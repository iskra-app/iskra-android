package wtf.iskra

import android.app.BroadcastOptions
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import wtf.iskra.core.notifications.PushTarget
import wtf.iskra.features.push.PushTransport

/**
 * Пуши `foss` — UnifiedPush (docs/PROMPT.md, 10.2): телефону без сервисов Google пуши везёт приложение-
 * дистрибьютор (ntfy и другие), а Matrix-шлюз у дистрибьютора свой. Sygnal в этом пути не участвует.
 *
 * Протокол — свой, а не библиотека `connector`: её третья версия тянет Tink (Google), а `foss` собирается
 * без единой библиотеки Google (решение 2026-10-20). Протокол на Android — несколько broadcast-интентов
 * (https://unifiedpush.org/developers/spec/android/): REGISTER/UNREGISTER — дистрибьютору,
 * NEW_ENDPOINT/MESSAGE/UNREGISTERED — от него в [UnifiedPushReceiver].
 */
object FlavorPush : PushTransport {
    @Synchronized
    override fun start(context: Context) {
        val available = distributors(context).map { it.packageName }
        val selected = distributor(context)?.takeIf { it in available } ?: available.firstOrNull()
        if (selected == null) stop(context) else register(context, selected)
    }

    @Synchronized
    override fun stop(context: Context) {
        val previous = connection(context)
        // Сначала отозвать доверие локально, даже если получателя уже нет на телефоне.
        save(context, UnifiedPushConnection(null, null, null))
        val distributor = previous.distributor ?: return
        val token = previous.token ?: return
        if (installed(context, distributor)) send(context, distributor, ACTION_UNREGISTER, token)
    }

    override fun state(context: Context): PushTransport.State = when {
        distributors(context).isEmpty() -> PushTransport.State.NO_DISTRIBUTOR
        preferences(context).getString(ENDPOINT, null) != null -> PushTransport.State.READY
        else -> PushTransport.State.WAITING
    }

    override fun distributors(context: Context): List<PushTransport.Distributor> {
        val manager = context.packageManager
        return manager.queryBroadcastReceivers(Intent(ACTION_REGISTER), PackageManager.GET_RESOLVED_FILTER)
            .mapNotNull { it.activityInfo?.applicationInfo }
            .filter { it.packageName != context.packageName }
            .distinctBy { it.packageName }
            .map { PushTransport.Distributor(it.packageName, manager.getApplicationLabel(it).toString()) }
    }

    override fun distributor(context: Context): String? = preferences(context).getString(DISTRIBUTOR, null)

    @Synchronized
    override fun choose(context: Context, packageName: String) {
        if (!installed(context, packageName)) return
        val previous = distributor(context)
        if (previous != null && previous != packageName) stop(context)
        register(context, packageName)
    }

    /** Адрес от дистрибьютора — только по нашему токену: остальное кто угодно мог прислать. */
    @Synchronized
    internal fun isOurs(context: Context, token: String, sender: String?): Boolean =
        connection(context).accepts(token, sender)

    @Synchronized
    internal fun rememberEndpoint(context: Context, token: String, endpoint: String): String? {
        val current = connection(context)
        if (!current.accepts(token, null)) return null
        val gateway = UnifiedPushConnection.gateway(endpoint) ?: return null
        save(context, UnifiedPushConnection(current.distributor, token, endpoint))
        return gateway
    }

    @Synchronized
    internal fun revoked(context: Context, token: String, registrationFailed: Boolean): Boolean {
        val current = connection(context)
        if (!current.accepts(token, null)) return false
        val next = current.revoked(registrationFailed)
        if (next === current) return false
        save(context, next)
        return true
    }

    @Synchronized
    internal fun acknowledge(context: Context, token: String, id: String?) {
        val current = connection(context)
        if (id == null || id.toByteArray().size > 100 || !current.accepts(token, null)) return
        val distributor = current.distributor ?: return
        broadcast(context, Intent(ACTION_MESSAGE_ACK).setPackage(distributor).putExtra(EXTRA_TOKEN, token).putExtra(EXTRA_ID, id))
    }

    private fun register(context: Context, distributor: String) {
        val next = connection(context).register(distributor)
        save(context, next)
        send(context, distributor, ACTION_REGISTER, checkNotNull(next.token))
    }

    private fun connection(context: Context) = with(preferences(context)) {
        UnifiedPushConnection(getString(DISTRIBUTOR, null), getString(TOKEN, null), getString(ENDPOINT, null))
    }

    private fun save(context: Context, next: UnifiedPushConnection) {
        preferences(context).edit()
            .putString(DISTRIBUTOR, next.distributor)
            .putString(TOKEN, next.token)
            .putString(ENDPOINT, next.endpoint)
            .apply()
        val target = next.endpoint?.let { endpoint ->
            UnifiedPushConnection.gateway(endpoint)?.let { PushTarget(endpoint, it) }
        }
        (context.applicationContext as IskraApplication).graph.push.targetChanged(target)
    }

    private fun send(context: Context, distributor: String, action: String, token: String) {
        val intent = Intent(action)
            .setPackage(distributor)
            .putExtra(EXTRA_TOKEN, token)
            .putExtra(EXTRA_APPLICATION, context.packageName)
            // AND_3: дистрибьютор узнаёт приложение по создателю этого интента, а не по словам в extras.
            .putExtra(EXTRA_PI, PendingIntent.getBroadcast(context, 0, Intent(PI_ACTION).setPackage(context.packageName), PendingIntent.FLAG_IMMUTABLE))
            .putStringArrayListExtra(EXTRA_FEATURES, arrayListOf(FEATURE_BYTES_MESSAGE))
        broadcast(context, intent)
    }

    /** Android 14 передаёт дистрибьютору подтверждённое системой имя нашего пакета. */
    private fun broadcast(context: Context, intent: Intent) {
        if (Build.VERSION.SDK_INT >= 34) {
            val options = BroadcastOptions.makeBasic().setShareIdentityEnabled(true).toBundle()
            context.sendBroadcast(intent, null, options)
        } else {
            context.sendBroadcast(intent)
        }
    }

    private fun installed(context: Context, packageName: String) = distributors(context).any { it.packageName == packageName }

    private fun preferences(context: Context) = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    private const val FILE = "iskra.unifiedpush"
    private const val TOKEN = "token"
    private const val DISTRIBUTOR = "distributor"
    private const val ENDPOINT = "endpoint"

    private const val ACTION_REGISTER = "org.unifiedpush.android.distributor.REGISTER"
    private const val ACTION_UNREGISTER = "org.unifiedpush.android.distributor.UNREGISTER"
    private const val ACTION_MESSAGE_ACK = "org.unifiedpush.android.distributor.MESSAGE_ACK"
    private const val FEATURE_BYTES_MESSAGE = "org.unifiedpush.android.distributor.feature.BYTES_MESSAGE"
    private const val PI_ACTION = "org.unifiedpush.android.connector.AUTH"

    internal const val EXTRA_TOKEN = "token"
    internal const val EXTRA_ID = "id"
    private const val EXTRA_APPLICATION = "application"
    private const val EXTRA_PI = "pi"
    private const val EXTRA_FEATURES = "features"
}

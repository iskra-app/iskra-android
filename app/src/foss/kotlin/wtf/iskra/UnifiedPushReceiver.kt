package wtf.iskra

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.BadParcelableException
import android.os.Build
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONObject
import wtf.iskra.core.notifications.PushPayload
import wtf.iskra.core.support.Log
import java.net.HttpURLConnection
import java.net.URL

/**
 * Что дистрибьютор UnifiedPush говорит приложению: адрес, сообщение, «больше не доставляю». Только
 * проводка: пуш уходит в `Push.handle` (`:features`), адрес — в `Push.targetChanged`. Сообщение и адрес
 * принимаются только с нашим токеном.
 */
class UnifiedPushReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val sender = if (Build.VERSION.SDK_INT >= 34) sentFromPackage else null
        val work = try {
            receive(context, intent, sender)
        } catch (_: BadParcelableException) {
            null
        } ?: return
        val pending = goAsync()
        scope.launch {
            try {
                work()
            } finally {
                pending.finish()
            }
        }
    }

    /** Изменения регистрации идут в порядке получения. Сетевой ответ уже не меняет адрес. */
    private fun receive(context: Context, intent: Intent, sender: String?): (suspend () -> Unit)? {
        val token = intent.getStringExtra(FlavorPush.EXTRA_TOKEN) ?: return null
        if (!FlavorPush.isOurs(context, token, sender)) return null
        when (intent.action) {
            ACTION_NEW_ENDPOINT -> {
                val endpoint = intent.getStringExtra(EXTRA_ENDPOINT) ?: return null
                val gateway = FlavorPush.rememberEndpoint(context, token, endpoint) ?: return null
                FlavorPush.acknowledge(context, token, intent.getStringExtra(FlavorPush.EXTRA_ID))
                return { if (FlavorPush.isOurs(context, token, sender)) checkGateway(gateway) }
            }
            ACTION_MESSAGE -> {
                val bytes = intent.getByteArrayExtra(EXTRA_BYTES) ?: intent.getStringExtra(EXTRA_MESSAGE)?.toByteArray()
                FlavorPush.acknowledge(context, token, intent.getStringExtra(FlavorPush.EXTRA_ID))
                if (bytes == null) return null
                return {
                    val payload = PushPayload.fromMatrixNotify(bytes.decodeToString())
                    if (payload != null && FlavorPush.isOurs(context, token, sender)) {
                        (context.applicationContext as IskraApplication).graph.push.handle(payload)
                    }
                }
            }
            ACTION_UNREGISTERED -> FlavorPush.revoked(context, token, registrationFailed = false)
            ACTION_REGISTRATION_FAILED -> {
                if (FlavorPush.revoked(context, token, registrationFailed = true)) {
                    Log.error(Log.Category.PUSH, "the UnifiedPush distributor refused to register us")
                }
            }
        }
        return null
    }

    /**
     * Matrix-шлюз дистрибьютора: тот же хост, путь `/_matrix/push/v1/notify` (так у ntfy и у
     * большинства). Спецификация велит спросить сам шлюз, и он отвечает `{"unifiedpush":{"gateway":"matrix"}}`;
     * не ответил — адрес всё равно этот: чужой общий шлюз узнал бы наш endpoint, а это хуже, чем
     * сказать в логе, что пуши могут не дойти.
     */
    private fun checkGateway(gateway: String) {
        val confirmed = runCatching {
            val connection = URL(gateway).openConnection() as HttpURLConnection
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.connectTimeout = DISCOVERY_TIMEOUT_MS
            connection.readTimeout = DISCOVERY_TIMEOUT_MS
            try {
                if (connection.responseCode != HttpURLConnection.HTTP_OK) return@runCatching false
                val body = connection.inputStream.use { UnifiedPushConnection.gatewayDocument(it) } ?: return@runCatching false
                JSONObject(body).optJSONObject("unifiedpush")?.optString("gateway") == "matrix"
            } finally {
                connection.disconnect()
            }
        }.getOrDefault(false)
        if (!confirmed) Log.error(Log.Category.PUSH, "the distributor did not confirm a Matrix gateway; pushes may not arrive")
    }

    private companion object {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        const val ACTION_NEW_ENDPOINT = "org.unifiedpush.android.connector.NEW_ENDPOINT"
        const val ACTION_MESSAGE = "org.unifiedpush.android.connector.MESSAGE"
        const val ACTION_UNREGISTERED = "org.unifiedpush.android.connector.UNREGISTERED"
        const val ACTION_REGISTRATION_FAILED = "org.unifiedpush.android.connector.REGISTRATION_FAILED"
        const val EXTRA_ENDPOINT = "endpoint"
        const val EXTRA_BYTES = "bytesMessage"
        const val EXTRA_MESSAGE = "message"
        const val DISCOVERY_TIMEOUT_MS = 5_000
    }
}

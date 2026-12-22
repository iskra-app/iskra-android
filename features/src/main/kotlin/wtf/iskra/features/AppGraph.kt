package wtf.iskra.features

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import wtf.iskra.features.push.Push
import wtf.iskra.features.push.PushRouter
import wtf.iskra.features.push.PushTransport
import wtf.iskra.features.push.RootPushes
import wtf.iskra.features.signin.MockSignIn
import wtf.iskra.features.update.Updates
import wtf.iskra.core.update.GitHubUpdateSource
import wtf.iskra.core.update.InstalledBuild
import wtf.iskra.core.update.UpdateChecker
import wtf.iskra.core.notifications.NotificationActions
import wtf.iskra.core.notifications.PushDecoder
import wtf.iskra.core.notifications.PushTargets
import wtf.iskra.core.rooms.LocalNames
import wtf.iskra.core.security.KeystoreSecrets
import wtf.iskra.core.security.SessionStore
import wtf.iskra.core.session.AuthenticationService
import wtf.iskra.core.support.AppEnvironment
import wtf.iskra.core.support.AppSettings
import wtf.iskra.core.support.DeviceDescription
import wtf.iskra.core.support.SdkLogging
import wtf.iskra.core.support.Strings

/**
 * Граф объектов приложения. DI-фреймворка нет, как и на iOS: всё собирается здесь, один раз на
 * процесс, и передаётся через конструкторы (docs/PROMPT.md, 2.2). Строит его `Application`.
 */
class AppGraph(
    context: Context,
    private val appVersion: String,
    /** Как пуши доезжают до телефона — у каждого flavor'а свой (`:app/src/gms`, `:app/src/foss`). */
    pushTransport: PushTransport,
    /** Значок уведомлений в строке состояния — знак Искры, живущий в `:app`. */
    notificationIcon: Int,
    /** Что это за сборка — для проверки обновлений: flavor, versionCode, разрешена ли проверка. */
    installed: InstalledBuild,
    /** Список библиотек, который плагин aboutlibraries кладёт в `:app` (`R.raw.aboutlibraries`). */
    private val librariesResource: Int = 0,
) {
    private val context: Context = context.applicationContext

    val environment = AppEnvironment(
        filesDir = context.filesDir,
        cacheDir = context.cacheDir,
        processName = context.packageName,
    )
    val secrets = KeystoreSecrets(environment.secretsDir)
    val settings = AppSettings(context)

    /** Замок приложения: щит над экранами и «Искра заперта» в уведомлениях. */
    val appLock = wtf.iskra.core.security.AppLock(context)

    init {
        // Открытые и игравшие прошлым запуском файлы — открытый текст на диске, и он больше никому не нужен.
        wtf.iskra.features.support.FileOpener.sweepOnLaunch(context)
    }
    val sessionStore = SessionStore(secrets)

    /** Мост: переключатель, адрес, relay'и (docs/PROMPT.md, 9.4). Переживает выход из аккаунта. */
    val tunnelSettings = wtf.iskra.core.transport.TunnelSettings(context)

    /**
     * Ключ nostr устройства — в своём каталоге и под своим ключом Keystore, отдельно от секретов
     * сеансов: выход их опустошает, а ключ, пересозданный после выхода, закрытый мост больше не узнал бы.
     */
    val tunnelIdentity = wtf.iskra.core.transport.TunnelIdentity(
        KeystoreSecrets(environment.transportSecretsDir, alias = "wtf.iskra.transport"),
    )

    /** Куда едут пуши этого телефона: выдаёт транспорт flavor'а, помнится для выхода. */
    val pushTargets = PushTargets(context)

    val authentication = AuthenticationService(
        environment = environment,
        sessionStore = sessionStore,
        deviceName = context.getString(wtf.iskra.core.R.string.device_android),
        userAgent = DeviceDescription.userAgent(appVersion),
        strings = Strings.of(context),
        pushTargets = pushTargets,
        localNames = LocalNames.of(context),
        networkWatch = wtf.iskra.core.support.NetworkWatch(context),
        knownDevices = wtf.iskra.core.session.KnownDevices(context),
        locationSource = wtf.iskra.features.location.DeviceLocationSource(context),
        stickerSources = { settings.stickerSources() },
        tunnelSettings = tunnelSettings,
        tunnelIdentity = tunnelIdentity,
        onSessionRemoved = ::accountRemoved,
    )

    /** Нажатия на уведомления и чат на экране — один на процесс (см. [PushRouter]). */
    val pushRouter = PushRouter()

    /** Пуш → уведомление. Транспорты flavor'ов зовут [Push.handle]. */
    val push = Push(
        context = context,
        decoder = PushDecoder(authentication, Strings.of(context)),
        actions = NotificationActions(authentication),
        router = pushRouter,
        targets = pushTargets,
        settings = settings,
        transport = pushTransport,
        smallIcon = notificationIcon,
        appLock = appLock,
    )

    /** Проверка и установка обновлений (docs/PROMPT.md, 19.1). */
    val updates = Updates(
        context = context,
        // С указанным мостом фоновая проверка не ходит вовсе: прямой запрос к GitHub — тот самый тихий
        // обход, а через мост GitHub не пройдёт (docs/PROMPT.md, 19.1).
        checker = UpdateChecker(GitHubUpdateSource(), settings, installed, language = { appLanguage(context) }, bridgeEnabled = { tunnelSettings.asksForBridge }),
        source = GitHubUpdateSource(),
    )

    init {
        SdkLogging.start(environment.logsDir)
        wtf.iskra.features.map.MapNetwork.client = authentication::outsideHttp
        wtf.iskra.features.media.MediaSendHub.smallIcon = notificationIcon
        wtf.iskra.features.location.LiveLocationHub.smallIcon = notificationIcon
    }

    /**
     * Корень приложения для этого запуска. [mockSignIn] — слова флага демо-входа (`MockSignIn`), null —
     * обычный запуск: тогда аккаунт устройства и, по флагу [demo] или «Бете», демо-сервер. В release
     * демо-входа нет ([MockSignIn.isAvailable]), и флаг ничего не меняет.
     */
    /** Ссылки на людей и комнаты, открытые снаружи: `MainActivity` кладёт, корень забирает. */
    val linkRouter = LinkRouter()

    /** Отправленное в Искру из общего меню Android: `MainActivity` кладёт, корень забирает. */
    val shareRouter = ShareRouter()

    /** Ярлыки недавних чатов: лаунчер и Direct Share. */
    val chatShortcuts = wtf.iskra.features.push.ChatShortcuts(context)

    /** Виджет «Избранные чаты»; перерисовывается и когда приложение запирается или отпирается: заперто — без лиц и имён. */
    val widgets = wtf.iskra.features.widget.WidgetPublisher(context)
    private val rootPushes = RootPushes(context, push, pushRouter, pushTargets)

    private suspend fun accountRemoved(sessionId: String, anyoneLeft: Boolean) {
        try {
            rootPushes.signedOut(sessionId, anyoneLeft)
        } finally {
            widgets.forget(sessionId)
        }
    }

    init {
        val scope = CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default)
        scope.launch {
            kotlinx.coroutines.flow.combine(appLock.isEnabled, appLock.isLocked) { enabled, locked -> enabled && locked }
                .distinctUntilChanged().drop(1).collect { widgets.redraw() }
        }
    }

    /** Задачи отправки медиа → хаб и сервис с уведомлением (`MediaSendService`). */
    private val mediaJobsChanged: (String, List<wtf.iskra.core.media.MediaSendJobs.Job>) -> Unit = { account, jobs ->
        wtf.iskra.features.media.MediaSendHub.update(account, jobs)
        if (jobs.any { !it.isFinished }) wtf.iskra.features.media.MediaSendService.start(context)
    }

    /** Трансляция геопозиции → хаб и сервис с уведомлением (`LiveLocationService`). */
    private val liveLocationChanged: (String, wtf.iskra.features.location.LiveLocationShare?) -> Unit = { account, share ->
        wtf.iskra.features.location.LiveLocationHub.update(account, share)
        if (share != null) wtf.iskra.features.location.LiveLocationService.start(context)
    }

    private val liveLocationStopper: ((() -> Unit)?) -> Unit = { wtf.iskra.features.location.LiveLocationHub.stopAll = it }

    fun rootModel(scope: CoroutineScope, demo: Boolean, mockSignIn: String?): RootModel {
        if (mockSignIn == null || !MockSignIn.isAvailable) {
            return RootModel(authentication, scope, demo, settings, pushes = rootPushes, updates = updates,
                librariesResource = librariesResource, mediaJobsChanged = mediaJobsChanged, liveLocationChanged = liveLocationChanged, liveLocationStopper = liveLocationStopper, links = linkRouter, shares = shareRouter, shortcuts = chatShortcuts, widgets = widgets, tunnel = tunnelSettings)
        }
        val words = MockSignIn.words(mockSignIn)
        return RootModel(
            MockSignIn.authentication(context, appVersion),
            scope,
            settings = settings,
            signInAddress = { MockSignIn.start(words) },
        )
    }
}

/** Язык приложения (`localeConfig`): на нём «Что нового» и заглушка сервера. */
internal fun appLanguage(context: Context): String =
    context.resources.configuration.locales[0]?.language?.ifEmpty { null } ?: "en"

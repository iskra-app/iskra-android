package wtf.iskra.core.support

import org.matrix.rustcomponents.sdk.LogLevel
import org.matrix.rustcomponents.sdk.TracingConfiguration
import org.matrix.rustcomponents.sdk.TracingFileConfiguration
import org.matrix.rustcomponents.sdk.initPlatform
import wtf.iskra.core.BuildConfig
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Запускает Rust SDK один раз за процесс. Даже при INFO в адресах видны идентификаторы
 * людей, комнат и событий. Журнал в logcat и на диске доступен только в сборках Debug.
 */
object SdkLogging {
    private val started = AtomicBoolean(false)

    /** Предел файлов журнала на диске: несколько дней обычной работы, а не история всей жизни. */
    private val MAX_TOTAL_BYTES: ULong = 16uL * 1024uL * 1024uL

    /** И не старше недели: журнал — для отладки того, что случилось недавно. */
    private val MAX_AGE_SECONDS: ULong = 7uL * 24uL * 60uL * 60uL

    // У старых сборок суффикс «log» был без точки. Удаляем только журналы SDK с датой,
    // даже если в этом каталоге появятся другие файлы. Ссылки не обходим.
    private val sdkLogName = Regex("""sdk\.\d{4}-(?:\d{2}-\d{2}(?:-\d{2}){0,2}|W\d{2})\.?log""")

    internal fun removeOldLogs(directory: File) {
        if (Files.isSymbolicLink(directory.toPath())) return
        directory.listFiles()?.forEach { file ->
            if (sdkLogName.matches(file.name) && !Files.isSymbolicLink(file.toPath()) && file.isFile && !file.delete()) {
                Log.error(Log.Category.SESSION, "не удалось удалить старый журнал SDK")
            }
        }
    }

    internal fun configuration(directory: File) = TracingConfiguration(
        logLevel = if (BuildConfig.DEBUG) LogLevel.INFO else LogLevel.ERROR,
        traceLogPacks = emptyList(),
        // У этих модулей SDK сохраняет DEBUG или TRACE даже при общем INFO.
        // Последнее правило для каждого модуля задаёт нужный уровень.
        extraTargets = if (BuildConfig.DEBUG) listOf(
            "matrix_sdk::client", "matrix_sdk_crypto", "matrix_sdk_crypto::olm::account",
            "matrix_sdk::authentication::oauth", "matrix_sdk::http_client",
        ) else emptyList(),
        writeToStdoutOrSystem = BuildConfig.DEBUG,
        writeToFiles = if (BuildConfig.DEBUG) TracingFileConfiguration(
            path = directory.absolutePath,
            filePrefix = "sdk",
            fileSuffix = "log",
            maxTotalSizeBytes = MAX_TOTAL_BYTES,
            maxAgeSeconds = MAX_AGE_SECONDS,
        ) else null,
        sentryConfig = null,
    )

    fun start(directory: File) {
        if (!started.compareAndSet(false, true)) return
        if (BuildConfig.DEBUG) directory.mkdirs() else removeOldLogs(directory)
        try {
            initPlatform(config = configuration(directory), useLightweightTokioRuntime = false)
        } catch (error: Exception) {
            // Бросает, только если платформа уже поднята, а это флаг выше исключает.
            Log.error(Log.Category.SESSION, "ошибка запуска SDK: ${Log.describe(error)}")
        }
    }
}

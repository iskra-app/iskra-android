package wtf.iskra.core.support

import org.matrix.rustcomponents.sdk.ClientException
import org.matrix.rustcomponents.sdk.LogLevel
import wtf.iskra.core.BuildConfig
import java.io.File
import java.io.FileNotFoundException
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Порт `LogTests`: в журнал идёт вид ошибки, а не то, что она несёт. */
class LogTest {
    @Test
    fun sdkDiagnosticsAreDebugOnly() {
        val config = SdkLogging.configuration(File("logs"))
        assertEquals(BuildConfig.DEBUG, config.writeToStdoutOrSystem)
        assertEquals(BuildConfig.DEBUG, config.writeToFiles != null)
        assertEquals(if (BuildConfig.DEBUG) LogLevel.INFO else LogLevel.ERROR, config.logLevel)
        assertTrue(config.traceLogPacks.isEmpty())
        assertNull(config.sentryConfig)
        val targets = setOf(
            "matrix_sdk::client", "matrix_sdk_crypto", "matrix_sdk_crypto::olm::account",
            "matrix_sdk::authentication::oauth", "matrix_sdk::http_client",
        )
        assertEquals(if (BuildConfig.DEBUG) targets else emptySet(), config.extraTargets.toSet())
    }

    @Test
    fun onlyOldSdkLogsAreRemoved() {
        val root = Files.createTempDirectory("iskra-sdk-logs").toFile()
        try {
            val logs = root.resolve("logs").apply { mkdir() }
            val names = listOf("sdk.2026-12-22log", "sdk.2026-12-22-17.log", "sdk.2026-W51.log")
            names.forEach { logs.resolve(it).writeText("old log") }
            val other = logs.resolve("sdk.notes.log").apply { writeText("keep") }
            val outside = root.resolve("sdk.2026-12-21log").apply { writeText("keep") }
            val link = Files.createSymbolicLink(logs.resolve("sdk.2026-12-20log").toPath(), outside.toPath())
            val parentLink = Files.createSymbolicLink(root.resolve("alias").toPath(), logs.toPath())
            SdkLogging.removeOldLogs(parentLink.toFile())
            assertTrue(names.all { logs.resolve(it).isFile })
            Files.delete(parentLink)
            SdkLogging.removeOldLogs(logs)
            SdkLogging.removeOldLogs(logs)
            assertTrue(names.none { logs.resolve(it).exists() })
            assertTrue(Files.isSymbolicLink(link))
            assertEquals("keep", other.readText())
            assertEquals("keep", outside.readText())
        } finally {
            root.resolve("alias").delete()
            root.deleteRecursively()
        }
    }

    @Test
    fun theServersWordsStayOut() {
        val described = Log.describe(ClientException.Generic("Пароль hunter2 неверен", "details"))
        assertEquals("ClientException.Generic", described)
        assertFalse("hunter2" in described)
    }

    @Test
    fun theUsersFileNameStaysOut() {
        val described = Log.describe(FileNotFoundException("/storage/паспорт_скан.pdf"))
        assertEquals("FileNotFoundException", described)
    }
}

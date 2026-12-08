package wtf.iskra.x

import android.content.Context
import android.content.ContextWrapper
import android.util.Base64
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import wtf.iskra.x.account.ArchiveRecovery
import wtf.iskra.x.account.ArchiveRefused
import wtf.iskra.x.account.DevicePairing
import wtf.iskra.x.account.PairingQr
import wtf.iskra.x.foundation.AccountSession
import wtf.iskra.x.foundation.AndroidAccountStorage

@RunWith(AndroidJUnit4::class)
class DevicePairingTest {
    @Test
    fun activatedDeviceSurvivesReopenAndRefusesTamperedPairing() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val testDirectory = Files.createTempDirectory(context.cacheDir.toPath(), "pairing-").toFile()
        val destination = object : ContextWrapper(context) {
            override fun getApplicationContext(): Context = this
            override fun getNoBackupFilesDir(): File = testDirectory
        }
        val joining = DevicePairing(destination)
        assertFalse(ArchiveRecovery(destination).hasAccounts())
        AccountSession.open("iskra_x_sdk", File(testDirectory, "manager.sqlite3").absolutePath, ByteArray(32) { 59 }).use { manager ->
            val password = "synthetic test manager password"
            val export = sdk(manager, "register", "name" to "Synthetic manager", "device" to "Trusted fixture", "password" to password)
            val active = sdk(manager, "confirm_export", "file" to export.getString("file"),
                "recovery_key" to export.getString("recovery_key"), "password" to password)
            val root = active.getString("selected")
            val request = joining.begin(root, "Android fixture")

            val wrongRoot = joining.begin("1".repeat(64), "Wrong Root fixture")
            val refusal = runCatching { sdk(manager, "pair_approve", "offer" to objectValue(wrongRoot.offer), "code" to wrongRoot.opticalCode) }
            assertTrue(refusal.isFailure)

            val before = sdk(manager, "export_ledger").getJSONObject("ledger")
            val offerCode = opticalRoundtrip(request.opticalCode)
            val approved = sdk(manager, "pair_approve", "offer" to objectValue(request.offer), "code" to offerCode)
            val file = JSONObject().put("session", approved.getString("session"))
                .put("approval", approved.getJSONObject("approval")).toString().encodeToByteArray()
            val confirmation = approved.getJSONObject("confirmation")
            val optical = opticalRoundtrip(Base64.encodeToString(confirmation.toString().encodeToByteArray(), Base64.NO_WRAP))
            val digest = confirmation.getJSONArray("approval")
            digest.put(0, digest.getInt(0) xor 1)
            val corrupt = Base64.encodeToString(confirmation.toString().encodeToByteArray(), Base64.NO_WRAP)
            val invalid = runCatching { DevicePairing(destination).finish(request.session, file, corrupt) }
            assertTrue(invalid.exceptionOrNull() is ArchiveRefused)
            val oldRegistry = objectValue(file)
            oldRegistry.getJSONObject("approval").put("registry", before)
            val rolledBack = runCatching {
                DevicePairing(destination).finish(request.session, oldRegistry.toString().encodeToByteArray(), optical)
            }
            assertTrue(rolledBack.exceptionOrNull() is ArchiveRefused)
            assertFalse(ArchiveRecovery(destination).hasAccounts())

            val wrongSession = runCatching { DevicePairing(destination).finish(wrongRoot.session, file, optical) }
            assertTrue(wrongSession.exceptionOrNull() is ArchiveRefused)
            assertEquals(root, DevicePairing(destination).finish(request.session, file, optical))
            assertTrue(ArchiveRecovery(destination).hasAccounts())
            AndroidAccountStorage(destination).open("iskra_x_sdk").use { local ->
                assertEquals(root, sdk(local, "list").getString("selected"))
                val joinedLedger = sdk(local, "export_ledger").getJSONObject("ledger")
                val managerLedger = sdk(manager, "export_ledger").getJSONObject("ledger")
                assertEquals(managerLedger.toString(), joinedLedger.toString())
            }
            val replay = runCatching { DevicePairing(destination).finish(request.session, file, optical) }
            assertTrue(replay.exceptionOrNull() is ArchiveRefused)
        }
    }

    private fun objectValue(bytes: ByteArray): JSONObject = JSONObject(bytes.decodeToString(throwOnInvalidSequence = true))

    private fun opticalRoundtrip(code: String): String {
        val bitmap = PairingQr.render(code)
        return try { PairingQr.decode(bitmap) } finally { bitmap.recycle() }
    }

    private fun sdk(session: AccountSession, command: String, vararg fields: Pair<String, Any>): JSONObject {
        val call = JSONObject().put("command", command)
        fields.forEach { (key, value) -> call.put(key, value) }
        val bytes = call.toString().encodeToByteArray()
        val result = try { session.request(bytes) } finally { bytes.fill(0) }
        return try {
            val envelope = objectValue(result)
            check(envelope.isNull("error"))
            envelope.getJSONObject("data")
        } finally {
            result.fill(0)
        }
    }
}

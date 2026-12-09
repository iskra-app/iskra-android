package wtf.iskra.x

import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.system.Os
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import wtf.iskra.x.account.ArchiveRecovery
import wtf.iskra.x.account.ArchiveRefused
import wtf.iskra.x.account.EmergencyLock
import wtf.iskra.x.account.LocalDataState
import wtf.iskra.x.account.NativeGroups
import wtf.iskra.x.account.VaultCheckpoint
import wtf.iskra.x.account.VaultCheckpointRefused
import wtf.iskra.x.account.VaultFileTooLarge
import wtf.iskra.x.account.VaultPreview
import wtf.iskra.x.foundation.AccountSession
import wtf.iskra.x.foundation.AndroidAccountStorage

@RunWith(AndroidJUnit4::class)
class VaultRecoveryTest {
    @Test
    fun signedAppleVaultOpensReadOnlyAfterEmergencyAndRefusesRollback() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        assumeTrue("Run only on a fresh isolated emulator", InstrumentationRegistry.getArguments().getString("iskraXVaultFixture") == "true")
        val context = instrumentation.targetContext
        assertEquals("wtf.iskra.x.dev", context.packageName)
        val assets = instrumentation.context.assets
        val apple = assets.open("apple.iskravault").use { it.readBytes() }
        val appleKit = assets.open("apple-recovery-kit.json").use { it.readBytes() }
        val proof = assets.open("apple-vault-proof.json").bufferedReader().use { JSONObject(it.readText()) }
        val other = assets.open("vault-rollback-fixture.json").bufferedReader().use { JSONObject(it.readText()) }
        val resolver = context.contentResolver
        val docs = mutableListOf<Uri>()
        fun publish(bytes: ByteArray, extension: String = "iskravault"): Uri = document(resolver, extension).also { uri ->
            docs += uri
            resolver.openOutputStream(uri, "w")!!.use { it.write(bytes) }
        }

        val groups = NativeGroups(context)
        val emergency = EmergencyLock(context)
        val recovery = ArchiveRecovery(context)
        try {
            val preservedKit = publish(appleKit, "json")
            val preservedVault = publish(apple)
            seedActiveAccount(context)
            assertTrue(recovery.hasAccounts())
            emergency.eraseConfirmed()
            assertEquals(LocalDataState.Recovery, emergency.state().data)
            assertNull(groups.activeAccount())
            assertArrayEquals(appleKit, resolver.openInputStream(preservedKit)!!.use { it.readBytes() })
            assertArrayEquals(apple, resolver.openInputStream(preservedVault)!!.use { it.readBytes() })

            val revision = proof.getString("revision")
            val hash = proof.getString("hash")
            suspend fun applePreview(input: Uri, currentRevision: String = revision, currentHash: String = hash): VaultPreview =
                recovery.previewVault(preservedKit, input, proof.getString("password"), proof.getString("recovery_key"),
                    checkNotNull(VaultCheckpoint.parse(currentRevision, currentHash)))
            val result = applePreview(preservedVault)
            val expected = (0 until 18).map { "Synthetic Vault probe text $it\nEnd of encrypted sample" }.toSet()
            assertEquals(expected, result.messages.map { it.text }.toSet())
            assertEquals(18, result.total)
            assertEquals(0, result.missing)
            assertTrue(result.messages.none { it.truncated })
            val alternate = (if (hash.startsWith("0")) "1" else "0") + hash.drop(1)
            assertTrue(runCatching { applePreview(preservedVault, currentHash = alternate) }.exceptionOrNull() is VaultCheckpointRefused)
            assertTrue(runCatching { applePreview(preservedVault, currentRevision = ULong.MAX_VALUE.toString()) }
                .exceptionOrNull() is VaultCheckpointRefused)
            assertNull(VaultCheckpoint.parse("18446744073709551616", hash))
            assertNull(VaultCheckpoint.parse("0", hash))
            assertNull(VaultCheckpoint.parse(revision, "0".repeat(64)))
            assertTrue(runCatching { applePreview(publish(byteArrayOf(1, 2, 3))) }.exceptionOrNull() is ArchiveRefused)
            assertTrue(runCatching { applePreview(Uri.fromFile(File(context.cacheDir, "wrong-uri"))) }.exceptionOrNull() is ArchiveRefused)

            val large = publish(byteArrayOf(1))
            resolver.openFileDescriptor(large, "rw")!!.use { Os.ftruncate(it.fileDescriptor, 64L * 1024 * 1024 + 1) }
            assertTrue(runCatching { applePreview(large) }.exceptionOrNull() is VaultFileTooLarge)

            val portable = other.getJSONObject("portable")
            val head = portable.getJSONObject("head")
            fun hashFrom(json: JSONObject): String = json.bytes("hash").joinToString("") { "%02x".format(it.toInt() and 0xff) }
            val confirmed = checkNotNull(VaultCheckpoint.parse(head.getString("revision"), hashFrom(head)))
            val kit = publish(other.bytes("kit"), "json")
            suspend fun secondPreview(key: String) = recovery.previewVault(kit, publish(portable.bytes(key)),
                other.getString("password"), other.getString("code"), confirmed)
            assertTrue(secondPreview("bytes").messages.isNotEmpty())
            assertTrue(runCatching { secondPreview("previous") }.exceptionOrNull() is VaultCheckpointRefused)
            assertEquals(VaultPreview(total = 0, missing = 1, messages = emptyList()), secondPreview("partial"))

            assertArrayEquals(apple, resolver.openInputStream(preservedVault)!!.use { it.readBytes() })
            assertTrue(context.cacheDir.listFiles()!!.none { it.name.startsWith("iskra-x-vault-preview-") })
            assertFalse(recovery.hasAccounts())
            assertNull(groups.activeAccount())
            assertEquals(LocalDataState.Recovery, emergency.state().data)
        } finally { docs.forEach { resolver.delete(it, null, null) } }
        Unit
    }

    private fun document(resolver: ContentResolver, extension: String): Uri = checkNotNull(
        resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "iskra-vault-fixture-${UUID.randomUUID()}.$extension")
            put(MediaStore.MediaColumns.MIME_TYPE, if (extension == "json") "application/json" else "application/octet-stream")
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
        }),
    )

    private fun seedActiveAccount(context: Context) {
        AndroidAccountStorage(context).open("iskra_x_sdk").use { sdk ->
            val password = "Synthetic Vault local account password"
            val exported = account(sdk, JSONObject().put("command", "register").put("name", "Before emergency")
                .put("device", "Temporary Android").put("password", password))
            account(sdk, JSONObject().put("command", "confirm_export").put("file", exported.getString("file"))
                .put("recovery_key", exported.getString("recovery_key")).put("password", password))
        }
    }

    private fun account(session: AccountSession, request: JSONObject): JSONObject =
        JSONObject(session.request(request.toString().encodeToByteArray()).decodeToString()).getJSONObject("data")

    private fun JSONObject.bytes(name: String): ByteArray = getJSONArray(name).let { bytes ->
        ByteArray(bytes.length()) { bytes.getInt(it).toByte() }
    }
}

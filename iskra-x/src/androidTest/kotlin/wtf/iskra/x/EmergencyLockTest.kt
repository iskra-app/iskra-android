package wtf.iskra.x

import android.content.Context
import android.util.Base64
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.file.Files
import java.security.KeyStore
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import javax.crypto.KeyGenerator
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import wtf.iskra.x.account.ArchiveContent
import wtf.iskra.x.account.ArchiveRecovery
import wtf.iskra.x.account.DevicePairing
import wtf.iskra.x.account.EmergencyLock
import wtf.iskra.x.account.EmergencyState
import wtf.iskra.x.account.GroupDelivery
import wtf.iskra.x.account.LocalDataState
import wtf.iskra.x.account.NativeGroups
import wtf.iskra.x.foundation.AccountSession
import wtf.iskra.x.foundation.AndroidAccountStorage

@RunWith(AndroidJUnit4::class)
class EmergencyLockTest {
    @Test
    fun allLocalAccountsAreErasedAndRecoverySurvivesProcessRestart() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val phase = InstrumentationRegistry.getArguments().getString("iskraXEmergencyPhase")
        assumeTrue("Run only on a fresh isolated emulator", phase != null)
        val context = instrumentation.targetContext
        assertEquals("wtf.iskra.x.dev", context.packageName)
        val security = EmergencyLock(context)
        val groups = NativeGroups(context)
        val marker = File(context.noBackupFilesDir, "iskra-x-local-security/emergency-state")
        val sentinel = File(context.filesDir, "emergency-test-other-file")
        val roots = listOf("iskra-x-accounts", "iskra-x-native-groups", "iskra-x-attachments", "iskra-x-vault")
            .map { File(context.noBackupFilesDir, it) }
        when (phase) {
            "seed" -> {
                assertEquals(EmergencyState(LocalDataState.Ready, false), security.state())
                assertNull(groups.activeAccount())
                val first = AndroidAccountStorage(context).open(LIBRARY).use { register(it, "Synthetic first account") }
                val second = AndroidAccountStorage(context).open(LIBRARY).use { register(it, "Synthetic second account") }
                assertNotEquals(first, second)
                val account = checkNotNull(groups.activeAccount())
                val room = groups.create(account, "Synthetic emergency room")
                assertEquals(GroupDelivery.Queued, groups.send(account, room.id, QUEUED, groups.newNonce()).lines.single().delivery)
                writeSyntheticData(context, roots, sentinel)
                security.configure(PIN, PIN)
                assertEquals(EmergencyState(LocalDataState.Ready, true), security.state())
            }
            "erase" -> {
                val account = checkNotNull(groups.activeAccount())
                val room = groups.rooms(account).single()
                suspend fun assertPreserved() {
                    assertEquals(2, AndroidAccountStorage(context).open(LIBRARY).use { command(it, "list").getJSONArray("accounts").length() })
                    val queued = groups.timeline(account, room.id).lines.single()
                    assertEquals(QUEUED, queued.text)
                    assertEquals(GroupDelivery.Queued, queued.delivery)
                    assertTrue(roots.all { it.isDirectory })
                    assertTrue(DEVICE_ALIASES.all { keys().containsAlias(it) })
                }
                assertPreserved()
                repeat(2) { assertFalse(security.submit("536741")) }
                assertPreserved()
                val accountHandle = AndroidAccountStorage(context).open(LIBRARY)
                accountHandle.use {
                    val path = roots[1].resolve("test-open-handle.sqlite3")
                    accountHandle.openGroupWorkspace(path.absolutePath, ByteArray(32) { 170.toByte() }).use { groupHandle ->
                        assertTrue(decode(groupHandle.request(LIST)).isNull("error"))
                        assertTrue(security.submit(PIN))
                        assertEquals("no_account", decode(groupHandle.request(LIST)).getString("error"))
                        assertFalse(decode(accountHandle.request(LIST)).isNull("error"))
                    }
                }
                assertEquals(EmergencyState(LocalDataState.Recovery, false), security.state())
                assertNull(groups.activeAccount())
                assertTrue(runCatching { groups.timeline(account, room.id) }.isFailure)
                assertTrue(roots.none(File::exists))
                assertFalse(File(context.cacheDir, "emergency-cache").exists())
                assertTrue(DEVICE_ALIASES.none { keys().containsAlias(it) })
                assertTrue(keys().containsAlias(RETAINED_ALIAS))
                assertEquals(RETAINED, sentinel.readText())
            }
            "reopen" -> {
                assertEquals(EmergencyState(LocalDataState.Recovery, false), security.state())
                assertNull(groups.activeAccount())
                assertTrue(roots.none(File::exists))
                assertTrue(DEVICE_ALIASES.none { keys().containsAlias(it) })
                val fixture = instrumentation.context.assets.open("fixture.json").bufferedReader().use { JSONObject(it.readText()) }
                fun bytes(field: String): ByteArray = fixture.getJSONArray(field).let { array ->
                    ByteArray(array.length()) { array.getInt(it).toByte() }
                }
                val archive = ArchiveRecovery(context)
                assertEquals(ArchiveContent.Text(fixture.getString("plaintext")), archive.read(bytes("kit"), bytes("segment"),
                    fixture.getString("password"), fixture.getString("code")))
                assertFalse(archive.hasAccounts())
                assertEquals(LocalDataState.Recovery, security.state().data)
                assertNull(groups.activeAccount())
                restoreByPairing(context, security, groups)
            }
            "interrupt" -> {
                assertEquals(LocalDataState.Ready, security.state().data)
                assertTrue(ArchiveRecovery(context).hasAccounts())
                // Снимок очистки, прерванной после записи маркера и до удаления ключей.
                marker.writeText("E")
                assertTrue(keys().containsAlias(DEVICE_ALIASES.first()))
                assertTrue(runCatching { groups.activeAccount() }.isFailure)
                assertTrue(runCatching { ArchiveRecovery(context).hasAccounts() }.isFailure)
            }
            "resume" -> {
                assertEquals(LocalDataState.Erasing, security.state().data)
                security.resumeInterruptedErase()
                assertEquals(EmergencyState(LocalDataState.Recovery, false), security.state())
                assertNull(groups.activeAccount())
                assertTrue(roots.none(File::exists))
                assertTrue(DEVICE_ALIASES.none { keys().containsAlias(it) })
                assertEquals(RETAINED, sentinel.readText())
            }
            else -> error("Unknown emergency test phase")
        }
        Unit
    }

    private fun writeSyntheticData(context: Context, roots: List<File>, sentinel: File) {
        sentinel.writeText(RETAINED)
        val attachments = roots[2].apply { mkdirs() }
        attachments.resolve("encrypted-copy").writeText("Synthetic test attachment")
        Files.createSymbolicLink(attachments.resolve("outside-link").toPath(), sentinel.toPath())
        roots[3].apply { mkdirs() }.resolve("local-kit").writeText("Synthetic test recovery copy")
        File(context.cacheDir, "emergency-cache").writeText("Synthetic cache")
        KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(RETAINED_ALIAS, KeyProperties.PURPOSE_ENCRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }

    private suspend fun restoreByPairing(context: Context, security: EmergencyLock, groups: NativeGroups) {
        val pairing = DevicePairing(context)
        val path = File(context.filesDir, "independent-synthetic-pairing-account.sqlite3")
        AccountSession.open(LIBRARY, path.absolutePath, ByteArray(32) { 34 }).use { manager ->
            val root = register(manager, "Synthetic trusted manager")
            val offer = pairing.begin(root, "Replacement fixture device")
            val approved = command(manager, "pair_approve", "offer" to decode(offer.offer), "code" to offer.opticalCode)
            val approval = JSONObject().put("session", approved.getString("session"))
                .put("approval", approved.getJSONObject("approval")).toString().encodeToByteArray()
            val confirmation = Base64.encodeToString(approved.getJSONObject("confirmation").toString().encodeToByteArray(), Base64.NO_WRAP)
            assertTrue(runCatching { pairing.finish(offer.session, approval, "bad-code") }.isFailure)
            assertEquals(LocalDataState.Recovery, security.state().data)
            assertNull(groups.activeAccount())
            assertEquals(root, pairing.finish(offer.session, approval, confirmation))
            assertEquals(EmergencyState(LocalDataState.Ready, false), security.state())
            val account = checkNotNull(groups.activeAccount())
            assertEquals(root, account.root)
            assertTrue(groups.rooms(account).isEmpty())
        }
    }

    private fun register(session: AccountSession, name: String): String {
        val password = "Synthetic emergency test password"
        val exported = command(session, "register", "name" to name, "device" to "Test device", "password" to password)
        return command(session, "confirm_export", "file" to exported.getString("file"),
            "password" to password, "recovery_key" to exported.getString("recovery_key")).getString("selected")
    }

    private fun command(session: AccountSession, command: String, vararg fields: Pair<String, Any>): JSONObject {
        val request = JSONObject().put("command", command)
        fields.forEach { (key, value) -> request.put(key, value) }
        val envelope = decode(session.request(request.toString().encodeToByteArray()))
        check(envelope.isNull("error"))
        return envelope.getJSONObject("data")
    }

    private fun decode(bytes: ByteArray): JSONObject = JSONObject(bytes.decodeToString(throwOnInvalidSequence = true))

    private fun keys(): KeyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    companion object {
        private const val LIBRARY = "iskra_x_sdk"
        private const val PIN = "536740"
        private const val QUEUED = "Synthetic MLS ciphertext queued before the wipe"
        private const val RETAINED = "Outside the app-managed erasure paths"
        private const val RETAINED_ALIAS = "emergency.fixture.unrelated"
        private val LIST = """{"command":"list"}""".encodeToByteArray()
        private val DEVICE_ALIASES = listOf("wtf.iskra.x.account-storage.v1", "wtf.iskra.x.native-group-storage.v1", "wtf.iskra.x.emergency-pin.v1")
    }
}

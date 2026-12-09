package wtf.iskra.x

import android.content.Context
import android.content.ContextWrapper
import android.os.SystemClock
import android.util.Base64
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.file.Files
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNotEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import wtf.iskra.x.account.ArchiveRecovery
import wtf.iskra.x.account.ArchiveRefused
import wtf.iskra.x.account.DevicePairing
import wtf.iskra.x.account.GroupDelivery
import wtf.iskra.x.account.GroupRefused
import wtf.iskra.x.account.GroupScopeChanged
import wtf.iskra.x.account.GroupSyncStatus
import wtf.iskra.x.account.NativeGroups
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

    @Test
    fun protectedRegistrySurvivesSdkReplacement() = runBlocking {
        val phase = InstrumentationRegistry.getArguments().getString("iskraXSqlCipherPhase")
        assumeTrue("Run this probe in two phases across an APK replacement", phase == "seed" || phase == "verify")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals("wtf.iskra.x.dev", context.packageName)
        val fixture = File(context.noBackupFilesDir, "iskra-x-sqlcipher-compatibility")
        val marker = File(fixture, "expected")
        val destination = object : ContextWrapper(context) {
            override fun getApplicationContext(): Context = this
            override fun getNoBackupFilesDir(): File = fixture
        }
        val wrappedKey = File(fixture, "iskra-x-accounts/storage-key")
        val database = File(fixture, "iskra-x-accounts/accounts.sqlite3")
        if (phase == "seed") {
            assertFalse(marker.exists())
            AndroidAccountStorage(destination).open("iskra_x_sdk").use { session ->
                val password = "synthetic SQLCipher upgrade fixture"
                val export = sdk(session, "register", "name" to "Synthetic registry", "device" to "Previous APK", "password" to password)
                sdk(session, "confirm_export", "file" to export.getString("file"),
                    "recovery_key" to export.getString("recovery_key"), "password" to password)
                marker.writeText(registryFingerprint(session, wrappedKey))
            }
        } else {
            assertTrue(marker.isFile && database.isFile && wrappedKey.isFile)
            val expected = marker.readText()
            AndroidAccountStorage(destination).open("iskra_x_sdk").use { session ->
                assertEquals(expected, registryFingerprint(session, wrappedKey))
            }
        }
        val header = ByteArray(16)
        assertEquals(16, database.inputStream().use { it.read(header) })
        assertFalse(header.decodeToString().startsWith("SQLite format"))
    }

    @Test
    fun nativeMlsQueueIsKeystoreProtectedAndAccountBound() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals("wtf.iskra.x.dev", context.packageName)
        val directory = Files.createTempDirectory(context.cacheDir.toPath(), "native-groups-").toFile()
        val destination = groupScope(context, directory)
        val groups = NativeGroups(destination)
        assertEquals(null, groups.activeAccount())
        val firstRoot = groupAccount(destination, "First native account")
        val first = checkNotNull(groups.activeAccount())
        assertEquals(firstRoot, first.root)
        assertTrue(groups.rooms(first).isEmpty())
        val room = groups.create(first, "Authenticated group")
        assertTrue(groups.timeline(first, room.id).lines.isEmpty())

        val nonce = groups.newNonce()
        val pending = groups.send(first, room.id, "Native MLS test message", nonce)
        val line = pending.lines.single()
        assertEquals(GroupDelivery.Queued, line.delivery)
        assertEquals(firstRoot, line.senderId)
        assertTrue(line.outgoing && (line.timestampMs ?: 0) > 0)
        assertEquals(pending, groups.send(first, room.id, "Native MLS test message", nonce))
        assertTrue(runCatching { groups.send(first, room.id, "Changed plaintext", nonce) }.exceptionOrNull() is GroupRefused)
        assertTrue(runCatching { groups.timeline(first, "z".repeat(64)) }.exceptionOrNull() is GroupRefused)
        assertTrue(runCatching { groups.timeline(first, "1".repeat(64)) }.exceptionOrNull() is GroupRefused)

        val database = File(directory, "iskra-x-native-groups/${first.root}-${first.device}.sqlite3")
        val keys = java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        assertEquals(null, checkNotNull(keys.getKey("wtf.iskra.x.native-group-storage.v1", null)).encoded)
        val header = ByteArray(16)
        assertEquals(16, database.inputStream().use { it.read(header) })
        assertFalse(header.decodeToString().startsWith("SQLite format"))
        AndroidAccountStorage(destination).open("iskra_x_sdk").use { session ->
            assertTrue(runCatching { session.openGroupWorkspace(database.absolutePath, ByteArray(32) { 47 }).close() }.isFailure)
        }
        AndroidAccountStorage(destination).open("iskra_x_sdk", recoveryOnly = true).use { session ->
            assertTrue(runCatching {
                session.openGroupWorkspace(File(directory, "archive-only.sqlite3").absolutePath, ByteArray(32) { 48 }).close()
            }.isFailure)
        }

        val secondRoot = groupAccount(destination, "Second native account")
        assertNotEquals(firstRoot, secondRoot)
        assertTrue(runCatching { groups.rooms(first) }.exceptionOrNull() is GroupScopeChanged)
        val second = checkNotNull(groups.activeAccount())
        assertEquals(secondRoot, second.root)
        assertTrue(groups.rooms(second).isEmpty())
        assertTrue(runCatching { groups.timeline(second, room.id) }.exceptionOrNull() is GroupRefused)
        AndroidAccountStorage(destination).open("iskra_x_sdk").use { session ->
            sdk(session, "select", "id" to firstRoot)
        }
        assertEquals(pending, NativeGroups(destination).timeline(first, room.id))

        val session = AndroidAccountStorage(destination).open("iskra_x_sdk")
        session.use {
            val path = File(directory, "closed-account.sqlite3").absolutePath
            session.openGroupWorkspace(path, ByteArray(32) { 49 }).use { workspace ->
                session.close()
                val denied = JSONObject(workspace.request("""{"command":"list"}""".encodeToByteArray()).decodeToString())
                assertEquals("no_account", denied.getString("error"))
            }
        }
    }

    @Test
    fun nativeMlsQueueSurvivesProcessRestart() = runBlocking {
        val phase = InstrumentationRegistry.getArguments().getString("iskraXMlsPhase")
        assumeTrue("Run this probe on an isolated emulator in two separate processes", phase == "seed" || phase == "verify")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals("wtf.iskra.x.dev", context.packageName)
        val directory = File(context.noBackupFilesDir, "iskra-x-native-mls-probe")
        val marker = File(directory, "expected")
        val destination = groupScope(context, directory)
        val groups = NativeGroups(destination)
        val text = "Persisted native MLS queue"
        if (phase == "seed") {
            assertFalse(marker.exists())
            groupAccount(destination, "Native restart fixture")
            val account = checkNotNull(groups.activeAccount())
            val room = groups.create(account, "Native restart room")
            val line = groups.send(account, room.id, text, groups.newNonce()).lines.single()
            marker.writeText(JSONObject().put("room", room.id).put("event", line.id).put("time", line.timestampMs).toString())
        } else {
            val expected = JSONObject(marker.readText())
            val account = checkNotNull(groups.activeAccount())
            val line = groups.timeline(account, expected.getString("room")).lines.single()
            assertEquals(expected.getString("event"), line.id)
            assertEquals(expected.getLong("time"), line.timestampMs)
            assertEquals(text, line.text)
            assertEquals(GroupDelivery.Queued, line.delivery)
        }
    }

    @Test
    fun nativeMlsUsesOnlyThePinnedRelay() = runBlocking {
        val options = InstrumentationRegistry.getArguments()
        val port = options.getString("iskraXRelayPort")?.toIntOrNull()
        assumeTrue("Run with the loopback WSS relay fixture", port != null)
        val certificate = checkNotNull(options.getString("iskraXRelayCa"))
        val wrongCertificate = checkNotNull(options.getString("iskraXWrongCa"))
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals("wtf.iskra.x.dev", context.packageName)
        val directory = Files.createTempDirectory(context.cacheDir.toPath(), "native-relay-").toFile()
        val destination = groupScope(context, directory)
        groupAccount(destination, "Pinned relay fixture")
        val groups = NativeGroups(destination)
        val account = checkNotNull(groups.activeAccount())
        val room = groups.create(account, "Pinned relay room")
        val text = "Synthetic Android pinned relay text"
        val queued = groups.send(account, room.id, text, groups.newNonce()).lines.single()
        val address = "127.0.0.1:$port"
        val origin = "wss://relay-fixture.invalid:$port/"
        val pin = certificateFingerprint(certificate)
        assertEquals(GroupSyncStatus.RouteRequired, groups.synchronize(account, room.id).status)
        assertTrue(runCatching { groups.setRelay(account, 1, origin, address, certificate, "1".repeat(64)) }
            .exceptionOrNull() is GroupRefused)
        assertTrue(runCatching { groups.setRelay(account, 1, "ws://relay-fixture.invalid:$port/", address, certificate, pin) }
            .exceptionOrNull() is GroupRefused)
        assertTrue(runCatching { groups.setRelay(account, 1, origin, "relay-fixture.invalid:$port", certificate, pin) }
            .exceptionOrNull() is GroupRefused)
        assertTrue(groups.relays(account).isEmpty())

        groups.setRelay(account, 1, origin, address, wrongCertificate, certificateFingerprint(wrongCertificate))
        val rejected = groups.synchronize(account, room.id)
        assertEquals(GroupSyncStatus.WaitingForRelay, rejected.status)
        assertEquals(0, rejected.published)
        assertEquals(1, rejected.queued)
        assertEquals(queued, rejected.timeline.lines.single())

        groups.setRelay(account, 1, origin, address, certificate, pin)
        val reopened = NativeGroups(destination)
        assertEquals(pin, reopened.relays(account).single().fingerprint)
        delay(850) // Allow the native outbox's first retry delay to expire.
        val acknowledged = reopened.synchronize(account, room.id)
        assertEquals(GroupSyncStatus.Synchronized, acknowledged.status)
        assertEquals(1, acknowledged.published)
        assertEquals(0, acknowledged.received)
        assertEquals(0, acknowledged.queued)
        assertEquals(queued.copy(delivery = GroupDelivery.Published), acknowledged.timeline.lines.single())
        assertEquals(GroupDelivery.Published, NativeGroups(destination).timeline(account, room.id).lines.single().delivery)

        val stalled = groups.create(account, "Cancelled relay room")
        val stillQueued = groups.send(account, stalled.id, "Cancel this synthetic sync", groups.newNonce()).lines.single()
        ServerSocket(0, 1, InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))).use { socket ->
            val guestPort = socket.localPort
            groups.setRelay(account, 1, "wss://relay-fixture.invalid:$guestPort/", "127.0.0.1:$guestPort", certificate, pin)
            val sync = async { groups.synchronize(account, stalled.id) }
            withContext(Dispatchers.IO) {
                socket.soTimeout = 4000
                socket.accept().use { peer ->
                    val cancellation = SystemClock.elapsedRealtime()
                    sync.cancelAndJoin()
                    assertTrue(SystemClock.elapsedRealtime() - cancellation < 2000)
                    // Closing flags the in-flight native operation. A blocked socket read
                    // can finish at its existing three-second I/O deadline.
                    peer.soTimeout = 4000
                    while (peer.getInputStream().read() != -1) { /* Let the TLS ClientHello drain. */ }
                }
            }
            sync.join()
        }
        assertEquals(stillQueued, groups.timeline(account, stalled.id).lines.single())
        assertTrue(groups.removeRelay(account, 1).isEmpty())
        assertEquals(GroupSyncStatus.RouteRequired, groups.synchronize(account, stalled.id).status)
    }

    private fun certificateFingerprint(certificate: String): String = MessageDigest.getInstance("SHA-256")
        .digest(Base64.decode(certificate, Base64.NO_WRAP)).joinToString("") { "%02x".format(it.toInt() and 0xff) }

    private fun groupScope(context: Context, directory: File): Context = object : ContextWrapper(context) {
        override fun getApplicationContext(): Context = this
        override fun getNoBackupFilesDir(): File = directory
    }

    private fun groupAccount(context: Context, name: String): String = AndroidAccountStorage(context).open("iskra_x_sdk").use { session ->
        val password = "synthetic native chat fixture"
        val exported = sdk(session, "register", "name" to name, "device" to "Android groups test", "password" to password)
        sdk(session, "confirm_export", "file" to exported.getString("file"),
            "recovery_key" to exported.getString("recovery_key"), "password" to password).getString("selected")
    }

    private fun registryFingerprint(session: AccountSession, wrappedKey: File): String {
        val selected = sdk(session, "list").getString("selected")
        check(Regex("[0-9a-f]{64}").matches(selected))
        val registry = sdk(session, "export_ledger").getJSONObject("ledger").toString().encodeToByteArray()
        val hash = MessageDigest.getInstance("SHA-256")
        hash.update(selected.encodeToByteArray())
        hash.update(registry)
        return Base64.encodeToString(hash.digest(wrappedKey.readBytes()), Base64.NO_WRAP)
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

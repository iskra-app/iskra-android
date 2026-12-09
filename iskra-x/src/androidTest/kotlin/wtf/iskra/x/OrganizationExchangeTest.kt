package wtf.iskra.x

import android.content.Context
import android.content.ContextWrapper
import android.util.Base64
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.delay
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
import wtf.iskra.x.account.DevicePairing
import wtf.iskra.x.account.GroupAccount
import wtf.iskra.x.account.GroupManagement
import wtf.iskra.x.account.GroupOrganizationChange
import wtf.iskra.x.account.GroupRefused
import wtf.iskra.x.account.GroupSettingsSync
import wtf.iskra.x.account.GroupSyncStatus
import wtf.iskra.x.account.GroupTransport
import wtf.iskra.x.account.GroupTransportKind
import wtf.iskra.x.account.NativeGroups
import wtf.iskra.x.account.acceptGroupInvitation
import wtf.iskra.x.account.applyOrganization
import wtf.iskra.x.account.canSyncOrganization
import wtf.iskra.x.account.enableOrganization
import wtf.iskra.x.account.inviteGroupContact
import wtf.iskra.x.account.organization
import wtf.iskra.x.account.prepareGroupInvitation
import wtf.iskra.x.account.receiveGroupInvitations
import wtf.iskra.x.account.synchronizeOrganization
import wtf.iskra.x.account.trustGroupContact
import wtf.iskra.x.foundation.AccountSession
import wtf.iskra.x.foundation.AndroidAccountStorage

@RunWith(AndroidJUnit4::class)
class OrganizationExchangeTest {
    @Test
    fun explicitSettingsExchangeUsesSelectedWorkspaceAndPinnedRelay() = runBlocking {
        val phase = InstrumentationRegistry.getArguments().getString("iskraXExchangePhase")
        assumeTrue("Run on an isolated emulator with the local relay fixture", phase != null)
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals("wtf.iskra.x.dev", app.packageName)
        val fixture = File(app.noBackupFilesDir, "iskra-x-settings-exchange-test").apply { mkdirs() }
        when (phase) {
            "local" -> {
                val groups = NativeGroups(app)
                assertNull(groups.activeAccount())
                register(app, "Settings exchange UI")
                val account = checkNotNull(groups.activeAccount())
                assertFalse(groups.canSyncOrganization(account))
                assertTrue(runCatching { groups.synchronizeOrganization(account) }.exceptionOrNull() is GroupRefused)
                val settings = groups.create(account, "Exchange settings group")
                val chat = groups.create(account, "Exchange ordinary chat")
                val configured = groups.enableOrganization(account, settings.id)
                assertTrue(configured.shared)
                val pinned = groups.applyOrganization(account, GroupOrganizationChange.Pin(chat.id, true), groups.newNonce())
                assertTrue(groups.canSyncOrganization(account))
                val emptyRoute = groups.synchronizeOrganization(account)
                assertEquals(GroupSyncStatus.RouteRequired, emptyRoute.status)
                assertEquals(0L, emptyRoute.published)
                assertEquals(0L, emptyRoute.received)
                assertEquals(pinned, emptyRoute.organization)
                assertTrue(groups.relays(account).isEmpty())
            }
            "pair" -> {
                val owner = scope(app, fixture, "owner")
                val peer = scope(app, fixture, "peer")
                val root = register(owner, "Paired settings fixture")
                val pairing = DevicePairing(peer)
                val offer = pairing.begin(root, "Second fixture device")
                AndroidAccountStorage(owner).open(LIBRARY).use { manager ->
                    val reply = request(manager, JSONObject().put("command", "pair_approve")
                        .put("offer", JSONObject(offer.offer.decodeToString())).put("code", offer.opticalCode))
                    val approval = JSONObject().put("session", reply.getString("session"))
                        .put("approval", reply.getJSONObject("approval")).toString().encodeToByteArray()
                    val confirmation = Base64.encodeToString(reply.getJSONObject("confirmation").toString().encodeToByteArray(), Base64.NO_WRAP)
                    assertEquals(root, pairing.finish(offer.session, approval, confirmation))
                    fixture.resolve("root.txt").writeText(root)
                    fixture.resolve("ledger.json").writeText(request(manager, JSONObject().put("command", "export_ledger"))
                        .getJSONObject("ledger").toString())
                }
                val first = checkNotNull(NativeGroups(owner).activeAccount())
                val second = checkNotNull(NativeGroups(peer).activeAccount())
                assertEquals(first.root, second.root)
                assertNotEquals(first.device, second.device)
            }
            "network" -> exchange(app, fixture)
            "proxy_network" -> exchange(app, fixture, JSONObject(fixture.resolve("proxies.json").readText()))
            "proxy_upgrade" -> {
                val groups = NativeGroups(app)
                val local = checkNotNull(groups.activeAccount())
                val oldRelay = JSONObject(fixture.resolve("relay.json").readText())
                val settings = groups.deliverySettings(local)
                assertEquals(GroupTransport(GroupTransportKind.Direct, null), settings.transport)
                val saved = settings.routes.single()
                assertEquals(oldRelay.getString("relay"), saved.relay)
                assertEquals(oldRelay.getString("address"), saved.socket)
                assertEquals(oldRelay.getString("fingerprint"), saved.fingerprint)
                assertTrue(groups.canSyncOrganization(local))
            }
            "return" -> {
                val owner = NativeGroups(scope(app, fixture, "owner"))
                val first = checkNotNull(owner.activeAccount())
                val chat = owner.rooms(first).single { it.name == CHAT }.id
                assertArchiveArrived(owner, first, chat)
                fixture.resolve("chat.id").writeText(chat)
            }
            "reopen" -> reopen(app, fixture)
            "publish_local" -> {
                val groups = NativeGroups(app)
                val local = checkNotNull(groups.activeAccount())
                configure(groups, local, JSONObject(fixture.resolve("relay.json").readText()))
                val routes = groups.relays(local)
                val sent = groups.synchronizeOrganization(local)
                assertEquals(GroupSyncStatus.Synchronized, sent.status)
                assertEquals(1L, sent.published)
                assertEquals(0L, sent.received)
                assertEquals(routes, groups.relays(local))
                assertEquals(0L, groups.synchronizeOrganization(local).published)
            }
            else -> error("Unknown settings exchange fixture phase")
        }
        Unit
    }

    private suspend fun exchange(app: Context, fixture: File, proxies: JSONObject? = null) {
        val ownerContext = scope(app, fixture, "owner")
        val owner = NativeGroups(ownerContext)
        val peer = NativeGroups(scope(app, fixture, "peer"))
        val first = checkNotNull(owner.activeAccount())
        val second = checkNotNull(peer.activeAccount())
        val relay = JSONObject(fixture.resolve("relay.json").readText())
        val witness = fixture.resolve("witness.json").readText()
        assertTrue(owner.relays(first).isEmpty())
        assertTrue(peer.relays(second).isEmpty())
        configure(owner, first, relay)
        configure(peer, second, relay)
        val socks = proxies?.getString("socks5")
        val connect = proxies?.getString("http_connect")
        val denied = proxies?.getString("refused")
        val relayDenied = proxies?.getString("relay_refused")
        if (socks != null && connect != null) {
            owner.setTransport(first, GroupTransportKind.Socks5, socks)
            peer.setTransport(second, GroupTransportKind.HttpConnect, connect)
            peer.setRelay(second, 2, relay.getString("relay") + "without-ack", "", relay.getString("ca_der"),
                relay.getString("fingerprint"))
            val beforeRefusal = peer.deliverySettings(second)
            assertNull(beforeRefusal.routes.single { it.slot == 2 }.socket)
            assertTrue(runCatching { peer.setTransport(second, GroupTransportKind.Direct, "") }.exceptionOrNull() is GroupRefused)
            assertTrue(runCatching { peer.setTransport(second, GroupTransportKind.HttpConnect, "localhost:9000") }
                .exceptionOrNull() is GroupRefused)
            assertEquals(beforeRefusal, peer.deliverySettings(second))
        }
        val manager = GroupManagement(ownerContext, owner)
        suspend fun join(name: String, tryRefusedWitness: Boolean = false): String {
            val room = owner.create(first, name)
            val request = peer.prepareGroupInvitation(second, witness)
            val guest = owner.trustGroupContact(first, request.card.descriptor, request.card.fingerprint)
            assertEquals(second.device, guest.device)
            val card = manager.describe(first, room.id, witness)
            val inviter = peer.trustGroupContact(second, card.descriptor, card.fingerprint)
            assertEquals(first.device, inviter.device)
            if (tryRefusedWitness && socks != null && denied != null) {
                owner.setTransport(first, GroupTransportKind.Socks5, denied)
                val refused = owner.inviteGroupContact(first, room.id, guest)
                assertEquals(GroupSyncStatus.WaitingForContact, refused.status)
                owner.setTransport(first, GroupTransportKind.Socks5, socks)
            }
            val invitation = owner.inviteGroupContact(first, room.id, guest)
            assertEquals(GroupSyncStatus.Synchronized, invitation.status)
            val hint = peer.receiveGroupInvitations(second, request.id).single()
            assertEquals(room.id, hint.room)
            val joined = peer.acceptGroupInvitation(second, request.id, hint, name, listOf(inviter))
            assertEquals(room.id, joined.id)
            return room.id
        }

        val chat = join(CHAT, tryRefusedWitness = true)
        if (socks != null && relayDenied != null) {
            owner.send(first, chat, "Synthetic Android proxy exchange", owner.newNonce())
            owner.setTransport(first, GroupTransportKind.Socks5, relayDenied)
            val refused = owner.synchronize(first, chat)
            assertEquals(GroupSyncStatus.WaitingForRelay, refused.status)
            assertEquals(0, refused.published)
            assertEquals(1, refused.queued)
            owner.setTransport(first, GroupTransportKind.Socks5, socks)
            assertEquals(1, owner.synchronize(first, chat).published)
            val received = peer.synchronize(second, chat)
            assertEquals(1, received.received)
            assertEquals("Synthetic Android proxy exchange", received.timeline.lines.last().text)
        }
        val settings = join("Common empty settings")
        assertTrue(owner.enableOrganization(first, settings).shared)
        assertTrue(peer.enableOrganization(second, settings).shared)
        val ownerRoutes = owner.relays(first)
        val peerRoutes = peer.relays(second)

        owner.applyOrganization(first, GroupOrganizationChange.Pin(chat, true), owner.newNonce())
        val sent = exchangeWhenWitnessResponds(owner, first)
        assertEquals(GroupSyncStatus.Synchronized, sent.status)
        assertEquals(1L, sent.published)
        assertEquals(0L, sent.received)
        val delivered = exchangeWhenWitnessResponds(peer, second)
        assertEquals(GroupSyncStatus.Synchronized, delivered.status)
        assertEquals(0L, delivered.published)
        assertEquals(1L, delivered.received)
        assertEquals(listOf(chat), delivered.organization.pinnedRooms)

        peer.applyOrganization(second, GroupOrganizationChange.Archive(chat, true), peer.newNonce())
        assertEquals(1L, exchangeWhenWitnessResponds(peer, second).published)
        assertArchiveArrived(owner, first, chat)
        assertEquals(ownerRoutes, owner.relays(first))
        assertEquals(peerRoutes, peer.relays(second))
        if (socks != null && connect != null) {
            assertEquals(GroupTransport(GroupTransportKind.Socks5, socks), owner.deliverySettings(first).transport)
            assertEquals(GroupTransport(GroupTransportKind.HttpConnect, connect), peer.deliverySettings(second).transport)
        }
        fixture.resolve("chat.id").writeText(chat)
    }

    private suspend fun assertArchiveArrived(groups: NativeGroups, account: GroupAccount, chat: String) {
        val report = exchangeWhenWitnessResponds(groups, account)
        assertEquals(GroupSyncStatus.Synchronized, report.status)
        assertEquals(0L, report.published)
        assertEquals(1L, report.received)
        assertEquals(setOf(chat), report.organization.archivedRooms)
    }

    private suspend fun exchangeWhenWitnessResponds(groups: NativeGroups, account: GroupAccount): GroupSettingsSync {
        var result = groups.synchronizeOrganization(account)
        repeat(2) {
            if (result.status != GroupSyncStatus.WaitingForContact) return result
            assertEquals(0L, result.published)
            assertEquals(0L, result.received)
            // Повтор ждёт настоящего ответа свидетеля. Предыдущий вызов проверку не прошёл.
            delay(400)
            result = groups.synchronizeOrganization(account)
        }
        return result
    }

    private suspend fun reopen(app: Context, fixture: File) {
        val chat = fixture.resolve("chat.id").readText()
        for (role in listOf("owner", "peer")) {
            val groups = NativeGroups(scope(app, fixture, role))
            val account = checkNotNull(groups.activeAccount())
            val refresh = exchangeWhenWitnessResponds(groups, account)
            assertEquals(GroupSyncStatus.Synchronized, refresh.status)
            assertEquals(0L, refresh.published)
            assertEquals(0L, refresh.received)
            assertEquals(listOf(chat), refresh.organization.pinnedRooms)
            assertEquals(setOf(chat), refresh.organization.archivedRooms)
            assertEquals(groups.organization(account), refresh.organization)
        }
    }

    private suspend fun configure(groups: NativeGroups, account: GroupAccount, relay: JSONObject) {
        groups.setRelay(account, 1, relay.getString("relay"), relay.getString("address"), relay.getString("ca_der"),
            relay.getString("fingerprint"))
    }

    private fun scope(context: Context, base: File, role: String): Context = object : ContextWrapper(context) {
        override fun getApplicationContext(): Context = this
        override fun getNoBackupFilesDir(): File = base.resolve(role).apply { mkdirs() }
    }

    private fun register(context: Context, name: String): String = AndroidAccountStorage(context).open(LIBRARY).use { session ->
        val password = "Synthetic manual settings exchange password"
        val exported = request(session, JSONObject().put("command", "register").put("name", name)
            .put("device", "Temporary Android fixture").put("password", password))
        request(session, JSONObject().put("command", "confirm_export").put("file", exported.getString("file"))
            .put("recovery_key", exported.getString("recovery_key")).put("password", password)).getString("selected")
    }

    private fun request(session: AccountSession, json: JSONObject): JSONObject =
        JSONObject(session.request(json.toString().encodeToByteArray()).decodeToString()).getJSONObject("data")

    private companion object {
        const val LIBRARY = "iskra_x_sdk"
        const val CHAT = "Common ordinary chat"
    }
}

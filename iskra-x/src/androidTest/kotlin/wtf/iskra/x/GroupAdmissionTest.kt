package wtf.iskra.x

import android.content.Context
import android.content.ContextWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import wtf.iskra.x.account.*
import wtf.iskra.x.foundation.AccountSession
import wtf.iskra.x.foundation.AndroidAccountStorage

@RunWith(AndroidJUnit4::class)
class GroupAdmissionTest {
    @Test
    fun nativeAdmissionBetweenSeparateAndroidDevices() = runBlocking {
        val arguments = InstrumentationRegistry.getArguments()
        val phase = arguments.getString("iskraXAdmissionPhase")
        assumeTrue("Run on each isolated emulator using the local admission fixture", phase != null)
        val role = checkNotNull(arguments.getString("iskraXAdmissionRole"))
        check(role in setOf("owner", "guest", "member", "extra"))
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals("wtf.iskra.x.dev", target.packageName)
        val files = File(target.noBackupFilesDir, if (role == "extra") "iskra-x-admission-extra" else "iskra-x-admission-lab")
        val context = object : ContextWrapper(target) {
            override fun getApplicationContext(): Context = this
            override fun getNoBackupFilesDir(): File = files
        }
        val groups = NativeGroups(context)
        val management = GroupManagement(context, groups)
        if (phase == "seed") {
            assertNull(groups.activeAccount())
            seed(context, files, role)
            return@runBlocking
        }
        val local = checkNotNull(groups.activeAccount())
        val witness = { File(files, "witness.json").readText() }
        val relay = { JSONObject(File(files, "relay.json").readText()) }
        val applePeer = arguments.getString("iskraXApplePeer") == "true"
        val public = File(files, "public")
        val roomFile = File(files, "room.txt")

        suspend fun setRoute(withholdAck: Boolean = false) {
            val settings = relay()
            val url = settings.getString("relay").let { if (withholdAck) it.trimEnd('/') + "/without-ack" else it }
            groups.setRelay(local, 1, url, settings.getString("address"),
                settings.getString("ca_der"), settings.getString("fingerprint"))
            if (applePeer) {
                check(role == "guest" && !withholdAck)
                val backup = JSONObject(File(files, "backup-relay.json").readText())
                groups.setRelay(local, 2, backup.getString("relay"), backup.getString("address"),
                    backup.getString("ca_der"), backup.getString("fingerprint"))
            }
        }

        suspend fun verifyPeer(label: String = "peer"): GroupContact {
            val descriptor = File(files, "$label-card.json").readText()
            val independentlyConfirmed = File(files, "$label-card-fingerprint.txt").readText()
            val preview = groups.previewGroupContact(local, descriptor)
            assertNotEquals(local.root, preview.root)
            assertNotEquals(local.device, preview.device)
            assertTrue(runCatching { groups.trustGroupContact(local, descriptor, "1".repeat(64)) }.exceptionOrNull() is GroupRefused)
            return groups.trustGroupContact(local, descriptor, independentlyConfirmed).also { assertEquals(preview, it) }
        }

        when (phase) {
            "prepare" -> {
                check(role != "owner")
                setRoute()
                val prepared = groups.prepareGroupInvitation(local, witness())
                writeCard(public, prepared.card)
                assertEquals(prepared, NativeGroups(context).invitationSettings(local).request)
            }
            "invite", "hold_invite", "invite_later" -> {
                check(role == "owner")
                val hold = phase == "hold_invite"
                val later = phase == "invite_later"
                setRoute(hold)
                val guest = verifyPeer()
                val room = if (later) groups.rooms(local).single { it.id == roomFile.readText() }
                    else groups.create(local, "Android admission room")
                writeCard(public, management.describe(local, room.id, witness()))
                val sent = management.invite(local, room.id, guest)
                if (hold) {
                    assertEquals(GroupSyncStatus.WaitingForRelay, sent.report.status)
                    assertEquals(0, sent.report.published)
                    val pending = checkNotNull(sent.roster.pending)
                    assertEquals(guest.device, pending.device)
                    assertEquals(guest.fingerprint, pending.fingerprint)
                    assertEquals(room.epoch, pending.initialEpoch)
                    val rosterMember = sent.roster.membership.members.single { it.device == guest.device }
                    assertTrue(runCatching { management.remove(local, room.id, rosterMember) }.exceptionOrNull() is GroupRefused)
                } else {
                    assertEquals(GroupSyncStatus.Synchronized, sent.report.status)
                    assertEquals(if (later) 2 else 1, sent.report.published)
                    assertNull(sent.roster.pending)
                }
                roomFile.writeText(room.id)
            }
            "retry_invite" -> {
                check(role == "owner")
                val room = roomFile.readText()
                val reopened = management.roster(local, room)
                val pending = checkNotNull(reopened.pending)
                assertEquals(GroupOwnerChange.Invite, pending.change)
                assertEquals(pending.device, reopened.membership.members.single { !it.local }.device)
                setRoute()
                val result = management.retry(local, room)
                assertEquals(GroupSyncStatus.Synchronized, result.report.status)
                assertEquals(1, result.report.published)
                assertNull(result.roster.pending)
                assertNull(GroupManagement(context, groups).roster(local, room).pending)
            }
            "accept" -> {
                check(role == "guest" || role == "member")
                assertTrue(groups.rooms(local).isEmpty())
                val owner = verifyPeer()
                val prepared = checkNotNull(groups.invitationSettings(local).request)
                val hint = groups.receiveGroupInvitations(local, prepared.id).single()
                assertEquals(owner.root, hint.root)
                assertEquals(owner.device, hint.device)
                val joined = groups.acceptGroupInvitation(local, prepared.id, hint, "Approved Android room", listOf(owner))
                assertEquals(hint.room, joined.id)
                assertNull(groups.invitationSettings(local).request)
                assertTrue(runCatching { groups.acceptGroupInvitation(local, prepared.id, hint, "Replay", listOf(owner)) }.exceptionOrNull() is GroupRefused)
                roomFile.writeText(joined.id)
                public.resolve("room.txt").writeText(joined.id)
            }
            "accept_roster" -> {
                check(role == "guest")
                val inviter = verifyPeer()
                val member = verifyPeer("member")
                val extra = verifyPeer("extra")
                val prepared = checkNotNull(groups.invitationSettings(local).request)
                val hint = groups.receiveGroupInvitations(local, prepared.id).single()
                assertEquals(inviter.root, hint.root)
                assertEquals(inviter.device, hint.device)
                assertEquals(3, groups.invitationSettings(local).contacts.size)
                val invalid = listOf(
                    listOf(inviter),                     // Omit an actual verified leaf.
                    listOf(inviter, member, extra),      // Include a verified leaf outside this Welcome.
                    listOf(inviter, extra),              // Correct size, wrong verified leaf.
                    listOf(inviter, member, member),     // Repeat a device.
                    listOf(inviter, member.copy(fingerprint = "1".repeat(64))),
                    listOf(member),                      // Omit the verified inviter.
                )
                for (roster in invalid) {
                    assertTrue(runCatching {
                        groups.acceptGroupInvitation(local, prepared.id, hint, "Rejected roster", roster)
                    }.exceptionOrNull() is GroupRefused)
                    assertTrue(groups.rooms(local).isEmpty())
                    assertEquals(prepared, groups.invitationSettings(local).request)
                }
                val joined = groups.acceptGroupInvitation(local, prepared.id, hint, "Verified three-device room", listOf(inviter, member))
                assertEquals(hint.room, joined.id)
                assertEquals(hint.epoch, joined.epoch)
                val checked = management.roster(local, joined.id).membership.members.map { it.root to it.device }.toSet()
                assertEquals(setOf(local.root to local.device, inviter.root to inviter.device, member.root to member.device), checked)
                assertNull(groups.invitationSettings(local).request)
                roomFile.writeText(joined.id)
                public.resolve("room.txt").writeText(joined.id)
                public.resolve("roster-check.json").writeText(JSONObject().put("members", checked.size).put("epoch", joined.epoch)
                    .put("rejected_sets", invalid.size).toString())
            }
            "observe_added_member" -> {
                check(role == "member")
                val newcomer = verifyPeer("newcomer")
                val room = groups.rooms(local).single().id
                val before = management.roster(local, room)
                assertFalse(before.membership.members.any { it.device == newcomer.device })
                val synced = groups.synchronize(local, room)
                val after = management.roster(local, room)
                val contains = after.membership.members.any { it.root == newcomer.root && it.device == newcomer.device }
                val expected = arguments.getString("iskraXExpectRetainedAdvance") == "true"
                public.resolve("retained-sync.json").writeText(JSONObject().put("status", synced.status.wireValue)
                    .put("before_epoch", before.room.epoch).put("after_epoch", after.room.epoch)
                    .put("before_members", before.membership.members.size).put("after_members", after.membership.members.size)
                    .put("added_device_present", contains).toString())
                assertEquals(GroupSyncStatus.Synchronized, synced.status)
                assertEquals(expected, contains)
                assertEquals(if (expected) before.room.epoch + 1 else before.room.epoch, after.room.epoch)
                if (expected) {
                    val received = groups.synchronize(local, room).timeline.lines.single { it.text == GUEST_TEXT }
                    assertEquals(newcomer.root, received.senderId)
                    assertFalse(received.outgoing)
                }
            }
            "send", "queue", "deliver_queued" -> {
                val room = roomFile.readText()
                val text = if (role == "owner") OWNER_TEXT else GUEST_TEXT
                val timeline = if (phase == "deliver_queued") groups.timeline(local, room)
                    else groups.send(local, room, text, groups.newNonce())
                val queued = timeline.lines.single { it.text == text }
                assertEquals(GroupDelivery.Queued, queued.delivery)
                val staged = File(files, "queued-id.txt")
                if (phase == "queue") {
                    staged.writeText(queued.id)
                } else {
                    if (phase == "deliver_queued") assertEquals(staged.readText(), queued.id)
                    val sent = groups.synchronize(local, room)
                    assertEquals(1, sent.published)
                    assertEquals(GroupDelivery.Published, sent.timeline.lines.single { it.id == queued.id }.delivery)
                }
            }
            "receive", "reopen" -> {
                val room = roomFile.readText()
                val expected = when {
                    applePeer -> APPLE_TEXT
                    role == "guest" -> OWNER_TEXT
                    else -> GUEST_TEXT
                }
                val sender = groups.previewGroupContact(local, File(files, "peer-card.json").readText())
                assertTrue(sender in groups.invitationSettings(local).contacts)
                val timeline = if (phase == "receive") groups.synchronize(local, room).also {
                    assertEquals(GroupSyncStatus.Synchronized, it.status)
                    assertEquals(1, it.received)
                    assertEquals(0, groups.synchronize(local, room).received)
                }.timeline else groups.timeline(local, room)
                val row = timeline.lines.single { it.text == expected }
                assertEquals(sender.root, row.senderId)
                assertFalse(row.outgoing)
            }
            "guest_manage_denied" -> {
                check(role == "guest")
                val room = roomFile.readText()
                val roster = management.roster(local, room)
                assertFalse(roster.membership.owner)
                assertTrue(roster.candidates.isEmpty())
                val owner = roster.membership.members.single { it.owner }
                val verified = groups.invitationSettings(local).contacts.single()
                assertTrue(runCatching { management.describe(local, room, witness()) }.exceptionOrNull() is GroupRefused)
                assertTrue(runCatching { management.invite(local, room, verified) }.exceptionOrNull() is GroupRefused)
                assertTrue(runCatching { management.remove(local, room, owner) }.exceptionOrNull() is GroupRefused)
            }
            "remove" -> {
                check(role == "owner")
                val room = roomFile.readText()
                val before = management.roster(local, room)
                val guest = before.membership.members.single { !it.local }
                val removed = management.remove(local, room, guest)
                assertEquals(GroupSyncStatus.Synchronized, removed.report.status)
                assertEquals(before.room.epoch + 1, removed.roster.room.epoch)
                assertEquals(local.device, removed.roster.membership.members.single().device)
                assertNull(removed.roster.pending)
                groups.send(local, room, AFTER_REMOVAL, groups.newNonce())
                assertEquals(1, groups.synchronize(local, room).published)
            }
            "after_removal" -> {
                check(role == "guest")
                val room = roomFile.readText()
                val previous = groups.timeline(local, room)
                val result = groups.synchronize(local, room)
                assertEquals(GroupSyncStatus.Synchronized, result.status)
                assertEquals(0, result.received)
                assertFalse(result.timeline.lines.any { it.text == AFTER_REMOVAL })
                if (applePeer) {
                    // При исключении меняется адрес доставки MLS; удалённому Device управляющее событие не отправляется.
                    assertEquals(GroupRoomStatus.Active, previous.room.status)
                    assertTrue(previous.lines.any { it.text == APPLE_TEXT && !it.outgoing })
                    assertEquals(previous.room.epoch, result.timeline.room.epoch)
                    assertEquals(previous.lines, result.timeline.lines)
                    public.resolve("removed-observation.json").writeText(JSONObject().put("status", result.status.wireValue)
                        .put("received", result.received).put("epoch", result.timeline.room.epoch).toString())
                }
            }
            else -> error("Unknown admission phase")
        }
    }

    private fun seed(context: Context, files: File, role: String) {
        AndroidAccountStorage(context).open("iskra_x_sdk").use { session ->
            val password = "synthetic separate Android admission fixture"
            val export = sdk(session, JSONObject().put("command", "register").put("name", "Android $role")
                .put("device", "Separate $role device").put("password", password))
            val activated = sdk(session, JSONObject().put("command", "confirm_export").put("file", export.getString("file"))
                .put("password", password).put("recovery_key", export.getString("recovery_key")))
            val public = File(files, "public").apply { check(isDirectory || mkdirs()) }
            public.resolve("root.txt").writeText(activated.getString("selected"))
            public.resolve("ledger.json").writeText(sdk(session, JSONObject().put("command", "export_ledger")).getJSONObject("ledger").toString())
        }
    }

    private fun writeCard(directory: File, card: GroupContactCard) {
        directory.resolve("card.json").writeText(card.descriptor)
        directory.resolve("card-fingerprint.txt").writeText(card.fingerprint)
    }

    private fun sdk(session: AccountSession, command: JSONObject): JSONObject {
        val bytes = command.toString().encodeToByteArray()
        val response = try { session.request(bytes) } finally { bytes.fill(0) }
        return try {
            JSONObject(response.decodeToString()).also { check(it.isNull("error")) }.getJSONObject("data")
        } finally { response.fill(0) }
    }

    private companion object {
        const val OWNER_TEXT = "Android verified owner delivery"
        const val APPLE_TEXT = "Synthetic Apple to Android delivery"
        const val GUEST_TEXT = "Android verified guest delivery"
        const val AFTER_REMOVAL = "Android private text after removal"
    }
}

package wtf.iskra.x.account

import android.content.Context
import android.net.Uri
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

data class GroupContact(val root: String, val device: String, val fingerprint: String)
data class GroupContactCard(val descriptor: String, val fingerprint: String)
data class GroupInvitationRequest(val id: String, val card: GroupContactCard)
data class GroupInvitation internal constructor(val id: String, val root: String, val device: String, val room: String, val epoch: Long)
data class GroupInvitationSettings(val request: GroupInvitationRequest?, val contacts: List<GroupContact>)

private const val CARD_LIMIT = 100 * 1024
private const val WITNESS_LIMIT = 32 * 1024
const val MAX_GROUP_PEERS = 15 // The 16-leaf MLS limit includes this joining device.

suspend fun NativeGroups.invitationSettings(account: GroupAccount): GroupInvitationSettings = withWorkspace(account) { workspace ->
    val settings = workspace.call(command("delivery_settings"))
    GroupInvitationSettings(settings.optJSONObject("invite")?.let(::invitationRequest), groupContacts(settings))
}

suspend fun NativeGroups.prepareGroupInvitation(account: GroupAccount, witness: String): GroupInvitationRequest =
    withWorkspace(account) { workspace ->
        invitationRequest(workspace.call(command("prepare_invite").put("witness", checkedJson(witness, WITNESS_LIMIT))).getJSONObject("invite"))
    }

suspend fun NativeGroups.revokeGroupInvitation(account: GroupAccount, id: String): Boolean = withWorkspace(account) { workspace ->
    workspace.call(command("revoke_invite").put("id", digest(id))).getBoolean("revoked")
}

suspend fun NativeGroups.describeGroup(account: GroupAccount, room: String, witness: String): GroupContactCard = withWorkspace(account) { workspace ->
    val request = command("describe_group").put("room", digest(room)).put("witness", checkedJson(witness, WITNESS_LIMIT))
    card(workspace.call(request).getJSONObject("contact_card"))
}

suspend fun NativeGroups.previewGroupContact(account: GroupAccount, descriptor: String): GroupContact = withWorkspace(account) { workspace ->
    contact(workspace.call(command("preview_contact").put("descriptor", checkedJson(descriptor, CARD_LIMIT))).getJSONObject("contact"))
}

suspend fun NativeGroups.trustGroupContact(account: GroupAccount, descriptor: String, confirmedFingerprint: String): GroupContact =
    withWorkspace(account) { workspace ->
        val confirmed = digest(confirmedFingerprint.trim().replace(":", "").lowercase(Locale.ROOT))
        val request = command("trust_contact").put("descriptor", checkedJson(descriptor, CARD_LIMIT)).put("expected_fingerprint", confirmed)
        contact(workspace.call(request).getJSONObject("contact")).also { if (it.fingerprint != confirmed) throw GroupRefused() }
    }

suspend fun NativeGroups.inviteGroupContact(account: GroupAccount, roomId: String, recipient: GroupContact): GroupSync =
    withWorkspace(account) { workspace ->
        if (!groupMembership(workspace, account, roomId).owner) throw GroupRefused()
        if (recipient !in groupContacts(workspace.call(command("delivery_settings")))) throw GroupRefused()
        val request = command("invite_contact").put("room", digest(roomId))
            .put("account", digest(recipient.root)).put("device", digest(recipient.device))
        val result = workspace.call(request)
        parseGroupSync(projectedTimeline(result), result.getJSONObject("sync")).also { if (it.timeline.room.id != roomId) throw GroupRefused() }
    }

suspend fun NativeGroups.receiveGroupInvitations(account: GroupAccount, localRequest: String): List<GroupInvitation> =
    withWorkspace(account) { workspace ->
        val data = workspace.call(command("receive_invites").put("id", digest(localRequest)))
        data.getJSONArray("invites").objects { invitation ->
            val epoch = invitation.getLong("epoch")
            if (epoch <= 0) throw GroupRefused()
            GroupInvitation(digest(invitation.getString("id")), digest(invitation.getString("account")),
                digest(invitation.getString("device")), digest(invitation.getString("room")), epoch)
        }
    }

suspend fun NativeGroups.acceptGroupInvitation(
    account: GroupAccount, localRequest: String, invitation: GroupInvitation, name: String, roster: List<GroupContact>,
): GroupRoom =
    withWorkspace(account) { workspace ->
        val title = name.trim()
        if (title.isEmpty() || title.encodeToByteArray().size > 128) throw GroupRefused()
        val settings = workspace.call(command("delivery_settings"))
        if (settings.optJSONObject("invite")?.getString("id") != localRequest) throw GroupRefused()
        val current = groupContacts(settings).toSet()
        if (roster.size !in 1..MAX_GROUP_PEERS || roster.distinctBy(GroupContact::device).size != roster.size ||
            roster.none { it.root == invitation.root && it.device == invitation.device } ||
            roster.any { it.device == account.device || it !in current }
        ) throw GroupRefused()
        val contacts = JSONArray()
        roster.forEach { contacts.put(JSONObject().put("account", digest(it.root)).put("device", digest(it.device))) }
        val request = command("accept_invite").put("id", digest(localRequest)).put("event_id", digest(invitation.id))
            .put("name", title).put("contacts", contacts)
        val result = workspace.call(request)
        room(result.getJSONObject("room")).also { joined ->
            if (joined.id != invitation.room || joined.epoch != invitation.epoch || joined.status != GroupRoomStatus.Active) throw GroupRefused()
            val expected = roster.map { it.root to it.device }.toSet() + (account.root to account.device)
            val actual = groupMembership(workspace, account, joined.id).members.map { it.root to it.device }.toSet()
            if (actual != expected) throw GroupRefused()
        }
    }

/** Local document exchange keeps the descriptor separate from the confirmed fingerprint. */
class ChatInvitationFiles(context: Context) {
    private val app = context.applicationContext

    suspend fun read(uri: Uri): String = withTimeLimit {
        checkedJson(readAccountFile(app, uri, CARD_LIMIT).decodeToString(throwOnInvalidSequence = true), CARD_LIMIT)
    }

    suspend fun write(uri: Uri, descriptor: GroupContactCard) = withTimeLimit {
        if (uri.scheme != "content") throw GroupRefused()
        val data = checkedJson(descriptor.descriptor, CARD_LIMIT).encodeToByteArray()
        (app.contentResolver.openOutputStream(uri, "wt") ?: throw GroupRefused()).use { it.write(data) }
    }
}

internal fun command(name: String): JSONObject = JSONObject().put("command", name)

private fun checkedJson(text: String, limit: Int): String {
    if (text.isBlank() || text.length > limit || text.encodeToByteArray(throwOnInvalidSequence = true).size > limit) throw GroupRefused()
    return text
}

private fun contact(data: JSONObject): GroupContact = GroupContact(digest(data.getString("account")),
    digest(data.getString("device")), digest(data.getString("fingerprint")))

internal fun groupContacts(settings: JSONObject): List<GroupContact> = settings.getJSONArray("contacts").objects(::contact)

internal fun card(data: JSONObject): GroupContactCard = GroupContactCard(checkedJson(data.getString("descriptor"), CARD_LIMIT),
    digest(data.getString("fingerprint")))

private fun invitationRequest(data: JSONObject): GroupInvitationRequest = GroupInvitationRequest(digest(data.getString("id")), card(data))

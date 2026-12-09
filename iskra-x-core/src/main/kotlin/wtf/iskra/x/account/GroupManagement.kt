package wtf.iskra.x.account

import android.content.Context
import org.json.JSONObject
import wtf.iskra.x.foundation.GroupWorkspaceSession

data class GroupMember(val root: String, val device: String, val local: Boolean, val owner: Boolean)
data class GroupMembership(val members: List<GroupMember>, val owner: Boolean)

enum class GroupOwnerChange { Invite, Remove }

data class GroupOwnerPending internal constructor(
    val change: GroupOwnerChange, val root: String, val device: String, val initialEpoch: Long, val fingerprint: String?,
) {
    internal fun encode(): JSONObject = JSONObject().put("version", 1).put("change", change.name)
        .put("root", root).put("device", device).put("epoch", initialEpoch).put("fingerprint", fingerprint ?: JSONObject.NULL)

    internal companion object {
        fun decode(input: JSONObject): GroupOwnerPending {
            if (input.getInt("version") != 1) throw GroupRefused()
            val change = GroupOwnerChange.valueOf(input.getString("change"))
            val epoch = input.getLong("epoch")
            val fingerprint = if (input.isNull("fingerprint")) null else digest(input.getString("fingerprint"))
            if (epoch < 0 || (change == GroupOwnerChange.Invite) != (fingerprint != null)) throw GroupRefused()
            return GroupOwnerPending(change, digest(input.getString("root")), digest(input.getString("device")), epoch, fingerprint)
        }
    }
}

data class GroupOwnerRoster(
    val room: GroupRoom, val membership: GroupMembership, val candidates: List<GroupContact>, val pending: GroupOwnerPending?,
)

data class GroupOwnerResult(val roster: GroupOwnerRoster, val report: GroupSync)

/** Local intent is durable so a retry can only address the original verified device. The SDK owns the roster. */
class GroupManagement(context: Context, private val groups: NativeGroups) {
    private val journal = GroupOwnerJournal(NativeGroupStorage(context.applicationContext))

    suspend fun roster(account: GroupAccount, room: String): GroupOwnerRoster = groups.withWorkspace(account) { workspace ->
        journal.open(account, room) { record -> read(workspace, account, room, record.read()) }
    }

    suspend fun describe(account: GroupAccount, room: String, witness: String): GroupContactCard = groups.withWorkspace(account) { workspace ->
        if (!groupMembership(workspace, account, room).owner || witness.isBlank() || witness.encodeToByteArray().size > 32 * 1024) {
            throw GroupRefused()
        }
        val request = JSONObject().put("command", "describe_group").put("room", digest(room)).put("witness", witness)
        card(workspace.call(request).getJSONObject("contact_card"))
    }

    suspend fun invite(account: GroupAccount, room: String, contact: GroupContact): GroupOwnerResult = change(account, room) { roster ->
        if (contact !in roster.candidates) throw GroupRefused()
        GroupOwnerPending(GroupOwnerChange.Invite, contact.root, contact.device, roster.room.epoch, contact.fingerprint)
    }

    suspend fun remove(account: GroupAccount, room: String, member: GroupMember): GroupOwnerResult = change(account, room) { roster ->
        if (member.local || member !in roster.membership.members) throw GroupRefused()
        GroupOwnerPending(GroupOwnerChange.Remove, member.root, member.device, roster.room.epoch, null)
    }

    suspend fun retry(account: GroupAccount, room: String): GroupOwnerResult = change(account, room, prepare = null)

    private suspend fun change(account: GroupAccount, room: String, prepare: ((GroupOwnerRoster) -> GroupOwnerPending)?): GroupOwnerResult =
        groups.withWorkspace(account) { workspace ->
            journal.open(account, room) { record ->
                val previous = record.read()
                val current = read(workspace, account, room, previous)
                if (!current.membership.owner || (prepare != null && previous != null)) throw GroupRefused()
                val pending = prepare?.invoke(current) ?: previous ?: throw GroupRefused()
                val step = current.room.epoch - pending.initialEpoch
                val member = current.membership.members.any { it.root == pending.root && it.device == pending.device }
                val adding = pending.change == GroupOwnerChange.Invite
                val expectedMembership = if (step == 0L) !adding else adding
                if (step !in 0L..1L || member != expectedMembership) throw GroupRefused()
                if (adding) {
                    val settings = workspace.call(JSONObject().put("command", "delivery_settings"))
                    if (groupContacts(settings).none { it.root == pending.root && it.device == pending.device && it.fingerprint == pending.fingerprint }) {
                        throw GroupRefused()
                    }
                }
                if (previous == null) {
                    record.write(pending)
                    if (record.read() != pending) throw GroupRefused()
                }
                val command = if (adding) "invite_contact" else "remove_group_member"
                val result = workspace.call(JSONObject().put("command", command).put("room", room)
                    .put("account", pending.root).put("device", pending.device))
                val report = parseGroupSync(groups.projectedTimeline(result), result.getJSONObject("sync"))
                if (report.timeline.room.id != room || report.timeline.room.status != GroupRoomStatus.Active) throw GroupRefused()
                val updated = read(workspace, account, room, pending)
                if (report.status != GroupSyncStatus.Synchronized) return@open GroupOwnerResult(updated, report)
                val nowMember = updated.membership.members.any { it.root == pending.root && it.device == pending.device }
                if (nowMember != adding || updated.room.epoch - pending.initialEpoch != 1L) throw GroupRefused()
                record.clear()
                GroupOwnerResult(updated.copy(pending = null), report)
            }
        }

    private fun read(workspace: GroupWorkspaceSession, account: GroupAccount, id: String, pending: GroupOwnerPending?): GroupOwnerRoster {
        val membership = groupMembership(workspace, account, id)
        val room = groups.rooms(workspace).singleOrNull { it.id == id && it.status == GroupRoomStatus.Active } ?: throw GroupRefused()
        val candidates = if (membership.owner) {
            groupContacts(workspace.call(JSONObject().put("command", "delivery_settings"))).filter { contact ->
                membership.members.none { it.root == contact.root && it.device == contact.device }
            }
        } else emptyList()
        return GroupOwnerRoster(room, membership, candidates, pending.takeIf { membership.owner })
    }
}

internal fun groupMembership(workspace: GroupWorkspaceSession, account: GroupAccount, room: String): GroupMembership {
    val data = workspace.call(JSONObject().put("command", "group_members").put("room", digest(room)))
    val members = data.getJSONArray("members").objects { member ->
        GroupMember(digest(member.getString("account")), digest(member.getString("device")), member.getBoolean("local"), member.getBoolean("owner"))
    }
    val local = members.singleOrNull { it.local } ?: throw GroupRefused()
    val owner = data.getBoolean("can_remove")
    if (local.root != account.root || local.device != account.device || local.owner != owner || members.distinctBy(GroupMember::device).size != members.size) {
        throw GroupRefused()
    }
    return GroupMembership(members, owner)
}

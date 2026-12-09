package wtf.iskra.x.account

import org.json.JSONObject
import wtf.iskra.x.foundation.GroupWorkspaceSession

/** Изменения хранятся и применяются только в зашифрованном сторе SDK. */
data class GroupOrganization(val shared: Boolean, val archivedRooms: Set<String>, val pinnedRooms: List<String>) {
    fun visibleRooms(rooms: List<GroupRoom>, archived: Boolean): List<GroupRoom> {
        if (!shared) return rooms
        val rank = pinnedRooms.withIndex().associate { it.value to it.index }
        return rooms.filter { (it.id in archivedRooms) == archived }.sortedBy { rank[it.id] ?: Int.MAX_VALUE }
    }
}

sealed interface GroupOrganizationChange {
    val room: String

    data class Archive(override val room: String, val archived: Boolean) : GroupOrganizationChange
    data class Pin(override val room: String, val pinned: Boolean) : GroupOrganizationChange
}

data class GroupSettingsSync(val status: GroupSyncStatus, val published: Long, val received: Long, val organization: GroupOrganization)

suspend fun NativeGroups.organization(account: GroupAccount): GroupOrganization? = withWorkspace(account) { workspace ->
    if (roomList(workspace).canOrganize) organization(workspace) else null
}

suspend fun NativeGroups.canSyncOrganization(account: GroupAccount): Boolean = withWorkspace(account) { workspace ->
    roomList(workspace).canOrganize && settingsRoom(workspace) != null && organization(workspace).shared
}

suspend fun NativeGroups.synchronizeOrganization(account: GroupAccount): GroupSettingsSync = withWorkspace(account) { workspace ->
    if (!roomList(workspace).canOrganize) throw GroupRefused()
    val room = settingsRoom(workspace) ?: throw GroupRefused()
    if (!organization(workspace).shared) throw GroupRefused()
    val report = workspace.call(command("sync_settings")).getJSONObject("settings_sync")
    val status = groupSyncStatus(report.getString("status"))
    val published = report.checkedCount("published")
    val received = report.checkedCount("received")
    if (settingsRoom(workspace) != room) throw GroupRefused()
    val updated = organization(workspace).takeIf(GroupOrganization::shared) ?: throw GroupRefused()
    GroupSettingsSync(status, published, received, updated)
}

suspend fun NativeGroups.applyOrganization(account: GroupAccount, change: GroupOrganizationChange, nonce: String): GroupOrganization =
    withWorkspace(account) { workspace ->
        val id = digest(change.room)
        val catalog = roomList(workspace)
        if (!catalog.canOrganize || catalog.rooms.none { it.id == id }) throw GroupRefused()
        val body = JSONObject().put("room", id)
        when (change) {
            is GroupOrganizationChange.Archive -> body.put("kind", "archive").put("archived", change.archived)
            is GroupOrganizationChange.Pin -> body.put("kind", "pin").put("pinned", change.pinned)
        }
        val result = workspace.call(command("change_group_organization").put("nonce", digest(nonce))
            .put("organization_change", body)).organizationState()
        result.takeIf(GroupOrganization::shared) ?: throw GroupRefused()
    }

/** Назначается явно выбранная пустая группа. SDK проверяет происхождение и историю повторно. */
suspend fun NativeGroups.enableOrganization(account: GroupAccount, room: String): GroupOrganization = withWorkspace(account) { workspace ->
    val id = digest(room)
    val catalog = roomList(workspace)
    if (!catalog.canOrganize) throw GroupRefused()
    val current = settingsRoom(workspace)
    if (current == null) {
        val candidate = catalog.rooms.singleOrNull { it.id == id } ?: throw GroupRefused()
        val members = groupMembership(workspace, account, id)
        if (candidate.direct || candidate.status != GroupRoomStatus.Active ||
            members.members.any { it.root != account.root } ||
            workspace.call(command("timeline").put("room", id)).getJSONArray("messages").length() != 0) {
            throw GroupRefused()
        }
        val enabled = workspace.call(command("enable_settings_sync").put("room", id))
        if (enabled.getString("settings_room") != id) throw GroupRefused()
    } else if (current != id) throw GroupRefused()
    organization(workspace).takeIf(GroupOrganization::shared) ?: throw GroupRefused()
}

private fun organization(workspace: GroupWorkspaceSession): GroupOrganization =
    workspace.call(command("group_organization")).organizationState()

private fun settingsRoom(workspace: GroupWorkspaceSession): String? {
    val reply = workspace.call(command("settings_sync_status"))
    return if (reply.isNull("settings_room")) null else digest(reply.getString("settings_room"))
}

private fun JSONObject.checkedCount(field: String): Long {
    val count = when (val value = get(field)) {
        is Int -> value.toLong()
        is Long -> value
        else -> throw GroupRefused()
    }
    if (count < 0) throw GroupRefused()
    return count
}

private fun JSONObject.organizationState(): GroupOrganization {
    val data = getJSONObject("organization")
    fun entries(field: String): List<String> = data.getJSONArray(field).let { array ->
        List(array.length()) { digest(array.getString(it)) }.also { if (it.toSet().size != it.size) throw GroupRefused() }
    }
    return GroupOrganization(getBoolean("shared"), entries("archived_rooms").toSet(), entries("pinned_rooms"))
}

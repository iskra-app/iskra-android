package wtf.iskra.x.account

import org.json.JSONObject

data class GroupRoomList(val rooms: List<GroupRoom>, val canSearch: Boolean, val canOrganize: Boolean)

data class GroupSearchHit internal constructor(val room: GroupRoom, val message: String, val text: String)

private const val MAX_QUERY_BYTES = 512
private const val MAX_HITS = 60

suspend fun NativeGroups.searchMessages(account: GroupAccount, query: String): List<GroupSearchHit> {
    val text = query.trim()
    if (text.isEmpty()) return emptyList()
    if (text.length > MAX_QUERY_BYTES || '\u0000' in text) throw GroupRefused()
    val bytes = text.encodeToByteArray(throwOnInvalidSequence = true)
    try { if (bytes.size > MAX_QUERY_BYTES) throw GroupRefused() } finally { bytes.fill(0) }
    return withWorkspace(account) { workspace ->
        val catalog = roomList(workspace)
        if (!catalog.canSearch) throw GroupRefused()
        val rooms = catalog.rooms.associateBy(GroupRoom::id)
        val reply = workspace.call(JSONObject().put("command", "search").put("query", text)).getJSONArray("hits")
        if (reply.length() > MAX_HITS) throw GroupRefused()
        reply.objects { hit ->
            val room = rooms[digest(hit.getString("room"))] ?: throw GroupRefused()
            val message = digest(hit.getString("message"))
            val snippet = hit.get("text") as? String ?: throw GroupRefused()
            GroupSearchHit(room, message, snippet)
        }
    }
}

/** Подтверждает, что за время просмотра выдачи сообщение не изменилось и не было удалено. */
suspend fun NativeGroups.openSearchHit(account: GroupAccount, hit: GroupSearchHit): GroupTimeline? {
    val snapshot = timeline(account, hit.room.id)
    val current = snapshot.lines.singleOrNull { it.id == hit.message } ?: return null
    val text = current.attachmentName ?: current.text
    return snapshot.takeIf { !current.deleted && text == hit.text }
}

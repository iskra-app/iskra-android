package wtf.iskra.x.account

import android.content.Context
import java.io.IOException
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject
import wtf.iskra.x.foundation.AccountSession
import wtf.iskra.x.foundation.AndroidAccountStorage
import wtf.iskra.x.foundation.GroupWorkspaceSession

data class GroupAccount internal constructor(val root: String, val device: String, val name: String)

enum class GroupRoomStatus { Active, Removed, Conflict }
enum class GroupDelivery { Queued, Published, Read, Failed }

data class GroupRoom(val id: String, val name: String, val status: GroupRoomStatus, val epoch: Long, val direct: Boolean = false)
data class GroupLine(
    val id: String,
    val text: String?,
    val senderId: String,
    val sender: String?,
    val timestampMs: Long?,
    val outgoing: Boolean,
    val delivery: GroupDelivery?,
    val deleted: Boolean,
    val attachmentName: String?,
)
data class GroupTimeline(val room: GroupRoom, val lines: List<GroupLine>)

class GroupScopeChanged : IOException()
class GroupRefused : IOException()

private val hex = Regex("[a-f0-9]{64}")
private val random = SecureRandom()
private const val ROOM_NAME_BYTES = 128
private const val TEXT_BYTES = 16 * 1024

internal fun digest(value: String): String = value.takeIf { hex.matches(it) && it.any { digit -> digit != '0' } }
    ?: throw GroupRefused()

internal fun String.decodeDigest(): ByteArray {
    digest(this)
    return ByteArray(32) { index -> substring(index * 2, index * 2 + 2).toInt(16).toByte() }
}

/** Local, account-bound projection and outbox for authenticated native MLS groups. */
class NativeGroups(context: Context) {
    private val app = context.applicationContext
    private val accounts = AndroidAccountStorage(app)
    private val groups = NativeGroupStorage(app)
    private val localData = LocalDataAccess(app)

    suspend fun activeAccount(): GroupAccount? = withTimeLimit {
        localData.use(allowRecovery = true) {
            if (localData.state() == LocalDataState.Recovery) null else accounts.open(ACCOUNT_LIBRARY).use(::selected)
        }
    }

    suspend fun rooms(account: GroupAccount): List<GroupRoom> = withWorkspace(account, ::rooms)

    suspend fun roomList(account: GroupAccount): GroupRoomList = withWorkspace(account, ::roomList)

    suspend fun relays(account: GroupAccount): List<GroupRelay> = withWorkspace(account) { workspace ->
        readRelays(workspace.call(JSONObject().put("command", "delivery_settings")))
    }

    suspend fun deliverySettings(account: GroupAccount): GroupDeliverySettings = withWorkspace(account) { workspace ->
        readDeliverySettings(workspace.call(JSONObject().put("command", "delivery_settings")))
    }

    suspend fun setTransport(account: GroupAccount, kind: GroupTransportKind, address: String): GroupDeliverySettings {
        val transport = transportInput(kind, address)
        return withWorkspace(account) { workspace ->
            val settings = readDeliverySettings(workspace.call(JSONObject().put("command", "set_transport").put("transport", transport)))
            if (settings.transport?.kind != kind) throw GroupRefused()
            settings
        }
    }

    suspend fun setRelay(
        account: GroupAccount, slot: Int, relay: String, socket: String, certificate: String, fingerprint: String,
    ): List<GroupRelay> {
        if (slot !in 1..4) throw GroupRefused()
        val route = checkedRelayInput(relay, socket, certificate, fingerprint)
        return withWorkspace(account) { workspace ->
            readRelays(workspace.call(JSONObject().put("command", "set_route").put("slot", slot).put("route", route)))
        }
    }

    suspend fun removeRelay(account: GroupAccount, slot: Int): List<GroupRelay> = withWorkspace(account) { workspace ->
        if (slot !in 1..4) throw GroupRefused()
        readRelays(workspace.call(JSONObject().put("command", "remove_route").put("slot", slot)))
    }

    suspend fun synchronize(account: GroupAccount, roomId: String): GroupSync = withWorkspace(account) { workspace ->
        val snapshot = workspace.call(JSONObject().put("command", "sync").put("room", digest(roomId)))
        val timeline = projectedTimeline(snapshot)
        if (timeline.room.id != roomId) throw GroupRefused()
        parseGroupSync(timeline, snapshot.getJSONObject("sync"))
    }

    internal fun projectedTimeline(snapshot: JSONObject): GroupTimeline = GroupTimeline(
        room(snapshot.getJSONObject("room")), snapshot.getJSONArray("messages").objects(::line),
    )

    suspend fun create(account: GroupAccount, name: String): GroupRoom {
        val label = name.trim()
        validateText(label, ROOM_NAME_BYTES)
        return withWorkspace(account) { workspace ->
            room(workspace.call(JSONObject().put("command", "create").put("name", label)).getJSONObject("room"))
        }
    }

    suspend fun timeline(account: GroupAccount, roomId: String): GroupTimeline = withWorkspace(account) { workspace ->
        val snapshot = workspace.call(JSONObject().put("command", "timeline").put("room", digest(roomId)))
        timeline(workspace, roomId, snapshot)
    }

    fun newNonce(): String = ByteArray(32).also(random::nextBytes).joinToString("") { byte ->
        "%02x".format(byte.toInt() and 0xff)
    }

    suspend fun send(account: GroupAccount, roomId: String, text: String, nonce: String): GroupTimeline {
        validateText(text, TEXT_BYTES)
        return withWorkspace(account) { workspace ->
            val sent = workspace.call(JSONObject().put("command", "send").put("room", digest(roomId))
                .put("nonce", digest(nonce)).put("text", text))
            timeline(workspace, roomId, sent)
        }
    }

    private fun selected(session: AccountSession): GroupAccount? {
        val data = accountData(session, JSONObject().put("command", "list"))
        if (data.isNull("selected")) return null
        val root = digest(data.getString("selected"))
        val profile = data.getJSONArray("accounts").objects { it }.singleOrNull { it.getString("id") == root }
            ?: throw GroupRefused()
        if (!profile.getBoolean("active")) return null
        val local = profile.getJSONArray("devices").objects { it }.singleOrNull { it.getBoolean("local") }
            ?: throw GroupRefused()
        return GroupAccount(root, digest(local.getString("id")), profile.getString("name"))
    }

    internal suspend fun <T> withWorkspace(expected: GroupAccount, run: (GroupWorkspaceSession) -> T): T {
        val running = AtomicReference<GroupWorkspaceSession?>()
        val cancelled = AtomicBoolean()
        return try {
            withTimeLimit {
                localData.use(allowRecovery = false) {
                    accounts.open(ACCOUNT_LIBRARY).use { account ->
                        val scope = requireScope(account, expected)
                        try {
                            groups.open(account, scope).use { workspace ->
                                running.set(workspace)
                                if (cancelled.get()) throw CancellationException()
                                localData.workspace(workspace) { run(workspace) }
                            }
                        } finally {
                            requireScope(account, expected)
                        }
                    }
                }
            }
        } finally {
            // Timeout/cancellation also closes a workspace while the native call is in I/O.
            cancelled.set(true)
            running.getAndSet(null)?.close()
        }
    }

    private fun requireScope(account: AccountSession, expected: GroupAccount): GroupAccount {
        val scope = selected(account)
        if (scope == null || scope.root != expected.root || scope.device != expected.device) throw GroupScopeChanged()
        return scope
    }

    internal fun room(value: JSONObject): GroupRoom {
        if (value.getString("profile") != "native") throw GroupRefused()
        val status = when (value.getString("status")) {
            "active" -> GroupRoomStatus.Active
            "removed" -> GroupRoomStatus.Removed
            "conflict" -> GroupRoomStatus.Conflict
            else -> throw GroupRefused()
        }
        val epoch = value.getLong("epoch")
        if (epoch < 0) throw GroupRefused()
        return GroupRoom(digest(value.getString("id")), value.getString("name"), status, epoch, !value.isNull("direct"))
    }

    internal fun rooms(workspace: GroupWorkspaceSession): List<GroupRoom> = roomList(workspace).rooms

    internal fun roomList(workspace: GroupWorkspaceSession): GroupRoomList {
        val data = workspace.call(JSONObject().put("command", "list"))
        val capabilities = data.getJSONArray("capabilities").let { array ->
            List(array.length(), array::getString)
        }
        if ("native_groups" !in capabilities) throw GroupRefused()
        return GroupRoomList(data.getJSONArray("rooms").objects(::room), "group_search" in capabilities,
            "group_organization" in capabilities)
    }

    private fun timeline(workspace: GroupWorkspaceSession, id: String, data: JSONObject): GroupTimeline {
        val room = rooms(workspace).singleOrNull { it.id == id } ?: throw GroupRefused()
        return GroupTimeline(room, data.getJSONArray("messages").objects(::line))
    }

    private fun line(value: JSONObject): GroupLine {
        val delivery = when (value.nullableString("status")) {
            null -> null
            "queued" -> GroupDelivery.Queued
            "sent" -> GroupDelivery.Published
            "read" -> GroupDelivery.Read
            "failed" -> GroupDelivery.Failed
            else -> throw GroupRefused()
        }
        val outgoing = value.getBoolean("outgoing")
        val deleted = value.getBoolean("deleted")
        return GroupLine(
            digest(value.getString("id")),
            value.nullableString("text").takeUnless { deleted },
            digest(value.getString("sender_id")),
            value.nullableString("sender_name"),
            if (value.isNull("timestamp_ms")) null else value.getLong("timestamp_ms").takeIf { it > 0 },
            outgoing, delivery.takeIf { outgoing && !deleted }, deleted,
            value.optJSONObject("attachment")?.nullableString("filename").takeUnless { deleted },
        )
    }

    private fun validateText(text: String, limit: Int) {
        if (text.isBlank() || text.length > limit) throw GroupRefused()
        val utf8 = text.encodeToByteArray(throwOnInvalidSequence = true)
        try { if (utf8.size > limit) throw GroupRefused() } finally { utf8.fill(0) }
    }
}

private fun JSONObject.nullableString(key: String): String? = if (isNull(key)) null else getString(key)
internal inline fun <T> JSONArray.objects(read: (JSONObject) -> T): List<T> = List(length()) { read(getJSONObject(it)) }

internal fun GroupWorkspaceSession.call(command: JSONObject): JSONObject {
    val encoded = command.toString().encodeToByteArray()
    val result = try { request(encoded) } finally { encoded.fill(0) }
    return try {
        val json = JSONObject(result.decodeToString(throwOnInvalidSequence = true))
        if (json.getInt("version") != 1 || !json.isNull("error")) throw GroupRefused()
        json.getJSONObject("data")
    } finally {
        result.fill(0)
    }
}

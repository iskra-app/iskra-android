package wtf.iskra.x.account

import android.util.Base64
import java.security.MessageDigest
import java.util.Locale
import org.json.JSONObject

data class GroupRelay(val slot: Int, val relay: String, val socket: String?, val fingerprint: String)

enum class GroupTransportKind(val proxyKind: String?) {
    Direct(null), Socks5("socks5"), HttpConnect("http_connect"),
}

data class GroupTransport(val kind: GroupTransportKind, val address: String?)

data class GroupDeliverySettings(val routes: List<GroupRelay>, val transport: GroupTransport?)

enum class GroupSyncStatus(val wireValue: String) {
    Synchronized("synchronized"), WaitingForRelay("waiting_for_relay"),
    WaitingForContact("waiting_for_contact"), RouteRequired("route_required"),
}

data class GroupSync(val timeline: GroupTimeline, val status: GroupSyncStatus, val published: Int, val received: Int, val queued: Int)

internal fun checkedRelayInput(relay: String, socket: String, certificate: String, fingerprint: String): JSONObject {
    val origin = relay.trim()
    val address = socket.trim()
    if (origin.length !in 1..1024 || address.length > 64 || certificate.length !in 1..20_480) throw GroupRefused()
    val expected = fingerprint.trim().replace(":", "").lowercase(Locale.ROOT).decodeDigest()
    val base64 = certificate.filterNot(Char::isWhitespace)
    if (base64.length !in 1..16_384) throw GroupRefused()
    val der = try { Base64.decode(base64, Base64.NO_WRAP) } catch (_: IllegalArgumentException) { throw GroupRefused() }
    if (Base64.encodeToString(der, Base64.NO_WRAP) != base64 || !MessageDigest.isEqual(expected, MessageDigest.getInstance("SHA-256").digest(der))) {
        throw GroupRefused()
    }
    return JSONObject().put("relay", origin).put("ca_der", base64).apply {
        if (address.isNotEmpty()) put("address", address)
    }
}

internal fun readRelays(settings: JSONObject): List<GroupRelay> {
    val routes = settings.getJSONArray("routes")
    if (routes.length() > 4) throw GroupRefused()
    val result = List(routes.length()) { index ->
        val route = routes.getJSONObject(index)
        val slot = route.getInt("slot")
        val fingerprint = route.getString("tls_fingerprint")
        fingerprint.decodeDigest()
        if (slot !in 1..4) throw GroupRefused()
        val address = if (route.isNull("address")) null else route.get("address") as? String ?: throw GroupRefused()
        GroupRelay(slot, route.getString("relay"), address, fingerprint)
    }
    if (result.map(GroupRelay::slot).toSet().size != result.size) throw GroupRefused()
    return result
}

internal fun readDeliverySettings(settings: JSONObject): GroupDeliverySettings {
    // У старого SDK нет этой секции и экран оставляет прежние настройки реле.
    val transport = if (settings.has("transport")) readTransport(settings.getJSONObject("transport")) else null
    val routes = readRelays(settings)
    if (transport?.kind?.proxyKind == null && routes.any { it.socket == null }) throw GroupRefused()
    return GroupDeliverySettings(routes, transport)
}

private fun readTransport(value: JSONObject): GroupTransport = when (value.getString("mode")) {
    "direct" -> {
        if (value.has("proxy")) throw GroupRefused()
        GroupTransport(GroupTransportKind.Direct, null)
    }
    "private" -> {
        val proxy = value.getJSONObject("proxy")
        val kind = GroupTransportKind.entries.singleOrNull { it.proxyKind == proxy.getString("kind") } ?: throw GroupRefused()
        val address = proxy.get("address") as? String ?: throw GroupRefused()
        if (address.length !in 1..64) throw GroupRefused()
        GroupTransport(kind, address)
    }
    else -> throw GroupRefused()
}

internal fun transportInput(kind: GroupTransportKind, address: String): JSONObject {
    val proxy = kind.proxyKind
    if (proxy == null) return JSONObject().put("mode", "direct")
    val endpoint = address.trim()
    if (endpoint.length !in 1..64) throw GroupRefused()
    // SDK проверяет числовой SocketAddr без системного DNS и валидирует весь пул реле.
    return JSONObject().put("mode", "private").put("proxy", JSONObject().put("kind", proxy).put("address", endpoint))
}

internal fun parseGroupSync(timeline: GroupTimeline, report: JSONObject): GroupSync {
    val status = groupSyncStatus(report.getString("status"))
    val published = report.getInt("published")
    val received = report.getInt("received")
    val queued = report.getInt("queued")
    if (published < 0 || received < 0 || queued < 0) throw GroupRefused()
    return GroupSync(timeline, status, published, received, queued)
}

internal fun groupSyncStatus(value: String): GroupSyncStatus =
    GroupSyncStatus.entries.singleOrNull { it.wireValue == value } ?: throw GroupRefused()

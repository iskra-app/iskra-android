package wtf.iskra.x.account

import android.util.Base64
import java.security.MessageDigest
import java.util.Locale
import org.json.JSONObject

data class GroupRelay(val slot: Int, val relay: String, val socket: String, val fingerprint: String)

enum class GroupSyncStatus { Synchronized, WaitingForRelay, WaitingForContact, RouteRequired }

data class GroupSync(val timeline: GroupTimeline, val status: GroupSyncStatus, val published: Int, val received: Int, val queued: Int)

internal fun checkedRelayInput(relay: String, socket: String, certificate: String, fingerprint: String): JSONObject {
    val origin = relay.trim()
    val address = socket.trim()
    if (origin.length !in 1..1024 || address.length !in 1..64 || certificate.length !in 1..20_480) throw GroupRefused()
    val expected = fingerprint.trim().replace(":", "").lowercase(Locale.ROOT).decodeDigest()
    val base64 = certificate.filterNot(Char::isWhitespace)
    if (base64.length !in 1..16_384) throw GroupRefused()
    val der = try { Base64.decode(base64, Base64.NO_WRAP) } catch (_: IllegalArgumentException) { throw GroupRefused() }
    if (Base64.encodeToString(der, Base64.NO_WRAP) != base64 || !MessageDigest.isEqual(expected, MessageDigest.getInstance("SHA-256").digest(der))) {
        throw GroupRefused()
    }
    return JSONObject().put("relay", origin).put("address", address).put("ca_der", base64)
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
        GroupRelay(slot, route.getString("relay"), route.getString("address"), fingerprint)
    }
    if (result.map(GroupRelay::slot).toSet().size != result.size) throw GroupRefused()
    return result
}

internal fun parseGroupSync(timeline: GroupTimeline, report: JSONObject): GroupSync {
    val status = when (report.getString("status")) {
        "synchronized" -> GroupSyncStatus.Synchronized
        "waiting_for_relay" -> GroupSyncStatus.WaitingForRelay
        "waiting_for_contact" -> GroupSyncStatus.WaitingForContact
        "route_required" -> GroupSyncStatus.RouteRequired
        else -> throw GroupRefused()
    }
    val published = report.getInt("published")
    val received = report.getInt("received")
    val queued = report.getInt("queued")
    if (published < 0 || received < 0 || queued < 0) throw GroupRefused()
    return GroupSync(timeline, status, published, received, queued)
}

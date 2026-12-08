package wtf.iskra.x.account

import android.content.Context
import android.net.Uri
import android.util.Base64
import org.json.JSONObject
import wtf.iskra.x.foundation.AndroidAccountStorage

/** Подписанный файл и секретный оптический код передаются раздельно. */
class PairingRequest internal constructor(val session: String, val offer: ByteArray, val opticalCode: String)

class DevicePairing(context: Context) {
    private val app = context.applicationContext
    private val storage = AndroidAccountStorage(app)

    suspend fun begin(confirmedRoot: String, name: String): PairingRequest = withTimeLimit {
        val root = confirmedRoot.trim().lowercase()
        val label = name.trim()
        if (!isDigest(root) || root.all { it == '0' } || label.isEmpty() || label.encodeToByteArray().size > 128) {
            throw ArchiveRefused()
        }
        storage.open(ACCOUNT_LIBRARY, recoveryOnly = true).use { sdk ->
            val result = accountData(sdk, JSONObject().put("command", "pair_offer").put("root", root).put("label", label))
            val session = result.getString("session")
            val offer = result.getJSONObject("offer").toString().encodeToByteArray()
            val code = result.getString("pairing_code")
            if (!isDigest(session) || code.length !in 1..512) throw ArchiveRefused()
            PairingRequest(session, offer, code)
        }
    }

    suspend fun saveOffer(destination: Uri, request: PairingRequest) = withTimeLimit {
        if (destination.scheme != "content") throw ArchiveRefused()
        val output = app.contentResolver.openOutputStream(destination, "wt") ?: throw ArchiveRefused()
        output.use { it.write(request.offer) }
    }

    suspend fun finish(session: String, approval: Uri, opticalCode: String): String = withTimeLimit {
        finishFiles(session, readAccountFile(app, approval), opticalCode)
    }

    suspend fun finish(session: String, approval: ByteArray, opticalCode: String): String = withTimeLimit {
        finishFiles(session, approval, opticalCode)
    }

    private fun finishFiles(session: String, file: ByteArray, opticalCode: String): String {
        if (!isDigest(session) || file.size !in 1..MAX_ACCOUNT_FILE_BYTES || opticalCode.length !in 1..512) {
            throw ArchiveRefused()
        }
        val decoded = Base64.decode(opticalCode, Base64.NO_WRAP)
        val confirmation = try { JSONObject(decoded.decodeToString(throwOnInvalidSequence = true)) } finally { decoded.fill(0) }
        val message = JSONObject(file.decodeToString(throwOnInvalidSequence = true))
        if (message.length() != 2 || message.optString("session") != session) throw ArchiveRefused()
        return storage.open(ACCOUNT_LIBRARY, recoveryOnly = true).use { sdk ->
            val result = accountData(sdk, JSONObject().put("command", "pair_finish").put("session", session)
                .put("approval", message.getJSONObject("approval")).put("code", confirmation))
            val root = result.getString("selected")
            if (!isDigest(root)) throw ArchiveRefused()
            root
        }
    }

    private fun isDigest(value: String): Boolean = value.length == 64 && value.all { it in '0'..'9' || it in 'a'..'f' }
}

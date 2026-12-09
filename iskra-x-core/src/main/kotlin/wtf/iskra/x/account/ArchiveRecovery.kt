package wtf.iskra.x.account

import android.content.Context
import android.net.Uri
import android.util.Base64
import java.io.IOException
import org.json.JSONObject
import wtf.iskra.x.foundation.AndroidAccountStorage

class ArchiveTimeout : IOException()
class ArchiveRefused : IOException()

sealed interface ArchiveContent {
    data class Text(val text: String) : ArchiveContent
    data object Binary : ArchiveContent
}

/** В сеансе для чтения архива команды активации остаются недоступны интерфейсу. */
class ArchiveRecovery(context: Context) {
    private val app = context.applicationContext
    private val storage = AndroidAccountStorage(app)
    private val localData = LocalDataAccess(app)

    suspend fun hasAccounts(): Boolean = withTimeLimit {
        localData.use(allowRecovery = true) {
            storage.open(ACCOUNT_LIBRARY, recoveryOnly = true).use { session ->
                accountData(session, JSONObject().put("command", "list")).getJSONArray("accounts").length() > 0
            }
        }
    }

    suspend fun read(kit: Uri, segment: Uri, password: String, code: String): ArchiveContent = withTimeLimit {
        readFiles(readAccountFile(app, kit), readAccountFile(app, segment), password, code)
    }

    suspend fun read(kit: ByteArray, segment: ByteArray, password: String, code: String): ArchiveContent = withTimeLimit {
        readFiles(kit, segment, password, code)
    }

    private fun readFiles(kit: ByteArray, segment: ByteArray, password: String, code: String): ArchiveContent {
        if (kit.isEmpty() || kit.size > MAX_ACCOUNT_FILE_BYTES || segment.isEmpty() || segment.size > MAX_ACCOUNT_FILE_BYTES ||
            password.length !in 8..1024 || code.length !in 1..80
        ) throw ArchiveRefused()
        return localData.use(allowRecovery = true) {
            storage.open(ACCOUNT_LIBRARY, recoveryOnly = true).use { session ->
                val opened = accountData(session, JSONObject()
                    .put("command", "open_recovery")
                    .put("file", Base64.encodeToString(kit, Base64.NO_WRAP))
                    .put("password", password)
                    .put("recovery_key", code))
                if (opened.optString("access") != "archive_only" || !opened.isNull("freshness_request")) {
                    throw ArchiveRefused()
                }
                val contents = accountData(session, JSONObject().put("command", "read_archive")
                    .put("segment", JSONObject(segment.decodeToString(throwOnInvalidSequence = true))))
                val plain = Base64.decode(contents.getString("archive_segment"), Base64.NO_WRAP)
                try {
                    if (plain.size > MAX_PREVIEW_BYTES) ArchiveContent.Binary
                    else runCatching { ArchiveContent.Text(plain.decodeToString(throwOnInvalidSequence = true)) }
                        .getOrElse { ArchiveContent.Binary }
                } finally {
                    plain.fill(0)
                }
            }
        }
    }

    private companion object {
        const val MAX_PREVIEW_BYTES = 256 * 1024
    }
}

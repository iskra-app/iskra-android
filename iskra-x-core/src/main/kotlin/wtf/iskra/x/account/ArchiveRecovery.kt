package wtf.iskra.x.account

import android.content.Context
import android.net.Uri
import android.util.Base64
import java.io.IOException
import org.json.JSONObject
import wtf.iskra.x.foundation.AccountSession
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

    suspend fun previewVault(kit: Uri, vault: Uri, password: String, code: String, checkpoint: VaultCheckpoint): VaultPreview {
        val source = VaultPreviewInput(app, localData)
        return try {
            withTimeLimit {
                checkCredentials(password, code)
                val credentials = readAccountFile(app, kit)
                try {
                    source.read(vault) { path ->
                        withOpenedArchive(credentials, password, code) { session ->
                            val snapshot = accountData(session, JSONObject().put("command", "preview_vault_file")
                                .put("path", path).put("revision", checkpoint.revision.toString().toBigInteger())
                                .put("hash", checkpoint.hash)) { error ->
                                if (error == "checkpoint") VaultCheckpointRefused() else ArchiveRefused()
                            }
                            vaultPreview(snapshot)
                        }
                    }
                } finally { credentials.fill(0) }
            }
        } finally { source.cancelIfPending() }
    }

    private fun vaultPreview(snapshot: JSONObject): VaultPreview {
        val total = snapshot.getInt("total")
        val missing = snapshot.getInt("missing")
        val array = snapshot.getJSONArray("messages")
        if (total < 0 || missing < 0 || array.length() != minOf(total, MAX_VAULT_MESSAGES)) throw ArchiveRefused()
        val messages = array.objects { row ->
            val id = row.getString("id")
            val text = row.getString("text")
            if (!MESSAGE_ID.matches(id) || text.codePointCount(0, text.length) > MAX_VAULT_CHARACTERS) throw ArchiveRefused()
            VaultPreviewMessage(id, text, row.getBoolean("truncated"))
        }
        if (messages.distinctBy(VaultPreviewMessage::id).size != messages.size) throw ArchiveRefused()
        return VaultPreview(total, missing, messages)
    }

    private fun readFiles(kit: ByteArray, segment: ByteArray, password: String, code: String): ArchiveContent {
        if (segment.isEmpty() || segment.size > MAX_ACCOUNT_FILE_BYTES) throw ArchiveRefused()
        return withOpenedArchive(kit, password, code) { session ->
            val contents = accountData(session, JSONObject().put("command", "read_archive")
                .put("segment", JSONObject(segment.decodeToString(throwOnInvalidSequence = true))))
            val plain = Base64.decode(contents.getString("archive_segment"), Base64.NO_WRAP)
            try {
                if (plain.size > MAX_PREVIEW_BYTES) ArchiveContent.Binary
                else runCatching { ArchiveContent.Text(plain.decodeToString(throwOnInvalidSequence = true)) }
                    .getOrElse { ArchiveContent.Binary }
            } finally { plain.fill(0) }
        }
    }

    private fun <T> withOpenedArchive(kit: ByteArray, password: String, code: String, action: (AccountSession) -> T): T {
        checkCredentials(password, code)
        if (kit.isEmpty() || kit.size > MAX_ACCOUNT_FILE_BYTES) throw ArchiveRefused()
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
                action(session)
            }
        }
    }

    private fun checkCredentials(password: String, code: String) {
        if (password.length !in 8..1024 || code.length !in 1..80) throw ArchiveRefused()
    }

    private companion object {
        const val MAX_PREVIEW_BYTES = 256 * 1024
        const val MAX_VAULT_MESSAGES = 50
        const val MAX_VAULT_CHARACTERS = 2_000
        val MESSAGE_ID = Regex("[a-f0-9]{64}")
    }
}

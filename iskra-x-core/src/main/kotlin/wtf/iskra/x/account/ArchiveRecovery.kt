package wtf.iskra.x.account

import android.content.Context
import android.net.Uri
import android.util.Base64
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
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

    suspend fun hasAccounts(): Boolean = withTimeLimit {
        storage.open(LIBRARY, recoveryOnly = true).use { session ->
            data(session, JSONObject().put("command", "list")).getJSONArray("accounts").length() > 0
        }
    }

    suspend fun read(kit: Uri, segment: Uri, password: String, code: String): ArchiveContent = withTimeLimit {
        readFiles(readFile(kit), readFile(segment), password, code)
    }

    suspend fun read(kit: ByteArray, segment: ByteArray, password: String, code: String): ArchiveContent = withTimeLimit {
        readFiles(kit, segment, password, code)
    }

    private fun readFiles(kit: ByteArray, segment: ByteArray, password: String, code: String): ArchiveContent {
        if (kit.isEmpty() || kit.size > MAX_FILE_BYTES || segment.isEmpty() || segment.size > MAX_FILE_BYTES ||
            password.length !in 8..1024 || code.length !in 1..80
        ) throw ArchiveRefused()
        return storage.open(LIBRARY, recoveryOnly = true).use { session ->
            val opened = data(session, JSONObject()
                .put("command", "open_recovery")
                .put("file", Base64.encodeToString(kit, Base64.NO_WRAP))
                .put("password", password)
                .put("recovery_key", code))
            if (opened.optString("access") != "archive_only" || !opened.isNull("freshness_request")) {
                throw ArchiveRefused()
            }
            val contents = data(session, JSONObject().put("command", "read_archive")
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

    private fun readFile(uri: Uri): ByteArray {
        if (uri.scheme != "content") throw ArchiveRefused()
        val source = app.contentResolver.openInputStream(uri) ?: throw ArchiveRefused()
        return source.use { input ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(READ_BUFFER_BYTES)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                if (output.size() + count > MAX_FILE_BYTES) throw ArchiveRefused()
                output.write(buffer, 0, count)
            }
            output.toByteArray()
        }
    }

    private fun data(session: AccountSession, command: JSONObject): JSONObject {
        val request = command.toString().encodeToByteArray()
        val reply = try { session.request(request) } finally { request.fill(0) }
        return try {
            val result = JSONObject(reply.decodeToString(throwOnInvalidSequence = true))
            if (result.optInt("version") != 1 || !result.isNull("error")) throw ArchiveRefused()
            result.getJSONObject("data")
        } finally {
            reply.fill(0)
        }
    }

    // Rust может завершать вызов после таймаута. Сеанс закроется в том же рабочем вызове.
    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun <T> withTimeLimit(action: () -> T): T {
        currentCoroutineContext().ensureActive()
        val call = CoroutineScope(Dispatchers.IO + SupervisorJob()).async { action() }
        return try {
            select {
                call.onAwait { it }
                onTimeout(LOCAL_TIMEOUT_MS) { throw ArchiveTimeout() }
            }
        } finally {
            call.cancel(CancellationException("Archive call finished"))
        }
    }

    private companion object {
        const val LIBRARY = "iskra_x_sdk"
        const val MAX_FILE_BYTES = 8 * 1024 * 1024
        const val MAX_PREVIEW_BYTES = 256 * 1024
        const val READ_BUFFER_BYTES = 16 * 1024
        const val LOCAL_TIMEOUT_MS = 15_000L
    }
}

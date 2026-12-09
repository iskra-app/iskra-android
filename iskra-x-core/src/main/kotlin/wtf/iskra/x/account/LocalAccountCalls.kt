package wtf.iskra.x.account

import android.content.Context
import android.net.Uri
import java.io.ByteArrayOutputStream
import java.io.IOException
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

internal const val ACCOUNT_LIBRARY = "iskra_x_sdk"
internal const val MAX_ACCOUNT_FILE_BYTES = 8 * 1024 * 1024

internal fun readAccountFile(context: Context, uri: Uri, limit: Int = MAX_ACCOUNT_FILE_BYTES): ByteArray {
    if (uri.scheme != "content") throw ArchiveRefused()
    val source = context.contentResolver.openInputStream(uri) ?: throw ArchiveRefused()
    return source.use { input ->
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            if (output.size() + count > limit) throw ArchiveRefused()
            output.write(buffer, 0, count)
        }
        output.toByteArray()
    }
}

internal fun accountData(
    session: AccountSession, command: JSONObject, refused: (String) -> IOException = { ArchiveRefused() },
): JSONObject {
    val request = command.toString().encodeToByteArray()
    val reply = try { session.request(request) } finally { request.fill(0) }
    return try {
        val result = JSONObject(reply.decodeToString(throwOnInvalidSequence = true))
        if (result.optInt("version") != 1) throw ArchiveRefused()
        if (!result.isNull("error")) throw refused(result.getString("error"))
        result.getJSONObject("data")
    } finally {
        reply.fill(0)
    }
}

// Вызов Rust может завершиться после таймаута. Сеанс закрывается внутри операции.
@OptIn(ExperimentalCoroutinesApi::class)
internal suspend fun <T> withTimeLimit(action: () -> T): T {
    currentCoroutineContext().ensureActive()
    val call = CoroutineScope(Dispatchers.IO + SupervisorJob()).async { action() }
    return try {
        select {
            call.onAwait { it }
            onTimeout(15_000L) { throw ArchiveTimeout() }
        }
    } finally {
        call.cancel()
    }
}

package wtf.iskra.x.account

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardOpenOption
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class VaultCheckpointRefused : IOException()
class VaultFileTooLarge : IOException()

class VaultCheckpoint private constructor(internal val revision: ULong, internal val hash: String) {
    companion object {
        private val hex = Regex("[a-f0-9]{64}")

        fun parse(revision: String, hash: String): VaultCheckpoint? {
            val text = revision.trim()
            if (text.isEmpty() || text.length > 20 || text.any { it !in '0'..'9' }) return null
            val number = text.toULongOrNull()?.takeIf { it > 0uL } ?: return null
            val digest = hash.trim().lowercase(Locale.ROOT)
            if (!hex.matches(digest) || digest.all { it == '0' }) return null
            return VaultCheckpoint(number, digest)
        }
    }
}

data class VaultPreview(val total: Int, val missing: Int, val messages: List<VaultPreviewMessage>)
data class VaultPreviewMessage(val id: String, val text: String, val truncated: Boolean)

/** Подготавливает закрытую временную копию шифротекста для seek/read Rust SDK. */
internal class VaultPreviewInput(private val app: Context, private val localData: LocalDataAccess) {
    private val cancellation = CancellationSignal()
    private val cancelled = AtomicBoolean()
    private val finished = AtomicBoolean()
    private val stream = AtomicReference<InputStream?>()
    private val scratch = AtomicReference<File?>()

    fun <T> read(uri: Uri, preview: (String) -> T): T {
        if (uri.scheme != ContentResolver.SCHEME_CONTENT) throw ArchiveRefused()
        try {
            checkCancelled()
            app.contentResolver.openAssetFileDescriptor(uri, "r", cancellation)?.use { asset ->
                if (asset.length > MAX_BYTES) throw VaultFileTooLarge()
                asset.createInputStream().use { input ->
                    stream.set(input)
                    checkCancelled()
                    val file = localData.use(allowRecovery = true) {
                        File.createTempFile("iskra-x-vault-preview-", ".iskravault", app.cacheDir).also(scratch::set)
                    }
                    // WRITE без CREATE не воссоздаёт копию, если её уже удалила тревожная очистка.
                    Files.newOutputStream(file.toPath(), StandardOpenOption.WRITE).use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var copied = 0L
                        while (true) {
                            checkCancelled()
                            val count = input.read(buffer)
                            if (count < 0) break
                            if (count == 0) throw ArchiveRefused()
                            copied += count
                            if (copied > MAX_BYTES) throw VaultFileTooLarge()
                            output.write(buffer, 0, count)
                        }
                        if (copied == 0L) throw ArchiveRefused()
                    }
                }
            } ?: throw ArchiveRefused()
            stream.set(null)
            checkCancelled()
            val file = scratch.get() ?: throw ArchiveRefused()
            return preview(file.absolutePath).also { checkCancelled() }
        } finally {
            stream.set(null)
            scratch.getAndSet(null)?.let { Files.deleteIfExists(it.toPath()) }
            finished.set(true)
        }
    }

    fun cancelIfPending() {
        if (finished.get()) return
        cancelled.set(true)
        // Провайдер может всё ещё держать чтение. Окно приложения не ждёт Binder.
        CoroutineScope(Dispatchers.IO).launch {
            val input = stream.getAndSet(null)
            scratch.getAndSet(null)?.let { runCatching { Files.deleteIfExists(it.toPath()) } }
            runCatching { input?.close() }
            runCatching { cancellation.cancel() }
        }
    }

    private fun checkCancelled() {
        if (cancelled.get()) throw CancellationException()
    }

    companion object {
        private const val MAX_BYTES = 64L * 1024 * 1024
    }
}

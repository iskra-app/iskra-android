package wtf.iskra.x.account

import android.util.AtomicFile
import java.io.File
import java.io.FileNotFoundException
import java.io.RandomAccessFile
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.json.JSONObject

internal class GroupOwnerJournal(private val storage: NativeGroupStorage) {
    fun <T> open(account: GroupAccount, room: String, use: (Record) -> T): T {
        val scope = "${digest(account.root)}${digest(account.device)}${digest(room)}".encodeToByteArray()
        val name = MessageDigest.getInstance("SHA-256").digest(scope).joinToString("") { "%02x".format(it.toInt() and 0xff) }
        return synchronized(lock) {
            RandomAccessFile(File(storage.directory, "$name.control-lock"), "rw").use { lock ->
                lock.channel.lock().use {
                    val key = storage.scopedKey(account, domain)
                    try {
                        use(Record(AtomicFile(File(storage.directory, "$name.control")), key, scope))
                    } finally { key.fill(0) }
                }
            }
        }
    }

    class Record(private val file: AtomicFile, private val key: ByteArray, private val scope: ByteArray) {
        fun read(): GroupOwnerPending? {
            val sealed = try {
                file.openRead().use { input ->
                    val data = ByteArray(MAX_RECORD + 1)
                    var size = 0
                    while (size < data.size) {
                        val count = input.read(data, size, data.size - size)
                        if (count < 0) break
                        size += count
                    }
                    if (size !in 29..MAX_RECORD) throw GroupRefused()
                    data.copyOf(size)
                }
            } catch (missing: FileNotFoundException) {
                if (file.baseFile.exists()) throw missing
                return null
            }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, sealed, 0, NONCE))
            cipher.updateAAD(scope)
            val plain = cipher.doFinal(sealed, NONCE, sealed.size - NONCE)
            return try { GroupOwnerPending.decode(JSONObject(plain.decodeToString(throwOnInvalidSequence = true))) }
            finally { plain.fill(0) }
        }

        fun write(pending: GroupOwnerPending) {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"))
            check(cipher.iv.size == NONCE)
            cipher.updateAAD(scope)
            val plain = pending.encode().toString().encodeToByteArray()
            val sealed = try { cipher.doFinal(plain) } finally { plain.fill(0) }
            val output = file.startWrite()
            try {
                output.write(cipher.iv)
                output.write(sealed)
                file.finishWrite(output)
            } catch (error: Exception) {
                file.failWrite(output)
                throw error
            }
        }

        fun clear() { file.delete() }
    }

    private companion object {
        const val NONCE = 12
        const val MAX_RECORD = 1024
        val lock = Any()
        val domain = "Iskra X Android MLS group controls v1\u0000".encodeToByteArray()
    }
}

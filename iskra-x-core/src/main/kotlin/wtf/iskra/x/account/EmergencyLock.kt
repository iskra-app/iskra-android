package wtf.iskra.x.account

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.NativeLibrary
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal interface LocalSecurityAbi : Library {
    fun iskra_x_account_invalidate(): Byte
    fun iskra_x_account_pin(pin: ByteArray, length: Long, salt: ByteArray, verifier: ByteArray, verifyExisting: Byte): Byte
}

private val securityAbi: LocalSecurityAbi by lazy {
    val library = NativeLibrary.getInstance(ACCOUNT_LIBRARY)
    library.getFunction("iskra_x_account_invalidate")
    library.getFunction("iskra_x_account_pin")
    Native.load(ACCOUNT_LIBRARY, LocalSecurityAbi::class.java)
}

internal fun localSecurityAbi(): LocalSecurityAbi = try {
    securityAbi
} catch (error: LinkageError) {
    throw IOException("The SDK lacks local emergency controls", error)
}

data class EmergencyState(val data: LocalDataState, val hasPin: Boolean)

/** Очистка области всех локальных аккаунтов отдельного приложения Iskra X. */
class EmergencyLock(context: Context) {
    private val storage = LocalDataAccess(context.applicationContext)
    private val pinFile = AtomicFile(File(storage.securityDirectory, LocalDataAccess.PIN_FILENAME))

    suspend fun state(): EmergencyState = withTimeLimit {
        val data = storage.state()
        EmergencyState(data, data == LocalDataState.Ready && pinFile.baseFile.exists())
    }

    suspend fun configure(pin: String, repeated: String) = withTimeLimit {
        require(pin == repeated && validPin(pin))
        val digits = pin.encodeToByteArray()
        val salt = ByteArray(SALT_BYTES).also(SecureRandom()::nextBytes)
        val verifier = ByteArray(VERIFIER_BYTES)
        try {
            synchronized(pinMonitor) {
                storage.use(allowRecovery = false) {
                    check(localSecurityAbi().iskra_x_account_pin(digits, digits.size.toLong(), salt, verifier, 0) == 1.toByte())
                    val cipher = cipher().apply { init(Cipher.ENCRYPT_MODE, sealingKey(create = true)) }
                    cipher.updateAAD(PIN_DOMAIN)
                    check(cipher.iv.size == NONCE_BYTES)
                    val record = salt + verifier
                    try { writeSecurityFile(pinFile, cipher.iv + cipher.doFinal(record)) } finally { record.fill(0) }
                }
            }
        } finally {
            digits.fill(0)
            verifier.fill(0)
        }
    }

    suspend fun submit(pin: String): Boolean = withTimeLimit {
        if (!validPin(pin)) return@withTimeLimit false
        synchronized(pinMonitor) {
            val matched = storage.use(allowRecovery = false) {
                if (!pinFile.baseFile.exists()) return@use false
                val sealed = DataInputStream(pinFile.openRead()).use { input ->
                    ByteArray(NONCE_BYTES + SALT_BYTES + VERIFIER_BYTES + TAG_BYTES).also {
                        input.readFully(it)
                        check(input.read() == -1)
                    }
                }
                val cipher = cipher().apply {
                    init(Cipher.DECRYPT_MODE, sealingKey(create = false), GCMParameterSpec(128, sealed, 0, NONCE_BYTES))
                    updateAAD(PIN_DOMAIN)
                }
                val record = cipher.doFinal(sealed, NONCE_BYTES, sealed.size - NONCE_BYTES)
                val salt = record.copyOfRange(0, SALT_BYTES)
                val verifier = record.copyOfRange(SALT_BYTES, record.size)
                val digits = pin.encodeToByteArray()
                try { localSecurityAbi().iskra_x_account_pin(digits, digits.size.toLong(), salt, verifier, 1) == 1.toByte() }
                finally {
                    digits.fill(0)
                    record.fill(0)
                    verifier.fill(0)
                }
            }
            if (matched) storage.erase(start = true)
            matched
        }
    }

    suspend fun eraseConfirmed() = withTimeLimit { storage.erase(start = true) }

    suspend fun resumeInterruptedErase() = withTimeLimit { storage.erase(start = false) }

    private fun sealingKey(create: Boolean): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val existing = store.getKey(PIN_ALIAS, null)
        if (existing != null) return existing as SecretKey
        check(create && !pinFile.baseFile.exists())
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(PIN_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build())
        }.generateKey()
    }

    private fun cipher(): Cipher = Cipher.getInstance("AES/GCM/NoPadding")

    companion object {
        const val PIN_MAX_DIGITS = 12
        private const val PIN_ALIAS = "${LocalDataAccess.KEY_NAMESPACE}emergency-pin.v1"
        private const val NONCE_BYTES = 12
        private const val TAG_BYTES = 16
        private const val SALT_BYTES = 16
        private const val VERIFIER_BYTES = 32
        private val pinMonitor = Any()
        private val PIN_DOMAIN = "Iskra X Android emergency PIN record v1".encodeToByteArray()

        fun validPin(pin: String): Boolean = pin.length in 6..PIN_MAX_DIGITS && pin.all { it in '0'..'9' }
    }
}

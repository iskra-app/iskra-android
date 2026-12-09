package wtf.iskra.x.account

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.io.RandomAccessFile
import java.security.KeyStore
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKey
import wtf.iskra.x.foundation.AccountSession
import wtf.iskra.x.foundation.GroupWorkspaceSession

internal class NativeGroupStorage(context: Context) {
    val directory = File(context.noBackupFilesDir, "iskra-x-native-groups")

    fun open(account: AccountSession, scope: GroupAccount): GroupWorkspaceSession {
        val key = scopedKey(scope, DOMAIN)
        return try {
            val database = File(directory, "${scope.root}-${scope.device}.sqlite3")
            account.openGroupWorkspace(database.absolutePath, key)
        } finally {
            key.fill(0)
        }
    }

    fun scopedKey(scope: GroupAccount, domain: ByteArray): ByteArray {
        check(directory.isDirectory || directory.mkdirs())
        return synchronized(initializationLock) {
            RandomAccessFile(File(directory, "initialize"), "rw").use { file ->
                file.channel.lock().use { derive(scope, domain) }
            }
        }
    }

    private fun derive(scope: GroupAccount, domain: ByteArray): ByteArray {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val master = store.getKey(KEY_ALIAS, null)?.let { it as SecretKey } ?: run {
            check(directory.listFiles()?.none { it.name.endsWith(".sqlite3") } == true) { "Missing group storage key" }
            KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_HMAC_SHA256, "AndroidKeyStore").apply {
                init(KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_SIGN)
                    .setDigests(KeyProperties.DIGEST_SHA256).setKeySize(256).build())
            }.generateKey()
        }
        // RFC 5869 HKDF-Expand with a random 256-bit PRK held by Android Keystore.
        val expand = Mac.getInstance("HmacSHA256").apply { init(master) }
        expand.update(domain)
        expand.update(scope.root.decodeDigest())
        expand.update(scope.device.decodeDigest())
        expand.update(1.toByte())
        return expand.doFinal()
    }

    private companion object {
        const val KEY_ALIAS = "wtf.iskra.x.native-group-storage.v1"
        val DOMAIN = "Iskra X Android MLS group storage v1\u0000".encodeToByteArray()
        val initializationLock = Any()
    }
}

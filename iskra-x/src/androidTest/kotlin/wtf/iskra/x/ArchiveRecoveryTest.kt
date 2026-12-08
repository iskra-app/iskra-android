package wtf.iskra.x

import android.content.pm.ApplicationInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import wtf.iskra.x.account.ArchiveContent
import wtf.iskra.x.account.ArchiveRecovery
import wtf.iskra.x.account.ArchiveRefused

@RunWith(AndroidJUnit4::class)
class ArchiveRecoveryTest {
    @Test
    fun protectedStorageAndReadOnlyArchiveUseTheRealSdk() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        assertEquals("wtf.iskra.x.dev", context.packageName)
        assertEquals(0, context.applicationInfo.flags and ApplicationInfo.FLAG_ALLOW_BACKUP)
        assertEquals(android.content.pm.PackageManager.PERMISSION_DENIED, context.checkSelfPermission("android.permission.INTERNET"))
        val archive = ArchiveRecovery(context)
        assertFalse(archive.hasAccounts())
        val keyFile = File(context.noBackupFilesDir, "iskra-x-accounts/storage-key")
        val dbFile = File(context.noBackupFilesDir, "iskra-x-accounts/accounts.sqlite3")
        val sealedKey = keyFile.readBytes()
        assertEquals(60, sealedKey.size)
        val store = java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val wrappingKey = checkNotNull(store.getKey("wtf.iskra.x.account-storage.v1", null))
        assertEquals(null, wrappingKey.encoded)
        assertTrue(dbFile.isFile)
        val header = ByteArray(16)
        assertEquals(16, dbFile.inputStream().use { it.read(header) })
        assertFalse(header.decodeToString().startsWith("SQLite format"))

        val fixture = instrumentation.context.assets.open("fixture.json").bufferedReader().use { JSONObject(it.readText()) }
        fun bytes(name: String): ByteArray {
            val array = fixture.getJSONArray(name)
            return ByteArray(array.length()) { index -> array.getInt(index).toByte() }
        }
        val password = fixture.getString("password")
        val code = fixture.getString("code")
        val invalid = runCatching { archive.read(bytes("kit"), bytes("segment"), "incorrect synthetic password", code) }
        assertTrue(invalid.exceptionOrNull() is ArchiveRefused)
        val segment = bytes("segment")
        assertEquals(
            ArchiveContent.Text(fixture.getString("plaintext")),
            ArchiveRecovery(context).read(bytes("kit"), segment, password, code),
        )

        val tampered = JSONObject(segment.decodeToString())
        val ciphertext = tampered.getJSONArray("ciphertext")
        ciphertext.put(0, ciphertext.getInt(0) xor 1)
        val corrupt = runCatching { archive.read(bytes("kit"), tampered.toString().encodeToByteArray(), password, code) }
        assertTrue(corrupt.exceptionOrNull() is ArchiveRefused)
        assertFalse(ArchiveRecovery(context).hasAccounts())
        assertArrayEquals(sealedKey, keyFile.readBytes())
    }
}

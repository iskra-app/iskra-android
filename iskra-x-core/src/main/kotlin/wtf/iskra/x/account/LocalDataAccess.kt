package wtf.iskra.x.account

import android.app.NotificationManager
import android.content.Context
import android.util.AtomicFile
import java.io.DataInputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.security.KeyStore
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write
import wtf.iskra.x.foundation.GroupWorkspaceSession

enum class LocalDataState { Ready, Erasing, Recovery }

internal class LocalDataAccess(private val context: Context) {
    val securityDirectory = File(context.noBackupFilesDir, "iskra-x-local-security")
    private val marker = AtomicFile(File(securityDirectory, "emergency-state"))

    fun state(): LocalDataState = synchronized(monitor) { readState() }

    fun <T> use(allowRecovery: Boolean, action: () -> T): T = operations.read {
        requireAccess(allowRecovery)
        action().also { requireAccess(allowRecovery) }
    }

    fun <T> workspace(handle: GroupWorkspaceSession, action: () -> T): T {
        synchronized(monitor) {
            check(readState() == LocalDataState.Ready)
            workspaces[handle] = securityDirectory
        }
        return try { action() } finally { synchronized(monitor) { workspaces.remove(handle) } }
    }

    // Вызывается внутри use после подтверждённого SDK подключения доверенного устройства.
    fun recovered() = synchronized(monitor) {
        val state = readState()
        if (state == LocalDataState.Recovery) writeState(LocalDataState.Ready)
        else check(state == LocalDataState.Ready)
    }

    fun erase(start: Boolean) {
        check(context.packageName == "wtf.iskra.x" || context.packageName == "wtf.iskra.x.dev")
        val sdk = localSecurityAbi()
        val active = synchronized(monitor) {
            when (readState()) {
                LocalDataState.Recovery -> return
                LocalDataState.Ready -> {
                    if (!start) return
                    writeState(LocalDataState.Erasing)
                }
                LocalDataState.Erasing -> Unit
            }
            workspaces.filterValues { it == securityDirectory }.keys.toList()
        }
        // Закрытие C handle отменяет ожидание WSS. Строки и ключи остаются недоступны новым операциям.
        active.forEach(GroupWorkspaceSession::close)
        operations.write {
            if (state() != LocalDataState.Erasing) return
            check(sdk.iskra_x_account_invalidate() == 1.toByte())
            val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            store.aliases().toList().filter { it.startsWith(KEY_NAMESPACE) }.forEach { alias ->
                store.deleteEntry(alias)
                check(!store.containsAlias(alias))
            }

            // Корни принадлежат только этому приложению. Обход не следует по символьным ссылкам.
            val noBackup = context.noBackupFilesDir
            val roots = listOf("iskra-x-accounts", "iskra-x-native-groups", "iskra-x-attachments", "iskra-x-vault")
                .map { File(noBackup, it) } + context.cacheDir
            roots.forEach { eraseTree(it.toPath()) }
            AtomicFile(File(securityDirectory, PIN_FILENAME)).delete()
            context.getSystemService(NotificationManager::class.java)?.cancelAll()
            synchronized(monitor) { writeState(LocalDataState.Recovery) }
        }
    }

    private fun requireAccess(allowRecovery: Boolean) {
        val current = state()
        check(current == LocalDataState.Ready || (allowRecovery && current == LocalDataState.Recovery))
    }

    private fun readState(): LocalDataState = try {
        marker.openRead().use { input ->
            val value = input.read()
            check(input.read() == -1)
            when (value) {
                'N'.code -> LocalDataState.Ready
                'E'.code -> LocalDataState.Erasing
                'R'.code -> LocalDataState.Recovery
                else -> error("Unknown local security state")
            }
        }
    } catch (missing: FileNotFoundException) {
        if (marker.baseFile.exists()) throw missing
        LocalDataState.Ready
    }

    private fun writeState(state: LocalDataState) {
        val value = when (state) {
            LocalDataState.Ready -> 'N'
            LocalDataState.Erasing -> 'E'
            LocalDataState.Recovery -> 'R'
        }
        writeSecurityFile(marker, byteArrayOf(value.code.toByte()))
    }

    internal companion object {
        const val KEY_NAMESPACE = "wtf.iskra.x."
        const val PIN_FILENAME = "emergency-pin"
        private val monitor = Any()
        private val operations = ReentrantReadWriteLock(true)
        private val workspaces = mutableMapOf<GroupWorkspaceSession, File>()
    }
}

private fun eraseTree(root: Path) {
    // NOFOLLOW_LINKS нужен и для корня, включая сломанную ссылку внутри песочницы.
    if (Files.notExists(root, LinkOption.NOFOLLOW_LINKS)) return
    Files.walkFileTree(root, object : SimpleFileVisitor<Path>() {
        override fun visitFile(file: Path, attributes: BasicFileAttributes): FileVisitResult {
            Files.delete(file)
            return FileVisitResult.CONTINUE
        }

        override fun postVisitDirectory(directory: Path, failure: IOException?): FileVisitResult {
            if (failure != null) throw failure
            Files.delete(directory)
            return FileVisitResult.CONTINUE
        }
    })
}

internal fun writeSecurityFile(file: AtomicFile, bytes: ByteArray) {
    val parent = checkNotNull(file.baseFile.parentFile)
    check(parent.isDirectory || parent.mkdirs())
    val output = file.startWrite()
    try { output.write(bytes) } catch (error: Exception) {
        file.failWrite(output)
        throw error
    }
    file.finishWrite(output)
    check(DataInputStream(file.openRead()).use { input ->
        val persisted = ByteArray(bytes.size)
        input.readFully(persisted)
        input.read() == -1 && bytes.contentEquals(persisted)
    })
}

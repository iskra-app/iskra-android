package wtf.iskra.x

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import wtf.iskra.design.EntryField
import wtf.iskra.design.PrimaryActionButton
import wtf.iskra.design.SecondaryActionButton
import wtf.iskra.design.Theme
import wtf.iskra.x.account.ArchiveRecovery
import wtf.iskra.x.account.ArchiveTimeout
import wtf.iskra.x.account.VaultCheckpoint
import wtf.iskra.x.account.VaultCheckpointRefused
import wtf.iskra.x.account.VaultFileTooLarge
import wtf.iskra.x.account.VaultPreview

@Composable
internal fun VaultRecoveryScreen(recovery: ArchiveRecovery, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    var kit by remember { mutableStateOf<Uri?>(null) }
    var vault by remember { mutableStateOf<Uri?>(null) }
    var revision by remember { mutableStateOf("") }
    var hash by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var problem by remember { mutableStateOf<Int?>(null) }
    var preview by remember { mutableStateOf<VaultPreview?>(null) }
    var pending by remember { mutableStateOf<Job?>(null) }

    fun clearPreview() {
        problem = null
        preview = null
    }

    val selectKit = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { selected ->
        if (selected != null) { kit = selected; clearPreview() }
    }
    val selectVault = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { selected ->
        if (selected != null) { vault = selected; clearPreview() }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        pending?.cancel()
        clearPreview()
        password = ""
        code = ""
    }
    BackHandler(onBack = onBack)

    val busy = pending != null
    val checkpoint = VaultCheckpoint.parse(revision, hash)
    Surface(Modifier.fillMaxSize()) {
        Column(
            Modifier.safeDrawingPadding().imePadding().verticalScroll(rememberScrollState()).padding(Theme.Spacing.generous),
            verticalArrangement = Arrangement.spacedBy(Theme.Spacing.roomy),
        ) {
            Text(stringResource(R.string.iskra_x_vault_title), style = MaterialTheme.typography.headlineMedium)
            SecondaryActionButton({ selectKit.launch(arrayOf("*/*")) }, Modifier.fillMaxWidth(), !busy) {
                Text(stringResource(if (kit == null) R.string.iskra_x_choose_kit else R.string.iskra_x_kit_selected))
            }
            SecondaryActionButton({ selectVault.launch(arrayOf("*/*")) }, Modifier.fillMaxWidth(), !busy) {
                Text(stringResource(if (vault == null) R.string.iskra_x_vault_choose else R.string.iskra_x_vault_selected))
            }
            Text(stringResource(R.string.iskra_x_vault_checkpoint_help))
            EntryField(revision, { if (it.length <= 20) { revision = it; clearPreview() } },
                stringResource(R.string.iskra_x_vault_revision), enabled = !busy,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
            EntryField(hash, { if (it.length <= 66) { hash = it; clearPreview() } },
                stringResource(R.string.iskra_x_vault_hash), enabled = !busy,
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false))
            ProtectedField(password, { if (it.length <= 1024) password = it }, R.string.iskra_x_password, !busy)
            ProtectedField(code, { if (it.length <= 80) code = it }, R.string.iskra_x_recovery_code, !busy)
            PrimaryActionButton({
                val kitFile = kit ?: return@PrimaryActionButton
                val vaultFile = vault ?: return@PrimaryActionButton
                val trusted = checkpoint ?: return@PrimaryActionButton
                val inputPassword = password
                val inputCode = code
                password = ""
                code = ""
                clearPreview()
                val work = scope.launch(start = CoroutineStart.LAZY) {
                    try {
                        preview = recovery.previewVault(kitFile, vaultFile, inputPassword, inputCode, trusted)
                    } catch (error: CancellationException) {
                        throw error
                    } catch (_: VaultCheckpointRefused) {
                        problem = R.string.iskra_x_vault_wrong_checkpoint
                    } catch (_: VaultFileTooLarge) {
                        problem = R.string.iskra_x_vault_file_too_large
                    } catch (_: ArchiveTimeout) {
                        problem = R.string.iskra_x_archive_timeout
                    } catch (_: Exception) {
                        problem = R.string.iskra_x_vault_refused
                    } finally { pending = null }
                }
                pending = work
                work.start()
            }, Modifier.fillMaxWidth(), !busy && kit != null && vault != null && checkpoint != null && password.length >= 8 && code.isNotBlank()) {
                Text(stringResource(R.string.iskra_x_vault_open))
            }
            if (busy) CircularProgressIndicator()
            problem?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
            preview?.let { snapshot ->
                Text(stringResource(R.string.iskra_x_vault_count, snapshot.messages.size, snapshot.total))
                if (snapshot.missing > 0) Text(stringResource(R.string.iskra_x_vault_missing, snapshot.missing))
                snapshot.messages.forEach { message ->
                    HorizontalDivider()
                    Text(message.text)
                    if (message.truncated) Text(stringResource(R.string.iskra_x_vault_truncated), style = MaterialTheme.typography.labelSmall)
                }
            }
            SecondaryActionButton(onBack, Modifier.fillMaxWidth()) { Text(stringResource(R.string.iskra_x_back_to_archive)) }
        }
    }
}

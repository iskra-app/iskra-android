package wtf.iskra.x

import android.net.Uri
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import wtf.iskra.design.EntryField
import wtf.iskra.design.PrimaryActionButton
import wtf.iskra.design.SecondaryActionButton
import wtf.iskra.design.Theme
import wtf.iskra.x.account.ArchiveContent
import wtf.iskra.x.account.ArchiveRecovery
import wtf.iskra.x.account.ArchiveTimeout

@Composable
internal fun ArchiveScreen(
    recovery: ArchiveRecovery, onPair: () -> Unit, onVault: () -> Unit, onGroups: (() -> Unit)?, onEmergency: (() -> Unit)?,
) {
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf<Int?>(null) }
    var kit by remember { mutableStateOf<Uri?>(null) }
    var segment by remember { mutableStateOf<Uri?>(null) }
    var password by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(true) }
    var output by remember { mutableStateOf<ArchiveContent?>(null) }
    var pending by remember { mutableStateOf<Job?>(null) }
    var available by remember { mutableStateOf(false) }
    var hasAccount by remember { mutableStateOf(false) }
    val pickKit = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { kit = it ?: kit }
    val pickSegment = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { segment = it ?: segment }

    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        pending?.cancel()
        output = null
        password = ""
        code = ""
    }

    LaunchedEffect(recovery) {
        try {
            hasAccount = recovery.hasAccounts()
            status = if (hasAccount) R.string.iskra_x_account_ready else R.string.iskra_x_archive_only
            available = true
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            status = R.string.iskra_x_storage_unavailable
        } finally {
            loading = false
        }
    }

    Surface(Modifier.fillMaxSize()) {
        Column(
            Modifier.safeDrawingPadding().imePadding().verticalScroll(rememberScrollState()).padding(Theme.Spacing.generous),
            verticalArrangement = Arrangement.spacedBy(Theme.Spacing.roomy),
        ) {
            Text(stringResource(R.string.iskra_x_app_name), style = MaterialTheme.typography.headlineMedium)
            if (onEmergency == null) Text(stringResource(R.string.iskra_x_emergency_recovery))
            status?.let { Text(stringResource(it)) }
            if (available) {
                if (hasAccount && onGroups != null) {
                    SecondaryActionButton(onGroups, Modifier.fillMaxWidth(), !loading) {
                        Text(stringResource(R.string.iskra_x_groups))
                    }
                }
                SecondaryActionButton(onPair, Modifier.fillMaxWidth(), !loading) {
                    Text(stringResource(R.string.iskra_x_pair_device))
                }
                SecondaryActionButton(onVault, Modifier.fillMaxWidth(), !loading) {
                    Text(stringResource(R.string.iskra_x_vault_title))
                }
                SecondaryActionButton({ pickKit.launch(arrayOf("*/*")) }, Modifier.fillMaxWidth(), !loading) {
                    Text(stringResource(if (kit == null) R.string.iskra_x_choose_kit else R.string.iskra_x_kit_selected))
                }
                SecondaryActionButton({ pickSegment.launch(arrayOf("*/*")) }, Modifier.fillMaxWidth(), !loading) {
                    Text(stringResource(if (segment == null) R.string.iskra_x_choose_segment else R.string.iskra_x_segment_selected))
                }
                ProtectedField(password, { if (it.length <= 1024) password = it }, R.string.iskra_x_password, !loading)
                ProtectedField(code, { if (it.length <= 80) code = it }, R.string.iskra_x_recovery_code, !loading)
                PrimaryActionButton(
                    onClick = {
                        val kitFile = kit ?: return@PrimaryActionButton
                        val segmentFile = segment ?: return@PrimaryActionButton
                        val inputPassword = password
                        val inputCode = code
                        password = ""
                        code = ""
                        output = null
                        status = null
                        loading = true
                        pending = scope.launch {
                            try {
                                output = recovery.read(kitFile, segmentFile, inputPassword, inputCode)
                            } catch (error: CancellationException) {
                                throw error
                            } catch (_: ArchiveTimeout) {
                                status = R.string.iskra_x_archive_timeout
                            } catch (_: Exception) {
                                status = R.string.iskra_x_archive_refused
                            } finally {
                                loading = false
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !loading && kit != null && segment != null && password.length >= 8 && code.isNotBlank(),
                ) {
                    Text(stringResource(R.string.iskra_x_open_segment))
                }
            }
            if (onEmergency != null) {
                SecondaryActionButton(onEmergency, Modifier.fillMaxWidth(), !loading) {
                    Text(stringResource(R.string.iskra_x_emergency_title))
                }
            }
            if (loading) CircularProgressIndicator()
            when (val verified = output) {
                is ArchiveContent.Text -> Text(verified.text)
                ArchiveContent.Binary -> Text(stringResource(R.string.iskra_x_verified_no_preview))
                null -> Unit
            }
        }
    }
}

@Composable
internal fun ProtectedField(value: String, change: (String) -> Unit, label: Int, enabled: Boolean) {
    EntryField(
        value = value,
        onValueChange = change,
        placeholder = stringResource(label),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
        visualTransformation = PasswordVisualTransformation(),
        enabled = enabled,
    )
}

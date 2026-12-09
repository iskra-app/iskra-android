package wtf.iskra.x

import androidx.activity.compose.BackHandler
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import wtf.iskra.design.EntryField
import wtf.iskra.design.PrimaryActionButton
import wtf.iskra.design.SecondaryActionButton
import wtf.iskra.design.Theme
import wtf.iskra.x.account.EmergencyLock
import wtf.iskra.x.account.EmergencyState

@Composable
internal fun EmergencyPanel(emergency: EmergencyLock, security: EmergencyState, onChange: (EmergencyState) -> Unit, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    var configuring by remember { mutableStateOf(false) }
    var confirming by remember { mutableStateOf(false) }
    var pin by remember { mutableStateOf("") }
    var repeated by remember { mutableStateOf("") }
    var problem by remember { mutableStateOf<Int?>(null) }
    var busy by remember { mutableStateOf(false) }

    fun run(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        problem = null
        pin = ""
        repeated = ""
        scope.launch {
            try {
                action()
                onChange(emergency.state())
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                problem = R.string.iskra_x_emergency_unavailable
                runCatching { emergency.state() }.getOrNull()?.let(onChange)
            } finally {
                busy = false
            }
        }
    }

    BackHandler { if (!busy) onBack() }
    SecurityContent {
        Text(stringResource(R.string.iskra_x_emergency_title), style = MaterialTheme.typography.headlineMedium)
        Text(stringResource(R.string.iskra_x_emergency_scope))
        if (configuring) {
            Text(stringResource(R.string.iskra_x_emergency_pin_help))
            PinField(pin, { pin = it }, R.string.iskra_x_emergency_pin, !busy)
            PinField(repeated, { repeated = it }, R.string.iskra_x_emergency_repeat, !busy)
            PrimaryActionButton({
                val entered = pin
                val confirmation = repeated
                run { emergency.configure(entered, confirmation); configuring = false }
            }, Modifier.fillMaxWidth(), !busy && EmergencyLock.validPin(pin) && pin == repeated) {
                Text(stringResource(R.string.iskra_x_emergency_save_pin))
            }
        } else {
            if (security.hasPin) {
                PinField(pin, { pin = it }, R.string.iskra_x_emergency_pin, !busy)
                PrimaryActionButton({
                    val entered = pin
                    run { if (!emergency.submit(entered)) problem = R.string.iskra_x_emergency_wrong_pin }
                }, Modifier.fillMaxWidth(), !busy && EmergencyLock.validPin(pin)) {
                    Text(stringResource(R.string.iskra_x_emergency_submit))
                }
            }
            SecondaryActionButton({
                configuring = true
                problem = null
                pin = ""
            }, Modifier.fillMaxWidth(), !busy) {
                Text(stringResource(if (security.hasPin) R.string.iskra_x_emergency_change_pin else R.string.iskra_x_emergency_set_pin))
            }
            SecondaryActionButton({ confirming = true }, Modifier.fillMaxWidth(), !busy) {
                Text(stringResource(R.string.iskra_x_emergency_erase))
            }
        }
        problem?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
        if (busy) CircularProgressIndicator()
        SecondaryActionButton(onBack, Modifier.fillMaxWidth(), !busy) { Text(stringResource(R.string.iskra_x_back_to_archive)) }
    }
    if (confirming) AlertDialog(
        onDismissRequest = { confirming = false },
        title = { Text(stringResource(R.string.iskra_x_emergency_confirm)) },
        text = { Text(stringResource(R.string.iskra_x_emergency_scope)) },
        confirmButton = {
            TextButton(onClick = { confirming = false; run { emergency.eraseConfirmed() } }) {
                Text(stringResource(R.string.iskra_x_emergency_erase), color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = {
            TextButton(onClick = { confirming = false }) { Text(stringResource(android.R.string.cancel)) }
        },
    )
}

@Composable
internal fun EmergencyStartup(failed: Boolean, onRetry: () -> Unit) {
    SecurityContent {
        Text(stringResource(R.string.iskra_x_app_name), style = MaterialTheme.typography.headlineMedium)
        if (failed) {
            Text(stringResource(R.string.iskra_x_emergency_unavailable))
            PrimaryActionButton(onRetry, Modifier.fillMaxWidth()) { Text(stringResource(R.string.iskra_x_emergency_retry)) }
        } else {
            CircularProgressIndicator()
        }
    }
}

@Composable
private fun PinField(value: String, onChange: (String) -> Unit, label: Int, enabled: Boolean) {
    EntryField(value, { input ->
        if (input.length <= EmergencyLock.PIN_MAX_DIGITS && input.all { it in '0'..'9' }) onChange(input)
    }, stringResource(label), enabled = enabled, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
        visualTransformation = PasswordVisualTransformation())
}

@Composable
private fun SecurityContent(content: @Composable () -> Unit) {
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.safeDrawingPadding().imePadding().verticalScroll(rememberScrollState()).padding(Theme.Spacing.generous),
            verticalArrangement = Arrangement.spacedBy(Theme.Spacing.roomy)) { content() }
    }
}

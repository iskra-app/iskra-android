package wtf.iskra.x

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardCapitalization
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import wtf.iskra.design.EntryField
import wtf.iskra.design.PrimaryActionButton
import wtf.iskra.design.SecondaryActionButton
import wtf.iskra.design.Theme
import wtf.iskra.x.account.ArchiveTimeout
import wtf.iskra.x.account.DevicePairing
import wtf.iskra.x.account.PairingQr
import wtf.iskra.x.account.PairingRequest

@Composable
internal fun PairingScreen(pairing: DevicePairing, onBack: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var root by remember { mutableStateOf("") }
    var device by remember { mutableStateOf("") }
    var request by remember { mutableStateOf<PairingRequest?>(null) }
    var approval by remember { mutableStateOf<Uri?>(null) }
    var confirmation by remember { mutableStateOf<String?>(null) }
    var status by remember { mutableStateOf<Int?>(null) }
    var busy by remember { mutableStateOf(false) }
    var paired by remember { mutableStateOf(false) }

    fun run(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        status = null
        scope.launch {
            try {
                action()
            } catch (error: CancellationException) {
                throw error
            } catch (_: ArchiveTimeout) {
                status = R.string.iskra_x_pair_timeout
            } catch (_: Exception) {
                status = R.string.iskra_x_pair_refused
            } finally {
                busy = false
            }
        }
    }

    BackHandler { if (!busy) onBack() }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val selected = request
        if (uri != null && selected != null) run {
            pairing.saveOffer(uri, selected)
            status = R.string.iskra_x_pair_offer_saved
        }
    }
    val importApproval = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) approval = uri
    }
    val importQr = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) run { confirmation = PairingQr.read(context, uri) }
    }

    Surface(Modifier.fillMaxSize()) {
        Column(
            Modifier.safeDrawingPadding().imePadding().verticalScroll(rememberScrollState()).padding(Theme.Spacing.generous),
            verticalArrangement = Arrangement.spacedBy(Theme.Spacing.roomy),
        ) {
            Text(stringResource(R.string.iskra_x_pair_device), style = MaterialTheme.typography.headlineMedium)
            if (paired) {
                Text(stringResource(R.string.iskra_x_device_paired))
            } else {
                val offer = request
                if (offer == null) {
                    Text(stringResource(R.string.iskra_x_confirm_root))
                    EntryField(root, { if (it.length <= 64) root = it }, stringResource(R.string.iskra_x_root_fingerprint),
                        enabled = !busy, keyboardOptions = KeyboardOptions(autoCorrectEnabled = false))
                    EntryField(device, { if (it.length <= 64) device = it }, stringResource(R.string.iskra_x_device_name),
                        enabled = !busy, keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words))
                    PrimaryActionButton(
                        onClick = { run { request = pairing.begin(root, device) } },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !busy && root.length == 64 && device.isNotBlank(),
                    ) { Text(stringResource(R.string.iskra_x_prepare_pair_offer)) }
                } else {
                    Text(stringResource(R.string.iskra_x_pair_exchange))
                    val qr = remember(offer) { PairingQr.render(offer.opticalCode).asImageBitmap() }
                    Image(qr, stringResource(R.string.iskra_x_pair_optical_code),
                        Modifier.widthIn(max = Theme.Size.qrCard).fillMaxWidth(), filterQuality = FilterQuality.None)
                    SecondaryActionButton({ save.launch("pairing-request.json") }, Modifier.fillMaxWidth(), !busy) {
                        Text(stringResource(R.string.iskra_x_save_pair_offer))
                    }
                    SecondaryActionButton({ importApproval.launch(arrayOf("*/*")) }, Modifier.fillMaxWidth(), !busy) {
                        Text(stringResource(if (approval == null) R.string.iskra_x_choose_approval else R.string.iskra_x_approval_selected))
                    }
                    SecondaryActionButton({ importQr.launch(arrayOf("image/*")) }, Modifier.fillMaxWidth(), !busy) {
                        Text(stringResource(if (confirmation == null) R.string.iskra_x_choose_approval_qr else R.string.iskra_x_approval_qr_selected))
                    }
                    PrimaryActionButton(
                        onClick = {
                            val file = approval ?: return@PrimaryActionButton
                            val code = confirmation ?: return@PrimaryActionButton
                            run {
                                pairing.finish(offer.session, file, code)
                                request = null
                                approval = null
                                confirmation = null
                                paired = true
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !busy && approval != null && confirmation != null,
                    ) { Text(stringResource(R.string.iskra_x_finish_pairing)) }
                    SecondaryActionButton(
                        onClick = {
                            request = null
                            approval = null
                            confirmation = null
                            status = null
                        },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !busy,
                    ) { Text(stringResource(R.string.iskra_x_new_pair_offer)) }
                }
            }
            status?.let { Text(stringResource(it)) }
            if (busy) CircularProgressIndicator()
            SecondaryActionButton(onBack, Modifier.fillMaxWidth(), !busy) {
                Text(stringResource(R.string.iskra_x_back_to_archive))
            }
        }
    }
}

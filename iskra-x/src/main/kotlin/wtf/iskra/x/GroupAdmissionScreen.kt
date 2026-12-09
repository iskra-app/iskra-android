package wtf.iskra.x

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import wtf.iskra.design.EntryField
import wtf.iskra.design.PrimaryActionButton
import wtf.iskra.design.SecondaryActionButton
import wtf.iskra.design.Theme
import wtf.iskra.x.account.ChatInvitationFiles
import wtf.iskra.x.account.GroupAccount
import wtf.iskra.x.account.GroupContact
import wtf.iskra.x.account.GroupInvitation
import wtf.iskra.x.account.GroupInvitationSettings
import wtf.iskra.x.account.GroupRefused
import wtf.iskra.x.account.GroupRoom
import wtf.iskra.x.account.GroupScopeChanged
import wtf.iskra.x.account.MAX_GROUP_PEERS
import wtf.iskra.x.account.NativeGroups
import wtf.iskra.x.account.acceptGroupInvitation
import wtf.iskra.x.account.invitationSettings
import wtf.iskra.x.account.prepareGroupInvitation
import wtf.iskra.x.account.previewGroupContact
import wtf.iskra.x.account.receiveGroupInvitations
import wtf.iskra.x.account.revokeGroupInvitation
import wtf.iskra.x.account.trustGroupContact

@Composable
internal fun GroupAdmissionScreen(
    groups: NativeGroups, account: GroupAccount, onScopeChanged: () -> Unit,
    onPicker: (Boolean) -> Unit, onBack: () -> Unit, onJoined: (GroupRoom) -> Unit,
) {
    val context = LocalContext.current.applicationContext
    val files = remember(context) { ChatInvitationFiles(context) }
    val scope = rememberCoroutineScope()
    var settings by remember { mutableStateOf<GroupInvitationSettings?>(null) }
    var pendingContact by remember { mutableStateOf<Pair<GroupContact, String>?>(null) }
    var confirmation by remember { mutableStateOf("") }
    var offers by remember { mutableStateOf(emptyList<GroupInvitation>()) }
    var queried by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<GroupInvitation?>(null) }
    var selectedContacts by remember { mutableStateOf(emptySet<GroupContact>()) }
    var name by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    var rosterRefused by remember { mutableStateOf(false) }

    fun select(invitation: GroupInvitation?) {
        if (selected != invitation) {
            name = ""
            selectedContacts = emptySet()
            rosterRefused = false
        }
        selected = invitation
    }

    fun run(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = false
        scope.launch {
            try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: GroupScopeChanged) {
                onScopeChanged()
            } catch (_: Exception) {
                error = true
            } finally {
                busy = false
            }
        }
    }

    val witness = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        onPicker(false)
        uri?.let { run {
            groups.prepareGroupInvitation(account, files.read(uri))
            settings = groups.invitationSettings(account)
        } }
    }
    val importContact = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        onPicker(false)
        uri?.let { run {
            val descriptor = files.read(uri)
            pendingContact = groups.previewGroupContact(account, descriptor) to descriptor
            confirmation = ""
        } }
    }
    val exportInvite = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        onPicker(false)
        val card = settings?.request?.card
        if (card != null && uri != null) run { files.write(uri, card) }
    }

    BackHandler { onBack() }
    LaunchedEffect(account.root, account.device) { run { settings = groups.invitationSettings(account) } }

    val local = settings?.request
    val peer = pendingContact
    val invitation = selected
    val verified = settings?.contacts.orEmpty()
    Surface(Modifier.fillMaxSize()) {
        Column(
            Modifier.safeDrawingPadding().imePadding().verticalScroll(rememberScrollState()).padding(Theme.Spacing.generous),
            verticalArrangement = Arrangement.spacedBy(Theme.Spacing.roomy),
        ) {
            Text(stringResource(R.string.iskra_x_invitations), style = MaterialTheme.typography.headlineMedium)
            if (busy) CircularProgressIndicator()
            if (error) Text(stringResource(R.string.iskra_x_invitation_refused), color = MaterialTheme.colorScheme.error)
            if (settings != null) {
                if (local == null) {
                    SecondaryActionButton({ onPicker(true); witness.launch(arrayOf("*/*")) }, Modifier.fillMaxWidth(), !busy) {
                        Text(stringResource(R.string.iskra_x_invitation_prepare))
                    }
                } else {
                    Text(stringResource(R.string.iskra_x_invitation_share_pin))
                    SelectionContainer { Text(local.card.fingerprint, style = MaterialTheme.typography.labelSmall) }
                    SecondaryActionButton({ onPicker(true); exportInvite.launch("iskra-x-contact.json") }, Modifier.fillMaxWidth(), !busy) {
                        Text(stringResource(R.string.iskra_x_invitation_export))
                    }
                    SecondaryActionButton({ run {
                        groups.revokeGroupInvitation(account, local.id)
                        settings = groups.invitationSettings(account)
                        queried = false
                        offers = emptyList()
                        select(null)
                    } }, Modifier.fillMaxWidth(), !busy) { Text(stringResource(R.string.iskra_x_invitation_revoke)) }
                }
                SecondaryActionButton({ onPicker(true); importContact.launch(arrayOf("*/*")) }, Modifier.fillMaxWidth(), !busy) {
                    Text(stringResource(R.string.iskra_x_invitation_import_contact))
                }
                peer?.let { (contact, descriptor) ->
                    ContactFingerprintConfirmation(contact, confirmation, { confirmation = it }, busy) { run {
                        groups.trustGroupContact(account, descriptor, confirmation)
                        settings = groups.invitationSettings(account)
                        select(null)
                        confirmation = ""
                        pendingContact = null
                    } }
                }
                if (local != null) {
                    SecondaryActionButton({ run {
                        offers = groups.receiveGroupInvitations(account, local.id)
                        select(null)
                        queried = true
                    } }, Modifier.fillMaxWidth(), !busy) { Text(stringResource(R.string.iskra_x_invitation_check)) }
                    if (queried && offers.isEmpty()) Text(stringResource(R.string.iskra_x_invitation_empty))
                    if (offers.any { offer -> verified.none { it.root == offer.root && it.device == offer.device } }) {
                        Text(stringResource(R.string.iskra_x_invitation_needs_contact))
                    }
                    offers.filter { offer -> verified.any { it.root == offer.root && it.device == offer.device } }.forEach { offer ->
                        SecondaryActionButton({ select(offer) }, Modifier.fillMaxWidth(), !busy) {
                            Text(stringResource(R.string.iskra_x_invitation_from, offer.device.take(12)))
                        }
                    }
                    val inviter = invitation?.let { offer -> verified.singleOrNull { it.root == offer.root && it.device == offer.device } }
                    if (invitation != null && inviter != null) {
                        Text(stringResource(R.string.iskra_x_invitation_roster_help))
                        SelectionContainer { Text(stringResource(R.string.iskra_x_invitation_device, inviter.device), style = MaterialTheme.typography.labelSmall) }
                        verified.filter { it.device != inviter.device && it.device != account.device }.forEach { contact ->
                            val checked = contact in selectedContacts
                            val enabled = !busy && (checked || selectedContacts.size < MAX_GROUP_PEERS - 1)
                            Row(
                                Modifier.fillMaxWidth().toggleable(checked, enabled = enabled, role = Role.Checkbox, onValueChange = { include ->
                                    selectedContacts = if (include) selectedContacts + contact else selectedContacts - contact
                                    rosterRefused = false
                                }), verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Checkbox(checked, onCheckedChange = null, enabled = enabled, modifier = Modifier.padding(Theme.Spacing.close))
                                Column(Modifier.weight(1f)) {
                                    Text(stringResource(R.string.iskra_x_invitation_device, contact.device))
                                    Text(contact.fingerprint, style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                        if (rosterRefused) Text(stringResource(R.string.iskra_x_invitation_roster_refused), color = MaterialTheme.colorScheme.error)
                        EntryField(name, { if (it.length <= 128) name = it }, stringResource(R.string.iskra_x_group_name), enabled = !busy)
                        PrimaryActionButton({
                            val title = name
                            val confirmedRoster = listOf(inviter) + selectedContacts
                            run {
                                rosterRefused = false
                                try { onJoined(groups.acceptGroupInvitation(account, local.id, invitation, title, confirmedRoster)) }
                                catch (_: GroupRefused) { rosterRefused = true }
                            }
                        }, Modifier.fillMaxWidth(), !busy && name.isNotBlank() && selectedContacts.all { it in verified }) {
                            Text(stringResource(R.string.iskra_x_invitation_accept))
                        }
                    }
                }
            }
            SecondaryActionButton(onBack, Modifier.fillMaxWidth()) { Text(stringResource(R.string.iskra_x_groups)) }
        }
    }
}

@Composable
internal fun ContactFingerprintConfirmation(contact: GroupContact, pin: String, onPin: (String) -> Unit, busy: Boolean, confirm: () -> Unit) {
    SelectionContainer { Text(stringResource(R.string.iskra_x_invitation_device, contact.device), style = MaterialTheme.typography.labelSmall) }
    SelectionContainer { Text(contact.fingerprint, style = MaterialTheme.typography.labelSmall) }
    EntryField(pin, { if (it.length <= 96) onPin(it) }, stringResource(R.string.iskra_x_invitation_confirm_pin), enabled = !busy,
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false))
    PrimaryActionButton(confirm, Modifier.fillMaxWidth(), !busy && pin.isNotBlank()) {
        Text(stringResource(R.string.iskra_x_invitation_trust))
    }
}

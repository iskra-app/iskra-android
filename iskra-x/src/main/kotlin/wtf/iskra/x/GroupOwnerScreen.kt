package wtf.iskra.x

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
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import wtf.iskra.design.PrimaryActionButton
import wtf.iskra.design.SecondaryActionButton
import wtf.iskra.design.Theme
import wtf.iskra.x.account.ChatInvitationFiles
import wtf.iskra.x.account.GroupAccount
import wtf.iskra.x.account.GroupContact
import wtf.iskra.x.account.GroupContactCard
import wtf.iskra.x.account.GroupManagement
import wtf.iskra.x.account.GroupMember
import wtf.iskra.x.account.GroupOrganization
import wtf.iskra.x.account.GroupOwnerChange
import wtf.iskra.x.account.GroupOwnerResult
import wtf.iskra.x.account.GroupOwnerRoster
import wtf.iskra.x.account.GroupRoom
import wtf.iskra.x.account.GroupScopeChanged
import wtf.iskra.x.account.GroupSyncStatus
import wtf.iskra.x.account.NativeGroups
import wtf.iskra.x.account.enableOrganization
import wtf.iskra.x.account.previewGroupContact
import wtf.iskra.x.account.trustGroupContact

private sealed interface OwnerChoice {
    data class Invite(val contact: GroupContact) : OwnerChoice
    data class Remove(val member: GroupMember) : OwnerChoice
}

@Composable
internal fun GroupOwnerScreen(groups: NativeGroups, account: GroupAccount, room: GroupRoom,
    organization: GroupOrganization?, empty: Boolean,
    onOrganizationEnabled: (GroupOrganization) -> Unit,
    onScopeChanged: () -> Unit, onPicker: (Boolean) -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val manager = remember(context, groups) { GroupManagement(context, groups) }
    val files = remember(context) { ChatInvitationFiles(context) }
    val scope = rememberCoroutineScope()
    var roster by remember { mutableStateOf<GroupOwnerRoster?>(null) }
    var card by remember { mutableStateOf<GroupContactCard?>(null) }
    var imported by remember { mutableStateOf<Pair<GroupContact, String>?>(null) }
    var fingerprint by remember { mutableStateOf("") }
    var choice by remember { mutableStateOf<OwnerChoice?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<GroupSyncStatus?>(null) }
    var enableSettings by remember { mutableStateOf(false) }

    fun apply(updated: GroupOwnerResult) {
        roster = updated.roster
        result = updated.report.status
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
                try { roster = manager.roster(account, room.id) }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: GroupScopeChanged) { onScopeChanged() }
                catch (_: Exception) { roster = null }
            } finally { busy = false }
        }
    }

    val witness = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        onPicker(false)
        if (uri != null) run { card = manager.describe(account, room.id, files.read(uri)) }
    }
    val contact = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        onPicker(false)
        if (uri != null) run {
            val descriptor = files.read(uri)
            imported = groups.previewGroupContact(account, descriptor) to descriptor
            fingerprint = ""
        }
    }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        onPicker(false)
        val selected = card
        if (uri != null && selected != null) run { files.write(uri, selected) }
    }

    BackHandler { onBack() }
    LaunchedEffect(account.root, account.device, room.id) { run { roster = manager.roster(account, room.id) } }
    val current = roster
    val canEnable = organization?.shared == false && empty && current != null && !current.room.direct &&
        current.pending == null && current.membership.members.all { it.root == account.root }
    if (enableSettings && canEnable) {
        AlertDialog(onDismissRequest = { enableSettings = false },
            title = { Text(stringResource(R.string.iskra_x_organization_enable)) },
            text = { Text(stringResource(R.string.iskra_x_organization_help)) },
            confirmButton = { TextButton({
                enableSettings = false
                run { onOrganizationEnabled(groups.enableOrganization(account, room.id)) }
            }) { Text(stringResource(R.string.iskra_x_organization_confirm)) } },
            dismissButton = { TextButton({ enableSettings = false }) { Text(stringResource(R.string.iskra_x_owner_cancel)) } },
        )
    }
    val target = choice
    if (target != null) {
        val device = if (target is OwnerChoice.Invite) target.contact.device else (target as OwnerChoice.Remove).member.device
        val sending = target is OwnerChoice.Invite
        AlertDialog(onDismissRequest = { choice = null },
            title = { Text(stringResource(if (sending) R.string.iskra_x_owner_confirm_invite else R.string.iskra_x_owner_confirm_remove)) },
            text = { SelectionContainer { Text(stringResource(R.string.iskra_x_invitation_device, device)) } },
            confirmButton = { TextButton({
                choice = null
                result = null
                run { apply(when (target) {
                    is OwnerChoice.Invite -> manager.invite(account, room.id, target.contact)
                    is OwnerChoice.Remove -> manager.remove(account, room.id, target.member)
                }) }
            }) { Text(stringResource(if (sending) R.string.iskra_x_owner_send else R.string.iskra_x_owner_remove)) } },
            dismissButton = { TextButton({ choice = null }) { Text(stringResource(R.string.iskra_x_owner_cancel)) } },
        )
    }

    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.safeDrawingPadding().imePadding().verticalScroll(rememberScrollState()).padding(Theme.Spacing.generous),
            verticalArrangement = Arrangement.spacedBy(Theme.Spacing.roomy)) {
            Text(stringResource(R.string.iskra_x_group_members), style = MaterialTheme.typography.headlineMedium)
            if (busy) CircularProgressIndicator()
            if (error) Text(stringResource(R.string.iskra_x_owner_failed), color = MaterialTheme.colorScheme.error)
            result?.let { Text(stringResource(when (it) {
                GroupSyncStatus.Synchronized -> R.string.iskra_x_owner_updated
                GroupSyncStatus.WaitingForRelay -> R.string.iskra_x_sync_waiting_relay
                GroupSyncStatus.WaitingForContact -> R.string.iskra_x_sync_waiting_contact
                GroupSyncStatus.RouteRequired -> R.string.iskra_x_sync_route_required
            })) }
            current?.membership?.members?.forEach { member ->
                SelectionContainer { Text(stringResource(R.string.iskra_x_invitation_device, member.device), style = MaterialTheme.typography.labelSmall) }
                if (member.local) Text(stringResource(R.string.iskra_x_owner_local))
                if (member.owner) Text(stringResource(R.string.iskra_x_owner_role))
                if (current.membership.owner && current.pending == null && !member.local) {
                    SecondaryActionButton({ choice = OwnerChoice.Remove(member) }, Modifier.fillMaxWidth(), !busy) {
                        Text(stringResource(R.string.iskra_x_owner_remove))
                    }
                }
            }
            if (canEnable) {
                SecondaryActionButton({ enableSettings = true }, Modifier.fillMaxWidth(), !busy) {
                    Text(stringResource(R.string.iskra_x_organization_enable))
                }
            }
            if (current?.membership?.owner == true) {
                val pending = current.pending
                if (pending != null) {
                    Text(stringResource(if (pending.change == GroupOwnerChange.Invite) R.string.iskra_x_owner_invite_pending else R.string.iskra_x_owner_remove_pending))
                    SelectionContainer { Text(stringResource(R.string.iskra_x_invitation_device, pending.device), style = MaterialTheme.typography.labelSmall) }
                    PrimaryActionButton({ run { apply(manager.retry(account, room.id)) } }, Modifier.fillMaxWidth(), !busy) {
                        Text(stringResource(R.string.iskra_x_owner_retry))
                    }
                }
                SecondaryActionButton({
                    onPicker(true)
                    witness.launch(arrayOf("*/*"))
                }, Modifier.fillMaxWidth(), !busy) { Text(stringResource(R.string.iskra_x_owner_prepare_card)) }
                card?.let {
                    Text(stringResource(R.string.iskra_x_owner_share_pin))
                    SelectionContainer { Text(it.fingerprint, style = MaterialTheme.typography.labelSmall) }
                    SecondaryActionButton({
                        onPicker(true)
                        export.launch("iskra-x-group.json")
                    }, Modifier.fillMaxWidth(), !busy) { Text(stringResource(R.string.iskra_x_owner_export_card)) }
                }
                if (pending == null) {
                    SecondaryActionButton({
                        onPicker(true)
                        contact.launch(arrayOf("*/*"))
                    }, Modifier.fillMaxWidth(), !busy) { Text(stringResource(R.string.iskra_x_invitation_import_contact)) }
                    imported?.let { (identity, descriptor) ->
                        ContactFingerprintConfirmation(identity, fingerprint, { fingerprint = it }, busy) { run {
                            groups.trustGroupContact(account, descriptor, fingerprint)
                            roster = manager.roster(account, room.id)
                            imported = null
                            fingerprint = ""
                        } }
                    }
                    if (card != null) {
                        current.candidates.forEach { recipient ->
                            SecondaryActionButton({ choice = OwnerChoice.Invite(recipient) }, Modifier.fillMaxWidth(), !busy) {
                                Text(stringResource(R.string.iskra_x_owner_invite_device, recipient.device.take(12)))
                            }
                        }
                    }
                }
            }
            SecondaryActionButton(onBack, Modifier.fillMaxWidth()) { Text(stringResource(R.string.iskra_x_owner_back)) }
        }
    }
}

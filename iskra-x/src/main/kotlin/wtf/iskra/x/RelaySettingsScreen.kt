package wtf.iskra.x

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import wtf.iskra.design.EntryField
import wtf.iskra.design.PrimaryActionButton
import wtf.iskra.design.SecondaryActionButton
import wtf.iskra.design.Theme
import wtf.iskra.x.account.GroupAccount
import wtf.iskra.x.account.GroupOrganization
import wtf.iskra.x.account.GroupRelay
import wtf.iskra.x.account.GroupScopeChanged
import wtf.iskra.x.account.GroupSettingsSync
import wtf.iskra.x.account.GroupSyncStatus
import wtf.iskra.x.account.GroupTransport
import wtf.iskra.x.account.GroupTransportKind
import wtf.iskra.x.account.NativeGroups
import wtf.iskra.x.account.canSyncOrganization
import wtf.iskra.x.account.synchronizeOrganization

@Composable
internal fun RelaySettingsScreen(groups: NativeGroups, account: GroupAccount, onOrganizationChanged: (GroupOrganization?) -> Unit,
    onScopeChanged: () -> Unit, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    var routes by remember { mutableStateOf(emptyList<GroupRelay>()) }
    var transport by remember { mutableStateOf<GroupTransport?>(null) }
    var transportChoice by remember { mutableStateOf<GroupTransportKind?>(null) }
    var proxyAddress by remember { mutableStateOf("") }
    var editing by remember { mutableStateOf<Int?>(null) }
    var relay by remember { mutableStateOf("") }
    var socket by remember { mutableStateOf("") }
    var certificate by remember { mutableStateOf("") }
    var fingerprint by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var rejected by remember { mutableStateOf<Int?>(null) }
    var loaded by remember { mutableStateOf(false) }
    var canSync by remember { mutableStateOf(false) }
    var settingsSync by remember { mutableStateOf<GroupSettingsSync?>(null) }

    fun run(failure: Int = R.string.iskra_x_relay_refused, action: suspend () -> Unit) {
        if (busy) return
        busy = true
        rejected = null
        settingsSync = null
        scope.launch {
            try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: GroupScopeChanged) {
                onScopeChanged()
            } catch (_: Exception) {
                rejected = failure
            } finally {
                busy = false
            }
        }
    }

    fun edit(slot: Int, route: GroupRelay?) {
        editing = slot
        relay = route?.relay.orEmpty()
        socket = route?.socket.orEmpty()
        certificate = ""
        fingerprint = ""
        rejected = null
        settingsSync = null
    }

    fun back() {
        when {
            busy -> onBack()
            transportChoice != null -> transportChoice = null
            editing != null -> editing = null
            else -> onBack()
        }
        rejected = null
    }

    BackHandler { back() }
    LaunchedEffect(account.root, account.device) {
        run {
            val settings = groups.deliverySettings(account)
            routes = settings.routes
            transport = settings.transport
            loaded = true
            canSync = try { groups.canSyncOrganization(account) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (changed: GroupScopeChanged) { throw changed }
            catch (_: Exception) { false }
        }
    }

    Surface(Modifier.fillMaxSize()) {
        Column(
            Modifier.safeDrawingPadding().imePadding().verticalScroll(rememberScrollState()).padding(Theme.Spacing.generous),
            verticalArrangement = Arrangement.spacedBy(Theme.Spacing.roomy),
        ) {
            Text(stringResource(R.string.iskra_x_relays), style = MaterialTheme.typography.headlineMedium)
            if (busy) CircularProgressIndicator()
            rejected?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
            val slot = editing
            val choice = transportChoice
            val keyboard = KeyboardOptions(autoCorrectEnabled = false)
            val usesProxy = transport?.kind?.proxyKind != null
            if (choice != null) {
                val needsDirectAddress = choice == GroupTransportKind.Direct && routes.any { it.socket == null }
                Text(stringResource(R.string.iskra_x_transport_scope))
                Column(Modifier.selectableGroup()) {
                    GroupTransportKind.entries.forEach { kind ->
                        Row(
                            Modifier.fillMaxWidth().selectable(kind == choice, !busy, Role.RadioButton) { transportChoice = kind },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = kind == choice, onClick = null, enabled = !busy,
                                modifier = Modifier.padding(Theme.Spacing.roomy))
                            Text(stringResource(transportLabel(kind)))
                        }
                    }
                }
                if (choice.proxyKind != null) {
                    EntryField(proxyAddress, { if (it.length <= 64) proxyAddress = it },
                        stringResource(R.string.iskra_x_transport_proxy_address), enabled = !busy, keyboardOptions = keyboard)
                }
                if (needsDirectAddress) Text(stringResource(R.string.iskra_x_transport_direct_address_required))
                val address = proxyAddress.trim().takeIf { choice.proxyKind != null }
                val changed = GroupTransport(choice, address) != transport
                PrimaryActionButton({ run(R.string.iskra_x_transport_refused) {
                    val settings = groups.setTransport(account, choice, address.orEmpty())
                    routes = settings.routes
                    transport = settings.transport
                    transportChoice = null
                } }, Modifier.fillMaxWidth(),
                    !busy && changed && !needsDirectAddress && (address == null || address.isNotEmpty())) {
                    Text(stringResource(R.string.iskra_x_transport_save))
                }
            } else if (slot != null) {
                Text(stringResource(R.string.iskra_x_relay_check_pin))
                EntryField(relay, { if (it.length <= 1024) relay = it }, stringResource(R.string.iskra_x_relay_url),
                    enabled = !busy, keyboardOptions = keyboard)
                EntryField(socket, { if (it.length <= 64) socket = it }, stringResource(
                    if (usesProxy) R.string.iskra_x_relay_optional_socket else R.string.iskra_x_relay_socket),
                    enabled = !busy, keyboardOptions = keyboard)
                EntryField(certificate, { if (it.length <= 20_480) certificate = it }, stringResource(R.string.iskra_x_relay_der),
                    enabled = !busy, keyboardOptions = keyboard)
                EntryField(fingerprint, { if (it.length <= 96) fingerprint = it }, stringResource(R.string.iskra_x_relay_fingerprint),
                    enabled = !busy, keyboardOptions = keyboard)
                PrimaryActionButton({ run {
                    routes = groups.setRelay(account, slot, relay, socket, certificate, fingerprint)
                    editing = null
                    certificate = ""
                    fingerprint = ""
                } }, Modifier.fillMaxWidth(), !busy && (usesProxy || socket.isNotBlank()) &&
                    listOf(relay, certificate, fingerprint).none(String::isBlank)) {
                    Text(stringResource(R.string.iskra_x_relay_save))
                }
                if (routes.any { it.slot == slot }) {
                    SecondaryActionButton({ run {
                        routes = groups.removeRelay(account, slot)
                        editing = null
                    } }, Modifier.fillMaxWidth(), !busy) { Text(stringResource(R.string.iskra_x_relay_remove)) }
                }
            } else if (loaded) {
                transport?.let { selected ->
                    SecondaryActionButton({
                        transportChoice = selected.kind
                        proxyAddress = selected.address.orEmpty()
                        rejected = null
                        settingsSync = null
                    }, Modifier.fillMaxWidth(), !busy) {
                        Text(stringResource(R.string.iskra_x_transport_current, stringResource(transportLabel(selected.kind))))
                    }
                }
                for (id in 1..4) {
                    val route = routes.singleOrNull { it.slot == id }
                    SecondaryActionButton({ edit(id, route) }, Modifier.fillMaxWidth(), !busy) {
                        Text(route?.relay ?: stringResource(R.string.iskra_x_relay_slot, id))
                    }
                    route?.let {
                        SelectionContainer { Text(it.fingerprint, style = MaterialTheme.typography.labelSmall) }
                    }
                }
                if (canSync) {
                    SecondaryActionButton({ run(R.string.iskra_x_settings_sync_refused) {
                        onOrganizationChanged(null)
                        val result = groups.synchronizeOrganization(account)
                        onOrganizationChanged(result.organization)
                        settingsSync = result
                    } }, Modifier.fillMaxWidth(), !busy) {
                        Text(stringResource(R.string.iskra_x_settings_sync))
                    }
                    settingsSync?.let { report ->
                        Text(stringResource(when (report.status) {
                            GroupSyncStatus.Synchronized -> R.string.iskra_x_settings_sync_complete
                            GroupSyncStatus.WaitingForRelay -> R.string.iskra_x_sync_waiting_relay
                            GroupSyncStatus.WaitingForContact -> R.string.iskra_x_sync_waiting_contact
                            GroupSyncStatus.RouteRequired -> R.string.iskra_x_sync_route_required
                        }))
                        Text(stringResource(R.string.iskra_x_settings_sync_counts, report.published, report.received))
                    }
                }
            }
            SecondaryActionButton(::back, Modifier.fillMaxWidth()) {
                Text(stringResource(if (slot == null && choice == null) R.string.iskra_x_groups else R.string.iskra_x_relays))
            }
        }
    }
}

private fun transportLabel(kind: GroupTransportKind): Int = when (kind) {
    GroupTransportKind.Direct -> R.string.iskra_x_transport_direct
    GroupTransportKind.Socks5 -> R.string.iskra_x_transport_socks5
    GroupTransportKind.HttpConnect -> R.string.iskra_x_transport_http_connect
}

package wtf.iskra.x

import android.text.format.DateFormat
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import java.util.Date
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import wtf.iskra.design.EntryField
import wtf.iskra.design.LocalAccent
import wtf.iskra.design.PillField
import wtf.iskra.design.PrimaryActionButton
import wtf.iskra.design.SecondaryActionButton
import wtf.iskra.design.Theme
import wtf.iskra.x.account.ArchiveTimeout
import wtf.iskra.x.account.GroupAccount
import wtf.iskra.x.account.GroupDelivery
import wtf.iskra.x.account.GroupLine
import wtf.iskra.x.account.GroupOrganization
import wtf.iskra.x.account.GroupOrganizationChange
import wtf.iskra.x.account.GroupRoom
import wtf.iskra.x.account.GroupRoomStatus
import wtf.iskra.x.account.GroupScopeChanged
import wtf.iskra.x.account.GroupSyncStatus
import wtf.iskra.x.account.GroupTimeline
import wtf.iskra.x.account.NativeGroups
import wtf.iskra.x.account.applyOrganization
import wtf.iskra.x.account.organization

@Composable
internal fun GroupScreen(groups: NativeGroups, onExit: () -> Unit) {
    val scope = rememberCoroutineScope()
    var account by remember { mutableStateOf<GroupAccount?>(null) }
    var rooms by remember { mutableStateOf(emptyList<GroupRoom>()) }
    var canSearch by remember { mutableStateOf(false) }
    var organization by remember { mutableStateOf<GroupOrganization?>(null) }
    var organizationAttempt by remember { mutableStateOf<Pair<GroupOrganizationChange, String>?>(null) }
    var showingArchive by remember { mutableStateOf(false) }
    var timeline by remember { mutableStateOf<GroupTimeline?>(null) }
    var searchAnchor by remember { mutableStateOf<String?>(null) }
    var roomName by remember { mutableStateOf("") }
    var draft by remember { mutableStateOf("") }
    var nonce by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<Int?>(null) }
    var syncingStatus by remember { mutableStateOf<GroupSyncStatus?>(null) }
    var showRelays by remember { mutableStateOf(false) }
    var showInvitations by remember { mutableStateOf(false) }
    var showSearch by remember { mutableStateOf(false) }
    var exchangingFile by remember { mutableStateOf(false) }
    var managingRoom by remember { mutableStateOf<GroupRoom?>(null) }
    var busy by remember { mutableStateOf(false) }

    fun clearTimeline() {
        draft = ""
        nonce = null
        timeline = null
        searchAnchor = null
        syncingStatus = null
    }

    fun run(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: GroupScopeChanged) {
                clearTimeline()
                rooms = emptyList()
                organization = null
                organizationAttempt = null
                showingArchive = false
                roomName = ""
                account = null
                error = R.string.iskra_x_group_active_required
            } catch (_: ArchiveTimeout) {
                error = R.string.iskra_x_group_timeout
            } catch (_: Exception) {
                error = R.string.iskra_x_group_refused
            } finally {
                busy = false
            }
        }
    }

    suspend fun refreshOrganization(selected: GroupAccount) {
        organization = try { groups.organization(selected) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (changed: GroupScopeChanged) { throw changed }
        catch (_: Exception) { null }
        if (organization?.shared != true) showingArchive = false
    }

    fun organize(selected: GroupAccount, change: GroupOrganizationChange) = run {
        val nonce = organizationAttempt?.takeIf { it.first == change }?.second ?: groups.newNonce()
        organizationAttempt = change to nonce
        organization = groups.applyOrganization(selected, change, nonce)
        organizationAttempt = null
        if (change is GroupOrganizationChange.Archive) clearTimeline()
    }

    fun back() {
        when {
            busy -> onExit()
            timeline != null -> clearTimeline()
            showingArchive -> showingArchive = false
            else -> onExit()
        }
    }

    BackHandler { back() }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { if (!exchangingFile) onExit() }
    LaunchedEffect(groups) {
        run {
            val selected = groups.activeAccount()
            if (selected == null) error = R.string.iskra_x_group_active_required
            else {
                val list = groups.roomList(selected)
                rooms = list.rooms
                canSearch = list.canSearch
                if (list.canOrganize) refreshOrganization(selected)
                account = selected
            }
        }
    }

    val active = account
    val conversation = timeline
    if (showSearch && active != null) {
        GroupSearchScreen(groups, active, onScopeChanged = onExit, onBack = { showSearch = false }, onOpen = { result, message ->
            searchAnchor = message
            showingArchive = organization?.archivedRooms?.contains(result.room.id) == true
            timeline = result
            showSearch = false
        })
        return
    }
    if (showRelays && active != null) {
        key(active.root, active.device) {
            RelaySettingsScreen(groups, active, onOrganizationChanged = { organization = it }, onScopeChanged = onExit) {
                showRelays = false
                if (organization == null) run { refreshOrganization(active) }
            }
        }
        return
    }
    if (showInvitations && active != null) {
        GroupAdmissionScreen(groups, active, onScopeChanged = onExit,
            onPicker = { exchangingFile = it }, onBack = { showInvitations = false }, onJoined = { joined ->
                showInvitations = false
                run {
                    rooms = groups.rooms(active)
                    timeline = groups.timeline(active, joined.id)
                }
            })
        return
    }
    val managed = managingRoom
    if (managed != null && active != null) {
        GroupOwnerScreen(groups, active, managed, organization, empty = conversation?.lines?.isEmpty() == true,
            onOrganizationEnabled = { updated ->
                organization = updated
                rooms = rooms.filterNot { it.id == managed.id }
                managingRoom = null
                clearTimeline()
            }, onScopeChanged = onExit,
            onPicker = { picking ->
                exchangingFile = picking
                if (picking) clearTimeline()
            }, onBack = {
                managingRoom = null
                run {
                    val list = groups.roomList(active)
                    rooms = list.rooms
                    if (list.canOrganize) refreshOrganization(active)
                    if (rooms.any { it.id == managed.id }) timeline = groups.timeline(active, managed.id)
                    else clearTimeline()
                }
            })
        return
    }
    Surface(Modifier.fillMaxSize()) {
        Column(
            Modifier.safeDrawingPadding().imePadding().padding(Theme.Spacing.generous),
            verticalArrangement = Arrangement.spacedBy(Theme.Spacing.roomy),
        ) {
            Text(conversation?.room?.name ?: stringResource(if (showingArchive) R.string.iskra_x_organization_archived else R.string.iskra_x_groups),
                style = MaterialTheme.typography.headlineMedium)
            error?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
            if (busy) CircularProgressIndicator()
            if (conversation == null) {
                active?.let { selected ->
                    Text(selected.name, style = MaterialTheme.typography.labelLarge)
                    if (canSearch) {
                        SecondaryActionButton({ showSearch = true }, Modifier.fillMaxWidth(), !busy) {
                            Text(stringResource(R.string.iskra_x_group_search))
                        }
                    }
                    if (organization?.shared == true && !showingArchive) {
                        SecondaryActionButton({ showingArchive = true }, Modifier.fillMaxWidth(), !busy) {
                            Text(stringResource(R.string.iskra_x_organization_archived))
                        }
                    }
                    val visible = organization?.visibleRooms(rooms, showingArchive) ?: rooms
                    if (visible.isEmpty()) Text(stringResource(if (showingArchive) R.string.iskra_x_organization_empty else R.string.iskra_x_groups_empty))
                    LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Theme.Spacing.close)) {
                        items(visible, key = GroupRoom::id) { room ->
                            SecondaryActionButton({ run { timeline = groups.timeline(selected, room.id) } }, Modifier.fillMaxWidth(), !busy) {
                                Text(room.name)
                            }
                        }
                    }
                    if (!showingArchive) {
                        EntryField(roomName, { value -> if (value.length <= 128) roomName = value },
                            stringResource(R.string.iskra_x_group_name), enabled = !busy)
                        PrimaryActionButton({
                            run {
                                val created = groups.create(selected, roomName)
                                roomName = ""
                                rooms = rooms + created
                                timeline = groups.timeline(selected, created.id)
                            }
                        }, Modifier.fillMaxWidth(), !busy && roomName.isNotBlank()) {
                            Text(stringResource(R.string.iskra_x_group_create))
                        }
                        SecondaryActionButton({ showRelays = true }, Modifier.fillMaxWidth(), !busy) {
                            Text(stringResource(R.string.iskra_x_relays))
                        }
                        SecondaryActionButton({ showInvitations = true }, Modifier.fillMaxWidth(), !busy) {
                            Text(stringResource(R.string.iskra_x_invitations))
                        }
                    }
                }
            } else if (active != null) {
                val scroll = rememberLazyListState()
                LaunchedEffect(conversation.room.id, conversation.lines.lastOrNull()?.id) {
                    val target = conversation.lines.indexOfFirst { it.id == searchAnchor }
                    searchAnchor = null
                    if (conversation.lines.isNotEmpty()) {
                        scroll.scrollToItem(if (target >= 0) target else conversation.lines.lastIndex)
                    }
                }
                LazyColumn(Modifier.weight(1f), state = scroll, verticalArrangement = Arrangement.spacedBy(Theme.Spacing.close)) {
                    items(conversation.lines, key = GroupLine::id) { GroupMessage(it) }
                }
                when (conversation.room.status) {
                    GroupRoomStatus.Removed -> Text(stringResource(R.string.iskra_x_group_removed))
                    GroupRoomStatus.Conflict -> Text(stringResource(R.string.iskra_x_group_conflict))
                    GroupRoomStatus.Active -> {
                        syncingStatus?.let { status -> Text(stringResource(when (status) {
                            GroupSyncStatus.Synchronized -> R.string.iskra_x_sync_complete
                            GroupSyncStatus.WaitingForRelay -> R.string.iskra_x_sync_waiting_relay
                            GroupSyncStatus.WaitingForContact -> R.string.iskra_x_sync_waiting_contact
                            GroupSyncStatus.RouteRequired -> R.string.iskra_x_sync_route_required
                        })) }
                        SecondaryActionButton({
                            run {
                                val synced = groups.synchronize(active, conversation.room.id)
                                timeline = synced.timeline
                                syncingStatus = synced.status
                            }
                        }, Modifier.fillMaxWidth(), !busy) {
                            Text(stringResource(R.string.iskra_x_sync))
                        }
                        SecondaryActionButton({ managingRoom = conversation.room }, Modifier.fillMaxWidth(), !busy) {
                            Text(stringResource(R.string.iskra_x_group_members))
                        }
                        PillField(draft, { value -> if (value != draft && value.length <= 16_384) {
                            draft = value
                            nonce = null
                        } }, stringResource(R.string.iskra_x_group_text), modifier = Modifier.fillMaxWidth(),
                            singleLine = false, maxLines = 4, keyboardOptions = KeyboardOptions(autoCorrectEnabled = false))
                        PrimaryActionButton({
                            val text = draft
                            val operation = nonce ?: groups.newNonce().also { nonce = it }
                            run {
                                timeline = groups.send(active, conversation.room.id, text, operation)
                                syncingStatus = null
                                if (draft == text) {
                                    draft = ""
                                    nonce = null
                                }
                            }
                        }, Modifier.fillMaxWidth(), !busy && draft.isNotBlank()) {
                            Text(stringResource(R.string.iskra_x_group_queue))
                        }
                    }
                }
                organization?.takeIf(GroupOrganization::shared)?.let { state ->
                    GroupOrganizationMenu(conversation.room.id, state, !busy) { change -> organize(active, change) }
                }
            }
            SecondaryActionButton(::back, Modifier.fillMaxWidth()) {
                Text(stringResource(if (conversation == null && !showingArchive) R.string.iskra_x_back_to_archive else R.string.iskra_x_groups))
            }
        }
    }
}

@Composable
private fun GroupOrganizationMenu(room: String, organization: GroupOrganization, enabled: Boolean,
    onChange: (GroupOrganizationChange) -> Unit) {
    var expanded by remember(room) { mutableStateOf(false) }
    val pinned = room in organization.pinnedRooms
    val archived = room in organization.archivedRooms
    Box(Modifier.fillMaxWidth()) {
        SecondaryActionButton({ expanded = true }, Modifier.fillMaxWidth(), enabled) {
            Text(stringResource(R.string.iskra_x_organization_menu))
        }
        DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(text = {
                Text(stringResource(if (pinned) R.string.iskra_x_organization_unpin else R.string.iskra_x_organization_pin))
            }, onClick = {
                expanded = false
                onChange(GroupOrganizationChange.Pin(room, !pinned))
            })
            DropdownMenuItem(text = {
                Text(stringResource(if (archived) R.string.iskra_x_organization_restore else R.string.iskra_x_organization_archive))
            }, onClick = {
                expanded = false
                onChange(GroupOrganizationChange.Archive(room, !archived))
            })
        }
    }
}

@Composable
private fun GroupMessage(line: GroupLine) {
    val accent = LocalAccent.current
    val context = LocalContext.current
    Column(Modifier.fillMaxWidth(), horizontalAlignment = if (line.outgoing) Alignment.End else Alignment.Start) {
        Surface(
            shape = RoundedCornerShape(Theme.Radius.bubble),
            color = if (line.outgoing) accent.bubble else accent.incomingBubble,
            contentColor = if (line.outgoing) accent.onBubble else accent.onIncomingBubble,
        ) {
            Column(Modifier.padding(Theme.Spacing.roomy), verticalArrangement = Arrangement.spacedBy(Theme.Spacing.tight)) {
                if (!line.outgoing) Text(line.sender ?: line.senderId.take(12), style = MaterialTheme.typography.labelSmall)
                Text(if (line.deleted) stringResource(R.string.iskra_x_group_deleted)
                    else line.text ?: line.attachmentName ?: stringResource(R.string.iskra_x_group_unavailable))
                line.timestampMs?.let { Text(DateFormat.getTimeFormat(context).format(Date(it)), style = MaterialTheme.typography.labelSmall) }
                val delivery = when (line.delivery) {
                    GroupDelivery.Queued -> R.string.iskra_x_group_queued
                    GroupDelivery.Published -> R.string.iskra_x_group_published
                    GroupDelivery.Read -> R.string.iskra_x_group_read
                    GroupDelivery.Failed -> R.string.iskra_x_group_failed
                    null -> null
                }
                delivery?.let { Text(stringResource(it), style = MaterialTheme.typography.labelSmall) }
            }
        }
    }
}

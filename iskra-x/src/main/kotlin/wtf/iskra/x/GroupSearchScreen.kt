package wtf.iskra.x

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import wtf.iskra.design.PillField
import wtf.iskra.design.SecondaryActionButton
import wtf.iskra.design.Theme
import wtf.iskra.x.account.GroupAccount
import wtf.iskra.x.account.GroupScopeChanged
import wtf.iskra.x.account.GroupSearchHit
import wtf.iskra.x.account.GroupTimeline
import wtf.iskra.x.account.NativeGroups
import wtf.iskra.x.account.openSearchHit
import wtf.iskra.x.account.searchMessages

@Composable
internal fun GroupSearchScreen(
    groups: NativeGroups, account: GroupAccount, onScopeChanged: () -> Unit, onBack: () -> Unit,
    onOpen: (GroupTimeline, String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var query by remember(account) { mutableStateOf("") }
    var completed by remember(account) { mutableStateOf<String?>(null) }
    var hits by remember(account) { mutableStateOf(emptyList<GroupSearchHit>()) }
    var refresh by remember(account) { mutableIntStateOf(0) }
    var opening by remember(account) { mutableStateOf(false) }
    var error by remember(account) { mutableStateOf(false) }

    LaunchedEffect(account, query, refresh) {
        completed = null
        hits = emptyList()
        error = false
        val input = query
        if (input.isBlank()) return@LaunchedEffect
        try {
            delay(220)
            val result = groups.searchMessages(account, input)
            if (query == input) {
                hits = result
                completed = input
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: GroupScopeChanged) {
            onScopeChanged()
        } catch (_: Exception) {
            if (query == input) error = true
        }
    }

    fun open(hit: GroupSearchHit) {
        if (opening || completed != query) return
        opening = true
        scope.launch {
            try {
                val timeline = groups.openSearchHit(account, hit)
                if (timeline == null) {
                    hits = emptyList()
                    completed = null
                    refresh++
                } else onOpen(timeline, hit.message)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: GroupScopeChanged) {
                onScopeChanged()
            } catch (_: Exception) {
                hits = emptyList()
                completed = null
                error = true
            } finally { opening = false }
        }
    }

    BackHandler(onBack = onBack)
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.safeDrawingPadding().imePadding().padding(Theme.Spacing.generous),
            verticalArrangement = Arrangement.spacedBy(Theme.Spacing.roomy)) {
            Text(stringResource(R.string.iskra_x_group_search), style = MaterialTheme.typography.headlineMedium)
            PillField(query, { if (!opening && it.length <= 512) { query = it; error = false } },
                stringResource(R.string.iskra_x_group_search), Modifier.fillMaxWidth(),
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false))
            if (error) {
                Text(stringResource(R.string.iskra_x_group_search_refused), color = MaterialTheme.colorScheme.error)
            } else if (opening || (query.isNotBlank() && completed != query)) {
                CircularProgressIndicator()
            } else if (completed == query && hits.isEmpty()) {
                Text(stringResource(R.string.iskra_x_group_search_empty))
            }
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Theme.Spacing.close)) {
                if (completed == query) items(hits, key = { "${it.room.id}:${it.message}" }) { hit ->
                    SecondaryActionButton({ open(hit) }, Modifier.fillMaxWidth(), !opening) {
                        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Theme.Spacing.tight)) {
                            Text(hit.room.name, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(hit.text, maxLines = 3, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
            SecondaryActionButton(onBack, Modifier.fillMaxWidth()) { Text(stringResource(R.string.iskra_x_groups)) }
        }
    }
}

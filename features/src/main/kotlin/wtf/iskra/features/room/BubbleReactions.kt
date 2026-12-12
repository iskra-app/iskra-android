package wtf.iskra.features.room

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import wtf.iskra.core.timeline.Message
import wtf.iskra.core.timeline.MessageReaction
import wtf.iskra.design.ReactionCluster
import wtf.iskra.design.Theme
import wtf.iskra.design.reactionSlot
import wtf.iskra.features.R

/**
 * Эмодзи сообщения на углу его пузыря (`BubbleReactions`): в переписке и на копии, которую поднимает
 * меню, там без [onReact] — их видно, но не нажать.
 *
 * Есть и тогда, когда реакций нет: иначе первой не в чем было бы вырасти. Стекло сюда не переносится
 * (`docs/PROMPT.md`, 6.3): кружок на ролях Material, с тенью, чтобы не слиться с пузырём того же тона.
 */
@Composable
internal fun BubbleReactions(message: Message, onReact: ((String) -> Unit)?, modifier: Modifier = Modifier) {
    val current = message.reactions
    var shown by remember(message.id) { mutableStateOf(current) }
    val inPlace = reactionsInPlace(shown, current)
    if (inPlace != shown) shown = inPlace
    // То, что уже стояло, когда сообщение пролистали на экран, не появляется заново.
    val firstPass = remember(message.id) { FirstPass() }
    SideEffect { firstPass.isOpen = false }
    ReactionCluster(message.isOwn, modifier) {
        inPlace.forEach { reaction ->
            key(reaction.key) {
                val leaving = current.none { it.key == reaction.key }
                val presence = remember { Animatable(if (firstPass.isOpen) 1f else Theme.Reaction.SCALE_FROM) }
                LaunchedEffect(leaving) {
                    if (leaving) {
                        presence.animateTo(Theme.Reaction.SCALE_FROM, Theme.Timing.reactionLeaves.spec())
                        shown = shown.filterNot { it.key == reaction.key }
                    } else {
                        presence.animateTo(1f, Theme.Timing.reactionPops.spec())
                    }
                }
                ReactionCircle(
                    reaction,
                    messageId = message.id,
                    canReact = message.canReact,
                    leaving = leaving,
                    onReact = onReact,
                    modifier = Modifier.reactionSlot(leaving) { presence.value },
                )
            }
        }
    }
}

/** Идёт ли ещё первая композиция. Не состояние: прочитанный флаг не должен перерисовывать каждый пузырь. */
private class FirstPass {
    var isOpen = true
}

/**
 * Что рисовать: нынешние реакции и те из [shown], что уже ушли, но ещё не докатились до нуля, — на
 * своих прежних местах, чтобы соседи не прыгали через них. Повторный вызов ничего не меняет.
 */
internal fun reactionsInPlace(shown: List<MessageReaction>, current: List<MessageReaction>): List<MessageReaction> {
    val result = current.toMutableList()
    shown.forEachIndexed { index, reaction ->
        if (current.none { it.key == reaction.key }) result.add(index.coerceAtMost(result.size), reaction)
    }
    return result
}

/** Один эмодзи в кружке. Число делает кружок капсулой: ему надо где-то стоять. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ReactionCircle(
    reaction: MessageReaction,
    messageId: String,
    canReact: Boolean,
    leaving: Boolean,
    onReact: ((String) -> Unit)?,
    modifier: Modifier,
) {
    val showReactors = LocalShowReactors.current
    val spoken = stringResource(R.string.room_reaction_pill, reaction.key, reaction.count)
    val showReactorsLabel = pluralStringResource(R.plurals.message_menu_reactors, reaction.count, reaction.count)
    val ink = if (reaction.isMine) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurface
    Row(
        modifier
            .shadow(Theme.Spacing.tight, CircleShape)
            .clip(CircleShape)
            .background(if (reaction.isMine) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerHighest)
            .then(if (reaction.isMine) Modifier.border(Theme.Border.hairline, MaterialTheme.colorScheme.primary, CircleShape) else Modifier)
            .then(
                // Нажатие — своя реакция снимается или ставится; долгое — кто отреагировал (`ReactionPill`).
                if (onReact != null && !leaving) {
                    Modifier.combinedClickable(
                        enabled = canReact || showReactors != null,
                        role = Role.Button,
                        onLongClickLabel = showReactors?.let { showReactorsLabel },
                        onClick = { if (canReact) onReact(reaction.key) },
                        onLongClick = showReactors?.let { show -> { show(messageId, reaction.key) } },
                    )
                } else {
                    Modifier
                },
            )
            // Уходящая для скринридера уже ушла.
            .then(if (leaving) Modifier.clearAndSetSemantics {} else Modifier.semantics { contentDescription = spoken })
            .widthIn(min = Theme.Reaction.circle)
            .heightIn(min = Theme.Reaction.circle)
            .padding(horizontal = if (reaction.count > 1) Theme.Spacing.close else Dp(0f)),
        horizontalArrangement = Arrangement.spacedBy(Theme.Spacing.tight, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(reaction.key, style = MaterialTheme.typography.labelLarge, color = ink)
        if (reaction.count > 1) {
            Text(reaction.count.toString(), style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold, color = ink)
        }
    }
}

package dev.tgclient.messages

import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import dev.tgclient.archive.SILENT_MARK
import dev.tgclient.archive.SCHEDULED_MARK
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import dev.tgclient.R
import dev.tgclient.settings.spokenSummary

@Stable
internal class SpokenMessageActions(
    val canReply: () -> Boolean,
    val reply: (MessageRow) -> Unit,
    val forward: (MessageRow) -> Unit,
    val copy: (MessageRow) -> Unit,
    val delete: (MessageRow) -> Unit
)

@Composable
internal fun spokenMessageSummary(row: MessageRow, incomingRead: Boolean): String {
    val resources = LocalResources.current
    return remember(row, incomingRead, resources.configuration.locales) {
        val media = when (row.kind) {
            MessageKind.Text, MessageKind.Service, MessageKind.Other -> null
            MessageKind.Photo -> R.string.photo
            MessageKind.Album -> R.string.accessibility_album
            MessageKind.Video -> R.string.video
            MessageKind.Animation -> R.string.animation
            MessageKind.Voice -> R.string.voice_note
            MessageKind.Circle -> R.string.video_note
            MessageKind.Sticker -> R.string.sticker
            MessageKind.Document -> R.string.file
            MessageKind.Audio -> R.string.audio
            MessageKind.Location -> R.string.location
            MessageKind.Contact -> R.string.contact
            MessageKind.Poll -> R.string.poll
        }?.let(resources::getString)
        val state = when (row.delivery) {
            Delivery.Sending -> R.string.message_sending
            Delivery.Sent -> R.string.message_sent
            Delivery.Read -> R.string.message_read
            Delivery.Failed -> R.string.message_failed
            null -> when {
                row.outgoing || row.deleted || row.kind == MessageKind.Service -> null
                incomingRead -> R.string.accessibility_incoming_read
                else -> R.string.accessibility_incoming_unread
            }
        }?.let(resources::getString)
        val body = row.body
        val reactions = row.reactions.joinToString(", ") { chip ->
            val name = when (val type = chip.type) {
                is Reaction.Emoji -> type.value
                is Reaction.Custom -> resources.getString(R.string.message_reaction_custom)
                Reaction.Paid -> resources.getString(R.string.message_reaction_paid)
            }
            resources.getQuantityString(R.plurals.accessibility_reaction_count, chip.count, name, chip.count)
        }
        val displayedText = when {
            body.blocks.isNotEmpty() -> body.blocks.joinToString(" ") { it.text.text }
            body.richPage != null -> resources.getString(R.string.accessibility_rich_message)
            else -> body.copyText.ifBlank { body.sticker?.emoji.orEmpty() }
        }
        spokenSummary(
            row.copySender, media, body.attachment?.name ?: body.title.takeUnless { it == media },
            row.forwarded?.label, row.forwarded?.time?.let { resources.getString(R.string.message_forward_sent, it) },
            displayedText.takeUnless { it == body.title },
            row.time, state,
            resources.getString(R.string.message_edited).takeIf { row.editedIds.isNotEmpty() },
            resources.getString(R.string.archive_deleted).takeIf { row.deleted },
            resources.getString(R.string.message_sent_silently).takeIf { row.sendMarks and SILENT_MARK != 0 },
            resources.getString(R.string.message_was_scheduled).takeIf { row.sendMarks and SCHEDULED_MARK != 0 },
            reactions
        )
    }
}

@Composable
internal fun spokenMessageModifier(
    row: MessageRow,
    session: MessageSession,
    actions: SpokenMessageActions,
    summary: String,
    select: (() -> Unit)?
): Modifier {
    val reply = stringResource(R.string.message_reply)
    val react = stringResource(R.string.accessibility_react)
    val forward = stringResource(R.string.message_action_forward)
    val copy = stringResource(R.string.message_copy)
    val selectLabel = stringResource(R.string.message_select)
    val delete = stringResource(R.string.message_delete)
    val profile = stringResource(R.string.profile_open)
    val openProfile = LocalAuthorProfiles.current?.action(row.author)
    val applySummary: SemanticsPropertyReceiver.() -> Unit = {
        contentDescription = summary
        customActions = buildList {
            if (row.actionable) {
                if (actions.canReply()) add(CustomAccessibilityAction(reply) { actions.reply(row); true })
                add(CustomAccessibilityAction(react) { session.reactions.react(row.messageIds.last()); true })
                add(CustomAccessibilityAction(forward) { actions.forward(row); true })
            }
            if (openProfile != null) add(CustomAccessibilityAction(profile) { openProfile(); true })
            if (row.canCopy) add(CustomAccessibilityAction(copy) { actions.copy(row); true })
            if (select != null) add(CustomAccessibilityAction(selectLabel) { select(); true })
            if (row.actionable) add(CustomAccessibilityAction(delete) { actions.delete(row); true })
        }
    }
    val plainText = (row.kind == MessageKind.Text || row.kind == MessageKind.Service) &&
        row.body.web == null && row.body.richPage == null && row.reply == null &&
        row.editedIds.isEmpty() && row.reactions.isEmpty() && row.threadFooter == null &&
        row.body.blocks.none { block ->
            block.text.hasLinkAnnotations(0, block.text.length) ||
                block.text.hasStringAnnotations(MESSAGE_TAG, 0, block.text.length)
        }
    return if (plainText) Modifier.clearAndSetSemantics(applySummary)
    else Modifier.semantics(mergeDescendants = true, properties = applySummary)
}

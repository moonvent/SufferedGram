package dev.tgclient.messages

import dev.tgclient.R

internal enum class PinOptions { Private, Group, Silent }

internal const val maxSelectionActionIds = 100

internal data class MessageActions(
    val reactions: List<ReactionChoice>,
    val canReply: Boolean,
    val canForward: Boolean,
    val pinOptions: PinOptions?,
    val edit: MessageEdit?,
    val deletion: MessageDeletionOptions,
    val canStopPoll: Boolean
)

internal data class SelectionMessageActions(
    val reactions: List<ReactionChoice>,
    val pinOptions: PinOptions?
)

internal fun commonSelectionReactions(choices: List<List<ReactionChoice>>): List<ReactionChoice> {
    val first = choices.firstOrNull().orEmpty()
    val common = first.filterNot(ReactionChoice::needsPremium).mapTo(HashSet(), ReactionChoice::type)
    for (index in 1 until choices.size) {
        if (common.isEmpty()) return emptyList()
        common.retainAll(choices[index].filterNot(ReactionChoice::needsPremium).map(ReactionChoice::type).toSet())
    }
    return first.filter { it.type in common }
}

internal data class ReactionChange(val id: Long, val add: Boolean)

internal fun selectionReactionChanges(chosen: Map<Long, Boolean>): List<ReactionChange> {
    val add = chosen.values.any { !it }
    return chosen.mapNotNull { (id, hasReaction) ->
        if (hasReaction == add) null else ReactionChange(id, add)
    }
}

internal data class PinTarget(val id: Long, val pinned: Boolean)

internal data class PinPrompt(val targets: List<PinTarget>, val options: PinOptions) {
    val pinned = targets.all(PinTarget::pinned)
}

internal data class PinChange(val id: Long, val pin: Boolean, val notify: Boolean)

internal fun selectionPinChanges(prompt: PinPrompt, notify: Boolean): List<PinChange> {
    val pin = !prompt.pinned
    val targets = prompt.targets.filter { it.pinned != pin }.sortedBy(PinTarget::id)
    return targets.mapIndexed { index, target ->
        PinChange(target.id, pin, pin && notify && prompt.options == PinOptions.Group && index == targets.lastIndex)
    }
}

internal data class Reactor(val key: SenderKey, val person: MessagePeople.Person)
internal data class ReactorsPage(val reactors: List<Reactor>, val next: String)

internal data class ForwardRequest(val ids: List<Long>, val canHideSender: Boolean)
internal data class ForwardResult(val sent: Int, val attempted: Int, val commented: Set<Long>)

internal data class MessageDeletionOptions(
    val forSelf: Boolean,
    val forEveryone: Boolean,
    val plainLabel: Boolean,
    /** Only messages that are deleted already: nothing of them is kept this time. */
    val erases: Boolean = false
) {
    val selfLabel get() = when {
        erases -> R.string.message_delete_again
        plainLabel -> R.string.message_delete
        else -> R.string.message_delete_self
    }
    val everyoneLabel get() = if (plainLabel) R.string.message_delete else R.string.message_delete_all

    companion object {
        val Erase = MessageDeletionOptions(forSelf = true, forEveryone = false, plainLabel = true, erases = true)

        fun forChat(self: Boolean, everyone: Boolean, savedMessages: Boolean): MessageDeletionOptions {
            val forEveryone = everyone && !(savedMessages && self)
            return MessageDeletionOptions(self, forEveryone, plainLabel = !self || !forEveryone)
        }
    }
}

/** [erased] are messages that were deleted before and only the archive still has. */
internal class PendingMessageDeletion(val ids: Set<Long>, val revoke: Boolean, val erased: Set<Long>)

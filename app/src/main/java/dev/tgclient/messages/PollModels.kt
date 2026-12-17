package dev.tgclient.messages

import androidx.compose.runtime.Immutable
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.toImmutableList
import org.drinkless.tdlib.TdApi

internal const val pollQuestionLimit = 255
internal const val pollOptionLimit = 100
internal const val pollExplanationLimit = 200
internal const val defaultPollOptionCount = 10

@Immutable
internal data class PollOptionState(
    val position: Int,
    val key: String,
    val text: String,
    val blocks: ImmutableList<TextBlock>,
    val voters: Int,
    val percent: Int,
    val chosen: Boolean,
    val correct: Boolean
)

@Immutable
internal data class PollState(
    val id: Long,
    val question: ImmutableList<TextBlock>,
    val description: ImmutableList<TextBlock>,
    val explanation: ImmutableList<TextBlock>,
    val options: ImmutableList<PollOptionState>,
    val anonymous: Boolean,
    val multiple: Boolean,
    val quiz: Boolean,
    val closed: Boolean,
    val closeDate: Int,
    val totalVoters: Int,
    val showResults: Boolean,
    val canVote: Boolean,
    val canRetract: Boolean,
    val canGetVoters: Boolean,
    val canAddOption: Boolean,
    val voting: Boolean
)

internal fun TdApi.MessagePoll.toPollState(format: (TdApi.FormattedText?) -> ImmutableList<TextBlock>): PollState {
    val quiz = poll.type as? TdApi.PollTypeQuiz
    val options = poll.options.orEmpty()
    val voted = options.any { it.isChosen }
    val voting = options.any { it.isBeingChosen }
    val order = poll.optionOrder?.toList().orEmpty().takeIf {
        it.size == options.size && it.toSet() == options.indices.toSet()
    } ?: options.indices.toList()
    val showResults = poll.canSeeResults && (voted || poll.isClosed || poll.voteRestrictionReason != null)
    val canVote = !poll.isClosed && !voting && poll.voteRestrictionReason == null
    val percentages = if (poll.allowsMultipleAnswers) {
        options.map { it.votePercentage }
    } else {
        roundedPollPercentages(options.map { it.voterCount })
    }
    return PollState(
        poll.id, format(poll.question), format(description), format(quiz?.explanation),
        order.map { index ->
            val option = options[index]
            PollOptionState(
                index, option.id.orEmpty().ifEmpty { "position/$index" }, option.text?.text.orEmpty(), format(option.text),
                option.voterCount, percentages[index], option.isChosen, quiz?.correctOptionIds?.contains(index) == true
            )
        }.toImmutableList(),
        poll.isAnonymous, poll.allowsMultipleAnswers, quiz != null, poll.isClosed, poll.closeDate,
        poll.totalVoterCount, showResults, canVote && !voted, canVote && voted && quiz == null && poll.allowsRevoting,
        !poll.isAnonymous && poll.canGetVoters, canAddOption && !poll.isClosed, voting
    )
}

// Award leftover percentage points to the largest remainders, using option order to break ties.
internal fun roundedPollPercentages(counts: List<Int>): List<Int> {
    val total = counts.sumOf(Int::toLong)
    if (total == 0L) return List(counts.size) { 0 }
    val points = counts.map { (100L * it / total).toInt() }.toMutableList()
    val remainderOrder = counts.indices.sortedByDescending { 100L * counts[it] % total }
    for (index in remainderOrder.take(100 - points.sum())) points[index]++
    return points
}

internal data class PollVoterPage(val voters: List<Reactor>, val nextOffset: Int?)

internal data class PollDraft(
    val question: String,
    val options: List<String>,
    val anonymous: Boolean = true,
    val multiple: Boolean = false,
    val quiz: Boolean = false,
    val correct: Int? = null,
    val explanation: String = "",
    val openPeriod: Int = 0,
    val allowAddingOptions: Boolean = false
) {
    fun isValid(maxOptions: Int, maxPeriod: Int): Boolean =
        question.trim().fitsPollText(pollQuestionLimit) &&
            options.size in 2..maxOptions && options.all { it.trim().fitsPollText(pollOptionLimit) } &&
            openPeriod in 0..maxPeriod &&
            (!quiz || correct in options.indices && explanation.trim().codePointsCount() <= pollExplanationLimit &&
                explanation.trim().count { it == '\n' } <= 2)

    fun toInput(channel: Boolean): TdApi.InputMessagePoll {
        val isAnonymous = anonymous || channel
        val type = if (quiz) TdApi.InputPollTypeQuiz(intArrayOf(requireNotNull(correct)), pollText(explanation), null)
        else TdApi.InputPollTypeRegular(allowAddingOptions && !isAnonymous)
        return TdApi.InputMessagePoll(
            pollText(question), options.map(::inputPollOption).toTypedArray(), null, null,
            isAnonymous, multiple && !quiz, !quiz, false, emptyArray(), false, false,
            type, openPeriod, 0, false
        )
    }
}

internal fun String.codePointsCount(): Int = codePointCount(0, length)
internal fun String.fitsPollText(limit: Int): Boolean = isNotBlank() && codePointsCount() <= limit
internal fun inputPollOption(text: String) = TdApi.InputPollOption(pollText(text), null)
private fun pollText(text: String) = TdApi.FormattedText(text.trim(), emptyArray())


internal fun canSendGroupPolls(status: TdApi.ChatMemberStatus?, defaultAllowed: Boolean): Boolean = when (status) {
    is TdApi.ChatMemberStatusCreator -> status.isMember
    is TdApi.ChatMemberStatusAdministrator -> true
    is TdApi.ChatMemberStatusMember -> defaultAllowed
    is TdApi.ChatMemberStatusRestricted -> defaultAllowed && status.isMember && status.permissions.canSendPolls
    else -> false
}

package dev.tgclient.messages

import dev.tgclient.R
import dev.tgclient.td.TdException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.drinkless.tdlib.TdApi

/** Voting in polls and reading who voted. */
internal class MessagePolls(chat: OpenChat) : OpenChatPart(chat) {

    private val pendingRequests = HashSet<Long>()

    suspend fun loadLimits() = onSession {
        try {
            val count = (client.send(TdApi.GetOption("poll_answer_count_max")) as? TdApi.OptionValueInteger)?.value
            val period = (client.send(TdApi.GetOption("poll_open_period_max")) as? TdApi.OptionValueInteger)?.value
            val composer = mutableComposer.value
            mutableComposer.value = composer.copy(
                maxPollOptions = count?.takeIf { it in 2..Int.MAX_VALUE.toLong() }?.toInt() ?: composer.maxPollOptions,
                maxPollPeriod = period?.takeIf { it in 0..Int.MAX_VALUE.toLong() }?.toInt() ?: composer.maxPollPeriod
            )
        } catch (_: TdException) {
            // Older option sets can use the fallback limits.
        }
    }

    /** The poll of message [id] when it can take votes: sent, not archived. */
    fun live(id: Long): TdApi.MessagePoll? = timeline[id]?.takeIf {
        it.archived == null && it.message.sendingState == null && it.message.schedulingState == null
    }?.content as? TdApi.MessagePoll

    fun answer(id: Long, positions: IntArray) = scope.launch {
        val poll = live(id)?.poll ?: return@launch
        if (poll.isClosed || poll.voteRestrictionReason != null || poll.options.any { it.isBeingChosen }) return@launch
        val voted = poll.options.any { it.isChosen }
        if (positions.isEmpty()) {
            if (!voted || poll.type is TdApi.PollTypeQuiz || !poll.allowsRevoting) return@launch
        } else if (voted || positions.any { it !in poll.options.indices } ||
            positions.size > 1 && !poll.allowsMultipleAnswers
        ) return@launch
        request(id, TdApi.SetPollAnswer(chatId, id, positions), R.string.poll_vote_failed)
    }

    fun stop(id: Long) = scope.launch {
        if (live(id)?.poll?.isClosed != false || timeline[id]?.message?.isOutgoing != true) return@launch
        request(id, TdApi.StopPoll(chatId, id, null), R.string.poll_stop_failed)
    }

    suspend fun addOption(id: Long, text: String): Boolean = onSession {
        val content = live(id) ?: return@onSession false
        if (!content.canAddOption || content.poll.isClosed || !text.trim().fitsPollText(pollOptionLimit)) {
            return@onSession false
        }
        try {
            client.send(TdApi.AddPollOption(chatId, id, inputPollOption(text)))
            true
        } catch (_: TdException) {
            false
        }
    }

    private suspend fun request(id: Long, function: TdApi.Function<TdApi.Ok>, error: Int) {
        if (!pendingRequests.add(id)) return
        try {
            client.send(function)
        } catch (_: TdException) {
            report(error)
        } finally {
            pendingRequests.remove(id)
        }
    }

    suspend fun voters(id: Long, option: Int, offset: Int): PollVoterPage = onSession {
        val result = client.send(TdApi.GetPollVoters(chatId, id, option, offset, 40))
        val keys = result.voters.mapNotNull { it.voterId.senderKey() }.distinct()
        val voters = coroutineScope { keys.map { key -> async { Reactor(key, people.resolve(key)) } }.awaitAll() }
        val count = offset + result.voters.size
        PollVoterPage(voters, count.takeIf { result.voters.isNotEmpty() && count < result.totalCount })
    }
}

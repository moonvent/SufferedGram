package dev.tgclient.messages

import kotlinx.collections.immutable.persistentListOf
import org.drinkless.tdlib.TdApi
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PollModelsTest {
    @Test
    fun exclusiveResultsRoundToOneHundred() {
        assertEquals(listOf(34, 33, 33), roundedPollPercentages(listOf(1, 1, 1)))
        assertEquals(listOf(0, 100, 0), roundedPollPercentages(listOf(0, Int.MAX_VALUE, 0)))
        assertEquals(listOf(50, 50), roundedPollPercentages(listOf(Int.MAX_VALUE, Int.MAX_VALUE)))
        assertEquals(listOf(0, 0), roundedPollPercentages(listOf(0, 0)))
        assertEquals(100, roundedPollPercentages(listOf(1, 3, 5, 6, 8, 8, 13, 30)).sum())
    }

    @Test
    fun resultsUseDisplayOrderButRequestsUseOriginalPositions() {
        val content = samplePoll()
        content.poll.optionOrder = intArrayOf(1, 0)
        content.poll.options[1].isChosen = true
        content.poll.canSeeResults = true
        content.poll.canGetVoters = true
        val state = content.state()

        assertEquals(listOf("b", "a"), state.options.map { it.key })
        assertEquals(listOf(1, 0), state.options.map { it.position })
        assertTrue(state.options.first().chosen)
        assertTrue(state.showResults)
        assertTrue(state.canGetVoters)
        assertTrue(state.canRetract)
        assertFalse(state.canVote)
    }

    @Test
    fun multiSelectPercentagesAreSharesOfVoters() {
        val content = samplePoll()
        content.poll.allowsMultipleAnswers = true
        content.poll.options[0].votePercentage = 60
        content.poll.options[1].votePercentage = 80
        content.poll.isClosed = true
        content.poll.canSeeResults = true
        assertEquals(listOf(60, 80), content.state().options.map { it.percent })
        assertTrue(content.state().showResults)
        assertFalse(content.state().canAddOption)
    }

    @Test
    fun quizAndPendingAnswersDisableRetractionAndDuplicateVotes() {
        val content = samplePoll()
        content.poll.type = TdApi.PollTypeQuiz(intArrayOf(1), text("Explanation"), null)
        content.poll.options[0].isBeingChosen = true
        assertTrue(content.state().voting)
        assertFalse(content.state().canVote)
        assertFalse(content.state().showResults)
        content.poll.options[0].isBeingChosen = false
        content.poll.options[0].isChosen = true
        content.poll.canSeeResults = true
        val state = content.state()
        assertTrue(state.showResults)
        assertFalse(state.canRetract)
        assertFalse(state.options.first().correct)
        assertTrue(state.options.last().correct)
    }

    @Test
    fun validatesUnicodeLengthsOptionCountTimerAndQuizAnswer() {
        val draft = PollDraft("🎵".repeat(pollQuestionLimit), listOf("First", "Second"), openPeriod = 60)
        assertTrue(draft.isValid(2, 60))
        assertFalse(draft.copy(question = draft.question + "🎵").isValid(2, 60))
        assertFalse(draft.copy(options = listOf("First", " ")).isValid(2, 60))
        assertFalse(draft.copy(options = listOf("A", "B", "C")).isValid(2, 60))
        assertFalse(draft.isValid(2, 59))
        assertFalse(draft.copy(quiz = true).isValid(2, 60))
        assertFalse(draft.copy(quiz = true, correct = 2).isValid(2, 60))
        assertFalse(draft.copy(quiz = true, correct = 1, explanation = "A\nB\nC\nD").isValid(2, 60))
        assertTrue(draft.copy(quiz = true, correct = 1, explanation = "A\nB\nC").isValid(2, 60))
    }

    @Test
    fun mapsDraftToTdlibPollFlags() {
        val draft = PollDraft(" Why? ", listOf(" First ", "Second"), anonymous = false, allowAddingOptions = true)
        val public = draft.toInput(channel = false)
        val channel = draft.toInput(channel = true)
        val quiz = draft.copy(quiz = true, correct = 1, multiple = true, openPeriod = 60).toInput(channel = false)

        assertEquals("Why?", public.question.text)
        assertEquals("First", public.options.first().text.text)
        assertTrue((public.type as TdApi.InputPollTypeRegular).allowAddingOptions)
        assertTrue(channel.isAnonymous)
        assertFalse((channel.type as TdApi.InputPollTypeRegular).allowAddingOptions)
        assertFalse(quiz.allowsMultipleAnswers)
        assertFalse(quiz.allowsRevoting)
        assertEquals(60, quiz.openPeriod)
        assertArrayEquals(intArrayOf(1), (quiz.type as TdApi.InputPollTypeQuiz).correctOptionIds)
    }

    @Test
    fun effectiveGroupPollPermissionUsesMembershipAndRestrictions() {
        assertTrue(canSendGroupPolls(TdApi.ChatMemberStatusAdministrator(), false))
        assertFalse(canSendGroupPolls(TdApi.ChatMemberStatusMember(), false))
        assertTrue(canSendGroupPolls(TdApi.ChatMemberStatusMember(), true))
        assertFalse(canSendGroupPolls(TdApi.ChatMemberStatusLeft(), true))
        val permissions = TdApi.ChatPermissions().apply { canSendPolls = true }
        assertTrue(canSendGroupPolls(TdApi.ChatMemberStatusRestricted(true, 0, permissions), true))
        assertFalse(canSendGroupPolls(TdApi.ChatMemberStatusRestricted(true, 0, permissions), false))
        assertFalse(canSendGroupPolls(TdApi.ChatMemberStatusRestricted(false, 0, permissions), true))
    }

    private fun samplePoll() = TdApi.MessagePoll(TdApi.Poll().apply {
        id = 42
        question = text("Question")
        type = TdApi.PollTypeRegular()
        allowsRevoting = true
        options = arrayOf(
            TdApi.PollOption().apply { id = "a"; text = text("First"); voterCount = 1 },
            TdApi.PollOption().apply { id = "b"; text = text("Second"); voterCount = 2 }
        )
    }, null, null, true)

    private fun TdApi.MessagePoll.state() = toPollState { persistentListOf() }
    private fun text(value: String) = TdApi.FormattedText(value, emptyArray())
}

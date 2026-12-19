package dev.tgclient.archive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class ObservedActivityLogTest {
    private val start = 1_000_000

    @Test
    fun repeatedTypingExtendsOneSpan() {
        val first = planActivity(null, ObservedEvent(start, ActivityKind.Typing))
        val inserted = (first.changes.single() as ActivityChange.Insert).event
        assertEquals(ObservedEvent(start, ActivityKind.Typing, ended = start), inserted)

        val again = planActivity(inserted, ObservedEvent(start + 5, ActivityKind.Typing))
        assertEquals(ActivityChange.Update(inserted, start + 5, false), again.changes.single())
        assertEquals(5, inserted.copy(ended = start + 5).durationSeconds)
    }

    @Test
    fun typingAfterAPauseStartsANewSpan() {
        val previous = ObservedEvent(start, ActivityKind.Typing, ended = start + 20)
        val plan = planActivity(previous, ObservedEvent(start + 20 + ACTION_CONTINUE_SECONDS + 1, ActivityKind.Typing))
        assert(plan.changes.single() is ActivityChange.Insert)
    }

    @Test
    fun cancelEndsTheOngoingAction() {
        val typing = ObservedEvent(start, ActivityKind.Typing, ended = start + 4)
        assertEquals(ActivityChange.Update(typing, start + 7, false), planActionEnd(typing, start + 7).changes.single())
        assertEquals(ActivityPlan.None, planActionEnd(typing, start + 60))
        assertEquals(ActivityPlan.None, planActionEnd(ObservedEvent(start, ActivityKind.Online, open = true), start + 1))
    }

    @Test
    fun offlineClosesTheOpenOnlineSpan() {
        val online = (planActivity(null, ObservedEvent(start, ActivityKind.Online)).changes.single() as ActivityChange.Insert).event
        assertNull(online.durationSeconds)

        val heartbeat = planActivity(online, ObservedEvent(start + 60, ActivityKind.Online))
        assertFalse(heartbeat.visible)
        val confirmed = online.copy(ended = start + 60)

        val offline = planActivity(confirmed, ObservedEvent(start + 720, ActivityKind.Offline))
        val update = offline.changes.single() as ActivityChange.Update
        assertEquals(start + 720, update.ended)
        assertEquals(720, confirmed.copy(ended = update.ended, open = update.open).durationSeconds)
    }

    @Test
    fun aMissedEndKeepsWhatWasConfirmed() {
        val open = ObservedEvent(start, ActivityKind.Online, ended = start + 30, open = true)
        val plan = planActivity(open, ObservedEvent(start + ONLINE_STALE_SECONDS + 100, ActivityKind.Online))
        assertEquals(ActivityChange.Update(open, start + 30, false), plan.changes[0])
        assert((plan.changes[1] as ActivityChange.Insert).event.open)
    }

    @Test
    fun offlineWithoutAnOpenSpanIsAMoment() {
        val plan = planActivity(null, ObservedEvent(start, ActivityKind.Offline))
        assertEquals(ActivityChange.Insert(ObservedEvent(start, ActivityKind.Offline)), plan.changes.single())
    }
}

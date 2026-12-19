package dev.tgclient.archive

/**
 * One observed moment or span of a user's activity.
 *
 * [ended] is when the span ended (or, while [open], when it was last confirmed); 0 for a plain moment.
 */
internal data class ObservedEvent(
    val time: Int,
    val kind: ActivityKind,
    val ended: Int = 0,
    val open: Boolean = false
) {
    /** How long the span lasted, once its end is known. */
    val durationSeconds: Int? get() = if (!open && ended > time) ended - time else null
}

internal enum class ActivityKind(val isAction: Boolean = false) {
    Online, Offline, Message, Read, Typing(true), RecordingVoice(true), RecordingVideo(true),
    SendingVoice(true), SendingVideo(true), SendingPhoto(true), SendingFile(true), ChoosingSticker(true),
    ChoosingLocation(true), ChoosingContact(true), PlayingGame(true), WatchingAnimations(true)
}

/** TDLib repeats an ongoing action every few seconds: a repeat within this gap continues the same span. */
internal const val ACTION_CONTINUE_SECONDS = 10

/** An online span not confirmed for this long lost its end (the app was not running when it came). */
internal const val ONLINE_STALE_SECONDS = 15 * 60

internal sealed interface ActivityChange {
    data class Update(val previous: ObservedEvent, val ended: Int, val open: Boolean) : ActivityChange
    data class Insert(val event: ObservedEvent) : ActivityChange
}

/** What to write, and whether anything a person sees changes (a heartbeat of an open span does not). */
internal data class ActivityPlan(val changes: List<ActivityChange>, val visible: Boolean) {
    companion object {
        val None = ActivityPlan(emptyList(), false)
        fun of(vararg changes: ActivityChange) = ActivityPlan(changes.toList(), true)
    }
}

/**
 * Plans how [event] enters the log.
 *
 * [previous] is the user's latest event of the same kind for an action, and the latest Online event for
 * Online and Offline (Offline carries the time the user was last online).
 */
internal fun planActivity(previous: ObservedEvent?, event: ObservedEvent): ActivityPlan = when {
    event.kind.isAction -> {
        val continues = previous != null && previous.kind == event.kind && event.time >= previous.time &&
            event.time - maxOf(previous.time, previous.ended) <= ACTION_CONTINUE_SECONDS
        when {
            !continues -> ActivityPlan.of(ActivityChange.Insert(event.copy(ended = event.time, open = false)))
            event.time > previous.ended -> ActivityPlan.of(ActivityChange.Update(previous, event.time, false))
            else -> ActivityPlan.None
        }
    }
    event.kind == ActivityKind.Online -> {
        val open = previous?.takeIf { it.kind == ActivityKind.Online && it.open }
        val start = ActivityChange.Insert(event.copy(ended = event.time, open = true))
        when {
            open == null -> ActivityPlan.of(start)
            event.time - open.ended <= ONLINE_STALE_SECONDS ->
                ActivityPlan(listOf(ActivityChange.Update(open, maxOf(open.ended, event.time), true)), false)
            // The end of the old span was missed: keep what was confirmed of it and start a new one.
            else -> ActivityPlan.of(ActivityChange.Update(open, open.ended, false), start)
        }
    }
    event.kind == ActivityKind.Offline -> {
        val open = previous?.takeIf { it.kind == ActivityKind.Online && it.open }
        val offline = ActivityChange.Insert(event.copy(ended = 0, open = false))
        when {
            open == null -> ActivityPlan.of(offline)
            event.time - open.ended > ONLINE_STALE_SECONDS -> ActivityPlan.of(ActivityChange.Update(open, open.ended, false), offline)
            else -> ActivityPlan.of(ActivityChange.Update(open, maxOf(event.time, open.time), false))
        }
    }
    else -> ActivityPlan.of(ActivityChange.Insert(event.copy(ended = 0, open = false)))
}

/** Plans the end of the user's ongoing action when TDLib cancels it; [latest] is the user's latest action. */
internal fun planActionEnd(latest: ObservedEvent?, time: Int): ActivityPlan =
    if (latest != null && latest.kind.isAction && time > latest.ended &&
        time - maxOf(latest.time, latest.ended) <= ACTION_CONTINUE_SECONDS
    ) ActivityPlan.of(ActivityChange.Update(latest, time, false)) else ActivityPlan.None

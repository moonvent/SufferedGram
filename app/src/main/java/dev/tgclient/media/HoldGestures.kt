package dev.tgclient.media

import android.os.SystemClock
import androidx.compose.runtime.Stable
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.media3.common.Player
import kotlinx.coroutines.delay

internal enum class TapOrHold { Tap, Hold, Moved }

/**
 * Follows the gesture that started with [down] to its end: a lift before the long-press timeout is a tap; a
 * finger kept down is a hold, with [onHold] called with true when it starts and false when it ends (also when
 * the gesture is cancelled). A finger that moves past the touch slop first is left to whatever scrolls.
 */
internal suspend fun AwaitPointerEventScope.tapOrHold(
    down: PointerInputChange,
    consumeTap: Boolean = true,
    onHold: (Boolean) -> Unit
): TapOrHold {
    // True for a lift, false for a move or a cancel, null while the finger is still down at the timeout.
    val lifted = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
        var result: Boolean? = null
        while (result == null) {
            val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id }
            result = when {
                change == null || change.isConsumed -> false
                !change.pressed -> {
                    if (consumeTap) change.consume()
                    true
                }
                (change.position - down.position).getDistance() > viewConfiguration.touchSlop -> false
                else -> null
            }
        }
        result
    }
    if (lifted == true) return TapOrHold.Tap
    if (lifted == false) return TapOrHold.Moved
    try {
        onHold(true)
        while (true) {
            val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
            change.consume()
            if (!change.pressed) break
        }
    } finally {
        onHold(false)
    }
    return TapOrHold.Hold
}

internal suspend fun Player.rewindWhileHeld() {
    var last = SystemClock.uptimeMillis()
    while (true) {
        delay(100)
        val now = SystemClock.uptimeMillis()
        val position = (currentPosition - (now - last) * 2).coerceAtLeast(0L)
        last = now
        seekTo(position)
        if (position == 0L) return
    }
}

/**
 * Lets a circle's own click and long click tell whether a side gesture of its child already handled the touch:
 * the side zones do not consume the first touch, so a list can still scroll from them.
 */
@Stable
internal class SideTouch {
    private var holding = false
    private var lastSideTouch = 0L

    fun began() {
        holding = true
        lastSideTouch = SystemClock.uptimeMillis()
    }

    fun ended() {
        holding = false
        lastSideTouch = SystemClock.uptimeMillis()
    }

    /** True while, or right after, a side zone handled the touch. */
    fun handled() = holding || SystemClock.uptimeMillis() - lastSideTouch < 300
}

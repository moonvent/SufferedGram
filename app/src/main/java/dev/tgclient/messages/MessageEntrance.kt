package dev.tgclient.messages

import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import kotlinx.coroutines.launch
import org.drinkless.tdlib.TdApi

internal enum class MessageEntranceKind { Text, Voice, VideoNote }

internal data class MessageEntranceOrigin(val kind: MessageEntranceKind, val bounds: Rect)

internal class PendingMessageEntrance(val sendingId: Int, private val origin: MessageEntranceOrigin) {
    fun match(message: TdApi.Message, now: Long): MessageEntrance? {
        val pending = message.sendingState as? TdApi.MessageSendingStatePending ?: return null
        if (!message.isOutgoing || message.schedulingState != null || pending.sendingId != sendingId) return null
        return MessageEntrance(message.id, origin, now)
    }
}

internal class MessageEntrance(
    val pendingId: Long,
    val origin: MessageEntranceOrigin,
    private val arrivedAt: Long
) {
    private var claimed = false

    fun isFresh(now: Long) = !claimed && now - arrivedAt in 0..500L

    fun claim(now: Long): Boolean {
        if (!isFresh(now)) return false
        claimed = true
        return true
    }
}

private val entranceEasing = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)

internal fun LayoutCoordinates.unclippedBoundsInRoot(): Rect =
    Rect(positionInRoot(), Size(size.width.toFloat(), size.height.toFloat()))

private data class EntranceMotion(val offset: Offset, val scale: Float, val alpha: Float)

@Composable
internal fun messageEntranceModifier(
    entrance: MessageEntrance?, visible: Boolean, atDestination: () -> Boolean
): Modifier {
    val fresh = remember(entrance) { entrance?.takeIf { it.isFresh(SystemClock.uptimeMillis()) } }
        ?: return Modifier
    var finished by remember(fresh) { mutableStateOf(false) }
    if (finished) return Modifier
    val scope = rememberCoroutineScope()
    val progress = remember(fresh) { Animatable(0f) }
    var motion by remember(fresh) { mutableStateOf<EntranceMotion?>(null) }

    return Modifier.onGloballyPositioned { coordinates ->
        if (motion != null || finished) return@onGloballyPositioned
        // The list can place a sliver of the new row before the send's scroll-to-latest takes effect.
        if (!atDestination()) return@onGloballyPositioned
        if (!fresh.claim(SystemClock.uptimeMillis()) || !visible || coordinates.boundsInRoot().isEmpty) {
            finished = true
            return@onGloballyPositioned
        }
        val source = fresh.origin.bounds
        val target = coordinates.unclippedBoundsInRoot()
        val dy = source.center.y - target.center.y
        motion = when (fresh.origin.kind) {
            MessageEntranceKind.VideoNote -> EntranceMotion(source.center - target.center, source.width / target.width, 1f)
            MessageEntranceKind.Voice -> EntranceMotion(Offset(0f, dy.coerceAtLeast(0f)), 1f, 0.35f)
            MessageEntranceKind.Text -> EntranceMotion(Offset(0f, dy.coerceAtLeast(0f)), 1f, 0.85f)
        }
        scope.launch {
            val duration = if (fresh.origin.kind == MessageEntranceKind.Text) 200 else 250
            progress.animateTo(1f, tween(duration, easing = entranceEasing))
            finished = true
        }
    }.graphicsLayer {
        motion?.let { start ->
            val remaining = 1f - progress.value
            translationX = start.offset.x * remaining
            translationY = start.offset.y * remaining
            scaleX = 1f + (start.scale - 1f) * remaining
            scaleY = scaleX
            alpha = 1f + (start.alpha - 1f) * remaining
        }
    }
}

package dev.tgclient.media

import androidx.compose.ui.geometry.Offset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NoteRecordGestureTest {
    private val center = Offset(300f, 600f)
    private val gesture = NoteRecordGesture().also {
        it.begin(center, center, video = false, density = 2f)
    }

    @Test
    fun hiddenGestureTracksTargetsAndCanRevealAfterTheTapWindow() {
        assertTrue(gesture.tracking)
        assertFalse(gesture.visible)
        move(0f, -180f)
        assertEquals(RecordTarget.Lock, gesture.target)
        gesture.reveal()
        assertTrue(gesture.visible)
        gesture.end()
        assertFalse(gesture.visible)
        assertFalse(gesture.tracking)
    }

    @Test
    fun shortStationaryPressTogglesButDraggingCommitsEarlier() {
        assertEquals(120L, recordRevealMillis(dragged = true))
        assertTrue(isRecordModeTap(149L, dragged = false))
        assertFalse(isRecordModeTap(149L, dragged = true))
        assertFalse(isRecordModeTap(recordRevealMillis(dragged = false), dragged = false))
    }

    @Test
    fun armsInsideAndBeyondBothTargetsThenDisarmsBelowThreshold() {
        assertNull(gesture.target)
        move(0f, -80f)
        assertNull(gesture.target)
        assertTrue(gesture.progress(RecordTarget.Lock) > 0f)
        assertEquals(0f, gesture.progress(RecordTarget.Cancel))
        move(0f, -172f)
        assertEquals(RecordTarget.Lock, gesture.target)
        move(0f, -400f)
        assertEquals(RecordTarget.Lock, gesture.target)
        move(0f, -99f)
        assertNull(gesture.target)

        move(-216f, 0f)
        assertEquals(RecordTarget.Cancel, gesture.target)
        move(-350f, 0f)
        assertEquals(RecordTarget.Cancel, gesture.target)
        move(-143f, 0f)
        assertNull(gesture.target)
    }

    @Test
    fun diagonalUsesDominantDirection() {
        move(-130f, -180f)
        assertEquals(RecordTarget.Lock, gesture.target)
        move(0f, 0f)
        move(-180f, -130f)
        assertEquals(RecordTarget.Cancel, gesture.target)
        move(0f, 0f)
        move(-180f, -180f)
        assertNull(gesture.target)
        move(20f, 180f)
        assertNull(gesture.target)
    }

    @Test
    fun keepsArmedDirectionWithCrossAxisDriftUntilReturningBelowThreshold() {
        move(0f, -180f)
        move(-330f, -180f)
        assertEquals(RecordTarget.Lock, gesture.target)
        move(-330f, -99f)
        assertEquals(RecordTarget.Cancel, gesture.target)
        move(-150f, -330f)
        assertEquals(RecordTarget.Cancel, gesture.target)
        move(-143f, -330f)
        assertEquals(RecordTarget.Lock, gesture.target)
        gesture.end()
        assertNull(gesture.target)
    }

    private fun move(x: Float, y: Float) = gesture.move(center + Offset(x, y))
}

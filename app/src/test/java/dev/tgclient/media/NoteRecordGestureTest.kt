package dev.tgclient.media

import androidx.compose.ui.geometry.Offset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NoteRecordGestureTest {
    @Test
    fun targetsArmOnlyInsideTheirDrawnBounds() {
        val gesture = NoteRecordGesture()
        val center = Offset(300f, 600f)
        gesture.begin(center, center, video = false, density = 2f)
        assertNull(gesture.target)

        gesture.move(center + Offset(0f, -80f))
        assertNull(gesture.target)
        assertTrue(gesture.progress(RecordTarget.Lock) > 0f)
        assertEquals(0f, gesture.progress(RecordTarget.Cancel))
        gesture.move(center + RecordTarget.Lock.offsetDp * 2f)
        assertEquals(RecordTarget.Lock, gesture.target)

        gesture.move(center + RecordTarget.Cancel.offsetDp * 2f)
        assertEquals(RecordTarget.Cancel, gesture.target)
        gesture.move(center + Offset(-350f, 0f))
        assertNull(gesture.target)
    }
}

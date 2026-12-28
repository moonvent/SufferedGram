package dev.tgclient.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NoteVolumeTest {
    private class Phone : MediaVolume {
        val levelOf = mutableMapOf("speaker" to 5, "headphones" to 8)
        override var output: String? = "speaker"
        override val minimum = 0
        override var level: Int
            get() = levelOf.getValue(output!!)
            set(value) { levelOf[output!!] = value }
    }

    private class Levels : NoteLevels {
        val saved = mutableMapOf<String, Int>()
        override fun get(output: String) = saved[output]
        override fun set(output: String, level: Int) { saved[output] = level }
    }

    private val phone = Phone()
    private val levels = Levels()
    private val note = NoteVolume(phone, levels)

    @Test
    fun theLevelChosenDuringAMessageIsRememberedAndTheEarlierOneReturns() {
        note.start()
        assertEquals(5, phone.level)
        phone.level = 12
        note.finish()
        assertEquals(5, phone.level)

        note.start()
        assertEquals(12, phone.level)
        note.finish()
        assertEquals(5, phone.level)
        assertEquals(12, levels["speaker"])
    }

    @Test
    fun anUntouchedVolumeIsNotRemembered() {
        note.start()
        note.finish()
        assertNull(levels["speaker"])
    }

    @Test
    fun aMutedPhoneStaysMuted() {
        levels["speaker"] = 12
        phone.level = 0
        note.start()
        assertEquals(0, phone.level)
        note.finish()
        assertEquals(0, phone.level)
        assertEquals(12, levels["speaker"])
    }

    @Test
    fun mutingDuringAMessageLastsAndIsNotRemembered() {
        levels["speaker"] = 12
        note.start()
        phone.level = 0
        note.finish()
        assertEquals(0, phone.level)
        assertEquals(12, levels["speaker"])
    }

    @Test
    fun everyOutputHasItsOwnLevel() {
        levels["speaker"] = 12
        note.start()
        phone.output = "headphones"
        note.start()
        assertEquals(8, phone.level)
        phone.level = 3
        note.finish()
        assertEquals(8, phone.level)
        phone.output = "speaker"
        note.finish()
        assertEquals(5, phone.level)
        assertEquals(mapOf("speaker" to 12, "headphones" to 3), levels.saved)
    }

    @Test
    fun aFixedVolumeIsLeftAlone() {
        phone.output = null
        note.start()
        note.finish()
        assertEquals(mapOf("speaker" to 5, "headphones" to 8), phone.levelOf)
    }
}

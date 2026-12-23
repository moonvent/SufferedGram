package dev.tgclient.media

import org.junit.Assert.assertEquals
import org.junit.Test

class PlaybackSpeedTest {
    @Test
    fun defaultCycleGoesUpToThreeInHalves() {
        val options = PlaybackSpeedOptions()
        val speeds = generateSequence(1f, options::cycle).take(6).toList()

        assertEquals(listOf(1f, 1.5f, 2f, 2.5f, 3f, 1f), speeds)
    }

    @Test
    fun tenthsReachThreeWithoutDriftAndWrapToOne() {
        val options = PlaybackSpeedOptions(SpeedStep.Tenth, 3f)
        val speeds = generateSequence(1f, options::cycle).take(22).toList()

        assertEquals((10..30).map { it / 10f } + 1f, speeds)
    }

    @Test
    fun pickerOffersSlowerSpeedsAndTheConfiguredMaximum() {
        val options = PlaybackSpeedOptions(SpeedStep.Quarter, 1.5f)

        assertEquals(listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f), options.pickerValues())
        assertEquals(1f, options.cycle(0.75f))
        assertEquals(1.25f, options.cycle(1.2f))
        assertEquals(1.25f, options.cycle(1.249f))
        assertEquals(1f, options.cycle(2.35f))
    }

    @Test
    fun holdingPlaysTwiceAsFastAndTripleFromDoubleOn() {
        assertEquals(listOf(2f, 2f, 2f, 3f, 3f, 3f), listOf(0.5f, 1f, 1.75f, 2f, 2.5f, 3f).map(::boostSpeed))
    }

    @Test
    fun dialStepsShrinkOnlyWhenTheEdgeIsClose() {
        assertEquals(24f, dragPerStep(wanted = 24f, least = 7f, room = 500f, steps = 8))
        assertEquals(10f, dragPerStep(wanted = 24f, least = 7f, room = 80f, steps = 8))
        assertEquals(7f, dragPerStep(wanted = 24f, least = 7f, room = 20f, steps = 8))
        assertEquals(24f, dragPerStep(wanted = 24f, least = 7f, room = -5f, steps = 0))
    }
}

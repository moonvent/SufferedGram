package dev.tgclient.media

import kotlin.math.roundToInt

internal enum class SpeedStep(val hundredths: Int) {
    Tenth(10), Quarter(25), Half(50);

    val value: Float get() = hundredths / 100f
}

internal data class PlaybackSpeedOptions(
    val step: SpeedStep = SpeedStep.Half,
    val maximum: Float = 3f
) {
    fun cycle(current: Float): Float {
        if (current < 1f || current >= maximum) return 1f
        val limit = (maximum * 100).roundToInt()
        val next = (100 + step.hundredths..limit step step.hundredths).firstOrNull { it / 100f > current }
        return next?.div(100f) ?: maximum
    }

    fun pickerValues(): List<Float> {
        val limit = (maximum * 100).roundToInt()
        return (50..limit step step.hundredths).map { it / 100f }.let {
            if (it.last() == maximum) it else it + maximum
        }
    }

    companion object {
        val maximumChoices = listOf(1.5f, 2f, 2.5f, 3f)
        val supportedRange = 0.5f..3f
    }
}

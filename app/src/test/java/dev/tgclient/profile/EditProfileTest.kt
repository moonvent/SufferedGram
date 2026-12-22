package dev.tgclient.profile

import org.junit.Assert.assertEquals
import org.junit.Test

class EditProfileTest {
    @Test
    fun bioStaysOnOneLineWithinTheLimit() {
        assertEquals("a b", cleanBio("a\r\n\nb", 70))
        assertEquals("abc", cleanBio("abcdef", 3))
    }

    @Test
    fun untouchedCropTakesTheCentre() {
        assertEquals(Triple(50, 0, 100), CropState().square(200, 100, 300f))
        assertEquals(Triple(0, 150, 100), CropState().square(100, 400, 300f))
    }

    @Test
    fun pictureAlwaysCoversTheWindow() {
        val left = CropState().moved(200, 100, 300f, 9_000f, 9_000f, 1f)
        assertEquals(Triple(0, 0, 100), left.square(200, 100, 300f))
        val right = CropState().moved(200, 100, 300f, -9_000f, 0f, 1f)
        assertEquals(Triple(100, 0, 100), right.square(200, 100, 300f))
        assertEquals(1f, CropState().moved(200, 100, 300f, 0f, 0f, 0.2f).zoom)
    }

    @Test
    fun zoomHalvesTheSquare() {
        val zoomed = CropState().moved(200, 200, 300f, 0f, 0f, 2f)
        assertEquals(Triple(50, 50, 100), zoomed.square(200, 200, 300f))
        // Around the top left corner that corner stays in place.
        val corner = CropState().moved(200, 200, 300f, 0f, 0f, 2f, -150f, -150f)
        assertEquals(Triple(0, 0, 100), corner.square(200, 200, 300f))
    }
}

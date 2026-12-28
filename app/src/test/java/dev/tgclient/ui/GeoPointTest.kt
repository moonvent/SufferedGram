package dev.tgclient.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class GeoPointTest {
    private fun assertNear(expected: GeoPoint, actual: GeoPoint) {
        assertEquals(expected.latitude, actual.latitude, 1e-9)
        assertEquals(expected.longitude, actual.longitude, 1e-9)
    }

    @Test
    fun theMapIsASquareWithTheOriginInTheMiddle() {
        val middle = GeoPoint(0.0, 0.0).onMap(1.0)
        assertEquals(256.0, middle.x, 1e-9)
        assertEquals(256.0, middle.y, 1e-9)
        val corner = GeoPoint(90.0, -180.0).onMap(1.0)
        assertEquals(0.0, corner.x, 1e-6)
        assertEquals(0.0, corner.y, 1e-3)
    }

    @Test
    fun movingThereAndBackReturnsToTheSamePoint() {
        val start = GeoPoint(48.8584, 2.2945)
        assertNear(start, start.moved(300.0, -120.0, 15.5).moved(-300.0, 120.0, 15.5))
    }

    @Test
    fun rightIsEastAndDownIsSouth() {
        val moved = GeoPoint(-33.8568, 151.2153).moved(10.0, 10.0, 16.0)
        assert(moved.longitude > 151.2153 && moved.latitude < -33.8568)
    }

    @Test
    fun theDateLineIsCrossed() {
        assertEquals(-179.0, GeoPoint(0.0, 179.0).moved(2 * 256 / 360.0, 0.0, 0.0).longitude, 1e-9)
    }

    @Test
    fun mapsGetTheCoordinatesAndAReadableName() {
        val point = GeoPoint(48.8584, -2.5)
        assertEquals("geo:48.858400,-2.500000?q=48.858400,-2.500000", geoUri(point, "") { it })
        assertEquals("geo:48.858400,-2.500000?q=48.858400,-2.500000(Cafe old)", geoUri(point, "Cafe (old)") { it })
    }
}

package dev.tgclient.messages

import dev.tgclient.archive.ArchiveContent
import dev.tgclient.archive.archiveContent
import dev.tgclient.archive.sameAs
import dev.tgclient.ui.GeoPoint
import org.drinkless.tdlib.TdApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MessagePlaceTest {
    private val point = GeoPoint(48.8584, -2.2945)
    private val location = TdApi.Location(point.latitude, point.longitude, 0.0)

    private fun venue(title: String, address: String) = TdApi.MessageVenue(TdApi.Venue(location, title, address, "", "", ""))

    @Test
    fun aDeletedPlaceIsStillOnTheMap() {
        assertEquals(MessagePlace(point), TdApi.MessageLocation(location).archiveContent().place())
        assertEquals(MessagePlace(point, "Cafe (old), Main street 1"), venue("Cafe (old)", "Main street 1").archiveContent().place())
        assertEquals(MessagePlace(point), venue("", "").archiveContent().place())
    }

    @Test
    fun aPlaceKeptWithoutCoordinatesIsNotEdited() {
        val now = TdApi.MessageLocation(location).archiveContent()
        val earlier = now.copy(title = "")
        assertNull(earlier.place())
        assertTrue(earlier.sameAs(now))
        val elsewhere = TdApi.MessageLocation(TdApi.Location(1.0, 2.0, 0.0)).archiveContent()
        assertFalse(now.sameAs(elsewhere))
    }

    @Test
    fun aMovingLocationIsNotAnEdit() {
        fun live(latitude: Double): ArchiveContent = TdApi.MessageLiveLocation(
            TdApi.LiveLocation(TdApi.Location(latitude, 2.0, 0.0), 900, 0, 0), 900
        ).archiveContent()
        assertTrue(live(1.0).sameAs(live(1.5)))
    }

    @Test
    fun aLiveLocationEndsByTimeOrByHand() {
        assertEquals(600L, LivePlace(900, stopped = false).remaining(1000, 1300))
        assertEquals(0L, LivePlace(900, stopped = false).remaining(1000, 5000))
        assertEquals(0L, LivePlace(900, stopped = true).remaining(1000, 1300))
        assertNull(LivePlace(Int.MAX_VALUE, stopped = false).remaining(1000, 1300))
    }
}

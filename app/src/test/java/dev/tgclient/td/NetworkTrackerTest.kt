package dev.tgclient.td

import org.junit.Assert.assertEquals
import org.junit.Test

class NetworkTrackerTest {
    private val tracker = NetworkTracker<String>()

    private fun assertState(kind: NetworkKind, changes: Int) = assertEquals(NetworkState(kind, changes), tracker.state)

    @Test fun `the network of the start and its repeated reports are no change`() {
        tracker.start("home", NetworkKind.WiFi)
        repeat(3) { tracker.available("home", NetworkKind.WiFi) }
        tracker.blocked("home", false)
        assertState(NetworkKind.WiFi, 0)
    }

    @Test fun `starting offline is reported`() {
        tracker.start(null, NetworkKind.Other)
        assertState(NetworkKind.None, 1)
        tracker.available("home", NetworkKind.WiFi)
        assertState(NetworkKind.WiFi, 2)
    }

    @Test fun `losing the network and getting it back`() {
        tracker.start("home", NetworkKind.WiFi)
        tracker.lost("home")
        assertState(NetworkKind.None, 1)
        tracker.available("cell", NetworkKind.Mobile)
        assertState(NetworkKind.Mobile, 2)
    }

    @Test fun `another network of the same kind is a change`() {
        tracker.start("home", NetworkKind.WiFi)
        tracker.available("cafe", NetworkKind.WiFi)
        assertState(NetworkKind.WiFi, 1)
        tracker.lost("home")
        assertState(NetworkKind.WiFi, 1)
    }

    @Test fun `a VPN that moves to another network is a change`() {
        tracker.start("vpn", NetworkKind.WiFi)
        tracker.available("vpn", NetworkKind.Mobile)
        assertState(NetworkKind.Mobile, 1)
    }

    @Test fun `a blocked network counts as none until it is unblocked`() {
        tracker.start("home", NetworkKind.WiFi)
        tracker.blocked("home", true)
        tracker.available("home", NetworkKind.WiFi)
        assertState(NetworkKind.None, 1)
        tracker.blocked("home", false)
        assertState(NetworkKind.WiFi, 2)
    }
}

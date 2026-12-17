package dev.tgclient.settings

import org.junit.Assert.assertEquals
import org.junit.Test

class FolderPositionTest {
    @Test
    fun unsetPositionDefaultsToBottomTabs() {
        assertEquals(FolderPosition.BottomTabs, FolderPosition.fromKey(null))
    }

    @Test
    fun storedFolderPositionsKeepTheirLayout() {
        assertEquals(FolderPosition.LeftRail, FolderPosition.fromKey("left_rail"))
        assertEquals(FolderPosition.RightRail, FolderPosition.fromKey("right_rail"))
        assertEquals(FolderPosition.TopTabs, FolderPosition.fromKey("top_tabs"))
        assertEquals(FolderPosition.BottomTabs, FolderPosition.fromKey("bottom_tabs"))
    }
}

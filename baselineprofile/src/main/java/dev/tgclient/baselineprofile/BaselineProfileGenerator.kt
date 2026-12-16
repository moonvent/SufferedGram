package dev.tgclient.baselineprofile

import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.Direction
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BaselineProfileGenerator {
    @get:Rule
    val profile = BaselineProfileRule()

    @Test
    fun startup() = profile.collect(APP_ID, includeInStartupProfile = true) {
        pressHome()
        launchToChats()
    }

    @Test
    fun browseChats() = profile.collect(APP_ID) {
        pressHome()
        launchToChats()
        fling(CHAT_LIST, Direction.DOWN)
        fling(CHAT_LIST, Direction.UP)
        returnToFirstRow()
        openChat(FIRST_CHAT)
        repeat(3) { fling(MESSAGE_FEED, Direction.UP) }
        repeat(3) { fling(MESSAGE_FEED, Direction.DOWN) }
        returnToChats()
        openChat(SECOND_CHAT)
        returnToChats()
    }
}

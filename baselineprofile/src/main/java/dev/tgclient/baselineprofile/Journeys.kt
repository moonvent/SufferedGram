package dev.tgclient.baselineprofile

import android.content.Intent
import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until

internal const val APP_ID = "com.murbenchik.sufferedgram"
internal const val CHAT_LIST = "chat_list"
internal const val MESSAGE_FEED = "message_feed"
internal const val FIRST_CHAT = "chat_row_first"
internal const val SECOND_CHAT = "chat_row_second"
private const val TIMEOUT_MS = 15_000L

internal fun MacrobenchmarkScope.launchToChats() {
    startActivityAndWait { it.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK) }
    awaitTag(CHAT_LIST)
    awaitTag(SECOND_CHAT)
}

internal fun MacrobenchmarkScope.openChat(rowTag: String) {
    awaitTag(rowTag).click()
    awaitTag(MESSAGE_FEED)
}

internal fun MacrobenchmarkScope.returnToChats() {
    device.pressBack()
    awaitTag(CHAT_LIST)
}

internal fun MacrobenchmarkScope.fling(tag: String, direction: Direction): Boolean =
    awaitTag(tag).apply { setGestureMarginPercentage(0.15f) }.fling(direction)

internal fun MacrobenchmarkScope.returnToFirstRow() {
    val first = By.res(FIRST_CHAT)
    repeat(10) {
        if (device.hasObject(first)) return
        fling(CHAT_LIST, Direction.UP)
    }
    awaitTag(FIRST_CHAT)
}

private const val WHATS_NEW_DONE = "whats_new_done"

// The first launch after installing an update may show What's new over the chat list.
private fun MacrobenchmarkScope.awaitTag(tag: String): UiObject2 {
    device.findObject(By.res(WHATS_NEW_DONE))?.click()
    return checkNotNull(device.wait(Until.findObject(By.res(tag)), TIMEOUT_MS)) {
        if ("isKeyguardShowing=true" in device.executeShellCommand("dumpsys window")) {
            "Timed out waiting for $tag: the phone is locked. Unlock it (tools/run_benchmarks.sh keeps the screen on)."
        } else {
            "Timed out waiting for $tag. Use an unlocked, signed-in device with at least two chats and a nonempty feed."
        }
    }
}

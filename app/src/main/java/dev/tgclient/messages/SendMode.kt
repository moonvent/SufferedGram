package dev.tgclient.messages

import dev.tgclient.archive.SCHEDULED_MARK
import dev.tgclient.archive.SILENT_MARK
import org.drinkless.tdlib.TdApi

internal data class SendMode(
    val silent: Boolean = false,
    val schedule: TdApi.MessageSchedulingState? = null
) {
    val marks: Int
        get() = (if (silent) SILENT_MARK else 0) or (if (schedule != null) SCHEDULED_MARK else 0)

    /** [stars] pays for all messages of the request together, so an album of three costs three times the price of one. */
    fun options(sendingId: Int = 0, stars: Long = 0L): TdApi.MessageSendOptions? =
        if (marks == 0 && sendingId == 0 && stars == 0L) null else TdApi.MessageSendOptions().apply {
            disableNotification = silent
            schedulingState = schedule
            this.sendingId = sendingId
            paidMessageStarCount = stars
        }
}

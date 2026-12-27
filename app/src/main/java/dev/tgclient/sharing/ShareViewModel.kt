package dev.tgclient.sharing

import android.app.Application
import android.content.Intent
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.tgclient.messages.StagedAttachments
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class ShareDestination(val slotId: Int, val chatId: Long, val title: String)

internal data class ShareRequest(
    val id: String,
    val cold: Boolean,
    val shortcut: String?,
    val draft: ShareDraft? = null,
    val destination: ShareDestination? = null,
    val shortcutUnavailable: Boolean = false,
    val sent: Boolean = false
)

/** Lets the open chat hand what is about to be sent to another chat. */
internal class ShareRouting(
    /** Shows the list of chats. The last argument runs once another chat is chosen. */
    val move: (text: String, staged: StagedAttachments?, onMoved: () -> Unit) -> Unit,
    val sent: () -> Unit
)

internal val LocalShareRouting = staticCompositionLocalOf<ShareRouting?> { null }

internal class ShareViewModel(private val app: Application) : AndroidViewModel(app) {
    private val mutableRequest = MutableStateFlow<ShareRequest?>(null)
    val request = mutableRequest.asStateFlow()
    private var cache: ShareCache? = null
    private var copyJob: Job? = null
    private var onMoved: (() -> Unit)? = null

    fun start(intent: Intent, cold: Boolean, restoredId: String? = null, destination: ShareDestination? = null) {
        clear()
        val id = restoredId ?: UUID.randomUUID().toString()
        val request = ShareRequest(id, cold, shortcut = null, destination = destination)
        val files = ShareCache(app, UUID.randomUUID().toString())
        cache = files
        mutableRequest.value = request
        // The activity keeps its temporary read grants while the copy is in progress.
        check(files.acquire())
        copyJob = viewModelScope.launch {
            val (shortcut, draft) = withContext(Dispatchers.IO) {
                val (shortcut, share) = try {
                    intent.shareShortcut() to intent.readShare()
                } catch (_: RuntimeException) {
                    null to null
                }
                val draft = if (share == null || share.streams.isEmpty()) {
                    ShareDraft(share?.text.orEmpty(), emptyList(), 0, files)
                } else files.copy(share, intent.type)
                shortcut to draft
            }
            val current = mutableRequest.value
            if (current?.id == id) {
                mutableRequest.value = current.copy(
                    shortcut = shortcut, draft = draft, destination = current.destination.takeUnless { draft.isEmpty }
                )
            }
        }.also { job -> job.invokeOnCompletion { files.release() } }
    }

    fun move(text: String, staged: StagedAttachments?, moved: () -> Unit) {
        val previous = mutableRequest.value
        val held = staged?.shareCache
        if (held?.acquire() == false) return
        clear()
        val id = UUID.randomUUID().toString()
        val files = ShareCache(app, UUID.randomUUID().toString())
        cache = files
        onMoved = moved
        mutableRequest.value = ShareRequest(id, cold = previous?.cold == true, shortcut = null)
        check(files.acquire())
        copyJob = viewModelScope.launch {
            val draft = withContext(Dispatchers.IO) { files.adopt(text, staged) }
            val current = mutableRequest.value
            if (current?.id == id) mutableRequest.value = current.copy(draft = draft)
        }.also { job ->
            job.invokeOnCompletion {
                files.release()
                held?.release()
            }
        }
    }

    /** Back to the list of chats with what was shared. */
    fun reopen(requestId: String) {
        val current = mutableRequest.value ?: return
        if (current.id == requestId) mutableRequest.value = current.copy(shortcut = null, destination = null)
    }

    fun sent(requestId: String) {
        val current = mutableRequest.value ?: return
        if (current.id == requestId) mutableRequest.value = current.copy(sent = true)
    }

    fun open(requestId: String, slotId: Int, chatId: Long, title: String = "") {
        val current = mutableRequest.value ?: return
        if (current.id == requestId && current.destination == null) {
            onMoved?.invoke()
            onMoved = null
            mutableRequest.value = current.copy(destination = ShareDestination(slotId, chatId, title))
        }
    }

    fun shortcutUnavailable(requestId: String) {
        val current = mutableRequest.value ?: return
        if (current.id == requestId) {
            mutableRequest.value = current.copy(shortcut = null, destination = null, shortcutUnavailable = true)
        }
    }

    fun clear() {
        copyJob?.cancel()
        copyJob = null
        onMoved = null
        cache?.release()
        cache = null
        mutableRequest.value = null
    }

    override fun onCleared() = clear()
}

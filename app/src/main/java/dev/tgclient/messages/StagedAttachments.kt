package dev.tgclient.messages

import dev.tgclient.sharing.ShareCache
import dev.tgclient.sharing.ShareRequirements

/** What waits above the input field to be sent. */
internal data class StagedAttachments(
    val sources: List<AttachmentSource>,
    val fromMediaPicker: Boolean,
    val asMedia: Boolean = fromMediaPicker,
    val shareCache: ShareCache? = null,
    val shareRequirements: ShareRequirements? = null,
    /** Where the user started a new album. A full album is followed by another one without that. */
    val albumStarts: Set<AttachmentSource> = emptySet()
) {
    /** For each source, whether it starts an album by the user's choice. */
    val breaks: List<Boolean> get() = sources.map { it in albumStarts }

    fun albums(): List<List<AttachmentSource>> {
        var from = 0
        return attachmentBatchSizes(List(sources.size) { false }, true, breaks).map { size ->
            sources.subList(from, from + size).also { from += size }
        }
    }

    operator fun plus(more: StagedAttachments): StagedAttachments {
        val first = shareRequirements
        val second = more.shareRequirements
        return copy(
            sources = (sources + more.sources).distinct(),
            albumStarts = albumStarts + more.albumStarts,
            shareRequirements = if (first == null || second == null) null else ShareRequirements(
                first.hasText || second.hasText, first.photos || second.photos,
                first.videos || second.videos, first.documents || second.documents
            )
        )
    }

    /** The rest of an album stays an album when its first picture goes. */
    fun without(source: AttachmentSource): StagedAttachments {
        val index = sources.indexOf(source)
        if (index < 0) return this
        val starts = if (source in albumStarts) albumStarts - source + listOfNotNull(sources.getOrNull(index + 1)) else albumStarts
        return copy(sources = sources - source, albumStarts = starts)
    }

    /** Puts [source] in the place of [target], also when that is the first place of an album. */
    fun move(source: AttachmentSource, target: AttachmentSource): StagedAttachments {
        val from = sources.indexOf(source)
        val to = sources.indexOf(target)
        if (from < 0 || to < 0 || from == to) return this
        val rest = without(source)
        val order = rest.sources.toMutableList().apply { add(to, source) }
        val takesStart = to < from && target in rest.albumStarts
        return copy(sources = order, albumStarts = if (takesStart) rest.albumStarts - target + source else rest.albumStarts)
    }

    fun toggleAlbumStart(source: AttachmentSource): StagedAttachments =
        copy(albumStarts = if (source in albumStarts) albumStarts - source else albumStarts + source)

    /** Removes the camera captures among [removed] from the cache. Already sent ones have copies of their own. */
    fun deleteCaptures(removed: Collection<AttachmentSource> = sources) {
        for (source in removed) if (source is AttachmentSource.Copied && source.capture) source.file.delete()
    }

    fun canSend(state: ComposerState): Boolean =
        if (asMedia) canSendAsMedia(state) else state.documentsAllowed

    fun canSendAsMedia(state: ComposerState): Boolean =
        shareRequirements?.permits(text = false, photo = state.photosAllowed, video = state.videosAllowed, document = false)
            ?: (state.photosAllowed || state.videosAllowed)
}

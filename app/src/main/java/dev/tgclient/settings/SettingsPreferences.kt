package dev.tgclient.settings

import dev.tgclient.messages.LinkTargets
import android.content.Context
import dev.tgclient.R
import dev.tgclient.media.VideoNoteFrameRate
import dev.tgclient.media.VideoNoteFrontZoom
import dev.tgclient.media.VoiceMicrophone
import dev.tgclient.td.AccountSlot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal enum class FolderPosition(val key: String, val label: Int) {
    LeftRail("left_rail", R.string.settings_folders_left),
    RightRail("right_rail", R.string.settings_folders_right),
    TopTabs("top_tabs", R.string.settings_folders_top),
    BottomTabs("bottom_tabs", R.string.settings_folders_bottom);

    val isRail get() = this == LeftRail || this == RightRail

    companion object {
        val default = BottomTabs

        fun fromKey(key: String?): FolderPosition = entries.firstOrNull { it.key == key } ?: default
    }
}

internal enum class SelectionPanelSide(val label: Int) {
    Left(R.string.selection_panel_left),
    Right(R.string.selection_panel_right),
    Center(R.string.selection_panel_center)
}

internal enum class ChannelCache(val days: Int, val label: Int) {
    OneDay(1, R.string.storage_cache_one_day),
    TwoDays(2, R.string.storage_cache_two_days),
    SevenDays(7, R.string.storage_cache_seven_days)
}

internal class SettingsPreferences(context: Context, private val scope: CoroutineScope) {
    private val io = Dispatchers.IO.limitedParallelism(1)
    private val preferences by lazy { context.getSharedPreferences("settings", Context.MODE_PRIVATE) }
    private val mutableFolderPosition = MutableStateFlow<FolderPosition?>(null)
    val folderPosition = mutableFolderPosition.asStateFlow()

    private val mutableSelectionPanelSide = MutableStateFlow<SelectionPanelSide?>(null)
    val selectionPanelSide = mutableSelectionPanelSide.asStateFlow()

    private val mutableVoiceMicrophone = MutableStateFlow<VoiceMicrophone?>(null)
    val voiceMicrophone = mutableVoiceMicrophone.asStateFlow()

    private val mutablePauseMusicForVoice = MutableStateFlow<Boolean?>(null)
    /** Other apps stop playing while a voice message is recorded or played. */
    val pauseMusicForVoice = mutablePauseMusicForVoice.asStateFlow()
    private val mutablePauseMusicForMedia = MutableStateFlow<Boolean?>(null)
    /** Other apps stop playing for videos, round videos and audio files. */
    val pauseMusicForMedia = mutablePauseMusicForMedia.asStateFlow()
    private val mutableNoteVolume = MutableStateFlow<Boolean?>(null)
    /** Voice and video messages have a volume of their own. */
    val noteVolume = mutableNoteVolume.asStateFlow()
    private val mutableForwardToArchived = MutableStateFlow<Boolean?>(null)
    /** Archived chats are offered when forwarding. */
    val forwardToArchived = mutableForwardToArchived.asStateFlow()
    private val mutableKeepArchivedWhenWriting = MutableStateFlow<Boolean?>(null)
    /** An archived chat stays in the archive when the user writes to it. */
    val keepArchivedWhenWriting = mutableKeepArchivedWhenWriting.asStateFlow()
    private val mutableNewestAtBottom = MutableStateFlow<Boolean?>(null)
    /** Chat lists start at the bottom of the screen, within reach of the thumb. Also when forwarding and sharing. */
    val newestAtBottom = mutableNewestAtBottom.asStateFlow()
    private val mutableShowLinkTargets = MutableStateFlow<Boolean?>(null)
    /** A link hidden behind words shows its real address after them. */
    val showLinkTargets = mutableShowLinkTargets.asStateFlow()
    private val mutableInAppAlerts = MutableStateFlow<Boolean?>(null)
    /** A message for another chat appears at the top while the app is open. */
    val inAppAlerts = mutableInAppAlerts.asStateFlow()
    private val mutableQuietVoiceAlerts = MutableStateFlow<Boolean?>(null)
    val quietVoiceAlerts = mutableQuietVoiceAlerts.asStateFlow()

    private val mutableVideoNoteFrameRate = MutableStateFlow<VideoNoteFrameRate?>(null)
    val videoNoteFrameRate = mutableVideoNoteFrameRate.asStateFlow()

    private val mutableVideoNoteFrontZoom = MutableStateFlow<VideoNoteFrontZoom?>(null)
    val videoNoteFrontZoom = mutableVideoNoteFrontZoom.asStateFlow()

    private val mutableAutoplayStickers = MutableStateFlow<Boolean?>(null)
    val autoplayStickers = mutableAutoplayStickers.asStateFlow()

    private val mutableDisclaimerAccepted = MutableStateFlow<Boolean?>(null)
    val disclaimerAccepted = mutableDisclaimerAccepted.asStateFlow()

    private val mutableAccessibility = MutableStateFlow<AccessibilityOptions?>(null)
    val accessibility = mutableAccessibility.asStateFlow()

    init {
        scope.launch(io) {
            mutableAccessibility.compareAndSet(null, AccessibilityOptions(
                font = preferences.getString("reading_font", null).let { key ->
                    ReadingFont.entries.firstOrNull { it.name == key } ?: ReadingFont.System
                },
                textScale = clampTextScale(preferences.getInt("reading_scale", 100)),
                spacing = preferences.getBoolean("reading_spacing", false),
                reduceMotion = preferences.getBoolean("reduce_motion", false),
                palette = ColourPalette.fromKey(preferences.getString("colour_palette", null)),
                haptics = preferences.getBoolean("haptics", true)
            ))
            mutableAutoplayStickers.compareAndSet(null, preferences.getBoolean(AUTOPLAY_STICKERS, true))
            mutableDisclaimerAccepted.value = preferences.getBoolean(DISCLAIMER_ACCEPTED, false)
            val saved = preferences.getString(FOLDER_POSITION, null)
            val position = FolderPosition.fromKey(saved)
            mutableFolderPosition.compareAndSet(null, position)
            val side = preferences.getString(SELECTION_PANEL_SIDE, null)
            mutableSelectionPanelSide.compareAndSet(null, SelectionPanelSide.entries.firstOrNull { it.name == side }
                ?: SelectionPanelSide.Right)
            val microphone = preferences.getString("voice_microphone", null)
            mutableVoiceMicrophone.compareAndSet(null, VoiceMicrophone.entries.firstOrNull { it.name == microphone }
                ?: VoiceMicrophone.Automatic)
            mutablePauseMusicForVoice.compareAndSet(null, preferences.getBoolean("pause_music_voice", true))
            mutablePauseMusicForMedia.compareAndSet(null, preferences.getBoolean("pause_music_media", true))
            mutableNoteVolume.compareAndSet(null, preferences.getBoolean("note_volume", true))
            mutableForwardToArchived.compareAndSet(null, preferences.getBoolean("forward_to_archived", false))
            mutableKeepArchivedWhenWriting.compareAndSet(null, preferences.getBoolean("keep_archived_when_writing", true))
            mutableNewestAtBottom.compareAndSet(null, preferences.getBoolean("newest_at_bottom", true))
            if (mutableShowLinkTargets.compareAndSet(null, preferences.getBoolean("show_link_targets", true))) {
                LinkTargets.shown = mutableShowLinkTargets.value != false
            }
            mutableInAppAlerts.compareAndSet(null, preferences.getBoolean("in_app_alerts", true))
            mutableQuietVoiceAlerts.compareAndSet(null, preferences.getBoolean("quiet_voice_alerts", true))
            val fps = preferences.getInt(VIDEO_NOTE_FRAME_RATE, VideoNoteFrameRate.Smooth.fps)
            val frameRate = VideoNoteFrameRate.entries.firstOrNull { it.fps == fps } ?: VideoNoteFrameRate.Smooth
            mutableVideoNoteFrameRate.compareAndSet(null, frameRate)
            val frontZoom = preferences.getString("video_note_front_zoom", null)
            mutableVideoNoteFrontZoom.compareAndSet(null, VideoNoteFrontZoom.entries.firstOrNull { it.name == frontZoom }
                ?: VideoNoteFrontZoom.Widest)
        }
    }

    fun setAccessibility(options: AccessibilityOptions) {
        mutableAccessibility.value = options
        scope.launch(io) {
            preferences.edit()
                .putString("reading_font", options.font.name)
                .putInt("reading_scale", options.textScale)
                .putBoolean("reading_spacing", options.spacing)
                .putBoolean("reduce_motion", options.reduceMotion)
                .putString("colour_palette", options.palette.name)
                .putBoolean("haptics", options.haptics)
                .apply()
        }
    }

    fun setFolderPosition(position: FolderPosition) {
        mutableFolderPosition.value = position
        scope.launch(io) { preferences.edit().putString(FOLDER_POSITION, position.key).apply() }
    }

    fun setSelectionPanelSide(side: SelectionPanelSide) {
        mutableSelectionPanelSide.value = side
        scope.launch(io) { preferences.edit().putString(SELECTION_PANEL_SIDE, side.name).apply() }
    }

    fun setVoiceMicrophone(microphone: VoiceMicrophone) {
        mutableVoiceMicrophone.value = microphone
        scope.launch(io) { preferences.edit().putString("voice_microphone", microphone.name).apply() }
    }

    fun setPauseMusicForVoice(enabled: Boolean) {
        mutablePauseMusicForVoice.value = enabled
        scope.launch(io) { preferences.edit().putBoolean("pause_music_voice", enabled).apply() }
    }

    fun setPauseMusicForMedia(enabled: Boolean) {
        mutablePauseMusicForMedia.value = enabled
        scope.launch(io) { preferences.edit().putBoolean("pause_music_media", enabled).apply() }
    }

    fun setNoteVolume(enabled: Boolean) {
        mutableNoteVolume.value = enabled
        scope.launch(io) { preferences.edit().putBoolean("note_volume", enabled).apply() }
    }

    fun setKeepArchivedWhenWriting(enabled: Boolean) {
        mutableKeepArchivedWhenWriting.value = enabled
        scope.launch(io) { preferences.edit().putBoolean("keep_archived_when_writing", enabled).apply() }
    }

    fun setForwardToArchived(enabled: Boolean) {
        mutableForwardToArchived.value = enabled
        scope.launch(io) { preferences.edit().putBoolean("forward_to_archived", enabled).apply() }
    }

    fun setNewestAtBottom(enabled: Boolean) {
        mutableNewestAtBottom.value = enabled
        scope.launch(io) { preferences.edit().putBoolean("newest_at_bottom", enabled).apply() }
    }

    fun setShowLinkTargets(enabled: Boolean) {
        mutableShowLinkTargets.value = enabled
        LinkTargets.shown = enabled
        scope.launch(io) { preferences.edit().putBoolean("show_link_targets", enabled).apply() }
    }

    fun setInAppAlerts(enabled: Boolean) {
        mutableInAppAlerts.value = enabled
        scope.launch(io) { preferences.edit().putBoolean("in_app_alerts", enabled).apply() }
    }

    fun setQuietVoiceAlerts(enabled: Boolean) {
        mutableQuietVoiceAlerts.value = enabled
        scope.launch(io) { preferences.edit().putBoolean("quiet_voice_alerts", enabled).apply() }
    }

    fun setVideoNoteFrameRate(rate: VideoNoteFrameRate) {
        mutableVideoNoteFrameRate.value = rate
        scope.launch(io) { preferences.edit().putInt(VIDEO_NOTE_FRAME_RATE, rate.fps).apply() }
    }

    fun setVideoNoteFrontZoom(zoom: VideoNoteFrontZoom) {
        mutableVideoNoteFrontZoom.value = zoom
        scope.launch(io) { preferences.edit().putString("video_note_front_zoom", zoom.name).apply() }
    }

    fun setAutoplayStickers(autoplay: Boolean) {
        mutableAutoplayStickers.value = autoplay
        scope.launch(io) { preferences.edit().putBoolean(AUTOPLAY_STICKERS, autoplay).apply() }
    }

    fun acceptDisclaimer() {
        scope.launch(io) {
            if (mutableDisclaimerAccepted.value != true) {
                preferences.edit().putBoolean(DISCLAIMER_ACCEPTED, true).apply()
                mutableDisclaimerAccepted.value = true
            }
        }
    }

    fun declineDisclaimer(onClose: () -> Unit) {
        scope.launch(io) {
            preferences.edit().remove(DISCLAIMER_ACCEPTED).commit()
            withContext(Dispatchers.Main.immediate) {
                onClose()
                mutableDisclaimerAccepted.value = false
            }
        }
    }

    private companion object {
        const val AUTOPLAY_STICKERS = "autoplay_stickers"
        const val DISCLAIMER_ACCEPTED = "disclaimer_accepted"
        const val SELECTION_PANEL_SIDE = "selection_panel_side"
        const val FOLDER_POSITION = "folder_position"
        const val VIDEO_NOTE_FRAME_RATE = "video_note_frame_rate"
    }
}

internal class AccountStoragePreferences(context: Context, slot: AccountSlot, private val scope: CoroutineScope) {
    private val io = Dispatchers.IO.limitedParallelism(1)
    private val preferences by lazy { context.getSharedPreferences("settings", Context.MODE_PRIVATE) }
    private val galleryKey = slot.localName("save_private_media")
    private val channelCacheKey = slot.localName("channel_cache_days")
    private val demoBadgeKey = slot.localName("hide_demo_badge")
    private val mutableHideDemoBadge = MutableStateFlow<Boolean?>(null)
    val hideDemoBadge = mutableHideDemoBadge.asStateFlow()
    private val mutableSavePrivateMedia = MutableStateFlow<Boolean?>(null)
    val savePrivateMedia = mutableSavePrivateMedia.asStateFlow()
    private val mutableChannelCache = MutableStateFlow<ChannelCache?>(null)
    val channelCache = mutableChannelCache.asStateFlow()

    init {
        scope.launch(io) {
            mutableSavePrivateMedia.compareAndSet(null, preferences.getBoolean(galleryKey, slot.environment != dev.tgclient.td.TdEnvironment.Demo))
            if (slot.environment == dev.tgclient.td.TdEnvironment.Demo) {
                mutableHideDemoBadge.compareAndSet(null, preferences.getBoolean(demoBadgeKey, false))
            }
            val days = preferences.getInt(channelCacheKey, ChannelCache.TwoDays.days)
            mutableChannelCache.compareAndSet(null, ChannelCache.entries.firstOrNull { it.days == days } ?: ChannelCache.TwoDays)
        }
    }

    fun setSavePrivateMedia(save: Boolean) {
        mutableSavePrivateMedia.value = save
        scope.launch(io) { preferences.edit().putBoolean(galleryKey, save).apply() }
    }

    fun setHideDemoBadge(hide: Boolean) {
        mutableHideDemoBadge.value = hide
        scope.launch(io) { preferences.edit().putBoolean(demoBadgeKey, hide).apply() }
    }

    fun setChannelCache(cache: ChannelCache) {
        mutableChannelCache.value = cache
        scope.launch(io) { preferences.edit().putInt(channelCacheKey, cache.days).apply() }
    }
}

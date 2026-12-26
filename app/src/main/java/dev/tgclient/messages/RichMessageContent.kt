package dev.tgclient.messages

import dev.tgclient.ui.grouped
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import dev.tgclient.ui.AccessibleDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.tgclient.R
import dev.tgclient.bots.PostButtons
import dev.tgclient.files.FileRepository
import dev.tgclient.media.MediaPlaybackController
import dev.tgclient.media.PlaybackItem
import dev.tgclient.media.PlaybackKey
import dev.tgclient.media.PlaybackKind
import dev.tgclient.media.SoundBubble
import kotlinx.collections.immutable.ImmutableList

@Composable
internal fun RichMessageContent(
    page: RichPage,
    width: Dp,
    foreground: Color,
    files: FileRepository,
    playback: MediaPlaybackController,
    parent: MessageRef,
    sender: String,
    botId: Long?,
    buttonsEnabled: Boolean,
    onMenu: (() -> Unit)?,
    onQuickReaction: (() -> Unit)?,
    onMedia: (MediaTap) -> Unit
) {
    val renderer = remember(
        foreground, files, playback, parent, sender, botId, buttonsEnabled, onMenu, onQuickReaction, onMedia
    ) {
        RichBlockRenderer(
            foreground, files, playback, parent, sender, botId, buttonsEnabled, onMenu, onQuickReaction, onMedia
        )
    }
    key(page) { renderer.Blocks(page.blocks, width.coerceAtLeast(0.dp)) }
}

@Stable
private class RichBlockRenderer(
    private val foreground: Color,
    private val files: FileRepository,
    private val playback: MediaPlaybackController,
    private val parent: MessageRef,
    private val sender: String,
    private val botId: Long?,
    private val buttonsEnabled: Boolean,
    private val onMenu: (() -> Unit)?,
    private val onQuickReaction: (() -> Unit)?,
    private val onMedia: (MediaTap) -> Unit
) {
    @Composable
    fun Blocks(blocks: ImmutableList<RichBlock>, width: Dp) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            for (block in blocks) key(block.id) { Block(block, width) }
        }
    }

    @Composable
    private fun Block(block: RichBlock, width: Dp, ratio: Float? = null, wide: Boolean = false) {
        when (val content = block.content) {
            is RichContent.Text -> MessageTextBlocks(content.text.blocks, foreground)
            is RichContent.Visual -> {
                val media = content.media
                MessageImage(
                    media.image, width, files, ratio = ratio ?: media.image.aspectRatio, wide = wide,
                    showPlay = media.image.duration != null, onMenu = onMenu, loadOnVisibility = true,
                    onOpen = { thumbnail, path -> onMedia(MediaTap(parent.id, emptyList(), thumbnail, path, media.id)) }
                )
            }
            is RichContent.Sound -> {
                val sound = content
                val isAudio = sound.waveform == null
                val item = PlaybackItem(
                    PlaybackKey(parent.chatId, parent.id, if (isAudio) PlaybackKind.Audio else PlaybackKind.Voice, sound.fileId),
                    sound.fileId, sound.durationMs, sound.title?.takeIf(String::isNotBlank) ?: sender
                )
                SoundBubble(
                    item, sound.waveform, false, width, playback, { listOf(item) }, onMenu, onQuickReaction,
                    title = if (isAudio) sound.title?.takeIf(String::isNotBlank) ?: stringResource(R.string.audio) else null
                )
            }
            is RichContent.Location -> MapLabel(content, foreground)
            is RichContent.Quote -> {
                val shape = RoundedCornerShape(6.dp)
                val accent = MaterialTheme.colorScheme.primary
                Box(Modifier.width(width).clip(shape).background(accent.copy(alpha = 0.08f))) {
                    Box(Modifier.matchParentSize().padding(end = (width - 3.dp).coerceAtLeast(0.dp)).background(accent))
                    Column(
                        Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        content.heading?.let { MessageTextBlocks(it.blocks, foreground, MaterialTheme.typography.labelLarge) }
                        Blocks(content.children, (width - 18.dp).coerceAtLeast(0.dp))
                        Caption(block.caption)
                    }
                }
            }
            is RichContent.ListItems -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                for (item in content.items) {
                    val label = when (item.checked) {
                        true -> stringResource(R.string.rich_list_checked)
                        false -> stringResource(R.string.rich_list_unchecked)
                        null -> item.label ?: stringResource(R.string.rich_list_bullet)
                    }
                    Row {
                        Text(
                            label, Modifier.width(minOf(34.dp, width)).padding(end = 5.dp),
                            color = foreground, textAlign = TextAlign.End
                        )
                        Blocks(item.children, (width - 34.dp).coerceAtLeast(0.dp))
                    }
                }
            }
            is RichContent.Gallery -> Gallery(content, width)
            is RichContent.Disclosure -> Disclosure(content, block.caption, width)
            is RichContent.Buttons ->
                PostButtons(content.buttons, content.align, width, parent.id, botId, block.id.toInt(), buttonsEnabled)
            RichContent.Divider -> AccessibleDivider(Modifier.width(width))
            RichContent.Unsupported -> Text(
                stringResource(R.string.rich_unsupported_block), style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (block.caption != null && block.content !is RichContent.Quote && block.content !is RichContent.Disclosure) {
            Caption(block.caption)
        }
    }

    @Composable
    private fun Caption(caption: RichCaption?) {
        val style = MaterialTheme.typography.bodySmall
        caption?.text?.let { MessageTextBlocks(it.blocks, foreground, style) }
        caption?.credit?.let { MessageTextBlocks(it.blocks, MaterialTheme.colorScheme.onSurfaceVariant, style) }
    }

    @Composable
    private fun Disclosure(disclosure: RichContent.Disclosure, caption: RichCaption?, width: Dp) {
        var open by remember(disclosure) { mutableStateOf(disclosure.open) }
        val fallback = when (disclosure.kind) {
            DisclosureKind.Details -> R.string.rich_details
            DisclosureKind.Quote -> R.string.rich_quote
            DisclosureKind.Related -> R.string.rich_related_articles
        }
        val label = stringResource(if (open) R.string.rich_collapse else R.string.rich_expand)
        Row(
            Modifier.width(width).clip(RoundedCornerShape(6.dp))
                .clickable(onClickLabel = label, role = Role.Button) { open = !open }
                .padding(vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val accent = MaterialTheme.colorScheme.primary
            Text(stringResource(if (open) R.string.rich_expanded_marker else R.string.rich_collapsed_marker), color = accent)
            val heading = disclosure.heading
            if (heading == null) {
                Text(stringResource(fallback), color = accent, style = MaterialTheme.typography.labelLarge)
            } else {
                Column { MessageTextBlocks(heading.blocks, accent, MaterialTheme.typography.labelLarge) }
            }
        }
        if (open) {
            Column(Modifier.padding(start = 9.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Blocks(disclosure.children, (width - 9.dp).coerceAtLeast(0.dp))
                Caption(caption)
            }
        }
    }

    @Composable
    private fun Gallery(gallery: RichContent.Gallery, width: Dp) {
        val children = gallery.children
        if (children.isEmpty()) return
        if (gallery.slideshow) {
            val pager = rememberPagerState { children.size }
            HorizontalPager(pager, Modifier.width(width), key = { children[it].id }) { index ->
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Block(children[index], width, ratio = 1.45f)
                }
            }
            if (children.size > 1) {
                Text(
                    stringResource(R.string.media_counter, (pager.settledPage + 1).grouped(), children.size.grouped()),
                    Modifier.width(width), textAlign = TextAlign.Center, style = MaterialTheme.typography.labelSmall
                )
            }
        } else {
            val gap = 4.dp
            val tileWidth = ((width - gap) / 2).coerceAtLeast(0.dp)
            Column(verticalArrangement = Arrangement.spacedBy(gap)) {
                var index = 0
                if (children.size % 2 != 0) {
                    val lead = children.first()
                    key(lead.id) {
                        Column(verticalArrangement = Arrangement.spacedBy(gap)) {
                            Block(lead, width, ratio = 1.65f, wide = true)
                        }
                    }
                    index++
                }
                while (index < children.size) {
                    val left = children[index]
                    val right = children[index + 1]
                    key(left.id, right.id) {
                        Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                            Column(Modifier.width(tileWidth)) { Block(left, tileWidth, ratio = 1.14f) }
                            Column(Modifier.width(tileWidth)) { Block(right, tileWidth, ratio = 1.14f) }
                        }
                    }
                    index += 2
                }
            }
        }
    }
}

@Composable
private fun MapLabel(location: RichContent.Location, foreground: Color) {
    val context = LocalContext.current
    Row(
        Modifier.clip(RoundedCornerShape(6.dp)).clickable(
            role = Role.Button, onClickLabel = stringResource(R.string.rich_open_map)
        ) {
            val coordinates = "${location.latitude},${location.longitude}"
            val uri = Uri.parse("geo:$coordinates?q=$coordinates")
            try {
                context.startActivity(Intent(Intent.ACTION_VIEW, uri))
            } catch (_: ActivityNotFoundException) {
                Toast.makeText(context, R.string.rich_no_map_app, Toast.LENGTH_SHORT).show()
            }
        }.padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(painterResource(R.drawable.ic_profile_place), null, Modifier.size(20.dp), tint = foreground)
        Text(
            stringResource(R.string.message_location_coordinates, location.latitude, location.longitude),
            color = foreground, style = MaterialTheme.typography.bodyMedium
        )
    }
}

package dev.tgclient.chats

import dev.tgclient.ui.grouped
import dev.tgclient.settings.LocalReduceMotion
import dev.tgclient.settings.LocalHighContrast
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.tgclient.R
import kotlinx.collections.immutable.ImmutableList
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlin.math.abs

internal val folderPageSpring = spring<Float>(stiffness = Spring.StiffnessMediumLow, visibilityThreshold = 1f)

internal suspend fun PagerState.animateToFolder(index: Int) {
    val firstVisible = layoutInfo.visiblePagesInfo.firstOrNull()?.index ?: currentPage
    if (abs(index - firstVisible) < 3) {
        animateScrollToPage(index, animationSpec = folderPageSpring)
        return
    }
    // Compose pre-jumps on distant animateScrollToPage calls. Use one spring over the full distance.
    scroll {
        updateTargetPage(index)
        val pixels = (index - currentPage - currentPageOffsetFraction) * (layoutInfo.pageSize + layoutInfo.pageSpacing)
        var scrolled = 0f
        animate(0f, pixels, animationSpec = folderPageSpring) { value, _ ->
            scrolled += scrollBy(value - scrolled)
        }
    }
}

private val archiveAtBottom = object : Arrangement.Vertical {
    override fun Density.arrange(totalSize: Int, sizes: IntArray, outPositions: IntArray) {
        with(Arrangement.Top) { arrange(totalSize, sizes, outPositions) }
        val last = sizes.lastIndex
        if (last >= 0) outPositions[last] = maxOf(outPositions[last], totalSize - sizes[last])
    }
}

@Composable
internal fun chatFolderLabel(id: ChatListId, name: String): String = when (id) {
    ChatListId.Main -> stringResource(R.string.folder_all_chats)
    ChatListId.Archive -> stringResource(R.string.folder_archive)
    else -> name
}

@DrawableRes
internal fun ChatListId.builtInFolderIcon(): Int? = when (this) {
    ChatListId.Main -> R.drawable.ic_folder_all
    ChatListId.Archive -> R.drawable.ic_folder_archive
    else -> null
}

@Composable
internal fun ChatFolderRail(
    folders: ImmutableList<ChatFolderTab>,
    selected: ChatListId,
    onSelect: (ChatListId) -> Unit,
    onEdit: (ChatListId) -> Unit
) {
    val list = rememberLazyListState()
    KeepSelectedFolderVisible(list, folders, selected)
    LazyColumn(
        state = list,
        modifier = Modifier.width(72.dp).fillMaxHeight()
            .background(MaterialTheme.colorScheme.surfaceContainerLow).selectableGroup(),
        verticalArrangement = archiveAtBottom,
        contentPadding = PaddingValues(vertical = 4.dp)
    ) {
        items(folders, key = { it.id.value }) { tab ->
            ChatFolderItem(tab, tab.id == selected, onSelect, onEdit)
        }
    }
}

@Composable
internal fun ChatFolderTabs(
    folders: ImmutableList<ChatFolderTab>,
    pager: PagerState,
    enabled: Boolean,
    onSelect: (ChatListId) -> Unit,
    onEdit: (ChatListId) -> Unit
) {
    val list = rememberLazyListState()
    val color = MaterialTheme.colorScheme.primaryContainer
    val reduceMotion = LocalReduceMotion.current
    fun position() = if (reduceMotion) pager.currentPage.toFloat() else pager.currentPage + pager.currentPageOffsetFraction
    LaunchedEffect(list, pager, folders.size, reduceMotion) {
        snapshotFlow { list.layoutInfo }.first { it.visibleItemsInfo.isNotEmpty() }
        snapshotFlow { position() }.collectLatest { page ->
            val layout = list.layoutInfo
            val first = layout.visibleItemsInfo.firstOrNull() ?: return@collectLatest
            val start = first.offset + (page - first.index) * first.size
            val end = start + first.size
            val delta = when {
                start < layout.viewportStartOffset -> start - layout.viewportStartOffset
                end > layout.viewportEndOffset -> end - layout.viewportEndOffset
                else -> 0f
            }
            if (abs(delta) >= 1f) list.scrollBy(delta)
        }
    }
    LazyRow(
        state = list,
        modifier = Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerLow)
            .selectableGroup().clipToBounds().drawWithContent {
                val layout = list.layoutInfo
                val first = layout.visibleItemsInfo.firstOrNull()
                if (first != null) {
                    val center = layout.beforeContentPadding + first.offset + (position() - first.index + 0.5f) * first.size
                    val x = if (layoutDirection == LayoutDirection.Ltr) center else size.width - center
                    drawRoundRect(
                        color, Offset(x - 24.dp.toPx(), 5.dp.toPx()),
                        Size(48.dp.toPx(), 32.dp.toPx()), CornerRadius(16.dp.toPx())
                    )
                }
                drawContent()
            },
        contentPadding = PaddingValues(horizontal = 4.dp)
    ) {
        itemsIndexed(folders, key = { _, tab -> tab.id.value }) { index, tab ->
            ChatFolderItem(
                tab, index == pager.currentPage, onSelect, onEdit, modifier = Modifier.width(92.dp),
                minLabelLines = 2, enabled = enabled, showIndicator = false
            )
        }
    }
}

@Composable
private fun KeepSelectedFolderVisible(
    list: LazyListState,
    folders: ImmutableList<ChatFolderTab>,
    selected: ChatListId
) {
    LaunchedEffect(list, selected, folders.size) {
        val index = folders.indexOfFirst { it.id == selected }
        if (index >= 0) {
            val layout = snapshotFlow { list.layoutInfo }.first { it.totalItemsCount == folders.size }
            val item = layout.visibleItemsInfo.firstOrNull { it.key == selected.value }
            if (item == null) list.scrollToItem(index)
        }
    }
}

@Composable
private fun ChatFolderItem(
    tab: ChatFolderTab,
    selected: Boolean,
    onSelect: (ChatListId) -> Unit,
    onEdit: (ChatListId) -> Unit,
    modifier: Modifier = Modifier.fillMaxWidth(),
    minLabelLines: Int = 1,
    enabled: Boolean = true,
    showIndicator: Boolean = true
) {
    val colors = MaterialTheme.colorScheme
    val label = chatFolderLabel(tab.id, tab.label)
    val unread = if (tab.unread > 0) {
        val resource = if (tab.unreadUnmuted > 0) R.plurals.folder_unread_chats else R.plurals.folder_muted_unread_chats
        pluralStringResource(resource, tab.unread, tab.unread)
    } else null
    val iconTint = if (selected) {
        colors.onPrimaryContainer
    } else if (LocalHighContrast.current) colors.onSurface else {
        folderColors.getOrNull(tab.colorId)?.let { lerp(it, colors.onSurfaceVariant, 0.3f) }
            ?: colors.onSurfaceVariant
    }
    Column(
        modifier = modifier
            .combinedClickable(
                enabled = enabled, role = Role.Tab, onLongClickLabel = stringResource(R.string.folder_edit),
                onLongClick = { onEdit(tab.id) }, onClick = { onSelect(tab.id) }
            )
            .semantics {
                this.selected = selected
                unread?.let { stateDescription = it }
            }
            .heightIn(min = 60.dp)
            .padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(Modifier.fillMaxWidth().height(34.dp), contentAlignment = Alignment.Center) {
            Box(
                Modifier.size(width = 48.dp, height = 32.dp)
                    .background(if (selected && showIndicator) colors.primaryContainer else Color.Transparent, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(painterResource(tab.icon ?: R.drawable.ic_folder_custom), null, Modifier.size(22.dp), tint = iconTint)
            }
            if (tab.unread > 0) {
                val accented = tab.unreadUnmuted > 0
                Text(
                    text = tab.unread.grouped(),
                    modifier = Modifier.align(Alignment.TopEnd).padding(end = 3.dp)
                        .background(if (accented) colors.primary else colors.surfaceVariant, CircleShape)
                        .widthIn(min = 17.dp).padding(horizontal = 4.dp, vertical = 1.dp)
                        .clearAndSetSemantics {},
                    color = if (accented) colors.onPrimary else colors.onSurfaceVariant,
                    style = MaterialTheme.typography.labelSmall,
                    fontSize = 10.sp,
                    lineHeight = 12.sp,
                    textAlign = TextAlign.Center,
                    maxLines = 1
                )
            }
        }
        // A single long word shrinks to fit one line instead of breaking mid-word; several words
        // may wrap to two lines.
        BasicText(
            text = label,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 3.dp)
                .heightIn(min = with(LocalDensity.current) { (13 * minLabelLines).sp.toDp() }),
            style = MaterialTheme.typography.labelSmall.copy(
                color = if (selected) colors.primary else colors.onSurfaceVariant,
                lineHeight = 13.sp,
                textAlign = TextAlign.Center
            ),
            maxLines = if (label.trim().contains(' ')) 2 else 1,
            overflow = TextOverflow.Ellipsis,
            autoSize = TextAutoSize.StepBased(minFontSize = 8.sp, maxFontSize = 11.sp, stepSize = 0.5.sp)
        )
    }
}

private val folderColors = listOf(
    Color(0xFFD65862), Color(0xFFD17C2F), Color(0xFF9563CC), Color(0xFF4E9D50),
    Color(0xFF379CA5), Color(0xFF4E86C3), Color(0xFFD3689C)
)

/** Telegram's own names for the icons a folder can have. */
internal val folderIconNames = listOf(
    "All", "Unread", "Unmuted", "Bots", "Channels", "Groups", "Private", "Custom", "Setup", "Cat", "Crown", "Favorite",
    "Flower", "Game", "Home", "Love", "Mask", "Party", "Sport", "Study", "Trade", "Travel", "Work", "Airplane", "Book",
    "Light", "Like", "Money", "Note", "Palette"
)

@DrawableRes
internal fun folderIcon(name: String?): Int? = when (name) {
    "All" -> R.drawable.ic_folder_all
    "Unread" -> R.drawable.ic_folder_unread
    "Unmuted" -> R.drawable.ic_folder_unmuted
    "Bots" -> R.drawable.ic_folder_bots
    "Channels" -> R.drawable.ic_folder_channels
    "Groups" -> R.drawable.ic_folder_groups
    "Private" -> R.drawable.ic_folder_private
    "Custom" -> R.drawable.ic_folder_custom
    "Setup" -> R.drawable.ic_folder_setup
    "Cat" -> R.drawable.ic_folder_cat
    "Crown" -> R.drawable.ic_folder_crown
    "Favorite" -> R.drawable.ic_folder_favorite
    "Flower" -> R.drawable.ic_folder_flower
    "Game" -> R.drawable.ic_folder_game
    "Home" -> R.drawable.ic_folder_home
    "Love" -> R.drawable.ic_folder_love
    "Mask" -> R.drawable.ic_folder_mask
    "Party" -> R.drawable.ic_folder_party
    "Sport" -> R.drawable.ic_folder_sport
    "Study" -> R.drawable.ic_folder_study
    "Trade" -> R.drawable.ic_folder_trade
    "Travel" -> R.drawable.ic_folder_travel
    "Work" -> R.drawable.ic_folder_work
    "Airplane" -> R.drawable.ic_folder_airplane
    "Book" -> R.drawable.ic_folder_book
    "Light" -> R.drawable.ic_folder_light
    "Like" -> R.drawable.ic_folder_like
    "Money" -> R.drawable.ic_folder_money
    "Note" -> R.drawable.ic_folder_note
    "Palette" -> R.drawable.ic_folder_palette
    else -> null
}

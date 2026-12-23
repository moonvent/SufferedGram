package dev.tgclient.messages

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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.tgclient.R
import dev.tgclient.files.FileRepository

// A compact card below the newest channel post, as wide as a channel bubble.
@Composable
internal fun ChannelAdCard(
    ad: ChannelAd,
    session: MessageSession,
    files: FileRepository,
    availableWidth: Dp,
    foreground: Boolean,
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    val uri = LocalUriHandler.current
    val width = minOf(availableWidth, 540.dp)
    val active by rememberUpdatedState(foreground)
    var menu by remember { mutableStateOf(false) }
    var about by rememberSaveable { mutableStateOf(false) }
    val open: (Boolean) -> Unit = { media ->
        session.adClicked(media)
        if (ad.url.isNotBlank()) {
            try {
                uri.openUri(ad.url)
            } catch (_: IllegalArgumentException) {
                // There may be no app for this link.
            }
        }
    }
    Box(modifier.fillMaxWidth().padding(top = 4.dp), contentAlignment = Alignment.Center) {
        Column(
            Modifier.width(width).clip(RoundedCornerShape(12.dp)).background(colors.surfaceContainerHigh)
                .testTag("channel_ad").clickable { open(false) }.padding(top = 3.dp, bottom = 6.dp)
        ) {
            Row(Modifier.padding(start = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                ad.body.image?.let { image ->
                    val thumbnail = remember(image) { image.copy(duration = null) }
                    MessageImage(
                        thumbnail, 40.dp, files, ratio = 1f, modifier = Modifier.padding(end = 8.dp),
                        onOpen = { _, _ -> open(true) }
                    )
                }
                // The text is never cut: an ad may be small, but it has to be readable in full.
                Column(
                    Modifier.weight(1f).onGloballyPositioned { coordinates ->
                        // Counted as viewed only while the whole text is inside the feed's viewport.
                        if (active && coordinates.isAttached &&
                            coordinates.boundsInWindow().height >= coordinates.size.height - 1
                        ) session.adViewed()
                    }
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            stringResource(if (ad.recommended) R.string.ad_label_recommended else R.string.ad_label),
                            Modifier.alignByBaseline(), color = colors.primary,
                            style = MaterialTheme.typography.labelSmall, maxLines = 1
                        )
                        if (ad.title.isNotBlank()) Text(
                            ad.title, Modifier.weight(1f).alignByBaseline(), color = colors.onSurface,
                            style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold,
                            maxLines = 1, overflow = TextOverflow.Ellipsis
                        )
                    }
                    MessageTextBlocks(ad.body.blocks, colors.onSurface, MaterialTheme.typography.bodySmall)
                }
                Box {
                    IconButton(onClick = { menu = true }, Modifier.size(32.dp)) {
                        Icon(
                            painterResource(R.drawable.ic_media_more), stringResource(R.string.ad_menu),
                            Modifier.size(16.dp), tint = colors.onSurfaceVariant
                        )
                    }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.ad_about)) },
                            onClick = {
                                menu = false
                                about = true
                            }
                        )
                        if (ad.canReport) DropdownMenuItem(
                            text = { Text(stringResource(R.string.ad_report)) },
                            onClick = {
                                menu = false
                                session.reportAd()
                            }
                        )
                    }
                }
            }
            if (ad.button.isNotBlank()) {
                Text(
                    ad.button,
                    Modifier.padding(start = 8.dp, top = 5.dp, end = 8.dp).fillMaxWidth().clip(CircleShape)
                        .background(colors.secondaryContainer).clickable(role = Role.Button) { open(false) }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    color = colors.onSecondaryContainer, style = MaterialTheme.typography.labelMedium,
                    textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
    if (about) {
        AlertDialog(
            onDismissRequest = { about = false },
            title = { Text(stringResource(R.string.ad_about)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.ad_about_text))
                    if (ad.sponsorInfo.isNotBlank()) Text(ad.sponsorInfo, color = colors.onSurfaceVariant)
                    if (ad.additionalInfo.isNotBlank()) Text(ad.additionalInfo, color = colors.onSurfaceVariant)
                }
            },
            confirmButton = { TextButton(onClick = { about = false }) { Text(stringResource(R.string.ad_about_ok)) } }
        )
    }
}

@Composable
internal fun AdReportDialog(choice: AdReportChoice, session: MessageSession) {
    AlertDialog(
        onDismissRequest = session::dismissAdReport,
        title = { Text(choice.title.ifBlank { stringResource(R.string.ad_report) }) },
        text = {
            Column {
                for (option in choice.options) {
                    Text(
                        option.text,
                        Modifier.fillMaxWidth().clickable { session.reportAd(option) }.padding(vertical = 12.dp),
                        style = MaterialTheme.typography.bodyLarge
                    )
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = session::dismissAdReport) { Text(stringResource(R.string.ad_report_cancel)) } }
    )
}

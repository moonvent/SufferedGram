package dev.tgclient.messages

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.tgclient.files.FileRepository

private val accentWidth = 3.dp
private val thumbnailSize = 56.dp

// A link preview under the message text: an accent bar, the site, title, a few lines of the
// description and the page's picture. Tapping it opens the link (through the external link warning).
@Composable
internal fun LinkPreviewCard(preview: WebPreview, width: Dp, foreground: Color, files: FileRepository) {
    val colors = MaterialTheme.colorScheme
    val uri = LocalUriHandler.current
    val open: () -> Unit = { preview.url?.let(uri::openUri) }
    val clickable = if (preview.url == null) Modifier else Modifier.clickable(onClick = open)
    val image = preview.image
    val innerWidth = width - accentWidth - 10.dp
    Row(
        Modifier.padding(vertical = 2.dp).height(IntrinsicSize.Min).clip(RoundedCornerShape(6.dp))
            .background(colors.primary.copy(alpha = 0.08f)).then(clickable)
    ) {
        Box(Modifier.width(accentWidth).fillMaxHeight().background(colors.primary))
        Column(Modifier.padding(start = 7.dp, end = 6.dp, top = 5.dp, bottom = 6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            if (image != null && preview.largeImage && preview.imageAbove) {
                MessageImage(image, innerWidth, files, modifier = Modifier.padding(bottom = 4.dp))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Top) {
                Column(Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    if (preview.site.isNotBlank()) {
                        Text(
                            preview.site, style = MaterialTheme.typography.labelLarge, color = colors.primary,
                            maxLines = 1, overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (preview.title.isNotBlank()) {
                        Text(
                            preview.title, style = MaterialTheme.typography.bodyMedium, color = foreground,
                            fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (preview.description.isNotBlank()) {
                        Text(
                            preview.description, style = MaterialTheme.typography.bodySmall, color = foreground,
                            maxLines = if (preview.largeImage) 4 else 3, overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                if (image != null && !preview.largeImage) {
                    MessageImage(image, thumbnailSize, files, ratio = 1f)
                }
            }
            if (image != null && preview.largeImage && !preview.imageAbove) {
                MessageImage(image, innerWidth, files, modifier = Modifier.padding(top = 4.dp))
            }
        }
    }
}

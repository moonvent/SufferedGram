package dev.tgclient.stars

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.tgclient.R
import dev.tgclient.files.FileRepository
import dev.tgclient.messages.LockedMedia
import dev.tgclient.messages.MessageImage
import dev.tgclient.td.TdException
import dev.tgclient.ui.grouped
import kotlinx.coroutines.launch

/** Starts buying the paid media of a message. */
internal val LocalBuyMedia = staticCompositionLocalOf<((Long) -> Unit)?> { null }

@Composable
internal fun starsText(count: Long): String =
    pluralStringResource(R.plurals.stars_count, count.coerceIn(0, 1_000_000).toInt(), count.grouped())

@Composable
private fun Balance(balance: Long?, affordable: Boolean) {
    if (balance != null) Text(stringResource(R.string.stars_balance, starsText(balance)))
    if (!affordable) Text(stringResource(R.string.stars_not_enough), color = MaterialTheme.colorScheme.error)
}

/** Asks before messages that cost Stars are sent. */
@Composable
internal fun StarsOfferDialog(offer: StarsOffer, onAnswer: (accept: Boolean, remember: Boolean) -> Unit) {
    var remembered by remember(offer) { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = { if (!offer.recording) onAnswer(false, false) },
        title = { Text(stringResource(if (offer.resend) R.string.stars_resend_title else R.string.stars_message_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(pluralStringResource(R.plurals.stars_message_text, offer.count, offer.count.grouped(), starsText(offer.total)))
                Balance(offer.balance, offer.affordable)
                if (offer.canRemember && offer.affordable) Row(
                    Modifier.fillMaxWidth().toggleable(remembered, role = Role.Checkbox) { remembered = it }.padding(vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(remembered, onCheckedChange = null)
                    Text(stringResource(R.string.stars_message_remember))
                }
            }
        },
        confirmButton = {
            TextButton(enabled = offer.affordable, onClick = { onAnswer(true, remembered) }) {
                Text(stringResource(R.string.stars_send, starsText(offer.total)))
            }
        },
        dismissButton = {
            TextButton(onClick = { onAnswer(false, false) }) {
                if (offer.recording) Text(stringResource(R.string.stars_discard_recording), color = MaterialTheme.colorScheme.error)
                else Text(stringResource(R.string.message_actions_cancel))
            }
        }
    )
}

/** Shows the price the server asks and pays it only after a tap on the button that names the price. */
@Composable
internal fun BuyMediaDialog(
    load: suspend () -> StarsForm?, pay: suspend (StarsForm) -> StarsPayment, onDismiss: () -> Unit
) {
    var form by remember { mutableStateOf<StarsForm?>(null) }
    var error by remember { mutableStateOf<Int?>(null) }
    var paying by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) {
        try {
            form = load()
            if (form == null) error = R.string.stars_other_payment
        } catch (_: TdException) {
            error = R.string.stars_form_failed
        }
    }
    val offer = form
    AlertDialog(
        onDismissRequest = { if (!paying) onDismiss() },
        title = { Text(stringResource(R.string.stars_unlock_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (offer != null) {
                    Text(stringResource(R.string.stars_unlock_text, starsText(offer.price)))
                    Balance(offer.balance, offer.affordable)
                }
                if (paying || offer == null && error == null) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                error?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            if (offer != null && error == null) TextButton(
                enabled = !paying && offer.affordable,
                onClick = {
                    if (!paying) {
                        paying = true
                        scope.launch {
                            val result = pay(offer)
                            paying = false
                            if (result == StarsPayment.Paid) onDismiss() else error = result.message
                        }
                    }
                }
            ) { Text(stringResource(R.string.stars_pay, starsText(offer.price))) }
        },
        dismissButton = {
            TextButton(enabled = !paying, onClick = onDismiss) { Text(stringResource(R.string.message_actions_cancel)) }
        }
    )
}

/** The blurred previews of media that is not paid for, with its price. */
@Composable
internal fun LockedMediaCard(media: LockedMedia, messageId: Long, width: Dp, files: FileRepository) {
    val buy = LocalBuyMedia.current
    val label = stringResource(R.string.stars_unlock, starsText(media.price))
    Box(
        Modifier.clip(MaterialTheme.shapes.small)
            .then(if (buy == null) Modifier else Modifier.clickable(onClickLabel = label, role = Role.Button) { buy(messageId) }),
        contentAlignment = Alignment.Center
    ) {
        MessageImage(media.preview, width, files, ratio = media.preview.aspectRatio.coerceIn(0.8f, 1.9f))
        Column(
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                Modifier.background(Color.Black.copy(alpha = 0.62f), CircleShape).padding(horizontal = 14.dp, vertical = 9.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(painterResource(R.drawable.ic_record_lock), null, Modifier.size(18.dp), tint = Color.White)
                Text(label, color = Color.White, style = MaterialTheme.typography.labelLarge)
            }
            if (media.label.isNotEmpty()) Text(
                media.label,
                Modifier.background(Color.Black.copy(alpha = 0.5f), CircleShape).padding(horizontal = 9.dp, vertical = 3.dp),
                color = Color.White, style = MaterialTheme.typography.labelSmall
            )
        }
    }
}

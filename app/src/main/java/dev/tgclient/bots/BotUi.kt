package dev.tgclient.bots

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.tgclient.R
import kotlinx.collections.immutable.ImmutableList
import org.drinkless.tdlib.TdApi

@Composable
internal fun InlineKeyboard(keyboard: InlineBotKeyboard, width: Dp, enabled: Boolean) {
    val actions = LocalBotActions.current ?: return
    Column(Modifier.widthIn(max = width), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        keyboard.rows.forEachIndexed { rowIndex, row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                row.forEachIndexed { column, button ->
                    val pending = actions.pending(keyboard.messageId, rowIndex, column)
                    KeyboardButton(button.label, Modifier.weight(1f), enabled, pending, button.type.corner()) {
                        actions.inline(keyboard.messageId, keyboard.botId, rowIndex, column, button.type)
                    }
                }
            }
        }
    }
}

@DrawableRes
private fun TdApi.InlineKeyboardButtonType.corner(): Int? = when (this) {
    is TdApi.InlineKeyboardButtonTypeUrl, is TdApi.InlineKeyboardButtonTypeLoginUrl -> R.drawable.ic_bot_external
    is TdApi.InlineKeyboardButtonTypeWebApp -> R.drawable.ic_bot_grid
    is TdApi.InlineKeyboardButtonTypeSwitchInline -> R.drawable.ic_message_forward
    else -> null
}

/** One row of buttons in the text of a post. Without [align] they share the whole width. [row] is unique in the message. */
@Composable
internal fun PostButtons(
    buttons: ImmutableList<PostButton>,
    align: Alignment.Horizontal?,
    width: Dp,
    messageId: Long,
    botId: Long?,
    row: Int,
    enabled: Boolean
) {
    val actions = LocalBotActions.current ?: return
    val gap = 4.dp
    Row(Modifier.width(width), if (align == null) Arrangement.spacedBy(gap) else Arrangement.spacedBy(gap, align)) {
        buttons.forEachIndexed { column, button ->
            // Rows below the message count from zero.
            val key = -1 - row
            KeyboardButton(
                button.label, Modifier.weight(1f, fill = align == null),
                enabled && button.type !is TdApi.InlineKeyboardButtonTypeDisabled,
                actions.pending(messageId, key, column), button.type.corner(), button.look
            ) { actions.inline(messageId, botId, key, column, button.type) }
        }
    }
}

@Composable
internal fun ReplyKeyboardPanel(
    keyboard: ReplyBotKeyboard, modifier: Modifier, actions: BotActions
) {
    LazyColumn(
        modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        items(keyboard.rows.size, key = { index -> "${keyboard.messageId}:$index" }) { index ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                keyboard.rows[index].forEach { button ->
                    KeyboardButton(button.label, Modifier.weight(1f)) { actions.reply(keyboard, button) }
                }
            }
        }
    }
}

@Composable
private fun KeyboardButton(
    label: String,
    modifier: Modifier,
    enabled: Boolean = true,
    pending: Boolean = false,
    @DrawableRes corner: Int? = null,
    look: ButtonLook = ButtonLook.Plain,
    onClick: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val (background, foreground) = when (look) {
        ButtonLook.Plain -> colors.secondaryContainer to colors.onSecondaryContainer
        ButtonLook.Accent -> colors.primary to colors.onPrimary
        ButtonLook.Danger -> colors.error to colors.onError
        ButtonLook.Link -> Color.Transparent to colors.primary
    }
    val content = if (enabled) foreground else foreground.copy(alpha = 0.6f)
    val insets = if (corner != null || pending) 18.dp else 8.dp
    Box(
        modifier.heightIn(min = 44.dp).clip(RoundedCornerShape(8.dp))
            .background(background)
            .clickable(enabled = enabled && !pending, role = Role.Button, onClick = onClick)
            .padding(vertical = 4.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            label, Modifier.padding(horizontal = insets), color = content,
            style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis
        )
        if (pending) {
            CircularProgressIndicator(Modifier.align(Alignment.TopEnd).padding(end = 4.dp).size(12.dp), color = content, strokeWidth = 2.dp)
        } else if (corner != null) {
            Icon(painterResource(corner), null, Modifier.align(Alignment.TopEnd).padding(end = 4.dp).size(12.dp),
                tint = content)
        }
    }
}

@Composable
internal fun BotCommandList(
    groups: List<BotCommandGroup>,
    showBotNames: Boolean,
    groupChat: Boolean,
    send: (String) -> Unit,
    insert: (String) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 224.dp).background(colors.surfaceContainer)) {
        groups.forEach { bot ->
            if (showBotNames) {
                item(key = "bot-${bot.userId}") {
                    Text(
                        bot.botName, Modifier.padding(start = 16.dp, top = 8.dp).semantics { heading() },
                        style = MaterialTheme.typography.labelMedium, color = colors.primary
                    )
                }
            }
            items(bot.commands.distinctBy(BotCommandEntry::name), key = { "${bot.userId}/${it.name}" }) { command ->
                val value = botCommandText(command.name, groupChat, bot.username)
                Column(
                    Modifier.fillMaxWidth().combinedClickable(
                        role = Role.Button, onClick = { send(value) }, onLongClick = { insert(value) }
                    ).padding(horizontal = 16.dp, vertical = 6.dp)
                ) {
                    Text("/${command.name}", style = MaterialTheme.typography.labelLarge)
                    if (command.description.isNotBlank()) {
                        Text(command.description, style = MaterialTheme.typography.bodyMedium, maxLines = 2,
                            overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

@Composable
internal fun BotStartButton(bot: PrivateBot, actions: BotActions) {
    Button(
        onClick = { actions.start(bot) }, enabled = !actions.starting,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)
    ) {
        Text(stringResource(if (bot.blocked) R.string.bot_restart else R.string.bot_start))
    }
}

@Composable
internal fun BotDialogs(actions: BotActions) {
    val dialog = actions.dialog ?: return
    val cancel: @Composable () -> Unit = {
        TextButton(onClick = actions::dismissDialog) { Text(stringResource(R.string.message_actions_cancel)) }
    }
    when (dialog) {
        is BotDialog.Alert -> AlertDialog(
            onDismissRequest = actions::dismissDialog, text = { Text(dialog.text) },
            confirmButton = { TextButton(onClick = actions::dismissDialog) { Text(stringResource(R.string.bot_ok)) } }
        )
        is BotDialog.Login -> {
            var allowWrite by remember(dialog) { mutableStateOf(false) }
            AlertDialog(
                onDismissRequest = actions::dismissDialog,
                title = { Text(stringResource(R.string.bot_login_question, dialog.domain, dialog.ownName)) },
                text = if (dialog.requestWriteAccess) {
                    {
                        Row(
                            Modifier.toggleable(allowWrite, role = Role.Checkbox) { allowWrite = it }.heightIn(min = 48.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(allowWrite, onCheckedChange = null)
                            Text(stringResource(R.string.bot_login_allow, dialog.botName))
                        }
                    }
                } else null,
                confirmButton = {
                    TextButton(onClick = { actions.confirmLogin(dialog, allowWrite) }) { Text(stringResource(R.string.bot_login)) }
                },
                dismissButton = cancel
            )
        }
        is BotDialog.Phone -> AlertDialog(
            onDismissRequest = actions::dismissDialog,
            title = { Text(stringResource(R.string.bot_share_phone_question, dialog.botName)) },
            confirmButton = {
                TextButton(onClick = { actions.confirmPhone(dialog) }) { Text(stringResource(R.string.bot_share_phone)) }
            },
            dismissButton = cancel
        )
    }
}

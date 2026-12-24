package dev.tgclient.settings

import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import dev.tgclient.R

internal enum class SettingsCategory(val title: Int) {
    Account(R.string.settings_category_account),
    Privacy(R.string.settings_category_privacy),
    Chats(R.string.settings_category_chats),
    Media(R.string.settings_category_media),
    Notifications(R.string.settings_category_notifications),
    Storage(R.string.settings_category_storage),
    Accessibility(R.string.accessibility_title),
    About(R.string.settings_category_about)
}

internal class SettingsEntry(
    val id: String,
    val category: SettingsCategory,
    val text: SettingsSearchText,
    val content: @Composable (SettingsLabels) -> Unit
)

@Immutable
internal data class SettingsLabels(val title: AnnotatedString, val summary: AnnotatedString?)

@Composable
internal fun setting(
    id: String,
    category: SettingsCategory,
    @StringRes title: Int,
    @StringRes keywords: Int,
    summary: String? = null,
    titleArgument: String? = null,
    content: (@Composable (SettingsLabels) -> Unit)? = null
): SettingsEntry {
    val label = if (titleArgument == null) stringResource(title) else stringResource(title, titleArgument)
    return SettingsEntry(
        id, category, SettingsSearchText(label, summary, stringResource(keywords)),
        content ?: { labels -> SettingRow(labels) }
    )
}

@Composable
internal fun switchSetting(
    id: String,
    category: SettingsCategory,
    @StringRes title: Int,
    @StringRes keywords: Int,
    checked: Boolean,
    summary: String? = null,
    onChange: (Boolean) -> Unit
): SettingsEntry = setting(id, category, title, keywords, summary) { labels ->
    SettingRow(
        labels,
        Modifier.toggleable(checked, role = Role.Switch, onValueChange = onChange),
        trailing = { Switch(checked, onCheckedChange = null, modifier = Modifier.clearAndSetSemantics {}) }
    )
}

@Composable
internal fun <T> choiceSetting(
    id: String,
    category: SettingsCategory,
    @StringRes title: Int,
    @StringRes keywords: Int,
    current: T,
    choices: List<T>,
    label: @Composable (T) -> String,
    preview: (@Composable () -> Unit)? = null,
    onChange: (T) -> Unit
): SettingsEntry = setting(id, category, title, keywords, label(current)) { labels ->
    var expanded by remember { mutableStateOf(false) }
    Box {
        SettingRow(
            labels,
            Modifier.clickable(role = Role.Button) { expanded = true },
            trailing = { Icon(painterResource(R.drawable.ic_down), null) },
            preview = preview
        )
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            for (choice in choices) {
                DropdownMenuItem(
                    text = { Text(label(choice)) },
                    trailingIcon = if (choice == current) {
                        { Icon(painterResource(R.drawable.ic_tick), null) }
                    } else null,
                    modifier = Modifier.semantics { selected = choice == current },
                    onClick = {
                        onChange(choice)
                        expanded = false
                    }
                )
            }
        }
    }
}

@Composable
internal fun ActionSettingRow(
    labels: SettingsLabels,
    destructive: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    SettingRow(
        labels,
        Modifier.clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        color = if (destructive) MaterialTheme.colorScheme.error else Color.Unspecified,
        trailing = { Icon(painterResource(R.drawable.ic_back), null, Modifier.rotate(180f)) }
    )
}

@Composable
internal fun SettingRow(
    labels: SettingsLabels,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    trailing: (@Composable () -> Unit)? = null,
    preview: (@Composable () -> Unit)? = null
) {
    ListItem(
        headlineContent = { Text(labels.title, color = color) },
        supportingContent = if (labels.summary != null || preview != null) {
            {
                Column {
                    labels.summary?.let { Text(it, maxLines = 1 + it.count { c -> c == '\n' }, overflow = TextOverflow.Ellipsis) }
                    preview?.invoke()
                }
            }
        } else null,
        trailingContent = trailing,
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = modifier.semantics(mergeDescendants = true) {}
    )
}

package dev.tgclient.settings

import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.tgclient.BuildConfig
import dev.tgclient.R
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private data class LicenseEntry(
    @param:StringRes val title: Int,
    @param:StringRes val note: Int,
    @param:StringRes val license: Int,
    val file: String
)

private val licenseEntries = listOf(
    LicenseEntry(R.string.app_name, R.string.licenses_app_note, R.string.licenses_mit, "MIT-SufferedGram.txt"),
    LicenseEntry(R.string.licenses_tdlib_title, R.string.licenses_tdlib_note, R.string.licenses_bsl, "BSL-1.0.txt"),
    LicenseEntry(R.string.licenses_sqlcipher_title, R.string.licenses_sqlcipher_note, R.string.licenses_bsd, "BSD-SQLCipher.txt"),
    LicenseEntry(R.string.licenses_libraries_title, R.string.licenses_libraries_note, R.string.licenses_apache, "Apache-2.0.txt"),
    LicenseEntry(ReadingFont.Atkinson.label, R.string.licenses_font_note, R.string.licenses_ofl, "OFL-Atkinson.txt"),
    LicenseEntry(ReadingFont.OpenDyslexic.label, R.string.licenses_font_note, R.string.licenses_ofl, "OFL-OpenDyslexic.txt")
) + if (BuildConfig.CALL_AUDIO_PACKAGED) {
    listOf(
        LicenseEntry(R.string.licenses_tgcalls_title, R.string.licenses_tgcalls_note,
            R.string.licenses_lgpl3, "LGPL-3.0-tgcalls.txt"),
        LicenseEntry(R.string.licenses_call_audio_deps_title, R.string.licenses_call_audio_deps_note,
            R.string.licenses_call_audio_deps_terms, "Call-audio-dependencies.txt")
    )
} else {
    emptyList()
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LicensesScreen(onBack: () -> Unit) {
    Scaffold(topBar = {
        TopAppBar(
            title = { Text(stringResource(R.string.accessibility_licenses), Modifier.semantics { heading() }) },
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(painterResource(R.drawable.ic_back), stringResource(R.string.back))
                }
            }
        )
    }) { insets ->
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 16.dp, end = 16.dp, top = insets.calculateTopPadding() + 4.dp,
                bottom = insets.calculateBottomPadding() + 16.dp
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                Text(
                    stringResource(R.string.licenses_intro),
                    Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            items(licenseEntries, key = { it.file }) { LicenseCard(it) }
        }
    }
}

// Each license is its own outlined card, collapsed to its name, so where one ends and the next begins is plain.
@Composable
private fun LicenseCard(entry: LicenseEntry) {
    var open by rememberSaveable(entry.file) { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    OutlinedCard(Modifier.fillMaxWidth(), border = BorderStroke(1.dp, colors.outlineVariant)) {
        Column(Modifier.padding(16.dp)) {
            Text(stringResource(entry.title), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(2.dp))
            Text(stringResource(entry.license), style = MaterialTheme.typography.labelLarge, color = colors.primary)
            Spacer(Modifier.height(6.dp))
            Text(stringResource(entry.note), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
        }
        HorizontalDivider(color = colors.outlineVariant)
        Row(
            Modifier.fillMaxWidth().clickable(role = Role.Button) { open = !open }.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                stringResource(if (open) R.string.licenses_hide else R.string.licenses_show),
                Modifier.weight(1f), style = MaterialTheme.typography.labelLarge
            )
            Icon(painterResource(R.drawable.ic_down), null, Modifier.rotate(if (open) 180f else 0f))
        }
        if (open) {
            HorizontalDivider(color = colors.outlineVariant)
            LicenseText(entry.file)
        }
    }
}

@Composable
private fun LicenseText(file: String) {
    val assets = LocalContext.current.assets
    val error = stringResource(R.string.accessibility_license_error)
    val text by produceState<String?>(null, file) {
        value = withContext(Dispatchers.IO) {
            try {
                assets.open("licenses/$file").bufferedReader().use { it.readText() }.reflowed()
            } catch (_: IOException) {
                error
            }
        }
    }
    Text(
        text.orEmpty(), Modifier.padding(16.dp),
        style = MaterialTheme.typography.bodySmall
    )
}

// The files wrap at 80 columns; joining each paragraph's lines lets the text wrap to the screen instead.
internal fun String.reflowed(): String =
    replace("\r\n", "\n").split(Regex("\n[ \t]*\n")).joinToString("\n\n") { paragraph ->
        paragraph.lines().joinToString(" ") { it.trim() }.trim()
    }.trim()

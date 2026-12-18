package dev.tgclient.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.tgclient.R
import dev.tgclient.ui.ReadingScale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AccessibilityScreen(preferences: SettingsPreferences, onBack: () -> Unit) {
    val options by preferences.accessibility.collectAsStateWithLifecycle()
    var licenses by rememberSaveable { mutableStateOf(false) }
    val navigateBack = { if (licenses) licenses = false else onBack() }
    BackHandler(onBack = navigateBack)
    val title = if (licenses) R.string.accessibility_licenses else R.string.accessibility_title
    val optionsScroll = rememberScrollState()
    val licensesScroll = rememberScrollState()
    Scaffold(topBar = {
        TopAppBar(
            title = { Text(stringResource(title), Modifier.semantics { heading() }) },
            navigationIcon = {
                IconButton(onClick = navigateBack) {
                    Icon(painterResource(R.drawable.ic_back), stringResource(R.string.back))
                }
            }
        )
    }) { insets ->
        Column(Modifier.fillMaxSize().padding(insets).verticalScroll(if (licenses) licensesScroll else optionsScroll)) {
            if (licenses) {
                FontLicenses()
            } else {
                val current = options ?: return@Column
                ChoiceSetting(
                    R.string.accessibility_font, current.font, ReadingFont.entries, { stringResource(it.label) },
                    { preferences.setAccessibility(current.copy(font = it)) }
                )
                ReadingScale {
                    Text(
                        stringResource(R.string.accessibility_font_preview),
                        Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                        style = MaterialTheme.typography.bodyLarge
                    )
                }
                ChoiceSetting(
                    R.string.accessibility_text_size, current.textScale, textScales,
                    { stringResource(R.string.accessibility_percent, it) },
                    { preferences.setAccessibility(current.copy(textScale = it)) }
                )
                SettingsSwitch(R.string.accessibility_spacing, current.spacing) {
                    preferences.setAccessibility(current.copy(spacing = it))
                }
                SettingsSwitch(
                    R.string.accessibility_reduce_motion, current.reduceMotion,
                    supporting = R.string.accessibility_system_motion.takeIf { LocalSystemReduceMotion.current }
                ) {
                    preferences.setAccessibility(current.copy(reduceMotion = it))
                }
                ChoiceSetting(
                    R.string.accessibility_palette, current.palette, ColourPalette.entries, { stringResource(it.label) },
                    { preferences.setAccessibility(current.copy(palette = it)) }
                )
                SettingsSwitch(R.string.accessibility_haptics, current.haptics) {
                    preferences.setAccessibility(current.copy(haptics = it))
                }
                ListItem(
                    headlineContent = { Text(stringResource(R.string.accessibility_licenses)) },
                    modifier = Modifier.clickable { licenses = true }
                )
            }
        }
    }
}

@Composable
private fun FontLicenses() {
    val assets = LocalContext.current.assets
    val error = stringResource(R.string.accessibility_license_error)
    val licenses by produceState(emptyList<String>(), assets, error) {
        value = withContext(Dispatchers.IO) {
            listOf("OFL-Atkinson.txt", "OFL-OpenDyslexic.txt").map { file ->
                try {
                    assets.open("licenses/$file").bufferedReader().use { it.readText() }
                } catch (_: IOException) {
                    error
                }
            }
        }
    }
    licenses.forEachIndexed { index, license ->
        val font = if (index == 0) ReadingFont.Atkinson else ReadingFont.OpenDyslexic
        Text(
            stringResource(font.label), Modifier.padding(16.dp).semantics { heading() },
            style = MaterialTheme.typography.titleLarge
        )
        Text(license, Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
    }
}

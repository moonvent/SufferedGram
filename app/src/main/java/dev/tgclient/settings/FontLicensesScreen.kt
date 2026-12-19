package dev.tgclient.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.tgclient.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FontLicensesScreen(onBack: () -> Unit) {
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
        Column(Modifier.fillMaxSize().padding(insets).verticalScroll(rememberScrollState())) {
            FontLicenses()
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

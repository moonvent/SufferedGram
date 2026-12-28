package dev.tgclient.messages

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dev.tgclient.R
import dev.tgclient.profile.ProfileTopBar
import dev.tgclient.ui.GeoPoint
import dev.tgclient.ui.grouped
import dev.tgclient.ui.moved
import dev.tgclient.ui.onMap
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

/** What the server draws. */
private val mapZooms = 13.0..20.0
private val mapSides = 16..1024
private val ownBlue = Color(0xFF1A73E8)

private class ShownMap(val request: MapRequest, val image: ImageBitmap)

/** Sends the point under the pin: the phone's own place, or one that the map was moved to. */
@Composable
internal fun LocationPicker(session: MessageSession, state: ComposerState, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val owner = LocalLifecycleOwner.current
    var granted by remember { mutableStateOf(context.canLocate()) }
    var enabled by remember { mutableStateOf(context.locationEnabled()) }
    // Android does not ask again after a second refusal, only its settings help then.
    var refusedForGood by remember { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        granted = context.canLocate()
        refusedForGood = !granted && activity?.shouldShowRequestPermissionRationale(Manifest.permission.ACCESS_COARSE_LOCATION) == false
    }
    LaunchedEffect(Unit) { if (!granted) permission.launch(locationPermissions) }
    LifecycleResumeEffect(Unit) {
        granted = context.canLocate()
        enabled = context.locationEnabled()
        onPauseOrDispose {}
    }

    var own by remember { mutableStateOf<PhoneLocation?>(null) }
    var center by remember { mutableStateOf<GeoPoint?>(null) }
    var zoom by remember { mutableDoubleStateOf(16.0) }
    var chosenByHand by remember { mutableStateOf(false) }
    var slow by remember { mutableStateOf(false) }
    if (granted && enabled) LaunchedEffect(owner) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            phoneLocations(context).collect {
                own = it
                if (!chosenByHand) center = it.point
            }
        }
    }
    LaunchedEffect(granted, enabled, own == null) {
        slow = false
        if (granted && enabled && own == null) {
            delay(15_000)
            slow = true
        }
    }

    var submittingAt by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(state.sending, state.accepted, state.sendError, submittingAt) {
        val accepted = submittingAt ?: return@LaunchedEffect
        if (state.accepted > accepted) onDismiss()
        else if (!state.sending && state.sendError != null) submittingAt = null
    }

    Dialog(onDismiss, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Scaffold(topBar = { ProfileTopBar(stringResource(R.string.location), onDismiss) }) { insets ->
            Column(Modifier.fillMaxSize().padding(insets)) {
                Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                    val point = center
                    if (point != null) {
                        PickerMap(session.maps, point, zoom, own?.point) { dx, dy, pinch ->
                            // Reads the state itself: several moves can come before the next composition.
                            zoom = (zoom + log2(pinch)).coerceIn(mapZooms)
                            if (dx != 0.0 || dy != 0.0) {
                                chosenByHand = true
                                center = center?.moved(-dx, -dy, zoom)
                            }
                        }
                        Column(
                            Modifier.align(Alignment.BottomEnd).padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            SmallFloatingActionButton(onClick = { zoom = (zoom + 1).coerceIn(mapZooms) }) {
                                Icon(painterResource(R.drawable.ic_add), stringResource(R.string.location_zoom_in))
                            }
                            SmallFloatingActionButton(onClick = { zoom = (zoom - 1).coerceIn(mapZooms) }) {
                                Icon(painterResource(R.drawable.ic_remove), stringResource(R.string.location_zoom_out))
                            }
                            SmallFloatingActionButton(onClick = {
                                chosenByHand = false
                                own?.let { center = it.point }
                            }) { Icon(painterResource(R.drawable.ic_my_location), stringResource(R.string.location_mine)) }
                        }
                    } else when {
                        !granted -> LocationNotice(R.string.location_permission, R.string.location_allow) {
                            if (refusedForGood) context.startActivity(Intent(
                                Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)
                            )) else permission.launch(locationPermissions)
                        }
                        !enabled -> LocationNotice(R.string.location_off, R.string.location_turn_on) {
                            context.startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
                        }
                        else -> Column(
                            Modifier.padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(16.dp)
                        ) {
                            CircularProgressIndicator()
                            Text(
                                stringResource(if (slow) R.string.location_slow else R.string.location_searching),
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                }
                center?.let { point ->
                    val accuracy = own?.accuracy?.takeIf { !chosenByHand } ?: 0f
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                stringResource(if (chosenByHand) R.string.location_chosen else R.string.location_own),
                                style = MaterialTheme.typography.titleMedium
                            )
                            val shown = if (accuracy >= 1f)
                                stringResource(R.string.location_accuracy, point.text, accuracy.roundToInt().grouped())
                            else point.text
                            Text(
                                shown, style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            state.sendError?.takeIf { submittingAt == null }?.let {
                                Text(stringResource(R.string.location_send_error), color = MaterialTheme.colorScheme.error)
                            }
                        }
                        SendOptionsButton(!state.sending && state.allowed, state.whenOnline) { mode ->
                            submittingAt = state.accepted
                            session.outbox.sendLocation(point, accuracy, mode)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LocationNotice(text: Int, action: Int, onAction: () -> Unit) {
    Column(
        Modifier.padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text(stringResource(text), textAlign = TextAlign.Center)
        Button(onClick = onAction) { Text(stringResource(action)) }
    }
}

/** A map made of single pictures: the last one moves and stretches with the fingers until the next one is here. */
@Composable
private fun PickerMap(
    maps: MapPictures, center: GeoPoint, zoom: Double, own: GeoPoint?, onMove: (dx: Double, dy: Double, pinch: Double) -> Unit
) {
    val description = stringResource(R.string.location_map)
    BoxWithConstraints(
        Modifier.fillMaxSize().clipToBounds().background(MaterialTheme.colorScheme.surfaceVariant)
            .semantics { contentDescription = description }
    ) {
        val density = LocalDensity.current.density
        val drawnZoom = zoom.roundToInt()
        val stretch = 2.0.pow(zoom - drawnZoom)
        val request = MapRequest(
            center, drawnZoom, (maxWidth.value / stretch).roundToInt().coerceIn(mapSides),
            (maxHeight.value / stretch).roundToInt().coerceIn(mapSides)
        )
        var shown by remember { mutableStateOf<ShownMap?>(null) }
        var failed by remember { mutableStateOf(false) }
        LaunchedEffect(request) {
            // Not while the fingers are still moving.
            if (shown != null) delay(150)
            val image = maps.picture(request)
            failed = image == null
            if (image != null) shown = ShownMap(request, image)
        }
        val move by rememberUpdatedState(onMove)
        Canvas(Modifier.fillMaxSize().pointerInput(density) {
            detectTransformGestures { _, pan, pinch, _ ->
                move(pan.x.toDouble() / density, pan.y.toDouble() / density, pinch.toDouble())
            }
        }) {
            val middle = center.onMap(zoom)
            fun onScreen(point: GeoPoint) = point.onMap(zoom).let {
                Offset(size.width / 2 + ((it.x - middle.x) * density).toFloat(), size.height / 2 + ((it.y - middle.y) * density).toFloat())
            }
            shown?.let { map ->
                val unit = density * 2.0.pow(zoom - map.request.zoom)
                val width = map.request.width * unit
                val height = map.request.height * unit
                val at = onScreen(map.request.center)
                drawImage(
                    map.image, dstOffset = IntOffset((at.x - width / 2).roundToInt(), (at.y - height / 2).roundToInt()),
                    dstSize = IntSize(width.roundToInt(), height.roundToInt()), filterQuality = FilterQuality.Medium
                )
            }
            own?.let {
                drawCircle(Color.White, 9.dp.toPx(), onScreen(it))
                drawCircle(ownBlue, 6.dp.toPx(), onScreen(it))
            }
        }
        MapPin(pinRed, 48.dp)
        if (shown == null) {
            if (failed) Text(
                stringResource(R.string.location_map_error), Modifier.align(Alignment.TopCenter).padding(24.dp),
                textAlign = TextAlign.Center
            ) else CircularProgressIndicator(Modifier.align(Alignment.TopCenter).padding(24.dp).size(28.dp))
        }
    }
}

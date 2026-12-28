package dev.tgclient.messages

import android.graphics.BitmapFactory
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import dev.tgclient.R
import dev.tgclient.archive.ArchiveContent
import dev.tgclient.files.FileRepository
import dev.tgclient.files.coilMediaData
import dev.tgclient.td.TdException
import dev.tgclient.ui.ClockFormat
import dev.tgclient.ui.GeoPoint
import dev.tgclient.ui.openInMaps
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.drinkless.tdlib.TdApi

internal val pinRed = Color(0xFFD93025)
private val liveBlue = Color(0xFF1A73E8)

/** A live location is shared without an end when its period is this long. */
private const val ENDLESS = Int.MAX_VALUE

@Immutable
internal data class MessagePlace(
    val point: GeoPoint, val name: String = "", val address: String = "", val live: LivePlace? = null
)

/** The place moves with the sender for [period] seconds after the message, unless it was [stopped]. */
@Immutable
internal data class LivePlace(val period: Int, val stopped: Boolean) {
    /** Seconds until the end, null when there is none. */
    fun remaining(sentAt: Int, now: Long): Long? = when {
        stopped -> 0
        period == ENDLESS -> null
        else -> (sentAt.toLong() + period - now).coerceAtLeast(0)
    }
}

internal fun TdApi.Location.toGeoPoint() = GeoPoint(latitude, longitude)

internal fun TdApi.MessageContent.place(): MessagePlace? = when (this) {
    is TdApi.MessageLocation -> MessagePlace(location.toGeoPoint())
    is TdApi.MessageVenue -> MessagePlace(venue.location.toGeoPoint(), venue.title.orEmpty(), venue.address.orEmpty())
    is TdApi.MessageLiveLocation ->
        MessagePlace(location.location.toGeoPoint(), live = LivePlace(location.livePeriod, stopped = expiresIn == 0))
    else -> null
}

private val placeKinds = setOf(TdApi.MessageLocation.CONSTRUCTOR, TdApi.MessageVenue.CONSTRUCTOR)
private val archivedPoint = Regex("""^(?:(.*) \()?(-?\d+\.\d+), (-?\d+\.\d+)\)?$""", RegexOption.DOT_MATCHES_ALL)

/** The place kept in the archive as a readable title: "Name, address (latitude, longitude)". */
internal fun ArchiveContent.place(): MessagePlace? {
    if (kind !in placeKinds) return null
    val (name, latitude, longitude) = archivedPoint.matchEntire(title)?.destructured ?: return null
    return MessagePlace(GeoPoint(latitude.toDouble(), longitude.toDouble()), name)
}

/** [width] and [height] are in dp, the picture has twice as many pixels unless it is [coarse]. */
internal data class MapRequest(val center: GeoPoint, val zoom: Int, val width: Int, val height: Int, val coarse: Boolean = false)

/** Pictures of maps, which the server makes. */
internal class MapPictures(chat: OpenChat) : OpenChatPart(chat) {
    private val ids = ConcurrentHashMap<MapRequest, Int>()

    fun known(request: MapRequest): Int? = ids[request]

    suspend fun fileId(request: MapRequest): Int? = known(request) ?: try {
        val file = client.send(TdApi.GetMapThumbnailFile(
            TdApi.Location(request.center.latitude, request.center.longitude, 0.0), request.zoom,
            request.width, request.height, if (request.coarse) 1 else 2, chatId
        ))
        files.track(file)
        file.id.also { ids[request] = it }
    } catch (_: TdException) {
        null
    }

    /** The server refuses pictures over a megabyte, so a big one that fails is asked for once more with fewer pixels. */
    suspend fun picture(request: MapRequest): ImageBitmap? =
        load(request) ?: if (request.coarse) null else load(request.copy(coarse = true))

    private suspend fun load(request: MapRequest): ImageBitmap? {
        val path = try {
            files.loadForExport(fileId(request) ?: return null)
        } catch (_: TdException) {
            null
        } ?: return null
        return withContext(Dispatchers.IO) { BitmapFactory.decodeFile(File(path).path)?.asImageBitmap() }
    }
}

/** A pin whose tip is in the middle of the box. */
@Composable
internal fun BoxScope.MapPin(tint: Color, size: Dp = 40.dp) {
    val place = painterResource(R.drawable.ic_profile_place)
    // The tip is at 22 of the 24 units of the icon.
    val lift = Modifier.align(Alignment.Center).offset(y = size * (-10f / 24f))
    Icon(place, null, lift.size(size + 4.dp), tint = Color.White)
    Icon(place, null, lift.size(size), tint = tint)
}

@Composable
internal fun PlaceCard(
    place: MessagePlace, sentAt: Int, maps: MapPictures, files: FileRepository, width: Dp, foreground: Color,
    onMenu: (() -> Unit)?
) {
    val context = LocalContext.current
    val live = place.live
    // The label changes when the time is over, without any news from the server.
    val remaining by produceState(live?.remaining(sentAt, now()), live, sentAt) {
        value = live?.remaining(sentAt, now())
        val left = value ?: return@produceState
        if (left > 0) {
            delay(left * 1000)
            value = 0
        }
    }
    val ended = live != null && remaining == 0L
    val description = stringResource(R.string.location)
    Column(Modifier.width(minOf(width, 360.dp)), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Box(
            Modifier.width(minOf(width, 360.dp)).aspectRatio(CARD_WIDTH.toFloat() / CARD_HEIGHT).clip(RoundedCornerShape(10.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant).semantics { contentDescription = description }
                .combinedClickable(
                    onClickLabel = stringResource(R.string.rich_open_map),
                    onLongClickLabel = stringResource(R.string.message_select), onLongClick = onMenu
                ) { context.openInMaps(place.point, place.name) }
        ) {
            MapPicture(MapRequest(place.point, 16, CARD_WIDTH, CARD_HEIGHT), maps, files)
            MapPin(when {
                ended -> Color.Gray
                live != null -> liveBlue
                else -> pinRed
            })
        }
        if (place.name.isNotBlank()) Text(
            place.name, color = foreground, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium,
            maxLines = 3, overflow = TextOverflow.Ellipsis
        )
        if (place.address.isNotBlank()) Text(
            place.address, color = foreground.copy(alpha = 0.8f), style = MaterialTheme.typography.bodyMedium,
            maxLines = 3, overflow = TextOverflow.Ellipsis
        )
        if (live != null) {
            Text(stringResource(R.string.content_live_location), color = foreground, fontWeight = FontWeight.Medium)
            val left = remaining
            Text(
                when {
                    ended -> stringResource(R.string.location_live_ended)
                    left == null -> stringResource(R.string.location_live_endless)
                    else -> stringResource(R.string.location_live_until, liveEnd(sentAt.toLong() + live.period))
                },
                color = foreground.copy(alpha = 0.8f), style = MaterialTheme.typography.bodyMedium
            )
        }
    }
}

private const val CARD_WIDTH = 320
private const val CARD_HEIGHT = 170

private fun now() = System.currentTimeMillis() / 1000

@Composable
private fun liveEnd(second: Long): String {
    val locale = LocalContext.current.resources.configuration.locales[0]
    return remember(second, locale) {
        ClockFormat.timeFormatter(locale).format(Instant.ofEpochSecond(second).atZone(ZoneId.systemDefault()))
    }
}

@Composable
private fun MapPicture(request: MapRequest, maps: MapPictures, files: FileRepository) {
    val fileId by produceState(maps.known(request), request) { value = maps.fileId(request) }
    // A live location moves: the earlier map stays until the next one is here.
    var shown by remember { mutableStateOf<String?>(null) }
    fileId?.let { id ->
        val path by remember(files, id) { files.localPath(id) }.collectAsStateWithLifecycle()
        val current = path
        if (current == null) LaunchedEffect(files, id) { files.loadVisible(id) }
        else LaunchedEffect(current) { shown = current }
        (current ?: shown)?.let {
            AsyncImage(it.coilMediaData(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        }
    }
}

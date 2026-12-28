package dev.tgclient.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.runtime.Immutable
import dev.tgclient.R
import java.util.Locale
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sin

/** The edge of the square world map. */
private const val MAX_LATITUDE = 85.05112878
private const val TILE = 256.0

@Immutable
internal data class GeoPoint(val latitude: Double, val longitude: Double) {
    /** Six decimals are about ten centimetres. */
    val text: String get() = String.format(Locale.ROOT, "%.6f, %.6f", latitude, longitude)
}

/** A place on the flat map of the whole world, in units that are one dp when the map is shown at its own zoom. */
internal data class MapOffset(val x: Double, val y: Double)

private fun mapSize(zoom: Double) = TILE * 2.0.pow(zoom)

internal fun GeoPoint.onMap(zoom: Double): MapOffset {
    val size = mapSize(zoom)
    val sine = sin(latitude.coerceIn(-MAX_LATITUDE, MAX_LATITUDE) * PI / 180)
    return MapOffset((longitude + 180) / 360 * size, (0.5 - ln((1 + sine) / (1 - sine)) / (4 * PI)) * size)
}

internal fun MapOffset.toGeoPoint(zoom: Double): GeoPoint {
    val size = mapSize(zoom)
    val latitude = 360 / PI * atan(exp((0.5 - y / size) * 2 * PI)) - 90
    // Going on past the date line leads to the other side.
    val longitude = ((x / size) % 1 + 1) % 1 * 360 - 180
    return GeoPoint(latitude.coerceIn(-MAX_LATITUDE, MAX_LATITUDE), longitude)
}

/** The point that is [dx] to the right and [dy] below on the map. */
internal fun GeoPoint.moved(dx: Double, dy: Double, zoom: Double): GeoPoint =
    onMap(zoom).let { MapOffset(it.x + dx, it.y + dy) }.toGeoPoint(zoom)

internal fun geoUri(point: GeoPoint, label: String, encode: (String) -> String): String {
    val coordinates = String.format(Locale.ROOT, "%.6f,%.6f", point.latitude, point.longitude)
    // Parentheses would end the label early.
    val name = label.filterNot { it == '(' || it == ')' }.trim()
    return "geo:$coordinates?q=$coordinates" + if (name.isEmpty()) "" else "(${encode(name)})"
}

/** Shows the point in the maps app of the phone. */
internal fun Context.openInMaps(point: GeoPoint, label: String = "") {
    try {
        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(geoUri(point, label, Uri::encode))))
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(this, R.string.rich_no_map_app, Toast.LENGTH_SHORT).show()
    }
}

package dev.tgclient.messages

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.location.LocationRequest
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import dev.tgclient.ui.GeoPoint
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

/** Where the phone is, and how many metres that may be wrong. */
internal data class PhoneLocation(val point: GeoPoint, val accuracy: Float)

internal val locationPermissions = arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)

/** An approximate location is enough to begin with: the point can be moved by hand. */
internal fun Context.canLocate(): Boolean =
    locationPermissions.any { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

internal fun Context.locationEnabled(): Boolean = getSystemService(LocationManager::class.java)?.isLocationEnabled == true

private const val RECENT_NANOS = 5 * 60 * 1_000_000_000L

/** The last known place if it is recent, then new ones while somebody collects. Needs [canLocate]. */
internal fun phoneLocations(context: Context): Flow<PhoneLocation> = callbackFlow {
    val manager = context.getSystemService(LocationManager::class.java)
    val listener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            trySend(location.toPhoneLocation())
        }
        // Without these an older Android crashes when a provider is switched.
        override fun onProviderEnabled(provider: String) = Unit
        override fun onProviderDisabled(provider: String) = Unit
        @Deprecated("Deprecated in Java")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
    }
    try {
        val available = manager.allProviders
        val providers = if (LocationManager.FUSED_PROVIDER in available) listOf(LocationManager.FUSED_PROVIDER)
            else listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER).filter { it in available }
        available.mapNotNull(manager::getLastKnownLocation)
            .filter { SystemClock.elapsedRealtimeNanos() - it.elapsedRealtimeNanos < RECENT_NANOS }
            .maxByOrNull { it.elapsedRealtimeNanos }?.let { trySend(it.toPhoneLocation()) }
        val request = LocationRequest.Builder(1000).setQuality(LocationRequest.QUALITY_HIGH_ACCURACY).build()
        for (provider in providers) manager.requestLocationUpdates(provider, request, context.mainExecutor, listener)
    } catch (refused: SecurityException) {
        Log.d("TgLocation", "The permission is gone", refused)
    }
    awaitClose { manager.removeUpdates(listener) }
}

private fun Location.toPhoneLocation() = PhoneLocation(GeoPoint(latitude, longitude), if (hasAccuracy()) accuracy else 0f)

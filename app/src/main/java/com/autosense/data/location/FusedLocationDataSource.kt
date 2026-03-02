package com.autosense.data.location

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.os.Looper
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.Granularity
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.Priority
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Raw location data source wrapping Fused Location Provider.
 *
 * ─────────────────────────────────────────────────────────────
 * FusedLocationProvider vs. Raw GPS (LocationManager + GPS_PROVIDER)
 * ─────────────────────────────────────────────────────────────
 * FusedLocationProvider (chosen):
 *   ✓ Automatic sensor fusion: GPS + WiFi + Cell towers → better accuracy in urban canyons
 *   ✓ Batching + power management handled by Google Play Services
 *   ✓ Exponential back-off when stationary (saves battery)
 *   ✗ Requires Google Play Services (not available on all Android Box builds)
 *   ✗ Can't access raw NMEA sentences (GNSS metadata, satellite count)
 *
 * Raw GPS (LocationManager, fallback for AOSP / GMS-less boards):
 *   ✓ Works on any Android build, including AOSP automotive images
 *   ✓ NMEA access: can check SNR, HDOP, satellite count for quality filtering
 *   ✗ No sensor fusion — weaker in tunnels / urban canyons
 *   ✗ Manual power management required
 *
 * Production strategy: try FLP, fall back to LocationManager if Play Services unavailable.
 * ─────────────────────────────────────────────────────────────
 *
 * ─────────────────────────────────────────────────────────────
 * callbackFlow  vs. suspendCancellableCoroutine
 * ─────────────────────────────────────────────────────────────
 * callbackFlow is used here because FLP emits MULTIPLE location updates over time.
 * suspendCancellableCoroutine is for ONE-SHOT async results (e.g., lastKnownLocation).
 * ─────────────────────────────────────────────────────────────
 */
@Singleton
class FusedLocationDataSource @Inject constructor(
    @ApplicationContext private val context: Context,
    private val fusedLocationClient: FusedLocationProviderClient,
) {
    companion object {
        /**
         * 1-second interval chosen for automotive speed display (HMI refresh rate ~1Hz).
         * Shorter (500ms) would improve smoothness but double battery draw — not justified
         * for threshold-based alerts. Adjust to 500ms if building a live speedometer dial.
         */
        private const val LOCATION_INTERVAL_MS = 1_000L
        private const val FASTEST_INTERVAL_MS = 500L

        /**
         * PRIORITY_HIGH_ACCURACY: forces GPS hardware on, disables WiFi/cell-only fallback.
         * This is correct for moving vehicles — WiFi location jumping at 80 km/h is useless.
         *
         * Trade-off: Higher battery drain vs. PRIORITY_BALANCED_POWER_ACCURACY.
         * Acceptable for a car application where the device is usually charging.
         */
        private val LOCATION_REQUEST = LocationRequest.Builder(
            Priority.PRIORITY_HIGH_ACCURACY,
            LOCATION_INTERVAL_MS,
        ).apply {
            setMinUpdateIntervalMillis(FASTEST_INTERVAL_MS)
            // GRANULARITY_FINE: exact GPS coordinates, required for accurate speed via Doppler
            setGranularity(Granularity.GRANULARITY_FINE)
            // Don't block the first fix waiting for high accuracy — emit immediately
            setWaitForAccurateLocation(false)
        }.build()
    }

    /**
     * Cold flow: starts GPS updates on collection, cleans up on cancellation.
     * awaitClose guarantees removeLocationUpdates is always called — no GPS leak.
     *
     * trySend (not send): LocationCallback runs on MainLooper but the Flow consumer
     * may be slow. trySend is non-blocking; overflow is handled by the downstream buffer.
     */
    @SuppressLint("MissingPermission")  // Permission checked by ViewModel before collecting
    fun observeLocations(): Flow<Location> = callbackFlow {
        val callback = object : LocationCallback() {
            override fun onLocationResult(result: LocationResult) {
                result.lastLocation?.let { trySend(it) }
            }
        }

        fusedLocationClient.requestLocationUpdates(
            LOCATION_REQUEST,
            callback,
            Looper.getMainLooper(),
        ).addOnFailureListener { e -> close(e) }

        awaitClose {
            fusedLocationClient.removeLocationUpdates(callback)
        }
    }.flowOn(Dispatchers.IO)

    @SuppressLint("MissingPermission")
    suspend fun getLastKnownLocation(): Location? =
        fusedLocationClient.lastLocation.await()
}

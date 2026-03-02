package com.autosense.data.repository

import com.autosense.data.location.FusedLocationDataSource
import com.autosense.data.location.SpeedCalculator
import com.autosense.domain.model.LocationData
import com.autosense.domain.repository.LocationRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.shareIn
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Bridges the raw Location data source to the domain's LocationRepository contract.
 * Also applies speed smoothing here (data concern, not domain concern).
 *
 * ─────────────────────────────────────────────────────────────
 * shareIn vs. stateIn — Key Flow multicast decision
 * ─────────────────────────────────────────────────────────────
 * Both convert a cold Flow to a hot shared Flow that multiple collectors
 * can subscribe to WITHOUT re-starting the upstream (no duplicate GPS subscriptions).
 *
 * shareIn (chosen):
 *   - No initial/default value required
 *   - New collectors only receive updates from the moment they subscribe
 *   - replay=1: late subscribers get the last location immediately (avoids blank speedometer on start)
 *
 * stateIn:
 *   - Requires an initial value — awkward for GPS (no location yet)
 *   - Always replays the latest value to new subscribers (same as replay=1 shareIn)
 *   - Better for "current state" semantics (e.g., UI that always needs A value)
 *
 * Verdict: shareIn with replay=1 gives us stateIn's late-subscriber benefit
 * without forcing a fake initial LocationData.
 *
 * ─────────────────────────────────────────────────────────────
 * WhileSubscribed(5_000) — SharingStarted strategy
 * ─────────────────────────────────────────────────────────────
 * GPS updates stop 5 seconds after the last subscriber drops.
 * This covers screen rotation / config changes (ViewModel survives, but
 * the UI collector drops briefly). Without the 5s grace, GPS would restart
 * on every rotation — wasting battery and causing a 1-2s blank speedometer.
 * ─────────────────────────────────────────────────────────────
 */
@Singleton
class LocationRepositoryImpl @Inject constructor(
    private val locationDataSource: FusedLocationDataSource,
) : LocationRepository {

    /**
     * Application-scoped coroutine scope for the shared GPS flow.
     * SupervisorJob: a crash in one collector doesn't cancel the GPS source.
     * Dispatchers.IO: location callbacks and mapping run off the main thread.
     */
    private val repoScope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    private val sharedLocationFlow: SharedFlow<LocationData> =
        locationDataSource.observeLocations()
            .map { androidLocation ->
                LocationData(
                    latitude = androidLocation.latitude,
                    longitude = androidLocation.longitude,
                    speedMps = if (androidLocation.hasSpeed()) {
                        SpeedCalculator.smoothSpeed(androidLocation.speed)
                    } else {
                        // Fallback: device doesn't report speed (some embedded boards)
                        // In production: track previous location + timestamp → haversine
                        0f
                    },
                    accuracyMeters = androidLocation.accuracy,
                    bearing = if (androidLocation.hasBearing()) androidLocation.bearing else 0f,
                    timestamp = androidLocation.time,
                )
            }
            .shareIn(
                scope = repoScope,
                started = SharingStarted.WhileSubscribed(stopTimeoutMillis = 5_000),
                replay = 1,
            )

    override fun observeLocation(): Flow<LocationData> = sharedLocationFlow

    override fun observeSpeed(): Flow<Float> =
        sharedLocationFlow
            .map { it.speedKmh }
            .distinctUntilChanged()   // Only emit when speed actually changes — reduces UI redraws

    override suspend fun getLastKnownLocation(): LocationData? =
        sharedLocationFlow.replayCache.firstOrNull()
            ?: locationDataSource.getLastKnownLocation()?.let { androidLocation ->
                LocationData(
                    latitude = androidLocation.latitude,
                    longitude = androidLocation.longitude,
                    speedMps = 0f,
                    accuracyMeters = androidLocation.accuracy,
                )
            }
}

package com.autosense.data.camera

import com.autosense.domain.model.LocationData
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.cos
import kotlin.math.sin

/**
 * GPS accuracy handling for speed camera alerting.
 *
 * ─────────────────────────────────────────────────────────────
 * Why GPS accuracy matters for camera alerts
 * ─────────────────────────────────────────────────────────────
 * Android Location.accuracy = horizontal accuracy radius (meters, 68% confidence).
 * When accuracy = 40m, the driver could be up to 40m from the reported position.
 * At a 200m WARNING threshold, a 40m error = 20% of the alert zone — significant.
 *
 * Common automotive GPS accuracy scenarios:
 * - Open road: 3-8m (excellent)
 * - Urban canyon (tall buildings): 20-50m (multipath reflections)
 * - Tunnel: GPS LOST (accuracy = maxFloat or last known stale)
 * - Parking garage: 30-100m (signal through concrete)
 *
 * ─────────────────────────────────────────────────────────────
 * Three strategies — trade-off analysis
 * ─────────────────────────────────────────────────────────────
 *
 * STRICT:
 *   Drop readings with accuracy > 50m. Simple, predictable.
 *   ✓ No false alerts from bad GPS
 *   ✗ Gaps in coverage — driver may miss camera warning in urban canyons
 *   ✗ In tunnels: entire tunnel section has no alerts
 *
 * OPTIMISTIC (✓ chosen for production):
 *   Always pass readings. The use case compensates by subtracting accuracy from distance
 *   (effectiveDistance = measured - accuracy). Triggers alerts earlier when GPS is uncertain.
 *   ✓ Never misses a camera due to poor GPS
 *   ✓ False positive rate is acceptable: early alert ≠ wrong alert
 *   ✗ Higher false-positive rate in urban canyons
 *
 * DEAD_RECKONING:
 *   When GPS is lost or accuracy > threshold, extrapolate position from last known:
 *   pos_est = last_pos + speed × elapsed_time × bearing_unit_vector
 *   ✓ Extends coverage through tunnels (30-60s accuracy before drift)
 *   ✓ Speed from last GPS reading (Doppler) is more accurate than position
 *   ✗ Heading drift: without IMU, bearing degrades after ~10s
 *   ✗ Complex: needs last-known-good state management
 *   ✗ Error grows linearly with time: after 30s at 80km/h, ~666m of drift possible
 *
 * Production recommendation: OPTIMISTIC + DEAD_RECKONING hybrid:
 *   OPTIMISTIC when GPS available (even if poor), DEAD_RECKONING when GPS fully lost.
 * ─────────────────────────────────────────────────────────────
 */
@Singleton
class GpsAccuracyFilter @Inject constructor() {

    companion object {
        private const val STRICT_THRESHOLD_METERS = 50f
        private const val MAX_ACCURACY_FOR_CONFIDENCE = 100f     // 100m = 0% confidence
        private const val DEAD_RECKONING_MAX_AGE_MS = 30_000L    // 30s before dead reckoning is unreliable
        private const val METERS_PER_DEGREE_LAT = 111_111.0
    }

    enum class Strategy { STRICT, OPTIMISTIC, DEAD_RECKONING }

    data class FilteredLocation(
        val location: LocationData,
        /**
         * 1.0 = perfect GPS (< 5m accuracy), 0.0 = completely unreliable (> 100m).
         * Use this in UI: show accuracy indicator, dim the alert color for low confidence.
         */
        val confidence: Float,
        val isDeadReckoned: Boolean,
        val deadReckoningAgeMs: Long = 0L,
    )

    // Dead reckoning state — mutable, but filter is called sequentially from one coroutine
    private var lastGoodLocation: LocationData? = null
    private var lastGoodTimestampMs: Long = 0L

    fun filter(location: LocationData, strategy: Strategy): FilteredLocation {
        val confidence = computeConfidence(location.accuracyMeters)

        return when (strategy) {
            Strategy.STRICT -> {
                if (location.accuracyMeters > STRICT_THRESHOLD_METERS) {
                    // Poor GPS: return last good location with zero confidence
                    // Use case should suppress alerts based on confidence
                    val fallback = lastGoodLocation ?: location
                    FilteredLocation(fallback, confidence = 0f, isDeadReckoned = true)
                } else {
                    updateLastGood(location)
                    FilteredLocation(location, confidence, isDeadReckoned = false)
                }
            }

            Strategy.OPTIMISTIC -> {
                // Always pass through — alert use case compensates by expanding alert distance
                updateLastGood(location)
                FilteredLocation(location, confidence, isDeadReckoned = false)
            }

            Strategy.DEAD_RECKONING -> {
                if (location.accuracyMeters <= STRICT_THRESHOLD_METERS) {
                    updateLastGood(location)
                    FilteredLocation(location, confidence, isDeadReckoned = false)
                } else {
                    deadReckon(location)
                }
            }
        }
    }

    /**
     * Extrapolate position from last known good fix.
     *
     * Uses 2D dead reckoning:
     *   Δlat = speed × cos(bearing) × Δt / METERS_PER_DEGREE_LAT
     *   Δlon = speed × sin(bearing) × Δt / metersPerDegreeLon(lat)
     *
     * Accuracy degrades linearly with time. After DEAD_RECKONING_MAX_AGE_MS,
     * the estimate is no longer reliable — return last known with zero confidence.
     */
    private fun deadReckon(currentLocation: LocationData): FilteredLocation {
        val lastGood = lastGoodLocation
        if (lastGood == null || lastGood.speedMps <= 0f) {
            return FilteredLocation(currentLocation, confidence = 0f, isDeadReckoned = true)
        }

        val elapsedMs = System.currentTimeMillis() - lastGoodTimestampMs
        if (elapsedMs > DEAD_RECKONING_MAX_AGE_MS) {
            // Dead reckoning too old — drift is unacceptable
            return FilteredLocation(lastGood, confidence = 0f, isDeadReckoned = true, deadReckoningAgeMs = elapsedMs)
        }

        val elapsedSeconds = elapsedMs / 1000.0
        val bearingRad = Math.toRadians(lastGood.bearing.toDouble())
        val distanceMeters = lastGood.speedMps * elapsedSeconds

        val metersPerDegLon = METERS_PER_DEGREE_LAT * cos(Math.toRadians(lastGood.latitude))
        val deltaLat = distanceMeters * cos(bearingRad) / METERS_PER_DEGREE_LAT
        val deltaLon = distanceMeters * sin(bearingRad) / metersPerDegLon

        val estimatedLocation = lastGood.copy(
            latitude = lastGood.latitude + deltaLat,
            longitude = lastGood.longitude + deltaLon,
            timestamp = System.currentTimeMillis(),
        )

        // Confidence degrades linearly from 0.8 (at t=0) to 0 (at max age)
        val drConfidence = (0.8f * (1f - elapsedMs.toFloat() / DEAD_RECKONING_MAX_AGE_MS)).coerceAtLeast(0f)
        return FilteredLocation(estimatedLocation, drConfidence, isDeadReckoned = true, deadReckoningAgeMs = elapsedMs)
    }

    private fun updateLastGood(location: LocationData) {
        lastGoodLocation = location
        lastGoodTimestampMs = System.currentTimeMillis()
    }

    private fun computeConfidence(accuracyMeters: Float): Float =
        (1f - (accuracyMeters / MAX_ACCURACY_FOR_CONFIDENCE)).coerceIn(0f, 1f)
}

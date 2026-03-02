package com.autosense.domain.usecase

import com.autosense.data.camera.GpsAccuracyFilter
import com.autosense.data.camera.GpsAccuracyFilter.Strategy
import com.autosense.domain.model.AlertZone
import com.autosense.domain.model.CameraAlertEvent
import com.autosense.domain.model.SpeedCamera
import com.autosense.domain.repository.LocationRepository
import com.autosense.domain.repository.SpeedCameraRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.mapNotNull
import javax.inject.Inject
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Core use case: emit [CameraAlertEvent]s as the driver moves near speed cameras.
 *
 * ─────────────────────────────────────────────────────────────
 * Alert State Machine (per camera)
 * ─────────────────────────────────────────────────────────────
 *
 *   null ──(d < 500m)──► APPROACHING ──(d < 200m)──► WARNING ──(d < 50m)──► ACTIVE
 *    ▲                       │                          │                       │
 *    └──────(d ≥ 500m)───────┴──────────────────────────┴───────────────────────┘
 *                                          (Clear emitted on any → null transition)
 *
 * Why a state machine (not a simple threshold)?
 * - Prevents "flapping": without state, a driver hovering at exactly 500m would
 *   trigger Approaching/Clear/Approaching on every GPS update.
 * - Enables hysteresis: once WARNING, only return to APPROACHING if distance > 300m
 *   (not 500m) — avoids oscillating alerts near the boundary.
 * - Enables ETA in Approaching: only meaningful as a progressive count-down.
 *
 * ─────────────────────────────────────────────────────────────
 * Approach Direction Filtering
 * ─────────────────────────────────────────────────────────────
 * Fixed cameras are directional — they face one lane of traffic.
 * If the driver is going the other direction, no alert is needed.
 *
 * Check: abs(normalizeAngle(driverBearing - cameraBearing)) ≤ 45°
 * ±45° cone matches most dual-carriageway layouts.
 * Tighter (±30°) reduces false alerts but misses curved road approaches.
 *
 * ─────────────────────────────────────────────────────────────
 * GPS Accuracy Bias (OPTIMISTIC strategy)
 * ─────────────────────────────────────────────────────────────
 * When GPS reports accuracy = 40m, the driver could actually be 40m closer to the camera.
 * effectiveDistance = measuredDistance - accuracyMeters
 *
 * This intentionally errs toward early alerts (false positive > false negative).
 * Missing a camera alert is a safety failure; an early alert is just slightly annoying.
 * ─────────────────────────────────────────────────────────────
 */
class SpeedCameraAlertUseCase @Inject constructor(
    private val locationRepository: LocationRepository,
    private val cameraRepository: SpeedCameraRepository,
    private val accuracyFilter: GpsAccuracyFilter,
) {
    companion object {
        private const val DETECTION_RADIUS_METERS = 600.0       // Slightly beyond APPROACHING (500m)
        private const val DETECTION_BBOX_PADDING_DEG = 0.01     // ~1.1km padding per side
        private const val MAX_APPROACH_ANGLE_DEG = 45f
        // Hysteresis: once in WARNING, need to go back to 350m (not 500m) to return to APPROACHING
        private const val HYSTERESIS_BUFFER_METERS = 150f
    }

    /**
     * Per-camera alert state tracker.
     * Mutable state is safe here because the Flow is collected sequentially — no concurrent access.
     */
    private val alertStates = mutableMapOf<String, AlertZone?>()

    operator fun invoke(): Flow<CameraAlertEvent> =
        locationRepository.observeLocation()
            .mapNotNull { location ->
                val filtered = accuracyFilter.filter(location, Strategy.OPTIMISTIC)
                val loc = filtered.location

                // Bounding box for fast KD-tree pre-filter
                val cameras = cameraRepository.getCamerasInBoundingBox(
                    minLat = loc.latitude - DETECTION_BBOX_PADDING_DEG,
                    maxLat = loc.latitude + DETECTION_BBOX_PADDING_DEG,
                    minLon = loc.longitude - DETECTION_BBOX_PADDING_DEG,
                    maxLon = loc.longitude + DETECTION_BBOX_PADDING_DEG,
                )

                processLocation(loc.latitude, loc.longitude, loc.speedMps, loc.accuracyMeters, loc.bearing, cameras)
            }

    private fun processLocation(
        driverLat: Double,
        driverLon: Double,
        speedMps: Float,
        accuracyMeters: Float,
        driverBearing: Float,
        cameras: List<SpeedCamera>,
    ): CameraAlertEvent? {
        val nearbyIds = mutableSetOf<String>()
        var highestPriorityEvent: CameraAlertEvent? = null

        for (camera in cameras) {
            val distanceMeters = haversineMeters(driverLat, driverLon, camera.latitude, camera.longitude).toFloat()

            // Skip cameras beyond detection radius (bbox may include extras)
            if (distanceMeters > DETECTION_RADIUS_METERS) continue

            // Directional check: only alert for cameras the driver is approaching
            if (!isApproachingCamera(driverBearing, driverLat, driverLon, camera)) continue

            nearbyIds.add(camera.id)

            // OPTIMISTIC bias: effective distance is closer when GPS is uncertain
            val effectiveDistance = (distanceMeters - accuracyMeters).coerceAtLeast(0f)
            val eta = if (speedMps > 0.5f) effectiveDistance / speedMps else Float.MAX_VALUE

            val previousZone = alertStates[camera.id]
            val newZone = determineZone(effectiveDistance, previousZone)

            if (newZone != previousZone) {
                alertStates[camera.id] = newZone
                val event = when (newZone) {
                    AlertZone.APPROACHING -> CameraAlertEvent.Approaching(camera, distanceMeters, eta)
                    AlertZone.WARNING -> CameraAlertEvent.Warning(camera, distanceMeters)
                    AlertZone.ACTIVE -> CameraAlertEvent.Active(camera)
                    null -> CameraAlertEvent.Clear(camera.id)
                }
                // Emit the highest-priority event this GPS update (closest camera wins)
                if (highestPriorityEvent == null || newZone.higherPriorityThan(previousZone)) {
                    highestPriorityEvent = event
                }
            }
        }

        // Prune cameras that left detection range — emit Clear
        val departed = alertStates.keys.filter { id -> id !in nearbyIds && alertStates[id] != null }
        departed.forEach { id ->
            alertStates[id] = null
            if (highestPriorityEvent == null) highestPriorityEvent = CameraAlertEvent.Clear(id)
        }

        return highestPriorityEvent
    }

    /**
     * State machine transition with hysteresis.
     * Hysteresis prevents alert flapping at zone boundaries:
     * once in WARNING, you need to go back to 350m (not 500m) to return to APPROACHING.
     */
    private fun determineZone(effectiveDistance: Float, currentZone: AlertZone?): AlertZone? {
        return when {
            effectiveDistance <= AlertZone.ACTIVE.thresholdMeters -> AlertZone.ACTIVE
            effectiveDistance <= AlertZone.WARNING.thresholdMeters -> AlertZone.WARNING
            effectiveDistance <= AlertZone.APPROACHING.thresholdMeters + when (currentZone) {
                AlertZone.WARNING, AlertZone.ACTIVE -> HYSTERESIS_BUFFER_METERS
                else -> 0f
            } -> AlertZone.APPROACHING
            else -> null
        }
    }

    /**
     * Returns true if the driver is heading toward the camera (within ±45°).
     * For omni-directional cameras (bearing == null), always returns true.
     */
    private fun isApproachingCamera(
        driverBearing: Float,
        driverLat: Double,
        driverLon: Double,
        camera: SpeedCamera,
    ): Boolean {
        // Omni-directional: catches all traffic
        val cameraBearing = camera.bearing ?: return true

        // Bearing from driver to camera
        val bearingToCamera = bearingBetween(driverLat, driverLon, camera.latitude, camera.longitude)

        // The camera faces "cameraBearing" — drivers approaching from the opposite direction trigger it
        // e.g., camera faces North (0°) → catches southbound drivers (≈180°)
        val cameraFacingApproach = (cameraBearing + 180f) % 360f
        val angleDiff = abs(normalizeAngle(driverBearing - cameraFacingApproach))

        return angleDiff <= MAX_APPROACH_ANGLE_DEG
    }

    /** Compute bearing (degrees 0-360) from point 1 to point 2. */
    private fun bearingBetween(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Float {
        val dLon = Math.toRadians(lon2 - lon1)
        val lat1Rad = Math.toRadians(lat1)
        val lat2Rad = Math.toRadians(lat2)
        val y = sin(dLon) * cos(lat2Rad)
        val x = cos(lat1Rad) * sin(lat2Rad) - sin(lat1Rad) * cos(lat2Rad) * cos(dLon)
        return ((Math.toDegrees(atan2(y, x)).toFloat() + 360f) % 360f)
    }

    /** Normalize angle to [-180, 180] for comparison. */
    private fun normalizeAngle(angle: Float): Float {
        var a = angle % 360f
        if (a > 180f) a -= 360f
        if (a < -180f) a += 360f
        return a
    }

    private fun AlertZone?.higherPriorityThan(other: AlertZone?): Boolean {
        val order = listOf(null, AlertZone.APPROACHING, AlertZone.WARNING, AlertZone.ACTIVE)
        return (order.indexOf(this)) > (order.indexOf(other))
    }

    private fun haversineMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6_371_000.0
        val phi1 = Math.toRadians(lat1)
        val phi2 = Math.toRadians(lat2)
        val dPhi = Math.toRadians(lat2 - lat1)
        val dLambda = Math.toRadians(lon2 - lon1)
        val a = sin(dPhi / 2).pow(2) + cos(phi1) * cos(phi2) * sin(dLambda / 2).pow(2)
        return r * 2 * atan2(sqrt(a), sqrt(1 - a))
    }
}

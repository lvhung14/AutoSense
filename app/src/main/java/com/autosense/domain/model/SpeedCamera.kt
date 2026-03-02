package com.autosense.domain.model

/**
 * Immutable domain model representing a single speed camera installation.
 *
 * bearing: nullable — null means omni-directional (catches traffic from all directions).
 * When non-null, only vehicles approaching within ±45° of this bearing are alerted.
 *
 * alertRadiusMeters: per-camera override. Highways use larger zones (500m), urban 300m.
 * We store it on the model so future map data can drive per-camera tuning.
 */
data class SpeedCamera(
    val id: String,
    val latitude: Double,
    val longitude: Double,
    val speedLimitKmh: Float,
    val bearing: Float? = null,            // null = omni-directional
    val type: CameraType = CameraType.FIXED,
    val alertRadiusMeters: Float = AlertZone.APPROACHING.thresholdMeters,
    val country: String = "VN",
    val lastUpdatedMs: Long = 0L,
)

enum class CameraType {
    FIXED,               // Single-point enforcement
    AVERAGE_SPEED_START, // Start of average speed zone
    AVERAGE_SPEED_END,   // End of average speed zone (keep both points in DB)
    MOBILE,              // Temporary / patrol camera (lower confidence)
    RED_LIGHT,           // Red light + speed combined
}

/**
 * Three concentric alert zones around each camera.
 * Zone radii are automotive HMI standards — gives the driver enough reaction time
 * at the speed limit: at 80 km/h, 500m ≈ 22 seconds warning.
 */
enum class AlertZone(val thresholdMeters: Float) {
    APPROACHING(500f),
    WARNING(200f),
    ACTIVE(50f),
}

// ─── Alert Events ─────────────────────────────────────────────────────────────

/**
 * Sealed event hierarchy emitted by SpeedCameraAlertUseCase.
 *
 * Each subtype carries exactly the data needed by the consumer:
 * - Approaching: enough info for "Camera in Xm, ETA Xs" HMI display
 * - Warning: triggers audio pre-alert
 * - Active: triggers visual flash + audio alert
 * - Clear: tells ViewModel to dismiss the camera banner
 *
 * Sealed hierarchy (not an enum) because each variant has distinct payload shape.
 * Compiler enforces exhaustive when() at every call site.
 */
sealed class CameraAlertEvent {
    data class Approaching(
        val camera: SpeedCamera,
        val distanceMeters: Float,
        val etaSeconds: Float,           // distanceMeters / currentSpeedMps
    ) : CameraAlertEvent()

    data class Warning(
        val camera: SpeedCamera,
        val distanceMeters: Float,
    ) : CameraAlertEvent()

    data class Active(
        val camera: SpeedCamera,
    ) : CameraAlertEvent()

    /** Camera left the detection range or was passed. */
    data class Clear(val cameraId: String) : CameraAlertEvent()
}

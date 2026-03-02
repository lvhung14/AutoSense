package com.autosense.domain.model

/**
 * Immutable domain model for a GPS location snapshot.
 *
 * Design choice: raw speed from GNSS hardware (m/s) as the source-of-truth.
 * Derived units (km/h, mph) are computed properties — no storage duplication,
 * no sync bugs, no risk of passing wrong unit to an API.
 */
data class LocationData(
    val latitude: Double,
    val longitude: Double,
    /** Raw speed from GNSS chip, in meters/second. -1f if unavailable. */
    val speedMps: Float,
    /** Horizontal accuracy radius in meters. Lower = more accurate. */
    val accuracyMeters: Float,
    val bearing: Float = 0f,
    val timestamp: Long = System.currentTimeMillis(),
) {
    val speedKmh: Float get() = speedMps * 3.6f
    val speedMph: Float get() = speedMps * 2.23694f

    /**
     * Speed validity guard.
     * On embedded Android (Android Box / DVD):
     * - Accuracy > 20m often means the device is indoors or GNSS is weak
     * - Negative speed means the chip hasn't locked on yet
     * Both should be filtered before triggering alerts.
     */
    val isSpeedValid: Boolean
        get() = speedMps >= 0f && accuracyMeters < 20f
}

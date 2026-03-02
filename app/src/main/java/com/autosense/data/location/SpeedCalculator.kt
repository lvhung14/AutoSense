package com.autosense.data.location

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure utility for GPS speed processing. No Android dependency → fully unit-testable.
 *
 * Two responsibilities:
 * 1. EMA (Exponential Moving Average) smoothing of raw GPS speed
 * 2. Haversine fallback speed calculation from coordinate pairs
 *
 * ─────────────────────────────────────────────────────────────
 * EMA Smoothing  (trade-off discussion)
 * ─────────────────────────────────────────────────────────────
 * GPS speed readings are noisy, especially at:
 * - Low speeds (< 5 km/h): GNSS Doppler is inaccurate
 * - Acceleration transitions
 * - Tunnel/building entry (multipath)
 *
 * Options:
 *  A. Raw GNSS speed      — instantaneous, but noisy → false alerts
 *  B. EMA smoothing (✓)   — simple, low-latency, no state explosion
 *  C. Kalman filter        — optimal estimation but overkill for speed alerts
 *  D. Moving average       — needs ring buffer, adds fixed lag
 *
 * EMA formula: smoothed = α × raw + (1 - α) × smoothed_prev
 *   α = 0.3 → weighted towards history (smoother, ~3-sample lag)
 *   α = 0.8 → weighted towards raw (more responsive, noisier)
 *
 * For 60 km/h threshold alerts, a 300ms lag (α=0.3, 1Hz GPS) is acceptable.
 * ─────────────────────────────────────────────────────────────
 */
object SpeedCalculator {

    private const val EMA_ALPHA = 0.3f
    private var smoothedSpeedMps = 0f

    /**
     * Apply EMA smoothing to raw GPS speed.
     * Called once per location update — must be fast (< 1ms on embedded SoC).
     */
    fun smoothSpeed(rawSpeedMps: Float): Float {
        // Guard: some GNSS chips report -1f when speed unavailable
        if (rawSpeedMps < 0f) return smoothedSpeedMps
        smoothedSpeedMps = EMA_ALPHA * rawSpeedMps + (1f - EMA_ALPHA) * smoothedSpeedMps
        return smoothedSpeedMps
    }

    fun reset() {
        smoothedSpeedMps = 0f
    }

    /**
     * Haversine speed fallback: when Location.hasSpeed() == false (some embedded boards),
     * compute speed from consecutive coordinate pairs.
     *
     * Haversine accounts for Earth's spherical geometry — essential for long distances,
     * though at automotive scale (< 1 km between fixes) the error is negligible vs. flat earth.
     *
     * Spatial complexity: O(1). Time complexity: O(1). No allocations after warmup.
     */
    fun calculateSpeedFromPoints(
        lat1: Double, lon1: Double,
        lat2: Double, lon2: Double,
        elapsedSeconds: Double,
    ): Float {
        if (elapsedSeconds <= 0.0) return 0f
        val distanceMeters = haversineDistance(lat1, lon1, lat2, lon2)
        return (distanceMeters / elapsedSeconds).toFloat()
    }

    /**
     * Returns distance in meters between two GPS coordinates.
     * Earth radius: 6,371,000 m (mean radius WGS-84 approximation).
     */
    private fun haversineDistance(
        lat1: Double, lon1: Double,
        lat2: Double, lon2: Double,
    ): Double {
        val r = 6_371_000.0
        val phi1 = Math.toRadians(lat1)
        val phi2 = Math.toRadians(lat2)
        val dPhi = Math.toRadians(lat2 - lat1)
        val dLambda = Math.toRadians(lon2 - lon1)
        val a = sin(dPhi / 2).pow(2) + cos(phi1) * cos(phi2) * sin(dLambda / 2).pow(2)
        val c = 2 * atan2(sqrt(a), sqrt(1 - a))
        return r * c
    }
}

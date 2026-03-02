package com.autosense.data.location

import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

class SpeedCalculatorTest {

    @Before
    fun reset() {
        SpeedCalculator.reset()
    }

    @Test
    fun `EMA converges towards raw value over multiple calls`() {
        // Start at 0, send 100 km/h raw = 27.78 m/s repeatedly
        val rawMps = 100f / 3.6f
        repeat(20) { SpeedCalculator.smoothSpeed(rawMps) }
        val result = SpeedCalculator.smoothSpeed(rawMps)
        // After many calls EMA should be very close to the raw value
        assertEquals(rawMps, result, 0.5f)
    }

    @Test
    fun `ignores negative speed (chip not locked)`() {
        SpeedCalculator.smoothSpeed(10f)      // Set some history
        val result = SpeedCalculator.smoothSpeed(-1f)
        // Should return the previous smoothed value, not go negative
        assert(result >= 0f)
    }

    @Test
    fun `haversine same point returns zero distance`() {
        val speed = SpeedCalculator.calculateSpeedFromPoints(
            10.762622, 106.660172,
            10.762622, 106.660172,
            elapsedSeconds = 1.0,
        )
        assertEquals(0f, speed, 0.001f)
    }

    @Test
    fun `haversine distance HCMC to Hanoi approximately 1730km`() {
        // Rough coordinates
        val distSpeed = SpeedCalculator.calculateSpeedFromPoints(
            lat1 = 10.762622, lon1 = 106.660172,  // HCMC
            lat2 = 21.027763, lon2 = 105.834160,  // Hanoi
            elapsedSeconds = 1.0,
        )
        // Straight-line (Haversine) distance HCMC→Hanoi ≈ 1143 km = 1,143,000 m
        // (Road distance is ~1700 km; Haversine computes the chord, not the road)
        assert(distSpeed > 1_050_000f) { "Expected > 1.05M m/s but got $distSpeed" }
        assert(distSpeed < 1_250_000f) { "Expected < 1.25M m/s but got $distSpeed" }
    }

    @Test
    fun `zero elapsed time returns zero speed`() {
        val speed = SpeedCalculator.calculateSpeedFromPoints(
            10.0, 106.0, 10.001, 106.001,
            elapsedSeconds = 0.0,
        )
        assertEquals(0f, speed)
    }
}

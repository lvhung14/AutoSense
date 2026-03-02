package com.autosense.domain.usecase

import com.autosense.domain.model.LocationData
import com.autosense.domain.model.SpeedAlertEvent
import com.autosense.domain.repository.LocationRepository
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import kotlin.test.assertIs

/**
 * Unit tests for MonitorSpeedUseCase.
 *
 * Testing philosophy:
 * - Domain use cases are the most important layer to test: they contain business rules.
 * - Pure Kotlin: no Android dependencies, no Robolectric, runs in < 50ms per test.
 * - Uses MockK for concise, idiomatic Kotlin mocking (over Mockito).
 * - runTest from kotlinx-coroutines-test: fast, virtual time, no real delays.
 *
 * Each test follows the Given / When / Then pattern for readability.
 */
class MonitorSpeedUseCaseTest {

    private val locationRepository: LocationRepository = mockk()
    private lateinit var useCase: MonitorSpeedUseCase

    @Before
    fun setup() {
        useCase = MonitorSpeedUseCase(locationRepository)
    }

    // ─── Helper builders ─────────────────────────────────────────────────────

    private fun location(speedKmh: Float, accuracyMeters: Float = 5f) = LocationData(
        latitude = 10.762622,
        longitude = 106.660172,
        speedMps = speedKmh / 3.6f,
        accuracyMeters = accuracyMeters,
    )

    private val defaultParams = MonitorSpeedUseCase.Params(
        thresholdKmh = 80f,
        alertCooldownMs = 0L,   // Zero cooldown in tests: isolate threshold logic
    )

    // ─── Tests ───────────────────────────────────────────────────────────────

    @Test
    fun `emits ThresholdExceeded when speed is above limit`() = runTest {
        // Given
        every { locationRepository.observeLocation() } returns flowOf(location(speedKmh = 95f))

        // When
        val event = useCase(defaultParams).first()

        // Then
        assertIs<SpeedAlertEvent.ThresholdExceeded>(event)
        assertEquals(95f * 1f, (event as SpeedAlertEvent.ThresholdExceeded).currentSpeedKmh, 1f)
    }

    @Test
    fun `emits Normal when speed is below limit`() = runTest {
        every { locationRepository.observeLocation() } returns flowOf(location(speedKmh = 60f))

        val event = useCase(defaultParams).first()

        assertIs<SpeedAlertEvent.Normal>(event)
    }

    @Test
    fun `emits Normal when speed exactly equals limit`() = runTest {
        // Boundary test: limit is 80, speed is exactly 80 — should NOT alert
        every { locationRepository.observeLocation() } returns flowOf(location(speedKmh = 80f))

        val event = useCase(defaultParams).first()

        assertIs<SpeedAlertEvent.Normal>(event)
    }

    @Test
    fun `filters out inaccurate GPS readings`() = runTest {
        // accuracy > 20m is considered unreliable (see LocationData.isSpeedValid)
        val inaccurateLocation = location(speedKmh = 150f, accuracyMeters = 25f)
        every { locationRepository.observeLocation() } returns flow {
            emit(inaccurateLocation)
            emit(location(speedKmh = 60f, accuracyMeters = 5f))   // accurate + below limit
        }

        val events = useCase(defaultParams).toList()

        // Only the accurate location should produce an event
        assertEquals(1, events.size)
        assertIs<SpeedAlertEvent.Normal>(events.first())
    }

    @Test
    fun `respects cooldown between consecutive alerts`() = runTest {
        val highSpeed = location(speedKmh = 100f)
        every { locationRepository.observeLocation() } returns flow {
            emit(highSpeed)
            emit(highSpeed.copy(timestamp = System.currentTimeMillis() + 1_000))  // 1s later
            emit(highSpeed.copy(timestamp = System.currentTimeMillis() + 2_000))  // 2s later
        }

        val params = MonitorSpeedUseCase.Params(
            thresholdKmh = 80f,
            alertCooldownMs = 5_000L,   // 5s cooldown
        )

        val events = useCase(params).toList()
        val alertCount = events.filterIsInstance<SpeedAlertEvent.ThresholdExceeded>().size

        // Only 1 alert despite 3 over-speed readings within the cooldown window
        assertEquals(1, alertCount)
    }

    @Test
    fun `deduplicated by event type — no consecutive Normal duplicates`() = runTest {
        every { locationRepository.observeLocation() } returns flow {
            emit(location(speedKmh = 60f))
            emit(location(speedKmh = 65f))   // Still Normal, same event class
            emit(location(speedKmh = 90f))   // ThresholdExceeded
            emit(location(speedKmh = 50f))   // Back to Normal
        }

        val events = useCase(defaultParams).toList()

        // Expect: Normal, Exceeded, Normal — not Normal, Normal, Exceeded, Normal
        assertEquals(3, events.size)
        assertIs<SpeedAlertEvent.Normal>(events[0])
        assertIs<SpeedAlertEvent.ThresholdExceeded>(events[1])
        assertIs<SpeedAlertEvent.Normal>(events[2])
    }

    @Test
    fun `threshold can be changed at params level`() = runTest {
        every { locationRepository.observeLocation() } returns flowOf(location(speedKmh = 55f))

        // 55 km/h is Normal at 80 limit
        val event80 = useCase(MonitorSpeedUseCase.Params(thresholdKmh = 80f)).first()
        assertIs<SpeedAlertEvent.Normal>(event80)

        // 55 km/h is ThresholdExceeded at 50 limit
        every { locationRepository.observeLocation() } returns flowOf(location(speedKmh = 55f))
        val event50 = useCase(MonitorSpeedUseCase.Params(thresholdKmh = 50f)).first()
        assertIs<SpeedAlertEvent.ThresholdExceeded>(event50)
    }
}

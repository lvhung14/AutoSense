package com.autosense.domain.usecase

import com.autosense.domain.model.LocationData
import com.autosense.domain.model.SpeedAlertEvent
import com.autosense.domain.repository.LocationRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import javax.inject.Inject

/**
 * Use case: emit SpeedAlertEvents based on GPS speed vs. configured threshold.
 *
 * Why a Use Case class?
 * - Encapsulates ALL business rules for speed alerting (threshold, cooldown, validity)
 * - ViewModel stays dumb — just wires UI state to events
 * - Independently unit-testable with a fake LocationRepository
 *
 * Operator fun invoke() makes call-site look like: monitorSpeedUseCase(params)
 */
class MonitorSpeedUseCase @Inject constructor(
    private val locationRepository: LocationRepository,
) {
    data class Params(
        val thresholdKmh: Float,
        /**
         * Cooldown between consecutive alerts for the SAME over-speed event.
         * Without this, the alert fires every GPS update (1/sec) — annoying in automotive.
         * 5 seconds is the automotive HMI standard for repeated non-emergency alerts.
         */
        val alertCooldownMs: Long = 5_000L,
    )

    operator fun invoke(params: Params): Flow<SpeedAlertEvent> {
        // Mutable timestamp tracked in closure — safe because Flow is collected sequentially
        var lastAlertTime = 0L

        return locationRepository.observeLocation()
            .filter { it.isSpeedValid }   // Drop inaccurate or pre-lock readings
            .map { location -> toAlertEvent(location, params, lastAlertTime) { lastAlertTime = it } }
            /*
             * distinctUntilChangedBy subtype: suppress repeated Normal events.
             * Only emit if the event TYPE changes (Exceeded → Normal or vice versa).
             * This avoids flooding the ViewModel with Normal(80f), Normal(80f), Normal(81f)...
             */
            .distinctUntilChangedBy { it::class }
    }

    private inline fun toAlertEvent(
        location: LocationData,
        params: Params,
        lastAlertTime: Long,
        updateLastAlert: (Long) -> Unit,
    ): SpeedAlertEvent {
        val now = System.currentTimeMillis()
        val exceeds = location.speedKmh > params.thresholdKmh
        val cooldownElapsed = (now - lastAlertTime) > params.alertCooldownMs

        return if (exceeds && cooldownElapsed) {
            updateLastAlert(now)
            SpeedAlertEvent.ThresholdExceeded(
                currentSpeedKmh = location.speedKmh,
                thresholdKmh = params.thresholdKmh,
            )
        } else {
            SpeedAlertEvent.Normal(location.speedKmh)
        }
    }
}

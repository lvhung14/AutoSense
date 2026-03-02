package com.autosense.domain.repository

import com.autosense.domain.model.LocationData
import kotlinx.coroutines.flow.Flow

/**
 * Domain-layer contract for location data.
 *
 * Defined as an interface so:
 * - The data layer can swap FusedLocationProvider → NMEA parser → mock for tests
 * - The domain/presentation layers have zero Android dependency (pure Kotlin)
 * - Testable with fakes/mocks without spinning up real location hardware
 */
interface LocationRepository {
    /**
     * Hot Flow of location updates. Starts hardware updates when first collected,
     * stops when all collectors cancel (via shareIn WhileSubscribed strategy).
     */
    fun observeLocation(): Flow<LocationData>

    /**
     * Convenience stream of speed-only (km/h), deduplicated.
     * Useful for UI components that only care about the speed number.
     */
    fun observeSpeed(): Flow<Float>

    /** Last cached location, or null if GPS hasn't locked yet. */
    suspend fun getLastKnownLocation(): LocationData?
}

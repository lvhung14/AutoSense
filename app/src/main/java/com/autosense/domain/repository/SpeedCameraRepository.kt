package com.autosense.domain.repository

import com.autosense.domain.model.SpeedCamera

/**
 * Domain contract for speed camera data.
 *
 * Two-tier design:
 * 1. getCamerasInBoundingBox() — fast synchronous lookup in-memory (KD-tree)
 *    Called on every GPS update (up to 2/sec) — must be < 1ms on embedded SoC.
 *
 * 2. loadRegion() — async I/O operation: queries Room → populates KD-tree
 *    Called once at startup + whenever user moves > 20km from current loaded center.
 *    Runs on IO dispatcher, not called on critical path.
 *
 * This separation avoids blocking the GPS processing pipeline with I/O operations.
 */
interface SpeedCameraRepository {
    /**
     * Returns cameras within the given lat/lon bounding box from the in-memory KD-tree.
     * Sync, non-suspending: must return in < 1ms for real-time GPS processing.
     */
    fun getCamerasInBoundingBox(
        minLat: Double,
        maxLat: Double,
        minLon: Double,
        maxLon: Double,
    ): List<SpeedCamera>

    /**
     * Loads cameras for the given region from Room into the in-memory KD-tree.
     * Call this when the user has moved significantly (> 20km) from the last loaded area,
     * or on app startup.
     *
     * @param radiusKm search radius — 50km is typical for a driving session;
     *        smaller = less RAM, faster tree build; larger = fewer reloads needed.
     */
    suspend fun loadRegion(centerLat: Double, centerLon: Double, radiusKm: Double = 50.0)

    /** Seed the database with pre-bundled camera data (called once on first install). */
    suspend fun seedFromAssets()
}

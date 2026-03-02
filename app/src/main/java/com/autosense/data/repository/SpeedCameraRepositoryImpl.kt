package com.autosense.data.repository

import com.autosense.data.camera.CameraDao
import com.autosense.data.camera.CameraProximityDetector
import com.autosense.data.camera.KdTree
import com.autosense.data.camera.toSpeedCamera
import com.autosense.domain.model.SpeedCamera
import com.autosense.domain.repository.SpeedCameraRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Bridges Room persistence and in-memory KD-tree proximity detection.
 *
 * Data flow:
 *  Server sync → Room (CameraDao) → loadRegion() → KD-tree (CameraProximityDetector)
 *                                                        ↓
 *                                              getCamerasInBoundingBox() ← GPS updates
 *
 * getCamerasInBoundingBox() is the hot path (called every GPS update).
 * It hits the KD-tree only — no I/O, no DB calls. Must return in < 1ms.
 *
 * loadRegion() is the cold path (called every ~20km of travel).
 * It queries Room then rebuilds the KD-tree. Runs on IO dispatcher.
 */
@Singleton
class SpeedCameraRepositoryImpl @Inject constructor(
    private val cameraDao: CameraDao,
    private val proximityDetector: CameraProximityDetector,
) : SpeedCameraRepository {

    companion object {
        /** Bounding box padding in degrees — radius is 50km ≈ 0.45° lat, 0.5° lon */
        private const val REGION_PADDING_DEG = 0.45
    }

    override fun getCamerasInBoundingBox(
        minLat: Double,
        maxLat: Double,
        minLon: Double,
        maxLon: Double,
    ): List<SpeedCamera> {
        // KD-tree does the heavy lifting — O(log n) spatial search, no I/O
        val radiusMeters = (maxLat - minLat) / 2 * KdTree.METERS_PER_DEG_LAT * 1.5
        val centerLat = (minLat + maxLat) / 2
        val centerLon = (minLon + maxLon) / 2
        return proximityDetector.findNearby(centerLat, centerLon, radiusMeters)
            .map { (camera, _) -> camera }
    }

    override suspend fun loadRegion(centerLat: Double, centerLon: Double, radiusKm: Double) {
        withContext(Dispatchers.IO) {
            val paddingDeg = radiusKm / 111.0   // Approximate degrees for given km
            val cameras = cameraDao.getCamerasInBoundingBox(
                minLat = centerLat - paddingDeg,
                maxLat = centerLat + paddingDeg,
                minLon = centerLon - paddingDeg,
                maxLon = centerLon + paddingDeg,
            ).map { it.toSpeedCamera() }

            proximityDetector.loadCameras(cameras, centerLat, centerLon)
        }
    }

    override suspend fun seedFromAssets() {
        withContext(Dispatchers.IO) {
            // Only seed if database is empty (first install)
            if (cameraDao.count() > 0) return@withContext
            // In production: parse a bundled JSON/CSV asset and insert via upsertCameras()
            // For demo: the Room.createFromAsset("cameras.db") in CameraDatabase handles this
        }
    }
}

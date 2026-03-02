package com.autosense.data.camera

import com.autosense.domain.model.SpeedCamera
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Manages the in-memory KD-tree of speed cameras for the current driving region.
 *
 * Lifecycle:
 * 1. App starts → [loadCameras] called with cameras from Room (50km radius)
 * 2. GPS updates → [findNearby] called up to 2/sec (must be < 1ms)
 * 3. Driver moves 20km+ → [needsReload] returns true → [loadCameras] called again
 *
 * ─────────────────────────────────────────────────────────────
 * Why region-based loading?
 * ─────────────────────────────────────────────────────────────
 * A full country camera database (Vietnam: ~50,000 cameras) loaded into a KD-tree
 * would use ~10-20 MB RAM and take ~500ms to build — unacceptable for embedded SoC.
 *
 * Loading a 50km radius region:
 * - Typical cameras in 50km radius: ~200-2000 (urban) or ~50-200 (rural)
 * - KD-tree build: < 5ms for 2000 points
 * - KD-tree search: < 0.5ms for 2000 points
 * - RAM: < 1 MB
 *
 * Reload trigger: 20km movement from tree center.
 * At 120 km/h, 20km = 10 minutes of driving. Reload is off the critical path (IO dispatcher).
 * ─────────────────────────────────────────────────────────────
 */
@Singleton
class CameraProximityDetector @Inject constructor() {

    companion object {
        private const val RELOAD_DISTANCE_METERS = 20_000.0  // 20km
    }

    @Volatile
    private var tree: KdTree<SpeedCamera>? = null

    private var treeCenterLat: Double = Double.NaN
    private var treeCenterLon: Double = Double.NaN

    /**
     * Build a new KD-tree from [cameras]. Called from IO dispatcher — not on UI thread.
     * @Volatile on [tree] ensures visibility across threads without full synchronization.
     */
    fun loadCameras(cameras: List<SpeedCamera>, centerLat: Double, centerLon: Double) {
        val points = cameras.map { camera ->
            KdTree.KdPoint(lat = camera.latitude, lon = camera.longitude, data = camera)
        }
        tree = KdTree(points)
        treeCenterLat = centerLat
        treeCenterLon = centerLon
    }

    /**
     * Find all cameras within [radiusMeters] of the given position.
     * Returns (camera, exactDistanceMeters) pairs.
     *
     * The KD-tree provides O(log n) radius search with hyperplane pruning.
     * Exact Haversine distance is computed only for candidates passing the tree filter.
     */
    fun findNearby(lat: Double, lon: Double, radiusMeters: Double): List<Pair<SpeedCamera, Double>> {
        val currentTree = tree ?: return emptyList()
        return currentTree.withinRadius(lat, lon, radiusMeters)
            .map { camera ->
                val exactDist = KdTree.haversineMeters(lat, lon, camera.latitude, camera.longitude)
                Pair(camera, exactDist)
            }
    }

    /**
     * Returns true if the user has moved far enough from the loaded tree center
     * that a region reload is warranted.
     */
    fun needsReload(lat: Double, lon: Double): Boolean {
        if (tree == null) return true
        if (treeCenterLat.isNaN() || treeCenterLon.isNaN()) return true
        val distFromCenter = KdTree.haversineMeters(lat, lon, treeCenterLat, treeCenterLon)
        return distFromCenter > RELOAD_DISTANCE_METERS
    }

    fun getCameraCount(): Int = tree?.size ?: 0
}

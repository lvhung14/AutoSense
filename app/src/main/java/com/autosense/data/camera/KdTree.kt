package com.autosense.data.camera

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Generic 2D KD-Tree for GPS coordinate spatial queries.
 *
 * ─────────────────────────────────────────────────────────────
 * Why KD-tree vs. other spatial structures?
 * ─────────────────────────────────────────────────────────────
 *
 * | Structure   | Build     | Radius search | Best for                    |
 * |-------------|-----------|---------------|-----------------------------|
 * | KD-tree (✓) | O(n log n)| O(log n) avg  | Static point datasets       |
 * | R-tree      | O(n log n)| O(log n)      | Rectangle/region queries    |
 * | Quadtree    | O(n log n)| O(log n)      | Uniform point distribution  |
 * | Brute force | O(1)      | O(n)          | Very small datasets (< 100) |
 *
 * Speed cameras are a static point dataset (~10k-100k cameras per country).
 * We load a region subset (~500 cameras) into memory at a time.
 * KD-tree is optimal: O(n log n) build at region load, O(log n) per GPS update.
 *
 * R-tree would be better if cameras were areas (speed zones), but point cameras
 * are better served by KD-tree's simpler hyperplane splitting.
 *
 * ─────────────────────────────────────────────────────────────
 * Implementation: Recursive binary tree, alternating split axis
 * ─────────────────────────────────────────────────────────────
 * Depth 0: split on latitude  (axis=0)
 * Depth 1: split on longitude (axis=1)
 * Depth 2: split on latitude  (axis=0)
 * ...
 *
 * Median split (not mean): ensures balanced tree regardless of data distribution.
 * A skewed dataset (many cameras on one highway) stays O(log n) with median split.
 *
 * ─────────────────────────────────────────────────────────────
 * Key optimization: Hyperplane pruning
 * ─────────────────────────────────────────────────────────────
 * At each branch, compute the perpendicular distance from the query point to the
 * splitting plane IN METERS (not degrees). If this distance > radius, the entire
 * far subtree is outside the search sphere — skip it entirely.
 *
 * Critical: longitude degrees are NOT equal to latitude degrees in distance.
 * At latitude 10° (Ho Chi Minh City), 1° longitude ≈ 109km (not 111km).
 * At latitude 48° (Vienna), 1° longitude ≈ 74km.
 * We account for this with metersPerDegreeLon(lat) = 111111 * cos(lat).
 *
 * Without this correction, the pruning would be incorrect — we'd miss cameras
 * near the longitude boundary at high latitudes.
 * ─────────────────────────────────────────────────────────────
 *
 * Thread safety: NOT thread-safe. Build once, then read-only.
 * For concurrent access: rebuild under a write lock, read under read lock.
 */
class KdTree<T>(points: List<KdPoint<T>>) {

    data class KdPoint<T>(
        val lat: Double,
        val lon: Double,
        val data: T,
    )

    private sealed class Node<T> {
        class Leaf<T>(val point: KdPoint<T>) : Node<T>()
        class Branch<T>(
            val axis: Int,           // 0=lat, 1=lon
            val splitValue: Double,  // The coordinate value that divides left/right
            val left: Node<T>?,      // points with axis value < splitValue
            val right: Node<T>?,     // points with axis value >= splitValue
        ) : Node<T>()
    }

    private val root: Node<T>? = buildTree(points, depth = 0)

    val size: Int = points.size
    val isEmpty: Boolean get() = size == 0

    // ─── Construction ─────────────────────────────────────────────────────────

    private fun buildTree(points: List<KdPoint<T>>, depth: Int): Node<T>? {
        if (points.isEmpty()) return null
        if (points.size == 1) return Node.Leaf(points[0])

        val axis = depth % 2
        // Median split ensures balanced depth: O(log n) guaranteed regardless of input distribution
        val sorted = points.sortedBy { if (axis == 0) it.lat else it.lon }
        val mid = sorted.size / 2

        return Node.Branch(
            axis = axis,
            splitValue = if (axis == 0) sorted[mid].lat else sorted[mid].lon,
            left = buildTree(sorted.subList(0, mid), depth + 1),
            right = buildTree(sorted.subList(mid, sorted.size), depth + 1),
        )
    }

    // ─── Radius Search ────────────────────────────────────────────────────────

    /**
     * Returns all points within [radiusMeters] of ([queryLat], [queryLon]).
     *
     * Distance metric: Haversine (accounts for Earth's curvature).
     * Bounding box pre-filter is applied implicitly by the KD-tree structure.
     */
    fun withinRadius(queryLat: Double, queryLon: Double, radiusMeters: Double): List<T> {
        if (root == null) return emptyList()
        val results = mutableListOf<T>()
        searchRadius(root, queryLat, queryLon, radiusMeters, results)
        return results
    }

    private fun searchRadius(
        node: Node<T>?,
        lat: Double,
        lon: Double,
        radius: Double,
        results: MutableList<T>,
    ) {
        if (node == null) return

        when (node) {
            is Node.Leaf -> {
                val dist = haversineMeters(lat, lon, node.point.lat, node.point.lon)
                if (dist <= radius) results.add(node.point.data)
            }

            is Node.Branch -> {
                /*
                 * Perpendicular distance from query point to the splitting hyperplane.
                 * This is the minimum possible distance to ANY point in the far subtree.
                 * If minDist > radius → the entire far subtree is outside our sphere → PRUNE.
                 *
                 * The conversion from degrees to meters is critical for correctness:
                 *   - Latitude: constant ~111,111 m/degree globally
                 *   - Longitude: varies with latitude, ~111,111 * cos(lat) m/degree
                 */
                val queryAxisVal = if (node.axis == 0) lat else lon
                val planeDist = if (node.axis == 0) {
                    abs(lat - node.splitValue) * METERS_PER_DEG_LAT
                } else {
                    abs(lon - node.splitValue) * metersPerDegLon(lat)
                }

                // Always search the side the query point falls on
                val (near, far) = if (queryAxisVal < node.splitValue) {
                    Pair(node.left, node.right)
                } else {
                    Pair(node.right, node.left)
                }

                searchRadius(near, lat, lon, radius, results)

                // Only search far side if splitting plane is within search radius
                if (planeDist <= radius) {
                    searchRadius(far, lat, lon, radius, results)
                }
            }
        }
    }

    // ─── Nearest Neighbor ─────────────────────────────────────────────────────

    /**
     * Returns the single closest point to (queryLat, queryLon), or null if empty.
     * O(log n) average, O(n) worst case (degenerate tree — prevented by median split).
     */
    fun nearestNeighbor(queryLat: Double, queryLon: Double): T? {
        var bestDist = Double.MAX_VALUE
        var bestData: T? = null

        fun search(node: Node<T>?) {
            if (node == null) return
            when (node) {
                is Node.Leaf -> {
                    val d = haversineMeters(queryLat, queryLon, node.point.lat, node.point.lon)
                    if (d < bestDist) { bestDist = d; bestData = node.point.data }
                }
                is Node.Branch -> {
                    val queryAxisVal = if (node.axis == 0) queryLat else queryLon
                    val planeDist = if (node.axis == 0) {
                        abs(queryLat - node.splitValue) * METERS_PER_DEG_LAT
                    } else {
                        abs(queryLon - node.splitValue) * metersPerDegLon(queryLat)
                    }
                    val (near, far) = if (queryAxisVal < node.splitValue) {
                        Pair(node.left, node.right)
                    } else {
                        Pair(node.right, node.left)
                    }
                    search(near)
                    if (planeDist < bestDist) search(far)
                }
            }
        }

        search(root)
        return bestData
    }

    // ─── Distance utilities ───────────────────────────────────────────────────

    companion object {
        const val METERS_PER_DEG_LAT = 111_111.0

        fun metersPerDegLon(lat: Double): Double =
            METERS_PER_DEG_LAT * cos(Math.toRadians(lat))

        fun haversineMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
            val r = 6_371_000.0
            val phi1 = Math.toRadians(lat1)
            val phi2 = Math.toRadians(lat2)
            val dPhi = Math.toRadians(lat2 - lat1)
            val dLambda = Math.toRadians(lon2 - lon1)
            val a = sin(dPhi / 2).pow(2) + cos(phi1) * cos(phi2) * sin(dLambda / 2).pow(2)
            return r * 2 * atan2(sqrt(a), sqrt(1 - a))
        }
    }
}

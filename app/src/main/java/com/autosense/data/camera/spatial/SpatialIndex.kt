package com.autosense.data.camera.spatial

import kotlin.math.*

// ─── Shared data types ────────────────────────────────────────────────────────

data class GeoPoint<out T>(
    val lat: Double,
    val lon: Double,
    val data: T,
    val id: String = "",
)

data class SearchResult<out T>(
    val data: T,
    val distanceMeters: Double,
)

/**
 * Step-by-step trace of what a spatial structure did during one radius search.
 * Used to visually compare how KD-tree, Quadtree, and R-tree behave on the same query.
 */
data class SearchTrace<out T>(
    val results: List<SearchResult<T>>,
    val log: List<String>,         // Human-readable decision log
    val nodesVisited: Int,         // Nodes the algorithm actually entered
    val nodesPruned: Int,          // Subtrees skipped entirely (higher = better)
)

/** Common interface implemented identically by all three structures. */
interface SpatialIndex<T> {
    val size: Int
    val maxDepth: Int    // Depth of the deepest leaf (shows tree balance)

    fun searchRadius(queryLat: Double, queryLon: Double, radiusMeters: Double): List<SearchResult<T>>

    /** Same as searchRadius but also records every decision for inspection. */
    fun searchRadiusTraced(queryLat: Double, queryLon: Double, radiusMeters: Double): SearchTrace<T>
}

// ─── Bounding Box ─────────────────────────────────────────────────────────────

/**
 * Axis-aligned bounding rectangle in lat/lon space.
 * Used by both Quadtree (fixed quadrant boundaries) and R-tree (dynamic MBRs).
 */
data class BoundingBox(
    val minLat: Double,
    val maxLat: Double,
    val minLon: Double,
    val maxLon: Double,
) {
    val centerLat: Double get() = (minLat + maxLat) / 2.0
    val centerLon: Double get() = (minLon + maxLon) / 2.0

    /** Does this box contain the given point? */
    fun contains(lat: Double, lon: Double): Boolean =
        lat in minLat..maxLat && lon in minLon..maxLon

    /**
     * KEY OPERATION for both Quadtree and R-tree radius search pruning.
     *
     * Returns true if ANY point inside this box could be within radiusMeters of the query.
     * Equivalently: is the closest point of this box to the query within the radius?
     *
     * Closest point in box to query:
     *   closestLat = query.lat clamped to [minLat, maxLat]
     *   closestLon = query.lon clamped to [minLon, maxLon]
     *
     * If query is INSIDE the box → closest point IS the query → distance = 0 → always recurse.
     * If query is OUTSIDE the box → closest point is on the nearest edge/corner.
     *
     *   ┌─────────────────────┐
     *   │                     │
     *   │  box                │
     *   │        closest ─────┼─── query
     *   │         point       │
     *   └─────────────────────┘
     *
     * If haversine(query, closestPoint) > radius → whole box is outside sphere → PRUNE.
     */
    fun intersectsCircle(queryLat: Double, queryLon: Double, radiusMeters: Double): Boolean {
        val closestLat = queryLat.coerceIn(minLat, maxLat)
        val closestLon = queryLon.coerceIn(minLon, maxLon)
        return GeoMath.haversineMeters(queryLat, queryLon, closestLat, closestLon) <= radiusMeters
    }

    /**
     * Split this box into 4 equal quadrants — the Quadtree subdivision operation.
     *
     *   ┌────────┬────────┐  maxLat
     *   │  NW    │  NE    │
     *   │        │        │
     *   ├────────┼────────┤  centerLat
     *   │  SW    │  SE    │
     *   │        │        │
     *   └────────┴────────┘  minLat
     *   minLon center   maxLon
     *          Lon
     */
    fun subdivide(): Array<BoundingBox> = arrayOf(
        BoundingBox(centerLat, maxLat, minLon, centerLon),  // NW
        BoundingBox(centerLat, maxLat, centerLon, maxLon),  // NE
        BoundingBox(minLat, centerLat, minLon, centerLon),  // SW
        BoundingBox(minLat, centerLat, centerLon, maxLon),  // SE
    )

    override fun toString(): String =
        "[lat %.4f..%.4f, lon %.4f..%.4f]".format(minLat, maxLat, minLon, maxLon)
}

// ─── Shared Math ──────────────────────────────────────────────────────────────

object GeoMath {
    const val METERS_PER_DEG_LAT = 111_111.0
    fun metersPerDegLon(lat: Double) = METERS_PER_DEG_LAT * cos(Math.toRadians(lat))

    fun haversineMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6_371_000.0
        val p1 = Math.toRadians(lat1); val p2 = Math.toRadians(lat2)
        val dp = Math.toRadians(lat2 - lat1); val dl = Math.toRadians(lon2 - lon1)
        val a = sin(dp / 2).pow(2) + cos(p1) * cos(p2) * sin(dl / 2).pow(2)
        return r * 2 * atan2(sqrt(a), sqrt(1 - a))
    }

    fun <T> mbrOfPoints(points: List<GeoPoint<T>>): BoundingBox = BoundingBox(
        minLat = points.minOf { it.lat }, maxLat = points.maxOf { it.lat },
        minLon = points.minOf { it.lon }, maxLon = points.maxOf { it.lon },
    )

    fun mbrOfBoxes(boxes: List<BoundingBox>): BoundingBox = BoundingBox(
        minLat = boxes.minOf { it.minLat }, maxLat = boxes.maxOf { it.maxLat },
        minLon = boxes.minOf { it.minLon }, maxLon = boxes.maxOf { it.maxLon },
    )
}

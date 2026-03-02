package com.autosense.data.camera.spatial

import kotlin.math.*

/**
 * # KD-Tree (K-Dimensional Tree) — Educational Implementation
 *
 * ## What is a KD-Tree?
 * A binary tree that partitions k-dimensional space by alternating the split axis at each level.
 * For geo-coordinates: k=2 (lat, lon), so we alternate lat↔lon splits.
 *
 * ## Build Algorithm (Median Split):
 *
 *   Points: A(10.76, 106.66)  B(10.77, 106.70)  C(10.78, 106.65)
 *           D(10.75, 106.68)  E(10.80, 106.72)
 *
 *   Depth 0 → split on LAT (axis=0):  sort by lat, pick median → D(10.75)? No, median of 5 = index 2
 *   Sorted by lat: A(10.76) D(10.75) → actually: D B A C E by lat
 *   Median = A(10.76, 106.66)
 *
 *              A (lat=10.76)
 *             / \
 *            /   \
 *   left(lat<10.76)  right(lat≥10.76)
 *      D,B               C,E
 *      |                 |
 *   Depth 1 → split on LON (axis=1):
 *     D(106.68) split      C(106.65) split
 *    /          \          /           \
 *  leaf(D)   leaf(B)   leaf(C)      leaf(E)
 *
 * ## Radius Search — The Key Insight (Hyperplane Pruning):
 *
 *   Query Q at (10.762, 106.660), radius = 2km
 *
 *   At Branch(axis=LAT, split=10.76):
 *     planeDist = |Q.lat - 10.76| × 111,111m = 200m
 *     planeDist (200m) < radius (2000m) → MUST check BOTH sides
 *
 *   At Branch(axis=LON, split=106.68):
 *     planeDist = |Q.lon - 106.68| × 111,111 × cos(lat) m = 1,985m
 *     planeDist (1,985m) < radius (2000m) → check far side (borderline!)
 *
 *   At Branch(axis=LON, split=106.65):
 *     planeDist = |Q.lon - 106.65| × 111,111 × cos(lat) m = 1,107m
 *     planeDist (1,107m) < radius (2000m) → check both sides
 *
 * ## When Does Pruning Actually Help?
 *   Large radius / dense tree  → many visits, little pruning
 *   Small radius / sparse tree → far branches pruned early → O(log n)
 *
 * ## KD-Tree vs Alternatives (interview answer):
 *   ✓ Optimal for static point clouds (cameras don't move)
 *   ✓ No wasted space (unlike quadtree's fixed bounds)
 *   ✓ Balanced by construction (median split)
 *   ✗ Rebuilds required when points change (cameras updated from server)
 *   ✗ Performance degrades in high dimensions (k > 20) — irrelevant for k=2
 */
class KdTreeDemo<T>(points: List<GeoPoint<T>>) : SpatialIndex<T> {

    // ─── Internal Node Types ──────────────────────────────────────────────────

    /**
     * The tree is a sealed hierarchy:
     *   Empty  → nothing here
     *   Leaf   → single point (base case of recursion)
     *   Branch → split hyperplane + two subtrees
     *
     * Using sealed class (not null) makes the recursion pattern explicit and avoids NPEs.
     */
    private sealed class Node<out T> {
        object Empty : Node<Nothing>()

        data class Leaf<T>(val point: GeoPoint<T>, val depth: Int) : Node<T>()

        data class Branch<T>(
            val axis: Int,            // 0 = lat axis, 1 = lon axis
            val splitValue: Double,   // coordinate value at the split hyperplane
            val splitPoint: GeoPoint<T>,   // the median point stored at this branch
            val left: Node<T>,        // points with coord < splitValue on this axis
            val right: Node<T>,       // points with coord ≥ splitValue on this axis
            val depth: Int,
        ) : Node<T>()
    }

    // ─── Build ────────────────────────────────────────────────────────────────

    private val root: Node<T> = buildTree(points, depth = 0)
    override val size: Int = points.size
    override val maxDepth: Int = computeMaxDepth(root)

    /**
     * Recursively build the KD-tree.
     *
     * Key choices:
     * 1. Axis = depth % 2  (alternates lat/lon, giving balanced 2D partitioning)
     * 2. Sort + pick median  (guarantees O(log n) depth — tree stays balanced)
     * 3. Left = [0, mid),  Right = [mid+1, end)  (mid stored AT this node)
     *
     * Build complexity: O(n log² n) — each level does one O(n log n) sort.
     * Could be O(n log n) with median-of-medians, but sort is simpler + fast enough.
     */
    private fun buildTree(points: List<GeoPoint<T>>, depth: Int): Node<T> {
        if (points.isEmpty()) return Node.Empty
        if (points.size == 1) return Node.Leaf(points[0], depth)

        val axis = depth % 2
        val sorted = if (axis == 0) points.sortedBy { it.lat } else points.sortedBy { it.lon }
        val mid = sorted.size / 2
        val median = sorted[mid]

        return Node.Branch(
            axis = axis,
            splitValue = if (axis == 0) median.lat else median.lon,
            splitPoint = median,
            left = buildTree(sorted.subList(0, mid), depth + 1),
            right = buildTree(sorted.subList(mid + 1, sorted.size), depth + 1),
            depth = depth,
        )
    }

    private fun computeMaxDepth(node: Node<T>): Int = when (node) {
        is Node.Empty -> 0
        is Node.Leaf -> node.depth
        is Node.Branch -> maxOf(computeMaxDepth(node.left), computeMaxDepth(node.right))
    }

    // ─── Radius Search ────────────────────────────────────────────────────────

    override fun searchRadius(
        queryLat: Double,
        queryLon: Double,
        radiusMeters: Double,
    ): List<SearchResult<T>> {
        val results = mutableListOf<SearchResult<T>>()
        searchNode(root, queryLat, queryLon, radiusMeters, results)
        return results
    }

    /**
     * Core recursive search with hyperplane pruning.
     *
     * The CRITICAL optimization: at a Branch node, we compute how far the
     * HYPERPLANE (split line) is from the query in meters. If planeDist > radius,
     * ALL points on the far side of the hyperplane are outside the sphere → PRUNE.
     *
     * planeDist for lat axis: Δlat × 111,111 m/deg
     * planeDist for lon axis: Δlon × 111,111 × cos(lat) m/deg   ← lat-dependent!
     */
    private fun searchNode(
        node: Node<T>,
        lat: Double,
        lon: Double,
        radius: Double,
        results: MutableList<SearchResult<T>>,
    ) {
        when (node) {
            is Node.Empty -> return

            is Node.Leaf -> {
                val dist = GeoMath.haversineMeters(lat, lon, node.point.lat, node.point.lon)
                if (dist <= radius) results.add(SearchResult(node.point.data, dist))
            }

            is Node.Branch -> {
                // Check the split point itself (it's stored at the branch, not a leaf)
                val splitDist = GeoMath.haversineMeters(lat, lon, node.splitPoint.lat, node.splitPoint.lon)
                if (splitDist <= radius) results.add(SearchResult(node.splitPoint.data, splitDist))

                // Determine which side of the hyperplane the query falls on
                val queryAxisVal = if (node.axis == 0) lat else lon
                val (nearSubtree, farSubtree) = if (queryAxisVal < node.splitValue) {
                    node.left to node.right    // query is on left side → left is "near"
                } else {
                    node.right to node.left    // query is on right side → right is "near"
                }

                // Always search the near side (query could be anywhere within it)
                searchNode(nearSubtree, lat, lon, radius, results)

                // Only search far side if the hyperplane is within radius
                val planeDist = if (node.axis == 0) {
                    abs(lat - node.splitValue) * GeoMath.METERS_PER_DEG_LAT
                } else {
                    // Longitude degrees shrink near the poles — MUST use actual lat
                    abs(lon - node.splitValue) * GeoMath.metersPerDegLon(lat)
                }
                if (planeDist <= radius) {
                    searchNode(farSubtree, lat, lon, radius, results)
                }
                // else: far subtree PRUNED — every point there is > radius away
            }
        }
    }

    // ─── Traced Search (educational — records every decision) ─────────────────

    override fun searchRadiusTraced(
        queryLat: Double,
        queryLon: Double,
        radiusMeters: Double,
    ): SearchTrace<T> {
        val results = mutableListOf<SearchResult<T>>()
        val log = mutableListOf<String>()
        var nodesVisited = 0
        var nodesPruned = 0

        fun trace(node: Node<T>, indent: String = "") {
            when (node) {
                is Node.Empty -> return

                is Node.Leaf -> {
                    nodesVisited++
                    val dist = GeoMath.haversineMeters(queryLat, queryLon, node.point.lat, node.point.lon)
                    val included = dist <= radiusMeters
                    log.add("$indent[Leaf] '${node.point.id}' dist=%.1fm → ${if (included) "✓ INCLUDE" else "✗ EXCLUDE"}".format(dist))
                    if (included) results.add(SearchResult(node.point.data, dist))
                }

                is Node.Branch -> {
                    nodesVisited++
                    val axisName = if (node.axis == 0) "LAT" else "LON"
                    val queryAxisVal = if (node.axis == 0) queryLat else queryLon

                    // Check the split point
                    val splitDist = GeoMath.haversineMeters(queryLat, queryLon, node.splitPoint.lat, node.splitPoint.lon)
                    val splitIncluded = splitDist <= radiusMeters
                    log.add("$indent[Branch depth=${node.depth}] split on $axisName=${node.splitValue}")
                    log.add("$indent  split point '${node.splitPoint.id}' dist=%.1fm → ${if (splitIncluded) "✓ INCLUDE" else "✗ EXCLUDE"}".format(splitDist))
                    if (splitIncluded) results.add(SearchResult(node.splitPoint.data, splitDist))

                    val (nearSubtree, farSubtree, nearLabel, farLabel) = if (queryAxisVal < node.splitValue) {
                        listOf(node.left, node.right, "LEFT (near)", "RIGHT (far)")
                    } else {
                        listOf(node.right, node.left, "RIGHT (near)", "LEFT (far)")
                    }

                    // Near side — always search
                    log.add("$indent  → $nearLabel: always search")
                    @Suppress("UNCHECKED_CAST")
                    trace(nearSubtree as Node<T>, "$indent    ")

                    // Far side — prune check
                    val planeDist = if (node.axis == 0) {
                        abs(queryLat - node.splitValue) * GeoMath.METERS_PER_DEG_LAT
                    } else {
                        abs(queryLon - node.splitValue) * GeoMath.metersPerDegLon(queryLat)
                    }
                    if (planeDist <= radiusMeters) {
                        log.add("$indent  → $farLabel: planeDist=%.1fm ≤ radius=%.1fm → SEARCH".format(planeDist, radiusMeters))
                        @Suppress("UNCHECKED_CAST")
                        trace(farSubtree as Node<T>, "$indent    ")
                    } else {
                        nodesPruned++
                        log.add("$indent  → $farLabel: planeDist=%.1fm > radius=%.1fm → PRUNED ✂".format(planeDist, radiusMeters))
                    }
                }
            }
        }

        trace(root)
        return SearchTrace(results, log, nodesVisited, nodesPruned)
    }

    // ─── Nearest Neighbor ─────────────────────────────────────────────────────

    /**
     * Find the single closest point to (queryLat, queryLon).
     *
     * Algorithm: best-first search with backtracking.
     * 1. Descend to the leaf on the near side (as if searching the exact point)
     * 2. Check if this leaf is the current best
     * 3. On the way back UP, check if the hyperplane is closer than current best
     *    — if yes, we MUST backtrack into the far subtree (the true nearest might be there)
     *
     * This backtracking is why nearest-neighbor on a KD-tree is O(log n) average
     * but O(n) worst-case (perfectly balanced, all points equidistant).
     */
    fun nearestNeighbor(queryLat: Double, queryLon: Double): T? {
        var bestDist = Double.MAX_VALUE
        var bestData: T? = null

        fun nn(node: Node<T>) {
            when (node) {
                is Node.Empty -> return
                is Node.Leaf -> {
                    val d = GeoMath.haversineMeters(queryLat, queryLon, node.point.lat, node.point.lon)
                    if (d < bestDist) { bestDist = d; bestData = node.point.data }
                }
                is Node.Branch -> {
                    // Check split point
                    val d = GeoMath.haversineMeters(queryLat, queryLon, node.splitPoint.lat, node.splitPoint.lon)
                    if (d < bestDist) { bestDist = d; bestData = node.splitPoint.data }

                    val queryAxisVal = if (node.axis == 0) queryLat else queryLon
                    val (near, far) = if (queryAxisVal < node.splitValue) node.left to node.right else node.right to node.left

                    nn(near)   // Always descend near side first

                    // Backtrack into far side only if hyperplane is closer than current best
                    val planeDist = if (node.axis == 0) {
                        abs(queryLat - node.splitValue) * GeoMath.METERS_PER_DEG_LAT
                    } else {
                        abs(queryLon - node.splitValue) * GeoMath.metersPerDegLon(queryLat)
                    }
                    if (planeDist < bestDist) nn(far)
                }
            }
        }

        nn(root)
        return bestData
    }
}

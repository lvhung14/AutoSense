package com.autosense.data.camera.spatial

import kotlin.math.*

/**
 * # PR Quadtree (Point-Region Quadtree) — Educational Implementation
 *
 * ## What is a PR Quadtree?
 * A tree where each node represents a FIXED rectangular region of space.
 * When a region contains too many points (> bucket capacity), it SPLITS into
 * 4 equal quadrants (NW, NE, SW, SE) and redistributes points.
 *
 * Unlike a KD-tree (which splits on a single axis per level), a Quadtree
 * always splits into exactly 4 children simultaneously.
 *
 * ## Build Algorithm — Recursive Region Subdivision:
 *
 *   World bounds: lat[10.70..10.85], lon[106.60..106.75]  (HCMC bounding box)
 *   Bucket capacity = 2
 *
 *   Insert A, B, C (3 points > capacity) → SPLIT root into 4 quadrants:
 *
 *   ┌─────────────┬─────────────┐  lat=10.85
 *   │  NW quadrant │  NE quadrant │
 *   │  [A]        │  [C]         │
 *   ├─────────────┼─────────────┤  lat=10.775
 *   │  SW quadrant │  SE quadrant │
 *   │  [B,D]      │  []           │  ← D added later, SW still has room
 *   └─────────────┴─────────────┘  lat=10.70
 *   lon=106.60  106.675  lon=106.75
 *
 *   If SW gets a 3rd point → SW splits again (recursive):
 *
 *   SW:
 *   ┌────┬────┐
 *   │ [] │ [B]│
 *   ├────┼────┤
 *   │[D] │ [] │
 *   └────┴────┘
 *
 * ## Radius Search — Circle-Rectangle Intersection:
 *
 *   Query Q, radius r:
 *   For each node:
 *   1. Does this node's BoundingBox intersect the search circle?
 *      → If NO: skip entire subtree (PRUNE)
 *      → If YES: recurse into children OR check leaf points
 *
 *   BoundingBox.intersectsCircle() uses closest-point-in-rectangle:
 *     closestLat = query.lat.coerceIn(box.minLat, box.maxLat)
 *     closestLon = query.lon.coerceIn(box.minLon, box.maxLon)
 *     pruneIfTrue: haversine(query, closest) > radius
 *
 * ## Key Weakness — Non-Uniform Data Distribution:
 *
 *   In HCMC: cameras cluster densely downtown, sparse in suburbs.
 *   Dense regions keep splitting → very deep subtrees in city center.
 *   Sparse regions stay as leaves at depth 1.
 *   Result: UNBALANCED depth. The `maxDepth` stat shows this clearly.
 *
 *   Compare with KD-tree: always balanced because median split adapts
 *   to where the data actually is.
 *
 * ## Quadtree vs KD-tree (interview answer):
 *   Quadtree ✓: Simple to implement, easy to visualize/debug
 *   Quadtree ✓: Natural spatial indexing (tiles, map grids)
 *   Quadtree ✓: Insertion/deletion without rebuilding entire tree
 *   Quadtree ✗: World bounds required upfront (what if cameras are worldwide?)
 *   Quadtree ✗: Depth imbalance with clustered data (skewed performance)
 *   Quadtree ✗: 4 children vs KD-tree's 2 → more memory per node
 *
 * @param bounds The world bounding box — ALL points must be within this region.
 *               This is the key constraint vs KD-tree (which has no fixed bounds).
 * @param bucketCapacity Max points per leaf before subdivision. Default=4.
 */
class QuadtreeDemo<T>(
    private val bounds: BoundingBox,
    points: List<GeoPoint<T>>,
    private val bucketCapacity: Int = 4,
) : SpatialIndex<T> {

    // ─── Internal Node Types ──────────────────────────────────────────────────

    /**
     * Internal node representation:
     *
     *   Internal → has 4 child nodes (NW, NE, SW, SE), no points stored here
     *   Leaf     → stores up to [bucketCapacity] points, has a BoundingBox
     *
     * We never store points at Internal nodes — every point lives in exactly one Leaf.
     * This simplifies deletion and redistribution on split.
     */
    private sealed class QNode<out T> {
        abstract val box: BoundingBox
        abstract val depth: Int

        data class Leaf<T>(
            override val box: BoundingBox,
            override val depth: Int,
            val points: MutableList<GeoPoint<T>> = mutableListOf(),
        ) : QNode<T>()

        data class Internal<T>(
            override val box: BoundingBox,
            override val depth: Int,
            // Fixed order: NW(0), NE(1), SW(2), SE(3) — matches BoundingBox.subdivide()
            // List (not Array) avoids JVM array covariance: storing Internal into Leaf[] → ArrayStoreException
            val children: List<QNode<T>>,
        ) : QNode<T>()
    }

    // ─── Build ────────────────────────────────────────────────────────────────

    private var root: QNode<T> = QNode.Leaf(bounds, depth = 0)
    override val size: Int = points.size
    override val maxDepth: Int get() = computeMaxDepth(root)

    init {
        // Insert all points one by one (Quadtree is incrementally built)
        points.forEach { insert(it) }
    }

    /**
     * Insert a point into the quadtree.
     *
     * Walk down to the appropriate leaf, then:
     * - If leaf has room: just add the point
     * - If leaf is full: SPLIT (subdivide into 4) and re-insert all points
     *
     * Note: split may trigger another split if all points land in the same child.
     * Maximum depth is bounded by floating-point precision of lat/lon.
     */
    private fun insert(point: GeoPoint<T>) {
        root = insertInto(root, point)
    }

    private fun insertInto(node: QNode<T>, point: GeoPoint<T>): QNode<T> {
        return when (node) {
            is QNode.Leaf -> {
                if (!node.box.contains(point.lat, point.lon)) return node // out of bounds
                node.points.add(point)
                if (node.points.size > bucketCapacity) {
                    splitLeaf(node)
                } else {
                    node
                }
            }

            is QNode.Internal -> {
                // Route point to the correct quadrant child
                val quadrants = node.box.subdivide()
                val childIndex = quadrants.indexOfFirst { it.contains(point.lat, point.lon) }
                if (childIndex < 0) return node  // shouldn't happen if bounds are correct

                // Build a new children list with the updated child at childIndex
                val newChildren = node.children.toMutableList()
                newChildren[childIndex] = insertInto(node.children[childIndex], point)
                QNode.Internal(node.box, node.depth, newChildren)
            }
        }
    }

    /**
     * Split a full leaf into an Internal node with 4 child leaves.
     *
     * This is the defining operation of a Quadtree.
     * Each child inherits 1/4 of the parent's bounding box.
     * Points are redistributed based on which quadrant they fall in.
     */
    private fun splitLeaf(leaf: QNode.Leaf<T>): QNode<T> {
        val subBoxes = leaf.box.subdivide()  // [NW, NE, SW, SE]
        val childDepth = leaf.depth + 1

        val children: List<QNode<T>> = List(4) { i ->
            QNode.Leaf(subBoxes[i], childDepth)
        }

        var result: QNode<T> = QNode.Internal(leaf.box, leaf.depth, children)

        // Re-insert all points from the old leaf into the new Internal node
        for (p in leaf.points) {
            result = insertInto(result, p)
        }
        return result
    }

    private fun computeMaxDepth(node: QNode<T>): Int = when (node) {
        is QNode.Leaf -> node.depth
        is QNode.Internal -> node.children.maxOf { computeMaxDepth(it) }
    }

    // ─── Radius Search ────────────────────────────────────────────────────────

    override fun searchRadius(
        queryLat: Double,
        queryLon: Double,
        radiusMeters: Double,
    ): List<SearchResult<T>> {
        val results = mutableListOf<SearchResult<T>>()
        collectInRadius(root, queryLat, queryLon, radiusMeters, results)
        return results
    }

    /**
     * Circle-rectangle intersection pruning:
     *   At each Internal node, check if the node's BoundingBox intersects the search circle.
     *   If not → skip entire subtree (PRUNE).
     *   If yes → recurse into all 4 children.
     *
     * This is identical to the R-tree pruning technique — both use rectangle-circle intersection.
     * The difference is that R-tree builds MBRs dynamically around actual points,
     * while Quadtree always uses the fixed geometric subdivision boxes.
     */
    private fun collectInRadius(
        node: QNode<T>,
        lat: Double,
        lon: Double,
        radius: Double,
        results: MutableList<SearchResult<T>>,
    ) {
        // Prune: if node's box doesn't touch the search circle, skip all contents
        if (!node.box.intersectsCircle(lat, lon, radius)) return

        when (node) {
            is QNode.Leaf -> {
                for (p in node.points) {
                    val dist = GeoMath.haversineMeters(lat, lon, p.lat, p.lon)
                    if (dist <= radius) results.add(SearchResult(p.data, dist))
                }
            }
            is QNode.Internal -> {
                for (child in node.children) {
                    collectInRadius(child, lat, lon, radius, results)
                }
            }
        }
    }

    // ─── Traced Search ────────────────────────────────────────────────────────

    override fun searchRadiusTraced(
        queryLat: Double,
        queryLon: Double,
        radiusMeters: Double,
    ): SearchTrace<T> {
        val results = mutableListOf<SearchResult<T>>()
        val log = mutableListOf<String>()
        var nodesVisited = 0
        var nodesPruned = 0

        fun trace(node: QNode<T>, indent: String = "") {
            val boxStr = node.box.toString()
            val intersects = node.box.intersectsCircle(queryLat, queryLon, radiusMeters)

            if (!intersects) {
                nodesPruned++
                log.add("${indent}[depth=${node.depth}] $boxStr → ✂ PRUNED (circle misses box)")
                return
            }

            when (node) {
                is QNode.Leaf -> {
                    nodesVisited++
                    log.add("${indent}[Leaf depth=${node.depth}] $boxStr (${node.points.size} pts)")
                    for (p in node.points) {
                        val dist = GeoMath.haversineMeters(queryLat, queryLon, p.lat, p.lon)
                        val included = dist <= radiusMeters
                        log.add("$indent  '${p.id}' dist=%.1fm → ${if (included) "✓ INCLUDE" else "✗ EXCLUDE"}".format(dist))
                        if (included) results.add(SearchResult(p.data, dist))
                    }
                }
                is QNode.Internal -> {
                    nodesVisited++
                    val quadNames = arrayOf("NW", "NE", "SW", "SE")
                    log.add("${indent}[Internal depth=${node.depth}] $boxStr → circle intersects, check 4 children")
                    node.children.forEachIndexed { i, child ->
                        trace(child, "$indent  ${quadNames[i]}: ")
                    }
                }
            }
        }

        trace(root)
        return SearchTrace(results, log, nodesVisited, nodesPruned)
    }
}

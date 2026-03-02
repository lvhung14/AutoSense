package com.autosense.data.camera.spatial

import kotlin.math.*

/**
 * # R-Tree (Rectangle Tree) — Educational STR Bulk-Load Implementation
 *
 * ## What is an R-Tree?
 * A tree where each node stores a Minimum Bounding Rectangle (MBR) — the smallest
 * rectangle that contains all points/rectangles in its subtree.
 *
 * Unlike KD-tree (hyperplane splits) and Quadtree (fixed quadrant splits),
 * R-tree MBRs are computed DYNAMICALLY from the actual data distribution.
 *
 * ## Build Algorithm — STR (Sort-Tile-Recursive) Bulk Loading:
 *
 *   STR is optimal for static datasets (all points known at build time).
 *   Incremental insertion (one-by-one) is also possible but produces less efficient trees.
 *
 *   1. Sort ALL points by latitude (sort the "tiles" west-to-east strips)
 *   2. Divide into vertical strips of size √n points each
 *   3. Within each strip, sort by longitude
 *   4. Group into pages of M points each → these become leaf nodes
 *   5. Recursively build the tree bottom-up from leaf nodes
 *
 *   Example: 9 points, M=3 (max per node):
 *
 *   Step 1: Sort by lat:  [A,B,C,D,E,F,G,H,I]
 *   Step 2: Strip size = √9 = 3 → 3 vertical strips of 3 pts each
 *           Strip1=[A,B,C]  Strip2=[D,E,F]  Strip3=[G,H,I]
 *   Step 3: Within each strip, sort by lon
 *   Step 4: Group into leaves (M=3): [A,B,C] [D,E,F] [G,H,I]
 *   Step 5: Build leaf MBRs:
 *
 *   ┌────────────┐  ┌────────────┐  ┌────────────┐
 *   │  MBR1      │  │  MBR2      │  │  MBR3      │
 *   │ A  B  C    │  │ D  E  F    │  │ G  H  I    │
 *   └────────────┘  └────────────┘  └────────────┘
 *        └────────────────┴────────────────┘
 *                     Parent MBR
 *              (covers all 3 leaf MBRs)
 *
 * ## Radius Search — MBR Circle Intersection:
 *
 *   Query Q, radius r:
 *   For each node, test: does node.MBR intersect the search circle?
 *     → Uses BoundingBox.intersectsCircle() (closest point in rectangle)
 *     → If no intersection: PRUNE entire subtree
 *     → If intersection: recurse into all children
 *
 * ## The KEY Weakness — MBR Overlap:
 *
 *   MBRs of sibling nodes CAN overlap (unlike KD-tree hyperplanes which never overlap).
 *   When the query circle touches an overlapping region, BOTH children must be searched.
 *
 *   Example:
 *   ┌─────────────────────────────────────────────┐
 *   │               Parent MBR                    │
 *   │  ┌─────────────┐   ┌─────────────┐          │
 *   │  │  Left MBR   │   │  Right MBR  │          │
 *   │  │    A  B      │   │  D  E  F   │          │
 *   │  └──────────────┘   └─────────────┘          │
 *   │        C lives here — overlaps both          │
 *   └─────────────────────────────────────────────┘
 *
 *   Overlap is an intrinsic property of R-trees with arbitrary point distributions.
 *   KD-tree hyperplanes are DISJOINT (no overlap ever) — this is why KD-tree is
 *   often more efficient for point queries.
 *
 *   R-trees excel when the stored data are RECTANGLES (building footprints, road segments),
 *   not points. For point-only data (cameras), KD-tree wins.
 *
 * ## R-Tree vs KD-Tree vs Quadtree (interview answer):
 *   R-tree ✓: Supports rectangle data natively (road geofences, polygon regions)
 *   R-tree ✓: No fixed world bounds required (unlike Quadtree)
 *   R-tree ✓: Dynamic insertion possible (Guttman 1984 algorithm)
 *   R-tree ✗: MBR overlap causes extra traversal near boundaries
 *   R-tree ✗: More complex to implement correctly (split policy matters)
 *   R-tree ✗: For pure point data, KD-tree is simpler and equally fast
 *
 *   In practice: SQLite has a built-in R*Tree virtual table (a refinement of R-tree)
 *   used by systems like PostGIS, SpatiaLite, and Android's SQLite.
 *
 * @param maxPerNode Maximum points per leaf node. Default=4.
 */
class RTreeDemo<T>(
    points: List<GeoPoint<T>>,
    private val maxPerNode: Int = 4,
) : SpatialIndex<T> {

    // ─── Internal Node Types ──────────────────────────────────────────────────

    /**
     * RNode represents a node in the R-tree:
     *
     *   Leaf     → stores actual GeoPoints + their MBR
     *   Internal → stores child RNodes + their combined MBR
     *
     * The MBR at each node is the tight bounding rectangle of ALL its contents.
     * This is recomputed at build time (STR) and would be updated on insertion.
     */
    private sealed class RNode<out T> {
        abstract val mbr: BoundingBox
        abstract val depth: Int

        data class Leaf<T>(
            override val mbr: BoundingBox,
            override val depth: Int,
            val points: List<GeoPoint<T>>,
        ) : RNode<T>()

        data class Internal<T>(
            override val mbr: BoundingBox,
            override val depth: Int,
            val children: List<RNode<T>>,
        ) : RNode<T>()
    }

    // ─── Build — STR Bulk Loading ─────────────────────────────────────────────

    private val root: RNode<T>? = if (points.isEmpty()) null else buildSTR(points, depth = 0)
    override val size: Int = points.size
    override val maxDepth: Int = if (root == null) 0 else computeMaxDepth(root)

    /**
     * Sort-Tile-Recursive (STR) bulk loading.
     *
     * Why STR instead of one-by-one insertion?
     * - STR minimizes MBR overlap between siblings → better pruning at query time
     * - STR is O(n log n) with excellent cache locality
     * - Perfect for static datasets (camera database loaded at app startup)
     *
     * STR insight: by sorting on lat first, we create "horizontal strips" of points.
     * Sorting on lon within each strip packs nearby points together → small MBRs.
     */
    private fun buildSTR(points: List<GeoPoint<T>>, depth: Int): RNode<T> {
        // Base case: few enough points for a leaf node
        if (points.size <= maxPerNode) {
            return RNode.Leaf(
                mbr = GeoMath.mbrOfPoints(points),
                depth = depth,
                points = points,
            )
        }

        // Step 1: Sort by latitude (creates horizontal "tiles")
        val sortedByLat = points.sortedBy { it.lat }

        // Step 2: Determine strip size = √n (number of points per vertical strip)
        val stripSize = ceil(sqrt(points.size.toDouble())).toInt().coerceAtLeast(1)
        val numStrips = ceil(points.size.toDouble() / stripSize).toInt()

        // Step 3: For each strip, sort by longitude and pack into leaf-sized groups
        val leafGroups = mutableListOf<List<GeoPoint<T>>>()
        for (stripIdx in 0 until numStrips) {
            val from = stripIdx * stripSize
            val to = minOf(from + stripSize, points.size)
            val strip = sortedByLat.subList(from, to).sortedBy { it.lon }

            // Pack strip into pages of maxPerNode
            var i = 0
            while (i < strip.size) {
                leafGroups.add(strip.subList(i, minOf(i + maxPerNode, strip.size)))
                i += maxPerNode
            }
        }

        // Step 4: Build leaf nodes for each group
        val childNodes: List<RNode<T>> = leafGroups.map { group ->
            if (group.size <= maxPerNode) {
                RNode.Leaf(GeoMath.mbrOfPoints(group), depth + 1, group)
            } else {
                buildSTR(group, depth + 1)
            }
        }

        // Step 5: If we have more child nodes than maxPerNode, recursively pack them
        return packIntoInternal(childNodes, depth)
    }

    /**
     * Recursively group child nodes into Internal nodes of maxPerNode children.
     * This builds the tree bottom-up — exactly what "bulk loading" means.
     */
    private fun packIntoInternal(children: List<RNode<T>>, depth: Int): RNode<T> {
        if (children.size <= maxPerNode) {
            val mbr = GeoMath.mbrOfBoxes(children.map { it.mbr })
            return RNode.Internal(mbr, depth, children)
        }

        // Need another level of grouping
        val groups = children.chunked(maxPerNode)
        val nextLevel: List<RNode<T>> = groups.map { group ->
            val mbr = GeoMath.mbrOfBoxes(group.map { it.mbr })
            RNode.Internal(mbr, depth, group)
        }
        return packIntoInternal(nextLevel, depth - 1)
    }

    private fun computeMaxDepth(node: RNode<T>): Int = when (node) {
        is RNode.Leaf -> node.depth
        is RNode.Internal -> node.children.maxOf { computeMaxDepth(it) }
    }

    // ─── Radius Search ────────────────────────────────────────────────────────

    override fun searchRadius(
        queryLat: Double,
        queryLon: Double,
        radiusMeters: Double,
    ): List<SearchResult<T>> {
        val results = mutableListOf<SearchResult<T>>()
        if (root != null) collectInRadius(root, queryLat, queryLon, radiusMeters, results)
        return results
    }

    /**
     * MBR-based pruning:
     *   At each node, test if its MBR intersects the query circle.
     *   If NOT → prune the entire subtree (no point inside can be within radius).
     *   If YES → check children or individual points.
     *
     * KEY DIFFERENCE from KD-tree:
     *   KD-tree tests a HALF-SPACE (hyperplane), which divides space into exactly 2 disjoint parts.
     *   R-tree tests a RECTANGLE, which may OVERLAP with sibling rectangles.
     *   → Overlap forces visiting multiple children even when only one might contain a result.
     */
    private fun collectInRadius(
        node: RNode<T>,
        lat: Double,
        lon: Double,
        radius: Double,
        results: MutableList<SearchResult<T>>,
    ) {
        // Prune: MBR doesn't intersect search circle → no point inside can match
        if (!node.mbr.intersectsCircle(lat, lon, radius)) return

        when (node) {
            is RNode.Leaf -> {
                for (p in node.points) {
                    val dist = GeoMath.haversineMeters(lat, lon, p.lat, p.lon)
                    if (dist <= radius) results.add(SearchResult(p.data, dist))
                }
            }
            is RNode.Internal -> {
                // Must check ALL children whose MBR intersects — can't skip based on one child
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

        fun trace(node: RNode<T>, indent: String = "") {
            val intersects = node.mbr.intersectsCircle(queryLat, queryLon, radiusMeters)

            // Compute closest-point distance for logging (the actual MBR-circle distance)
            val closestLat = queryLat.coerceIn(node.mbr.minLat, node.mbr.maxLat)
            val closestLon = queryLon.coerceIn(node.mbr.minLon, node.mbr.maxLon)
            val mbrDist = GeoMath.haversineMeters(queryLat, queryLon, closestLat, closestLon)

            if (!intersects) {
                nodesPruned++
                log.add("${indent}MBR${node.mbr} closestPt=%.1fm > radius → ✂ PRUNED".format(mbrDist))
                return
            }

            when (node) {
                is RNode.Leaf -> {
                    nodesVisited++
                    log.add("${indent}[Leaf depth=${node.depth}] MBR${node.mbr} mbrDist=%.1fm → intersects".format(mbrDist))
                    for (p in node.points) {
                        val dist = GeoMath.haversineMeters(queryLat, queryLon, p.lat, p.lon)
                        val included = dist <= radiusMeters
                        log.add("$indent  '${p.id}' dist=%.1fm → ${if (included) "✓ INCLUDE" else "✗ EXCLUDE"}".format(dist))
                        if (included) results.add(SearchResult(p.data, dist))
                    }
                }
                is RNode.Internal -> {
                    nodesVisited++
                    log.add("${indent}[Internal depth=${node.depth}] MBR${node.mbr} mbrDist=%.1fm → check ${node.children.size} children".format(mbrDist))

                    // Demonstrate potential MBR overlap: count how many children also intersect
                    val intersectingChildren = node.children.count { it.mbr.intersectsCircle(queryLat, queryLon, radiusMeters) }
                    if (intersectingChildren > 1) {
                        log.add("$indent  ⚠ MBR OVERLAP: $intersectingChildren/${node.children.size} children intersect query circle → must visit all")
                    }

                    for (child in node.children) {
                        trace(child, "$indent  ")
                    }
                }
            }
        }

        if (root != null) trace(root)
        return SearchTrace(results, log, nodesVisited, nodesPruned)
    }
}

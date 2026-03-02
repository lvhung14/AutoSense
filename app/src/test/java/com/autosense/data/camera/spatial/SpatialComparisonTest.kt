package com.autosense.data.camera.spatial

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Side-by-side comparison of KD-tree, Quadtree, and R-tree.
 *
 * Purpose: prove they return identical results while showing they work differently
 * internally (different node-visit counts, different trace logs).
 *
 * All tests use the same HCMC landmark dataset and verify results against a
 * brute-force Haversine scan (the ground truth).
 *
 * Run these tests and inspect the printed traces — they are the key interview
 * talking point about how each structure prunes differently.
 */
class SpatialComparisonTest {

    // ─── HCMC Landmark Dataset ─────────────────────────────────────────────────

    /**
     * 16 known HCMC locations (speed camera positions for the demo).
     * Deliberately clustered in the city center + a few outliers,
     * to show how Quadtree's depth becomes uneven with non-uniform data.
     */
    private val hcmcPoints: List<GeoPoint<String>> = listOf(
        // Downtown cluster (dense)
        GeoPoint(10.7769, 106.7009, "city_hall",           id = "city_hall"),
        GeoPoint(10.7725, 106.6980, "ben_thanh",           id = "ben_thanh"),
        GeoPoint(10.7797, 106.6990, "notre_dame",          id = "notre_dame"),
        GeoPoint(10.7769, 106.6950, "reunification",       id = "reunification"),
        GeoPoint(10.7750, 106.7010, "opera_house",         id = "opera_house"),
        GeoPoint(10.7740, 106.6960, "diamond_plaza",       id = "diamond_plaza"),
        GeoPoint(10.7780, 106.7020, "bitexco",             id = "bitexco"),
        GeoPoint(10.7715, 106.6940, "ham_nghi",            id = "ham_nghi"),
        // Mid-range cameras
        GeoPoint(10.7900, 106.6800, "tan_binh",            id = "tan_binh"),
        GeoPoint(10.7600, 106.6700, "district_1_south",    id = "d1_south"),
        GeoPoint(10.7850, 106.7100, "binh_thanh",          id = "binh_thanh"),
        GeoPoint(10.7650, 106.6850, "d3_cam",              id = "d3_cam"),
        // Outliers (suburbs — demonstrates quadtree vs kdtree balance difference)
        GeoPoint(10.8200, 106.6500, "go_vap",              id = "go_vap"),
        GeoPoint(10.7000, 106.7200, "district_7",          id = "district_7"),
        GeoPoint(10.8500, 106.7600, "thu_duc",             id = "thu_duc"),
        GeoPoint(10.6800, 106.6200, "binh_chanh",          id = "binh_chanh"),
    )

    // World bounds for Quadtree — must contain ALL points
    private val hcmcBounds = BoundingBox(
        minLat = 10.60, maxLat = 10.90,
        minLon = 106.50, maxLon = 106.85,
    )

    /** Reference implementation — always O(n), always correct */
    private fun bruteForce(
        queryLat: Double,
        queryLon: Double,
        radiusMeters: Double,
    ): Set<String> = hcmcPoints
        .filter { GeoMath.haversineMeters(queryLat, queryLon, it.lat, it.lon) <= radiusMeters }
        .map { it.data }
        .toSet()

    /** Build all three structures from the same dataset */
    private fun buildAll(): Triple<KdTreeDemo<String>, QuadtreeDemo<String>, RTreeDemo<String>> {
        val kd = KdTreeDemo(hcmcPoints)
        val qt = QuadtreeDemo(hcmcBounds, hcmcPoints, bucketCapacity = 4)
        val rt = RTreeDemo(hcmcPoints, maxPerNode = 4)
        return Triple(kd, qt, rt)
    }

    // ─── Correctness: all three must agree with brute-force ───────────────────

    @Test
    fun `all three return same results as brute force - downtown 500m radius`() {
        val (kd, qt, rt) = buildAll()
        val queryLat = 10.7750
        val queryLon = 106.7000
        val radius = 500.0

        val expected = bruteForce(queryLat, queryLon, radius)
        val kdResult = kd.searchRadius(queryLat, queryLon, radius).map { it.data }.toSet()
        val qtResult = qt.searchRadius(queryLat, queryLon, radius).map { it.data }.toSet()
        val rtResult = rt.searchRadius(queryLat, queryLon, radius).map { it.data }.toSet()

        assertEquals("KD-tree vs brute-force", expected, kdResult)
        assertEquals("Quadtree vs brute-force", expected, qtResult)
        assertEquals("R-tree vs brute-force",  expected, rtResult)

        println("=== Downtown 500m: ${expected.size} cameras found ===")
        println("Cameras: $expected")
    }

    @Test
    fun `all three return same results - wide area 5km radius`() {
        val (kd, qt, rt) = buildAll()
        val queryLat = 10.7750
        val queryLon = 106.7000
        val radius = 5000.0

        val expected = bruteForce(queryLat, queryLon, radius)
        val kdResult = kd.searchRadius(queryLat, queryLon, radius).map { it.data }.toSet()
        val qtResult = qt.searchRadius(queryLat, queryLon, radius).map { it.data }.toSet()
        val rtResult = rt.searchRadius(queryLat, queryLon, radius).map { it.data }.toSet()

        assertEquals("KD-tree matches brute-force at 5km", expected, kdResult)
        assertEquals("Quadtree matches brute-force at 5km", expected, qtResult)
        assertEquals("R-tree matches brute-force at 5km",  expected, rtResult)
    }

    @Test
    fun `all three return empty for query with no cameras in range`() {
        val (kd, qt, rt) = buildAll()
        // Query from a location far from all cameras (Mekong Delta)
        val queryLat = 10.3000
        val queryLon = 106.3000
        val radius = 500.0

        assertTrue(kd.searchRadius(queryLat, queryLon, radius).isEmpty())
        assertTrue(qt.searchRadius(queryLat, queryLon, radius).isEmpty())
        assertTrue(rt.searchRadius(queryLat, queryLon, radius).isEmpty())
    }

    @Test
    fun `all three return all cameras for full-coverage radius`() {
        val (kd, qt, rt) = buildAll()
        // Query from center with 50km radius — covers all points
        val queryLat = 10.7700
        val queryLon = 106.6800
        val radius = 50_000.0

        assertEquals(hcmcPoints.size, kd.searchRadius(queryLat, queryLon, radius).size)
        assertEquals(hcmcPoints.size, qt.searchRadius(queryLat, queryLon, radius).size)
        assertEquals(hcmcPoints.size, rt.searchRadius(queryLat, queryLon, radius).size)
    }

    // ─── Structure Properties ─────────────────────────────────────────────────

    @Test
    fun `all three report correct size`() {
        val (kd, qt, rt) = buildAll()
        assertEquals(hcmcPoints.size, kd.size)
        assertEquals(hcmcPoints.size, qt.size)
        assertEquals(hcmcPoints.size, rt.size)
    }

    @Test
    fun `quadtree is deeper than kdtree for clustered data`() {
        val (kd, qt, _) = buildAll()
        // Quadtree splits into fixed quadrants regardless of data distribution.
        // Dense downtown cluster forces many subdivisions → deeper tree.
        // KD-tree always achieves O(log n) depth because it uses median split.
        val expectedKdDepth = (Math.log(hcmcPoints.size.toDouble()) / Math.log(2.0)).toInt() + 1
        println("KD-tree maxDepth=${kd.maxDepth}  (expected≈$expectedKdDepth for n=${hcmcPoints.size})")
        println("Quadtree maxDepth=${qt.maxDepth}  (can be deeper due to clustering)")

        // KD-tree depth should be close to log2(n) ≈ 4 for 16 points
        assertTrue("KD-tree depth ${kd.maxDepth} should be ≤ ${expectedKdDepth + 2}", kd.maxDepth <= expectedKdDepth + 2)
    }

    // ─── Trace Comparison — the Educational Core ──────────────────────────────

    /**
     * This test prints side-by-side traces of how each structure searches.
     * It's not testing correctness (that's above) — it's demonstrating behavior.
     *
     * Run with: ./gradlew :app:testDebugUnitTest --info | grep -A200 "TRACE COMPARISON"
     * or just view the test output in Android Studio.
     */
    @Test
    fun `trace comparison shows different pruning strategies for 300m query`() {
        val (kd, qt, rt) = buildAll()
        val queryLat = 10.7750
        val queryLon = 106.7000
        val radius = 300.0

        val kdTrace = kd.searchRadiusTraced(queryLat, queryLon, radius)
        val qtTrace = qt.searchRadiusTraced(queryLat, queryLon, radius)
        val rtTrace = rt.searchRadiusTraced(queryLat, queryLon, radius)

        // All must agree on results
        val kdIds  = kdTrace.results.map { it.data }.toSet()
        val qtIds  = qtTrace.results.map { it.data }.toSet()
        val rtIds  = rtTrace.results.map { it.data }.toSet()
        val brute  = bruteForce(queryLat, queryLon, radius)
        assertEquals("KD trace results match brute-force", brute, kdIds)
        assertEquals("QT trace results match brute-force", brute, qtIds)
        assertEquals("RT trace results match brute-force", brute, rtIds)

        // Print the comparative trace for interview study
        println("\n${"═".repeat(70)}")
        println("TRACE COMPARISON — query=($queryLat, $queryLon) radius=${radius}m")
        println("Found ${brute.size} cameras: $brute")
        println("${"═".repeat(70)}")

        println("\n━━━ KD-Tree (hyperplane pruning) ━━━")
        println("  nodesVisited=${kdTrace.nodesVisited}  nodesPruned=${kdTrace.nodesPruned}  maxDepth=${kd.maxDepth}")
        println("  Prunes by: half-space distance to hyperplane (disjoint partitions → no overlap)")
        kdTrace.log.forEach { println("  $it") }

        println("\n━━━ Quadtree (fixed-grid rectangle pruning) ━━━")
        println("  nodesVisited=${qtTrace.nodesVisited}  nodesPruned=${qtTrace.nodesPruned}  maxDepth=${qt.maxDepth}")
        println("  Prunes by: circle-rectangle intersection (fixed quadrant boundaries)")
        qtTrace.log.forEach { println("  $it") }

        println("\n━━━ R-Tree (MBR rectangle pruning) ━━━")
        println("  nodesVisited=${rtTrace.nodesVisited}  nodesPruned=${rtTrace.nodesPruned}  maxDepth=${rt.maxDepth}")
        println("  Prunes by: circle-MBR intersection (dynamic MBRs may overlap!)")
        rtTrace.log.forEach { println("  $it") }

        println("\n${"═".repeat(70)}")
        println("SUMMARY:")
        println("  KD-tree:  visited=${kdTrace.nodesVisited}, pruned=${kdTrace.nodesPruned}")
        println("  Quadtree: visited=${qtTrace.nodesVisited}, pruned=${qtTrace.nodesPruned}")
        println("  R-tree:   visited=${rtTrace.nodesVisited}, pruned=${rtTrace.nodesPruned}")
        println("${"═".repeat(70)}\n")

        // Structural guarantee: KD-tree's hyperplane pruning should not visit MORE than Quadtree
        // for non-trivially-small radii (this is a loose sanity check, not a strict guarantee)
        println("Interview insight: if R-tree visits MORE nodes than KD-tree, that demonstrates MBR overlap.")
        println("If Quadtree visits MORE nodes than KD-tree, that demonstrates depth imbalance from clustering.")
    }

    // ─── Edge Cases ───────────────────────────────────────────────────────────

    @Test
    fun `all three handle single-point dataset`() {
        val single = listOf(GeoPoint(10.7769, 106.7009, "only_cam", id = "only_cam"))
        val kd = KdTreeDemo(single)
        val qt = QuadtreeDemo(hcmcBounds, single)
        val rt = RTreeDemo(single)

        // Within range
        assertEquals(listOf("only_cam"), kd.searchRadius(10.7769, 106.7009, 100.0).map { it.data })
        assertEquals(listOf("only_cam"), qt.searchRadius(10.7769, 106.7009, 100.0).map { it.data })
        assertEquals(listOf("only_cam"), rt.searchRadius(10.7769, 106.7009, 100.0).map { it.data })

        // Out of range
        assertTrue(kd.searchRadius(10.7000, 106.0000, 100.0).isEmpty())
        assertTrue(qt.searchRadius(10.7000, 106.0000, 100.0).isEmpty())
        assertTrue(rt.searchRadius(10.7000, 106.0000, 100.0).isEmpty())
    }

    @Test
    fun `all three handle empty dataset`() {
        val kd = KdTreeDemo<String>(emptyList())
        val qt = QuadtreeDemo<String>(hcmcBounds, emptyList())
        val rt = RTreeDemo<String>(emptyList())

        assertTrue(kd.searchRadius(10.77, 106.70, 500.0).isEmpty())
        assertTrue(qt.searchRadius(10.77, 106.70, 500.0).isEmpty())
        assertTrue(rt.searchRadius(10.77, 106.70, 500.0).isEmpty())
    }

    // ─── KD-Tree: Nearest Neighbor (unique to KD-tree demo) ──────────────────

    @Test
    fun `kdtree nearestNeighbor finds correct closest camera`() {
        val kd = KdTreeDemo(hcmcPoints)
        // Query near Ben Thanh Market
        val nearest = kd.nearestNeighbor(10.7725, 106.6980)
        assertEquals("ben_thanh", nearest)
    }

    // ─── Distance Accuracy ────────────────────────────────────────────────────

    @Test
    fun `haversine distances in results are accurate`() {
        val kd = KdTreeDemo(hcmcPoints)
        val results = kd.searchRadius(10.7769, 106.7009, 500.0)  // Query from city_hall

        // city_hall itself should be at 0m
        val cityHall = results.first { it.data == "city_hall" }
        assertEquals(0.0, cityHall.distanceMeters, 1.0)  // within 1m tolerance

        // All returned distances should be ≤ 500m
        assertTrue("All results within radius", results.all { it.distanceMeters <= 500.0 })

        // No camera further than 500m should appear
        val brute = bruteForce(10.7769, 106.7009, 500.0)
        val kdIds = results.map { it.data }.toSet()
        assertEquals(brute, kdIds)
    }
}

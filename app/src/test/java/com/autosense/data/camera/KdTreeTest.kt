package com.autosense.data.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.test.assertNotNull

/**
 * Unit tests for KdTree radius search and nearest-neighbor.
 *
 * Testing approach:
 * 1. Correctness: verify results match brute-force Haversine scan
 * 2. Edge cases: empty tree, single point, boundary conditions
 * 3. Real coordinates: known HCMC landmarks to verify haversine accuracy
 * 4. Pruning verification: ensure far subtrees are correctly excluded
 */
class KdTreeTest {

    /** Build a tree of (label, lat, lon) points */
    private fun treeOf(vararg points: Triple<String, Double, Double>): KdTree<String> {
        val kdPoints = points.map { (label, lat, lon) ->
            KdTree.KdPoint(lat = lat, lon = lon, data = label)
        }
        return KdTree(kdPoints)
    }

    /** Brute-force reference implementation — always O(n), always correct */
    private fun bruteForce(
        points: List<Triple<String, Double, Double>>,
        queryLat: Double,
        queryLon: Double,
        radiusMeters: Double,
    ): Set<String> = points
        .filter { (_, lat, lon) ->
            KdTree.haversineMeters(queryLat, queryLon, lat, lon) <= radiusMeters
        }
        .map { it.first }
        .toSet()

    // ─── Basic correctness ─────────────────────────────────────────────────────

    @Test
    fun `empty tree returns empty list`() {
        val tree = KdTree<String>(emptyList())
        val result = tree.withinRadius(10.0, 106.0, 1000.0)
        assertTrue(result.isEmpty())
    }

    @Test
    fun `single point within radius is returned`() {
        val tree = treeOf(Triple("cam1", 10.762622, 106.660172))
        val result = tree.withinRadius(10.762622, 106.660172, 100.0)
        assertEquals(listOf("cam1"), result)
    }

    @Test
    fun `single point outside radius is not returned`() {
        // Camera at HCMC City Hall
        val tree = treeOf(Triple("cam1", 10.7769, 106.7009))
        // Query from 2km away
        val result = tree.withinRadius(10.762622, 106.660172, 100.0)  // 100m radius
        assertTrue(result.isEmpty())
    }

    @Test
    fun `point just inside radius boundary is included`() {
        val queryLat = 10.762622
        val queryLon = 106.660172
        val radiusMeters = 500.0

        // Place camera at 498m north — safely inside the 500m radius.
        // We avoid testing exact boundary due to floating-point differences between
        // the METERS_PER_DEG_LAT approximation and the actual Haversine Earth model.
        val cameraLat = queryLat + (498.0 / KdTree.METERS_PER_DEG_LAT)
        val cameraLon = queryLon

        val actualDist = KdTree.haversineMeters(queryLat, queryLon, cameraLat, cameraLon)
        assertTrue("Camera should be < 500m away, was $actualDist", actualDist < radiusMeters)

        val tree = treeOf(Triple("near_boundary_cam", cameraLat, cameraLon))
        val result = tree.withinRadius(queryLat, queryLon, radiusMeters)
        assertEquals(listOf("near_boundary_cam"), result)
    }

    @Test
    fun `point just outside radius is excluded`() {
        val queryLat = 10.762622
        val queryLon = 106.660172
        val radiusMeters = 500.0

        // Place camera 501m away
        val cameraLat = queryLat + (501.0 / KdTree.METERS_PER_DEG_LAT)

        val tree = treeOf(Triple("just_outside", cameraLat, queryLon))
        val result = tree.withinRadius(queryLat, queryLon, radiusMeters)
        assertTrue(result.isEmpty())
    }

    // ─── Multiple points ───────────────────────────────────────────────────────

    @Test
    fun `returns correct subset from multiple points`() {
        // Known HCMC landmarks (approximate coordinates)
        val points = listOf(
            Triple("city_hall", 10.7769, 106.7009),       // ~1.9km from query
            Triple("ben_thanh", 10.7725, 106.6980),       // ~1.4km
            Triple("notre_dame", 10.7797, 106.6990),      // ~2.2km
            Triple("reunification", 10.7769, 106.6950),   // ~1.5km
            Triple("nearby_cam", 10.7630, 106.6610),      // ~20m — should be inside 100m
        )
        val queryLat = 10.7628
        val queryLon = 106.6608
        val radiusMeters = 200.0

        val tree = KdTree(points.map { (l, lat, lon) -> KdTree.KdPoint(lat, lon, l) })
        val result = tree.withinRadius(queryLat, queryLon, radiusMeters).toSet()
        val expected = bruteForce(points, queryLat, queryLon, radiusMeters)

        assertEquals("KD-tree result must match brute-force", expected, result)
    }

    @Test
    fun `results match brute force for 50 random points`() {
        // Generate 50 points in a grid pattern around HCMC
        val points = (0 until 50).map { i ->
            Triple(
                "cam_$i",
                10.6 + (i % 10) * 0.02,   // lat: 10.6 to 10.78
                106.5 + (i / 10) * 0.02,  // lon: 106.5 to 106.58
            )
        }

        val tree = KdTree(points.map { (l, lat, lon) -> KdTree.KdPoint(lat, lon, l) })

        // Query from center with 2km radius
        val queryLat = 10.70
        val queryLon = 106.55
        val radiusMeters = 2000.0

        val kdResult = tree.withinRadius(queryLat, queryLon, radiusMeters).toSet()
        val bruteResult = bruteForce(points, queryLat, queryLon, radiusMeters)

        assertEquals("KD-tree must return same set as brute-force for 50 points", bruteResult, kdResult)
    }

    // ─── Haversine accuracy ────────────────────────────────────────────────────

    @Test
    fun `haversine distance is accurate for real HCMC coordinates`() {
        // City Hall to Ben Thanh Market: ~580m (approximate)
        val dist = KdTree.haversineMeters(
            lat1 = 10.7769, lon1 = 106.7009,  // City Hall
            lat2 = 10.7725, lon2 = 106.6980,  // Ben Thanh
        )
        // Should be in the 500-700m range
        assertTrue("Expected 500-700m but got ${dist}m", dist in 500.0..700.0)
    }

    // ─── Nearest neighbor ─────────────────────────────────────────────────────

    @Test
    fun `nearest neighbor returns closest point`() {
        val points = listOf(
            Triple("close", 10.7630, 106.6610),   // ~20m
            Triple("medium", 10.7700, 106.6650),  // ~900m
            Triple("far", 10.7900, 106.6800),     // ~3km
        )
        val tree = KdTree(points.map { (l, lat, lon) -> KdTree.KdPoint(lat, lon, l) })
        val nearest = tree.nearestNeighbor(10.762622, 106.660172)
        assertEquals("close", nearest)
    }

    @Test
    fun `nearest neighbor on empty tree returns null`() {
        val tree = KdTree<String>(emptyList())
        assertNull(tree.nearestNeighbor(10.0, 106.0))
    }

    // ─── Longitude degree correction at different latitudes ───────────────────

    @Test
    fun `longitude degree conversion is smaller at higher latitudes`() {
        // At equator (0°): 1° lon ≈ 111,111m
        // At 60° latitude: 1° lon ≈ 55,556m (cos(60°) = 0.5)
        val atEquator = KdTree.metersPerDegLon(0.0)
        val at60Deg = KdTree.metersPerDegLon(60.0)

        assertEquals(KdTree.METERS_PER_DEG_LAT, atEquator, 1.0)
        assertEquals(KdTree.METERS_PER_DEG_LAT * 0.5, at60Deg, 100.0)  // ~100m tolerance
    }
}

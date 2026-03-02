package com.autosense.data.camera

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert

/**
 * Room DAO for speed camera persistence.
 *
 * Query design notes:
 *
 * 1. getCamerasInBoundingBox() uses the composite (lat, lon) B-tree index.
 *    Returns a superset of the true radius — the KD-tree does exact filtering.
 *    This two-phase approach (bounding box → KD-tree exact) is efficient because:
 *    - SQL handles the O(log n) B-tree lookup
 *    - Java/Kotlin handles the O(k) haversine checks on the small candidate set
 *
 * 2. @Upsert replaces @Insert(onConflict = REPLACE) in Room 2.5+.
 *    This is idiomatic for camera data sync: if a camera moves, upsert updates it.
 *
 * 3. All functions are suspend — they must run on a coroutine (Room enforces this
 *    to prevent main-thread I/O — a common mistake in Android development).
 */
@Dao
interface CameraDao {

    /**
     * Bounding box pre-filter query.
     * Returns cameras whose lat/lon fall within the given rectangle.
     * Result is a superset of cameras within a circular radius — the caller
     * applies exact Haversine filtering for the final set.
     *
     * Indexed on (lat, lon) composite B-tree → fast range scan.
     */
    @Query("""
        SELECT * FROM speed_cameras
        WHERE lat BETWEEN :minLat AND :maxLat
        AND lon BETWEEN :minLon AND :maxLon
        AND country = :country
    """)
    suspend fun getCamerasInBoundingBox(
        minLat: Double,
        maxLat: Double,
        minLon: Double,
        maxLon: Double,
        country: String = "VN",
    ): List<SpeedCameraEntity>

    @Upsert
    suspend fun upsertCameras(cameras: List<SpeedCameraEntity>)

    @Query("SELECT COUNT(*) FROM speed_cameras")
    suspend fun count(): Int

    @Query("DELETE FROM speed_cameras WHERE country = :country AND last_updated_ms < :olderThanMs")
    suspend fun deleteStale(country: String, olderThanMs: Long)

    /*
     * ─── Interview talking point: SQLite R-tree alternative ─────────────────
     *
     * For > 500k cameras, replace the above with an R-tree virtual table:
     *
     *   // In CameraDatabase onCreate():
     *   db.execSQL("""
     *     CREATE VIRTUAL TABLE IF NOT EXISTS camera_rtree
     *     USING rtree(id, min_lat, max_lat, min_lon, max_lon)
     *   """)
     *
     *   // Then populate it alongside the main table insert.
     *   // Query:
     *   @RawQuery
     *   suspend fun getCamerasViaRtree(query: SupportSQLiteQuery): List<SpeedCameraEntity>
     *
     *   // Usage:
     *   val q = SimpleSQLiteQuery("""
     *     SELECT c.* FROM speed_cameras c
     *     JOIN camera_rtree r ON c.id = r.id
     *     WHERE r.min_lat >= $minLat AND r.max_lat <= $maxLat
     *     AND r.min_lon >= $minLon AND r.max_lon <= $maxLon
     *   """)
     *
     * R-tree gives true O(log n) bounding box with no false positives.
     * Trade-off: more complex schema, no Room type safety on the @RawQuery.
     * ────────────────────────────────────────────────────────────────────────
     */
}

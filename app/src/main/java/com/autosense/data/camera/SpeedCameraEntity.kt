package com.autosense.data.camera

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.autosense.domain.model.CameraType
import com.autosense.domain.model.SpeedCamera

/**
 * Room database entity for speed cameras.
 *
 * Index strategy:
 * - B-tree composite index on (lat, lon): enables the bounding box query
 *   WHERE lat BETWEEN ? AND ? AND lon BETWEEN ? AND ? to use the index.
 * - Single-column indexes on lat and lon separately are less effective for range queries
 *   because the query optimizer typically only uses one index per table scan.
 *
 * ─────────────────────────────────────────────────────────────
 * Bounding box query O(n) vs SQLite R-tree virtual table O(log n)
 * ─────────────────────────────────────────────────────────────
 * This implementation uses a B-tree indexed bounding box query:
 * - Simple to implement (standard Room @Query)
 * - Excellent performance for < 100k cameras (the typical national database)
 * - The bounding box returns a small candidate set → KD-tree then does exact filtering
 *
 * SQLite R-tree virtual table alternative:
 *   CREATE VIRTUAL TABLE camera_spatial USING rtree(id, min_lat, max_lat, min_lon, max_lon)
 *   → O(log n) bounding box query, better for 1M+ point databases
 *   → Requires raw SQL @RawQuery in Room, no type safety
 *   → Two tables instead of one (spatial index + data table)
 *
 * For < 100k cameras, B-tree + KD-tree hybrid performs well.
 * If scaling to multi-country (> 500k cameras), add SQLite R-tree.
 * ─────────────────────────────────────────────────────────────
 */
@Entity(
    tableName = "speed_cameras",
    indices = [
        Index(value = ["lat", "lon"]),   // Composite index for bounding box queries
        Index(value = ["country"]),       // Filter by country when loading region
    ],
)
data class SpeedCameraEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "lat") val latitude: Double,
    @ColumnInfo(name = "lon") val longitude: Double,
    @ColumnInfo(name = "speed_limit_kmh") val speedLimitKmh: Float,
    @ColumnInfo(name = "bearing") val bearing: Float?,         // null = omni-directional
    @ColumnInfo(name = "type") val type: String,               // CameraType enum name
    @ColumnInfo(name = "alert_radius_meters") val alertRadiusMeters: Float,
    @ColumnInfo(name = "country") val country: String = "VN",
    @ColumnInfo(name = "last_updated_ms") val lastUpdatedMs: Long = 0L,
)

// ─── Mapping extensions ───────────────────────────────────────────────────────

fun SpeedCameraEntity.toSpeedCamera(): SpeedCamera = SpeedCamera(
    id = id,
    latitude = latitude,
    longitude = longitude,
    speedLimitKmh = speedLimitKmh,
    bearing = bearing,
    type = runCatching { CameraType.valueOf(type) }.getOrDefault(CameraType.FIXED),
    alertRadiusMeters = alertRadiusMeters,
    country = country,
    lastUpdatedMs = lastUpdatedMs,
)

fun SpeedCamera.toEntity(): SpeedCameraEntity = SpeedCameraEntity(
    id = id,
    latitude = latitude,
    longitude = longitude,
    speedLimitKmh = speedLimitKmh,
    bearing = bearing,
    type = type.name,
    alertRadiusMeters = alertRadiusMeters,
    country = country,
    lastUpdatedMs = lastUpdatedMs,
)

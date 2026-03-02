package com.autosense.data.camera

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Room database for speed camera persistence.
 *
 * Pre-population strategy:
 * Ship the app with a bundled SQLite file at assets/cameras.db.
 * On first launch, Room copies this file into the app's data directory.
 * This gives the user immediate offline camera coverage without a server round-trip.
 *
 * Subsequent updates: server sync via [CameraDao.upsertCameras].
 * Stale cameras: [CameraDao.deleteStale] removes cameras not updated in 30 days.
 *
 * ─────────────────────────────────────────────────────────────
 * createFromAsset() vs. createFromFile() vs. fallbackToDestructiveMigration()
 * ─────────────────────────────────────────────────────────────
 * createFromAsset: copy bundled DB from APK assets → correct for pre-populated data
 * createFromFile: use existing file on device → for user-imported databases
 * fallbackToDestructiveMigration: wipe DB on schema upgrade → acceptable here because
 *   camera data is always re-fetchable from server; never stores user-generated content
 *
 * For user data (trips, favorites), migrations would be required. Not for camera data.
 * ─────────────────────────────────────────────────────────────
 */
@Database(
    entities = [SpeedCameraEntity::class],
    version = 1,
    exportSchema = true,   // Generates schema JSON for migration testing CI
)
abstract class CameraDatabase : RoomDatabase() {

    abstract fun cameraDao(): CameraDao

    companion object {
        private const val DB_NAME = "cameras.db"

        fun create(context: Context): CameraDatabase =
            Room.databaseBuilder(context, CameraDatabase::class.java, DB_NAME)
                // Pre-populate from bundled asset file (ships with APK)
                // Falls back to empty DB if asset not present (development/test builds)
                .createFromAsset("cameras.db")
                // Wipe and rebuild on version bump — camera data is always re-fetchable
                .fallbackToDestructiveMigration(dropAllTables = true)
                .addCallback(object : Callback() {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        // Opportunity to create auxiliary structures (e.g., R-tree) on first create
                        // db.execSQL("CREATE VIRTUAL TABLE IF NOT EXISTS camera_rtree USING rtree(...)")
                    }
                })
                .build()
    }
}

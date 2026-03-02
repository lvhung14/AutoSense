package com.autosense.di

import android.content.Context
import com.autosense.data.camera.CameraDao
import com.autosense.data.camera.CameraDatabase
import com.autosense.data.repository.AudioRepositoryImpl
import com.autosense.data.repository.LocationRepositoryImpl
import com.autosense.data.repository.SpeedCameraRepositoryImpl
import com.autosense.domain.repository.AudioRepository
import com.autosense.domain.repository.LocationRepository
import com.autosense.domain.repository.SpeedCameraRepository
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationServices
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * Hilt DI module.
 *
 * ─────────────────────────────────────────────────────────────
 * @Provides vs @Binds
 * ─────────────────────────────────────────────────────────────
 * @Provides: used when you need code to construct the object (e.g., calling a builder)
 * @Binds: used when Hilt just needs to know "use this impl for that interface"
 *         — generates less code, slightly faster build
 *
 * ─────────────────────────────────────────────────────────────
 * Why SingletonComponent (not ActivityComponent)?
 * ─────────────────────────────────────────────────────────────
 * GPS and audio resources are expensive to start/stop. They should outlive
 * individual Activities (screen rotation recreates the Activity, but we don't
 * want to re-initialize the GPS hardware each time).
 * Singletons live for the application lifetime — correct for hardware resources.
 * ─────────────────────────────────────────────────────────────
 */
@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    @Provides
    @Singleton
    fun provideFusedLocationClient(
        @ApplicationContext context: Context,
    ): FusedLocationProviderClient =
        LocationServices.getFusedLocationProviderClient(context)

    // @Provides (not @Binds) because CameraDatabase construction requires a builder call
    @Provides
    @Singleton
    fun provideCameraDatabase(
        @ApplicationContext context: Context,
    ): CameraDatabase = CameraDatabase.create(context)

    @Provides
    @Singleton
    fun provideCameraDao(db: CameraDatabase): CameraDao = db.cameraDao()
}

@Module
@InstallIn(SingletonComponent::class)
abstract class RepositoryModule {

    // @Binds is abstract — Hilt generates the delegation at compile time (no reflection)
    @Binds
    @Singleton
    abstract fun bindLocationRepository(impl: LocationRepositoryImpl): LocationRepository

    @Binds
    @Singleton
    abstract fun bindAudioRepository(impl: AudioRepositoryImpl): AudioRepository

    @Binds
    @Singleton
    abstract fun bindSpeedCameraRepository(impl: SpeedCameraRepositoryImpl): SpeedCameraRepository
}

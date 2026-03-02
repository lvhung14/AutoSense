package com.autosense.data.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.autosense.domain.model.SpeedAlertEvent
import com.autosense.domain.repository.AudioRepository
import com.autosense.domain.repository.LocationRepository
import com.autosense.domain.usecase.MonitorSpeedUseCase
import com.autosense.presentation.MainActivity
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Foreground service that keeps speed monitoring alive when the app is in the background.
 *
 * WHY a foreground service?
 * Android 8+ kills background processes aggressively. A car app must monitor speed even
 * when the driver switches to maps or music. Foreground service + persistent notification
 * is the only reliable way to guarantee GPS access in background on modern Android.
 *
 * Automotive context: This service would be declared in the manifest with
 * foregroundServiceType="location" (already done in AndroidManifest.xml).
 *
 * For embedded Android (Android Box / DVD):
 * The app often runs as a system app — could use a persistent process instead of
 * a foreground service, but the service approach is more portable.
 */
@AndroidEntryPoint
class SpeedMonitorService : Service() {

    @Inject lateinit var monitorSpeedUseCase: MonitorSpeedUseCase
    @Inject lateinit var audioRepository: AudioRepository

    private val serviceScope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    companion object {
        private const val NOTIFICATION_ID = 1001
        private const val CHANNEL_ID = "speed_monitor_channel"
        const val EXTRA_SPEED_LIMIT = "speed_limit_kmh"
        const val DEFAULT_SPEED_LIMIT = 80f
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val speedLimit = intent?.getFloatExtra(EXTRA_SPEED_LIMIT, DEFAULT_SPEED_LIMIT)
            ?: DEFAULT_SPEED_LIMIT

        createNotificationChannel()
        startForeground(NOTIFICATION_ID, buildNotification("Monitoring speed — limit: ${speedLimit.toInt()} km/h"))

        serviceScope.launch {
            monitorSpeedUseCase(MonitorSpeedUseCase.Params(thresholdKmh = speedLimit))
                .collect { event ->
                    if (event is SpeedAlertEvent.ThresholdExceeded) {
                        audioRepository.playSpeedAlert(event.currentSpeedKmh)
                        updateNotification("⚠ Speed: ${event.currentSpeedKmh.toInt()} km/h — over limit!")
                    }
                }
        }

        // START_STICKY: OS restarts the service if killed (e.g., memory pressure)
        return START_STICKY
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Speed Monitor",
            NotificationManager.IMPORTANCE_LOW,   // Low importance: no sound/vibration for status
        ).apply {
            description = "Shows current speed monitoring status"
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private fun buildNotification(text: String): Notification {
        val pendingIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("AutoSense")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .build()
    }

    private fun updateNotification(text: String) {
        val manager = getSystemService(NotificationManager::class.java)
        manager.notify(NOTIFICATION_ID, buildNotification(text))
    }
}

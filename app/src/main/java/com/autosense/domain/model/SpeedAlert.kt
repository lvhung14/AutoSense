package com.autosense.domain.model

import java.util.UUID

/**
 * Represents a configured speed threshold that triggers an alert.
 * Modelled as a value object — identity is the threshold value, not an ID.
 */
data class SpeedAlert(
    val id: String = UUID.randomUUID().toString(),
    val thresholdKmh: Float,
    val isEnabled: Boolean = true,
    val alertType: AlertType = AlertType.AUDIO,
)

enum class AlertType {
    AUDIO,       // TTS or audio beep
    VISUAL,      // On-screen color/flash
    VIBRATION,   // Haptic feedback (if device supports)
    ALL,         // Combined — highest urgency
}

/**
 * Sealed event emitted by the speed monitor use case.
 * Using sealed classes (not enums) allows each variant to carry typed payload
 * without stringly-typed bundles. Safe to exhaustively switch in UI/ViewModel.
 */
sealed class SpeedAlertEvent {
    data class ThresholdExceeded(
        val currentSpeedKmh: Float,
        val thresholdKmh: Float,
    ) : SpeedAlertEvent()

    data class Normal(val currentSpeedKmh: Float) : SpeedAlertEvent()
}

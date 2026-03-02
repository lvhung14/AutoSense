package com.autosense.domain.model

/**
 * Parsed intent from a voice transcript.
 *
 * Sealed class hierarchy over a String/enum approach:
 * ✓ Each subtype carries exactly the data it needs (type-safe payload)
 * ✓ Exhaustive when() — compiler forces handling every command
 * ✓ Extends cleanly: add SetDestination without touching existing handlers
 *
 * Trade-off: more boilerplate vs. a simple command string map.
 * In a safety-relevant automotive system, the extra type safety is worth it.
 */
sealed class VoiceCommand {
    /** "Set speed limit to 80" / "80 km" */
    data class SetSpeedLimit(val speedKmh: Float) : VoiceCommand()

    /** "Enable speed alert" / "Turn on alerts" */
    data object EnableAlerts : VoiceCommand()

    /** "Disable alert" / "Mute alerts" */
    data object DisableAlerts : VoiceCommand()

    /** "What's my speed?" / "How fast am I going?" */
    data object GetCurrentSpeed : VoiceCommand()

    /** Transcript didn't match any known command — kept for analytics/training */
    data class Unknown(val rawTranscript: String) : VoiceCommand()
}

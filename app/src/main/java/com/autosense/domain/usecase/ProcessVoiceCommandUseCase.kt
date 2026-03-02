package com.autosense.domain.usecase

import com.autosense.domain.model.VoiceCommand
import com.autosense.domain.repository.AudioRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject

/**
 * Transforms raw speech transcripts into typed VoiceCommand domain objects.
 *
 * NLP approach: simple keyword/regex matching.
 * Trade-off analysis:
 *
 * | Approach              | Accuracy | Latency | Offline | APK size |
 * |----------------------|----------|---------|---------|----------|
 * | Keyword matching (✓) | ~80%     | <1ms    | Yes     | 0 MB     |
 * | On-device ML (NLU)   | ~95%     | 50ms    | Yes     | +30 MB   |
 * | Cloud NLP (Dialogflow)| ~99%   | 200ms+  | No      | 0 MB     |
 *
 * For an automotive dashboard where commands are limited and well-defined,
 * keyword matching is the right starting point. In production, an on-device
 * TFLite intent classifier (MobileNLP) would improve handling of varied phrasing.
 */
class ProcessVoiceCommandUseCase @Inject constructor(
    private val audioRepository: AudioRepository,
) {
    operator fun invoke(): Flow<VoiceCommand> =
        audioRepository.startVoiceRecognition()
            .map { transcript -> parseCommand(transcript) }

    private fun parseCommand(transcript: String): VoiceCommand {
        val lower = transcript.lowercase().trim()
        return when {
            lower.matchesSetSpeedLimit() -> {
                val speed = extractNumber(lower) ?: DEFAULT_SPEED_LIMIT_KMH
                VoiceCommand.SetSpeedLimit(speed)
            }
            lower.containsAny("enable alert", "turn on alert", "activate alert") ->
                VoiceCommand.EnableAlerts

            lower.containsAny("disable alert", "turn off alert", "mute alert", "silence") ->
                VoiceCommand.DisableAlerts

            lower.containsAny("current speed", "how fast", "my speed", "speed now") ->
                VoiceCommand.GetCurrentSpeed

            else -> VoiceCommand.Unknown(transcript)
        }
    }

    private fun String.matchesSetSpeedLimit(): Boolean =
        containsAny("set speed", "speed limit", "limit to", "change limit")

    private fun String.containsAny(vararg keywords: String): Boolean =
        keywords.any { this.contains(it) }

    private fun extractNumber(text: String): Float? =
        Regex("""\b(\d{1,3}(?:\.\d+)?)\b""").find(text)?.groupValues?.get(1)?.toFloatOrNull()

    companion object {
        private const val DEFAULT_SPEED_LIMIT_KMH = 80f
    }
}

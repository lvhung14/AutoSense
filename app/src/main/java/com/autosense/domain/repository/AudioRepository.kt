package com.autosense.domain.repository

import kotlinx.coroutines.flow.Flow

/**
 * Domain contract for all audio I/O:
 * - Output: TTS alerts, audio beeps
 * - Input: Voice recognition transcripts
 *
 * Separating audio I/O into one repository keeps the domain agnostic of whether
 * the underlying engine is Android SpeechRecognizer, Vosk (offline), or a mock.
 */
interface AudioRepository {
    /** Speak a speed-exceeded alert via TTS. Suspends until audio focus is acquired. */
    suspend fun playSpeedAlert(speedKmh: Float)

    /** General TTS output — used for voice command feedback ("Speed limit set to 80"). */
    suspend fun speakText(text: String)

    /**
     * Emits recognized speech transcripts as a cold Flow.
     * Collecting starts the mic; cancelling the coroutine stops it.
     */
    fun startVoiceRecognition(): Flow<String>
}

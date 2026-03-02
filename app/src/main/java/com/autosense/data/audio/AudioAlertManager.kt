package com.autosense.data.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.Locale
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume

/**
 * Manages audio output: TTS speech for voice feedback, audio focus for automotive HMI.
 *
 * ─────────────────────────────────────────────────────────────
 * Audio Focus Strategy (critical in automotive)
 * ─────────────────────────────────────────────────────────────
 * In a car, multiple audio streams compete: navigation, media, calls, alerts.
 * Android AudioFocus coordinates who "owns" the speaker at any moment.
 *
 * Options for our speed alert:
 *  AUDIOFOCUS_GAIN          → Take full focus (silences music). Too aggressive for warnings.
 *  AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK (✓)
 *                           → "Duck" (lower) other audio, play alert, restore.
 *                             Standard for navigation guidance — feels natural to drivers.
 *  AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE → Used only for ringtones/calls.
 *
 * USAGE_ASSISTANCE_NAVIGATION_GUIDANCE:
 *   Signals to the OS that this is a navigation alert → Android routes it correctly
 *   on multi-speaker vehicles that have separate navigation audio routing.
 * ─────────────────────────────────────────────────────────────
 *
 * ─────────────────────────────────────────────────────────────
 * TTS vs. Pre-recorded Audio Files
 * ─────────────────────────────────────────────────────────────
 * TTS (chosen):
 *   ✓ Dynamic content: "You are going 95 km/h, limit is 80"
 *   ✓ No asset management (no per-speed audio files)
 *   ✓ Locale-aware
 *   ✗ Slightly higher latency (~50ms init after first use)
 *   ✗ Robotic voice may feel unpolished for premium automotive
 *
 * Pre-recorded audio (alternative for production):
 *   ✓ Natural voice, no latency
 *   ✗ Static text only, large APK, localization overhead
 *
 * Best practice: TTS for dynamic messages, pre-recorded for critical alerts (chimes).
 * ─────────────────────────────────────────────────────────────
 */
@Singleton
class AudioAlertManager @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    private var tts: TextToSpeech? = null
    private var isTtsReady = false

    private val audioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    private val focusRequest = AudioFocusRequest.Builder(
        AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK,
    ).setAudioAttributes(audioAttributes)
        .setAcceptsDelayedFocusGain(false)   // Alert now or not at all
        .build()

    init {
        initTts()
    }

    private fun initTts() {
        tts = TextToSpeech(context) { status ->
            isTtsReady = status == TextToSpeech.SUCCESS
            if (isTtsReady) {
                tts?.language = Locale.getDefault()
                tts?.setSpeechRate(1.1f)   // Slightly faster: reduces time driver is distracted
                tts?.setPitch(1.0f)
            }
        }
    }

    /**
     * Speak a speed alert, suspending until the utterance completes.
     * Allows the caller (ViewModel) to await speech before doing anything else.
     */
    suspend fun playSpeedAlert(speedKmh: Float) {
        val message = "Speed alert: ${speedKmh.toInt()} kilometres per hour"
        speak(message)
    }

    suspend fun speakText(text: String) {
        speak(text)
    }

    private suspend fun speak(text: String) = suspendCancellableCoroutine { continuation ->
        if (!isTtsReady) {
            continuation.resume(Unit)
            return@suspendCancellableCoroutine
        }

        audioManager.requestAudioFocus(focusRequest)

        val utteranceId = UUID.randomUUID().toString()
        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String) {}
            override fun onDone(utteranceId: String) {
                audioManager.abandonAudioFocusRequest(focusRequest)
                continuation.resume(Unit)
            }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String) {
                audioManager.abandonAudioFocusRequest(focusRequest)
                continuation.resume(Unit)
            }
        })

        tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, utteranceId)

        continuation.invokeOnCancellation {
            tts?.stop()
            audioManager.abandonAudioFocusRequest(focusRequest)
        }
    }

    fun release() {
        tts?.stop()
        tts?.shutdown()
        tts = null
    }
}

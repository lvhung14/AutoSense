package com.autosense.data.audio

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Voice recognition data source using Android SpeechRecognizer.
 *
 * ─────────────────────────────────────────────────────────────
 * SpeechRecognizer vs. Offline ML (Vosk / Whisper / ONNX)
 * ─────────────────────────────────────────────────────────────
 * Android SpeechRecognizer (chosen for demo):
 *   ✓ Zero additional APK size
 *   ✓ Highest accuracy (Google's ASR models)
 *   ✓ Handles accents, background noise well
 *   ✗ Requires internet (sends audio to Google servers)
 *   ✗ Latency = network RTT (150-400ms)
 *   ✗ Privacy: audio leaves the device
 *   ✗ Not available on GMS-less Android Box builds
 *
 * Vosk (offline, recommended for production automotive):
 *   ✓ Fully offline — works in tunnels, remote areas
 *   ✓ 40ms latency on typical embedded SoC
 *   ✓ Privacy: audio stays on device
 *   ✓ Works on AOSP/GMS-less builds
 *   ✗ ~40MB model size (small model) or ~150MB (accurate model)
 *   ✗ Lower accuracy than cloud ASR, especially for accents
 *
 * Whisper (OpenAI, via ONNX Runtime):
 *   ✓ State-of-the-art accuracy, even on-device
 *   ✗ Whisper-tiny: 150MB model; whisper-base: 300MB — large for embedded
 *   ✗ Higher CPU/RAM than Vosk on resource-constrained SoCs
 *
 * Production recommendation: Vosk offline + SpeechRecognizer online fallback.
 * Intent signals online capability, NLU keeps command set small → Vosk sufficient.
 * ─────────────────────────────────────────────────────────────
 *
 * ─────────────────────────────────────────────────────────────
 * channelFlow vs. callbackFlow
 * ─────────────────────────────────────────────────────────────
 * channelFlow is used (not callbackFlow) because we call withContext(Dispatchers.Main)
 * inside the producer block. callbackFlow prohibits context switching internally.
 * channelFlow allows launching coroutines from within the flow builder.
 * ─────────────────────────────────────────────────────────────
 */
@Singleton
class VoiceRecognitionManager @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val recognizerIntent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)    // Emit while user is still speaking
        putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)           // We only need the top result
        putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1500L)
    }

    fun startListening(): Flow<String> = channelFlow {
        // SpeechRecognizer MUST be created on Main thread (it's a view-system component)
        val recognizer = withContext(Dispatchers.Main) {
            SpeechRecognizer.createSpeechRecognizer(context)
        }

        val listener = object : RecognitionListener {
            override fun onResults(results: Bundle) {
                results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    ?.let { trySend(it) }
                // Auto-restart: continuous listening for hands-free automotive UX
                recognizer.startListening(recognizerIntent)
            }

            override fun onPartialResults(partialResults: Bundle) {
                // Emit partial results for faster command detection (responsiveness)
                partialResults.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    ?.let { trySend(it) }
            }

            override fun onError(error: Int) {
                when (error) {
                    SpeechRecognizer.ERROR_NO_MATCH,
                    SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> {
                        // Normal — user was silent. Restart without propagating error.
                        recognizer.startListening(recognizerIntent)
                    }
                    SpeechRecognizer.ERROR_NETWORK,
                    SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> {
                        // Network error: close Flow with exception so ViewModel can show offline fallback UI
                        close(IOException("Speech recognition network error ($error)"))
                    }
                    SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> {
                        // Temporary — retry once
                        recognizer.cancel()
                        recognizer.startListening(recognizerIntent)
                    }
                    else -> recognizer.startListening(recognizerIntent)
                }
            }

            override fun onReadyForSpeech(params: Bundle) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray) {}
            override fun onEndOfSpeech() {}
            override fun onEvent(eventType: Int, params: Bundle) {}
        }

        withContext(Dispatchers.Main) {
            recognizer.setRecognitionListener(listener)
            recognizer.startListening(recognizerIntent)
        }

        awaitClose {
            recognizer.cancel()
            recognizer.destroy()
        }
    }.flowOn(Dispatchers.Main)
}

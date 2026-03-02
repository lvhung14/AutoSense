package com.autosense.data.repository

import com.autosense.data.audio.AudioAlertManager
import com.autosense.data.audio.VoiceRecognitionManager
import com.autosense.domain.repository.AudioRepository
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class AudioRepositoryImpl @Inject constructor(
    private val audioAlertManager: AudioAlertManager,
    private val voiceRecognitionManager: VoiceRecognitionManager,
) : AudioRepository {

    override suspend fun playSpeedAlert(speedKmh: Float) =
        audioAlertManager.playSpeedAlert(speedKmh)

    override suspend fun speakText(text: String) =
        audioAlertManager.speakText(text)

    override fun startVoiceRecognition(): Flow<String> =
        voiceRecognitionManager.startListening()
}

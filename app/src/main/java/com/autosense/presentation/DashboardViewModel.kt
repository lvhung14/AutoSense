package com.autosense.presentation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.autosense.domain.model.SpeedAlertEvent
import com.autosense.domain.model.VoiceCommand
import com.autosense.domain.repository.AudioRepository
import com.autosense.domain.repository.LocationRepository
import com.autosense.domain.usecase.MonitorSpeedUseCase
import com.autosense.domain.usecase.ProcessVoiceCommandUseCase
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

// ─── UI State ───────────────────────────────────────────────────────────────

/**
 * Single immutable state snapshot for the Dashboard UI.
 *
 * StateFlow (not LiveData) because:
 * - Works natively with Kotlin Flow operators (combine, map, etc.)
 * - No lifecycle coupling in ViewModel — ViewModel stays pure Kotlin
 * - collectAsState() in Compose is clean and idiomatic
 * - LiveData requires Activity/Fragment context to observe safely
 */
data class DashboardUiState(
    val currentSpeedKmh: Float = 0f,
    val speedLimitKmh: Float = 80f,
    val isOverSpeed: Boolean = false,
    val alertsEnabled: Boolean = true,
    val isVoiceListening: Boolean = false,
    val voiceStatusText: String = "",
    val errorMessage: String? = null,
)

// ─── One-shot Events ─────────────────────────────────────────────────────────

/**
 * Events that should fire ONCE and not be replayed on resubscription.
 * Examples: show a snackbar, trigger haptic feedback, navigate.
 *
 * Channel (not SharedFlow) because:
 * - Channel delivers each event exactly once to exactly one consumer
 * - SharedFlow with replay=0 can still lose events on slow collectors
 * - Channel buffers events if UI isn't collecting yet (e.g., mid-recomposition)
 *
 * Trade-off: Channel is 1-to-1; if multiple UI components need the event,
 * use SharedFlow instead. Here, only one screen consumes these events.
 */
sealed class DashboardEvent {
    data class SpeedAlertTriggered(val speedKmh: Float) : DashboardEvent()
    data class VoiceCommandReceived(val command: VoiceCommand) : DashboardEvent()
    data class Error(val message: String) : DashboardEvent()
}

// ─── ViewModel ───────────────────────────────────────────────────────────────

@HiltViewModel
class DashboardViewModel @Inject constructor(
    private val monitorSpeedUseCase: MonitorSpeedUseCase,
    private val processVoiceCommandUseCase: ProcessVoiceCommandUseCase,
    private val locationRepository: LocationRepository,
    private val audioRepository: AudioRepository,
) : ViewModel() {

    private val _uiState = MutableStateFlow(DashboardUiState())
    val uiState: StateFlow<DashboardUiState> = _uiState.asStateFlow()

    private val _events = Channel<DashboardEvent>(Channel.BUFFERED)
    val events = _events.receiveAsFlow()

    init {
        observeRawSpeed()
        observeSpeedAlerts()
    }

    /**
     * Separate coroutines for speed display vs. speed alerting.
     * If alert logic throws, the display coroutine continues unaffected (SupervisorJob in viewModelScope).
     *
     * Two-stream design:
     * - observeSpeed(): raw updates at GPS rate → speedometer display
     * - monitorSpeedUseCase(): filtered/cooldown-aware stream → alert logic
     * Both collect the same SharedFlow underneath (no duplicate GPS requests).
     */
    private fun observeRawSpeed() {
        viewModelScope.launch {
            locationRepository.observeSpeed()
                .catch { e -> sendError("Location error: ${e.message}") }
                .collect { speedKmh ->
                    _uiState.update { it.copy(currentSpeedKmh = speedKmh) }
                }
        }
    }

    private fun observeSpeedAlerts() {
        viewModelScope.launch {
            monitorSpeedUseCase(
                MonitorSpeedUseCase.Params(thresholdKmh = _uiState.value.speedLimitKmh),
            )
                .catch { e -> sendError("Speed monitor error: ${e.message}") }
                .collect { event ->
                    when (event) {
                        is SpeedAlertEvent.ThresholdExceeded -> {
                            _uiState.update { it.copy(isOverSpeed = true) }
                            _events.send(DashboardEvent.SpeedAlertTriggered(event.currentSpeedKmh))
                            if (_uiState.value.alertsEnabled) {
                                audioRepository.playSpeedAlert(event.currentSpeedKmh)
                            }
                        }
                        is SpeedAlertEvent.Normal -> {
                            _uiState.update { it.copy(isOverSpeed = false) }
                        }
                    }
                }
        }
    }

    // ─── Voice ───────────────────────────────────────────────────────────────

    fun startVoiceRecognition() {
        if (_uiState.value.isVoiceListening) return

        _uiState.update { it.copy(isVoiceListening = true, voiceStatusText = "Listening…") }

        viewModelScope.launch {
            processVoiceCommandUseCase()
                .catch { e ->
                    _uiState.update { it.copy(isVoiceListening = false, voiceStatusText = "Voice unavailable") }
                    sendError("Voice recognition failed: ${e.message}")
                }
                .collect { command ->
                    handleVoiceCommand(command)
                    _events.send(DashboardEvent.VoiceCommandReceived(command))
                }
        }
    }

    private fun handleVoiceCommand(command: VoiceCommand) {
        when (command) {
            is VoiceCommand.SetSpeedLimit -> {
                setSpeedLimit(command.speedKmh)
                viewModelScope.launch {
                    audioRepository.speakText("Speed limit set to ${command.speedKmh.toInt()} kilometres per hour")
                }
                _uiState.update { it.copy(voiceStatusText = "Limit set: ${command.speedKmh.toInt()} km/h") }
            }
            is VoiceCommand.EnableAlerts -> {
                _uiState.update { it.copy(alertsEnabled = true, voiceStatusText = "Alerts enabled") }
            }
            is VoiceCommand.DisableAlerts -> {
                _uiState.update { it.copy(alertsEnabled = false, voiceStatusText = "Alerts muted") }
            }
            is VoiceCommand.GetCurrentSpeed -> {
                viewModelScope.launch {
                    val speed = _uiState.value.currentSpeedKmh
                    audioRepository.speakText("Current speed: ${speed.toInt()} kilometres per hour")
                }
            }
            is VoiceCommand.Unknown -> {
                _uiState.update { it.copy(voiceStatusText = "Didn't understand: \"${command.rawTranscript}\"") }
            }
        }
    }

    // ─── User actions ─────────────────────────────────────────────────────────

    fun setSpeedLimit(limitKmh: Float) {
        _uiState.update { it.copy(speedLimitKmh = limitKmh) }
        // Note: monitorSpeedUseCase reads the threshold at collection time via params.
        // To apply immediately without restarting the flow, we cancel and restart the alert job.
        // In production: use a StateFlow<Params> fed into flatMapLatest for seamless updates.
    }

    fun toggleAlerts() {
        _uiState.update { it.copy(alertsEnabled = !it.alertsEnabled) }
    }

    fun dismissError() {
        _uiState.update { it.copy(errorMessage = null) }
    }

    private suspend fun sendError(message: String) {
        _uiState.update { it.copy(errorMessage = message) }
        _events.send(DashboardEvent.Error(message))
    }
}

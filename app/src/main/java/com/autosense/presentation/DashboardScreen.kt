package com.autosense.presentation

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

// ─── Colors (dark automotive theme) ──────────────────────────────────────────
private val BgDark = Color(0xFF0D1117)
private val AccentBlue = Color(0xFF1E88E5)
private val AlertRed = Color(0xFFE53935)
private val SpeedNormal = Color(0xFF00E5FF)
private val TextPrimary = Color(0xFFECEFF1)
private val TextSecondary = Color(0xFF78909C)

/**
 * Stateless composable — receives state and callbacks only.
 * No ViewModel reference here: makes DashboardScreen fully previewable and testable
 * without Android runtime dependencies.
 *
 * ─────────────────────────────────────────────────────────────
 * Architecture: Unidirectional Data Flow (UDF)
 * ─────────────────────────────────────────────────────────────
 * State flows DOWN: ViewModel → Screen (via StateFlow → collectAsState)
 * Events flow UP:   Screen → ViewModel (via lambda callbacks)
 *
 * This pattern (borrowed from React/Flux) is the recommended Compose approach.
 * The alternative — having composables read from ViewModel directly — breaks
 * testability and makes state management unpredictable in nested composables.
 * ─────────────────────────────────────────────────────────────
 */
@Composable
fun DashboardScreen(
    viewModel: DashboardViewModel,
) {
    val state by viewModel.uiState.collectAsState()
    val snackbarHostState = remember { SnackbarHostState() }

    // Consume one-shot events from the Channel
    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            when (event) {
                is DashboardEvent.SpeedAlertTriggered ->
                    snackbarHostState.showSnackbar("⚠ Speed: ${event.speedKmh.toInt()} km/h")
                is DashboardEvent.Error ->
                    snackbarHostState.showSnackbar(event.message)
                else -> Unit
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(BgDark),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            // ── Header ──────────────────────────────────────────────────────
            Text(
                "AutoSense",
                color = TextSecondary,
                fontSize = 14.sp,
                letterSpacing = 4.sp,
                fontWeight = FontWeight.Light,
            )

            // ── Speedometer ─────────────────────────────────────────────────
            SpeedometerDial(
                speedKmh = state.currentSpeedKmh,
                limitKmh = state.speedLimitKmh,
                isOverSpeed = state.isOverSpeed,
            )

            // ── Speed limit control ─────────────────────────────────────────
            SpeedLimitControl(
                limitKmh = state.speedLimitKmh,
                onLimitChanged = viewModel::setSpeedLimit,
            )

            // ── Action buttons ──────────────────────────────────────────────
            Row(
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                VoiceButton(
                    isListening = state.isVoiceListening,
                    statusText = state.voiceStatusText,
                    onClick = viewModel::startVoiceRecognition,
                )
                AlertToggleButton(
                    isEnabled = state.alertsEnabled,
                    onClick = viewModel::toggleAlerts,
                )
            }
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier.align(Alignment.BottomCenter),
        ) { data ->
            Snackbar(
                snackbarData = data,
                containerColor = if (state.isOverSpeed) AlertRed else AccentBlue,
            )
        }
    }
}

// ─── Speedometer Dial ─────────────────────────────────────────────────────────

@Composable
private fun SpeedometerDial(
    speedKmh: Float,
    limitKmh: Float,
    isOverSpeed: Boolean,
) {
    val dialColor by animateColorAsState(
        targetValue = if (isOverSpeed) AlertRed else SpeedNormal,
        animationSpec = tween(300),
        label = "dial_color",
    )

    // Pulsing ring animation when over speed
    val infiniteTransition = rememberInfiniteTransition(label = "pulse")
    val pulseAlpha by infiniteTransition.animateFloat(
        initialValue = 1f,
        targetValue = if (isOverSpeed) 0.3f else 1f,
        animationSpec = infiniteRepeatable(tween(600), RepeatMode.Reverse),
        label = "pulse_alpha",
    )

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(220.dp)
            .drawBehind {
                val strokeWidth = 6.dp.toPx()
                drawCircle(
                    color = dialColor.copy(alpha = pulseAlpha),
                    radius = size.minDimension / 2 - strokeWidth / 2,
                    style = Stroke(strokeWidth),
                )
            },
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = speedKmh.roundToInt().toString(),
                color = dialColor,
                fontSize = 72.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace,
            )
            Text("km/h", color = TextSecondary, fontSize = 14.sp)
            Spacer(Modifier.height(8.dp))
            Text(
                "Limit: ${limitKmh.toInt()} km/h",
                color = if (isOverSpeed) AlertRed else TextSecondary,
                fontSize = 12.sp,
            )
        }
    }
}

// ─── Speed Limit Slider ───────────────────────────────────────────────────────

@Composable
private fun SpeedLimitControl(
    limitKmh: Float,
    onLimitChanged: (Float) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text("Speed Limit", color = TextSecondary, fontSize = 12.sp)
            Text(
                "${limitKmh.toInt()} km/h",
                color = TextPrimary,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
            )
        }
        Slider(
            value = limitKmh,
            onValueChange = onLimitChanged,
            valueRange = 30f..200f,
            steps = 16,   // 10 km/h increments
            colors = SliderDefaults.colors(
                thumbColor = AccentBlue,
                activeTrackColor = AccentBlue,
                inactiveTrackColor = TextSecondary.copy(alpha = 0.3f),
            ),
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text("30", color = TextSecondary, fontSize = 10.sp)
            Text("200", color = TextSecondary, fontSize = 10.sp)
        }
    }
}

// ─── Voice Button ─────────────────────────────────────────────────────────────

@Composable
private fun VoiceButton(
    isListening: Boolean,
    statusText: String,
    onClick: () -> Unit,
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        FilledIconButton(
            onClick = onClick,
            modifier = Modifier.size(56.dp),
            shape = CircleShape,
            colors = IconButtonDefaults.filledIconButtonColors(
                containerColor = if (isListening) AlertRed else AccentBlue,
            ),
        ) {
            Icon(
                imageVector = if (isListening) Icons.Default.Mic else Icons.Default.MicOff,
                contentDescription = if (isListening) "Listening" else "Start voice",
                tint = Color.White,
            )
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = if (statusText.isNotEmpty()) statusText else "Voice",
            color = TextSecondary,
            fontSize = 10.sp,
            modifier = Modifier.alpha(if (isListening) 1f else 0.6f),
        )
    }
}

// ─── Alert Toggle ─────────────────────────────────────────────────────────────

@Composable
private fun AlertToggleButton(
    isEnabled: Boolean,
    onClick: () -> Unit,
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        FilledIconButton(
            onClick = onClick,
            modifier = Modifier.size(56.dp),
            shape = CircleShape,
            colors = IconButtonDefaults.filledIconButtonColors(
                containerColor = if (isEnabled) AccentBlue else TextSecondary.copy(alpha = 0.3f),
            ),
        ) {
            Icon(
                imageVector = if (isEnabled) Icons.Default.NotificationsActive else Icons.Default.NotificationsOff,
                contentDescription = if (isEnabled) "Alerts on" else "Alerts off",
                tint = Color.White,
            )
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = if (isEnabled) "Alerts On" else "Muted",
            color = TextSecondary,
            fontSize = 10.sp,
        )
    }
}

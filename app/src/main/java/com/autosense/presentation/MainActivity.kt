package com.autosense.presentation

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.core.content.ContextCompat
import dagger.hilt.android.AndroidEntryPoint

/**
 * Single Activity — Compose UIs don't need multiple Activities.
 *
 * Responsibilities (thin Activity — business logic stays in ViewModel):
 * 1. Handle runtime permission requests
 * 2. Set up Compose content
 * 3. Bridge system events (intents, lifecycle) to ViewModel if needed
 */
@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    private val viewModel: DashboardViewModel by viewModels()

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { permissions ->
        val locationGranted = permissions[Manifest.permission.ACCESS_FINE_LOCATION] == true
        val audioGranted = permissions[Manifest.permission.RECORD_AUDIO] == true
        if (locationGranted) {
            // GPS collection starts automatically via Flow collection in ViewModel
            // No explicit "start" call needed — reactive design handles it
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        requestRequiredPermissions()

        setContent {
            // Minimal dark theme — automotive dashboards use dark UI to reduce eye strain
            MaterialTheme(colorScheme = darkColorScheme()) {
                DashboardScreen(viewModel = viewModel)
            }
        }
    }

    private fun requestRequiredPermissions() {
        val required = listOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.RECORD_AUDIO,
        )
        val notGranted = required.filter { permission ->
            ContextCompat.checkSelfPermission(this, permission) != PackageManager.PERMISSION_GRANTED
        }
        if (notGranted.isNotEmpty()) {
            permissionLauncher.launch(notGranted.toTypedArray())
        }
    }
}

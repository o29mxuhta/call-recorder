package io.github.joroizin.callrecorder.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.joroizin.callrecorder.app
import io.github.joroizin.callrecorder.service.RecorderAccessibilityService

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            AppTheme { AppRoot() }
        }
    }
}

@Composable
private fun AppTheme(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val colors = if (isSystemInDarkTheme()) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    MaterialTheme(colorScheme = colors, content = content)
}

private enum class Screen { RECORDINGS, SETTINGS, DIAGNOSTICS, VOIP_APPS }

@Composable
private fun AppRoot() {
    val context = LocalContext.current
    var screen by rememberSaveable { mutableStateOf(Screen.RECORDINGS) }
    var status by remember { mutableStateOf(readSetupStatus(context)) }
    val refresh = { status = readSetupStatus(context) }

    // Permissions and the accessibility toggle are changed outside the app, so re-read on return.
    LifecycleResumeEffect(Unit) {
        refresh()
        context.app.requestRetentionPurge()
        onPauseOrDispose { }
    }
    val connected by RecorderAccessibilityService.connected.collectAsStateWithLifecycle()
    LaunchedEffect(connected) { refresh() }

    when (screen) {
        Screen.RECORDINGS -> RecordingsScreen(
            status = status,
            onStatusChanged = refresh,
            onOpenSettings = { screen = Screen.SETTINGS },
        )

        Screen.SETTINGS -> {
            BackHandler { screen = Screen.RECORDINGS }
            SettingsScreen(
                status = status,
                onStatusChanged = refresh,
                onBack = { screen = Screen.RECORDINGS },
                onOpenDiagnostics = { screen = Screen.DIAGNOSTICS },
                onOpenVoipApps = { screen = Screen.VOIP_APPS },
            )
        }

        Screen.DIAGNOSTICS -> {
            BackHandler { screen = Screen.SETTINGS }
            DiagnosticsScreen(onBack = { screen = Screen.SETTINGS })
        }

        Screen.VOIP_APPS -> {
            BackHandler { screen = Screen.SETTINGS }
            VoipAppsScreen(onBack = { screen = Screen.SETTINGS })
        }
    }
}

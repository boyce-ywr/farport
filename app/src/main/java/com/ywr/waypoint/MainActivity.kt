package com.ywr.waypoint

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import com.ywr.waypoint.data.HostProfile
import com.ywr.waypoint.feature.terminal.TerminalScreen
import com.ywr.waypoint.session.ActiveSession
import com.ywr.waypoint.ui.HomeScreen
import com.ywr.waypoint.ui.HostEditorScreen
import com.ywr.waypoint.ui.InteractionPrompts
import com.ywr.waypoint.ui.SettingsDialog
import com.ywr.waypoint.ui.theme.MonoFamily
import com.ywr.waypoint.ui.theme.WaypointTheme
import com.ywr.waypoint.ui.theme.WpTheme

private sealed interface Screen {
    data object Home : Screen
    data class EditHost(val hostId: String?) : Screen
    data class Terminal(val sessionId: String) : Screen
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val app = application as WaypointApp
        setContent {
            WaypointTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background,
                ) {
                    WaypointRoot(app)
                }
            }
        }
    }
}

@Composable
private fun WaypointRoot(app: WaypointApp) {
    var screen by remember { mutableStateOf<Screen>(Screen.Home) }
    var showSettings by remember { mutableStateOf(false) }
    var fontSize by remember { mutableFloatStateOf(app.settings.fontSizeSp) }
    val sessions = app.sessions

    val notifPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    fun ensureNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(app, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    fun open(s: ActiveSession) {
        ensureNotificationPermission()
        screen = Screen.Terminal(s.id)
    }

    BackHandler(enabled = screen != Screen.Home) { screen = Screen.Home }

    val inset = Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)
    when (val s = screen) {
        Screen.Home -> androidx.compose.foundation.layout.Box(inset) {
            HomeScreen(
                sessions = sessions.sessions,
                hosts = app.hosts.hosts,
                onOpenSession = ::open,
                onCloseSession = { sessions.close(it.id) },
                onLocalShell = { open(sessions.openLocal()) },
                onConnect = { h: HostProfile -> open(sessions.openSsh(h)) },
                onEditHost = { h -> screen = Screen.EditHost(h?.id) },
                onSettings = { showSettings = true },
            )
        }
        is Screen.EditHost -> androidx.compose.foundation.layout.Box(inset) {
            HostEditorScreen(
                initial = s.hostId?.let(app.hosts::get),
                creds = app.creds,
                onSave = { h ->
                    app.hosts.upsert(h)
                    screen = Screen.Home
                },
                onDelete = { h ->
                    app.hosts.delete(h.id)
                    Thread {
                        listOf(h.passwordCredId, h.keyCredId, h.keyPassphraseCredId).forEach(app.creds::delete)
                    }.start()
                    screen = Screen.Home
                },
                onCancel = { screen = Screen.Home },
            )
        }
        is Screen.Terminal -> {
            val active = sessions.get(s.sessionId)
            if (active == null) {
                screen = Screen.Home
            } else {
                val extras = WpTheme.extras
                TerminalScreen(
                    controller = active.controller,
                    input = active.input,
                    viewState = active.viewState,
                    palette = extras.terminal,
                    chrome = extras.chrome,
                    fontFamily = MonoFamily,
                    fontSizeSp = fontSize,
                    onFontSize = {
                        fontSize = it
                        app.settings.fontSizeSp = it
                    },
                    onBack = { screen = Screen.Home },
                    onCloseSession = {
                        sessions.close(active.id)
                        screen = Screen.Home
                    },
                    modifier = inset,
                )
            }
        }
    }

    InteractionPrompts(sessions.interaction)
    if (showSettings) SettingsDialog(app.settings) { showSettings = false }
}

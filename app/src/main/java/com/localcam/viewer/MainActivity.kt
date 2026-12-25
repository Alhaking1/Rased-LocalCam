package com.localcam.viewer

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshots.SnapshotStateList
import com.localcam.viewer.ui.CamColors
import com.localcam.viewer.ui.CamerasScreen
import com.localcam.viewer.ui.DiagnoseScreen
import com.localcam.viewer.ui.EditCameraScreen
import com.localcam.viewer.ui.EventsScreen
import com.localcam.viewer.ui.LiveScreen
import com.localcam.viewer.ui.LocalCamTheme
import com.localcam.viewer.ui.PasswordScreen
import com.localcam.viewer.ui.RecordingsScreen
import com.localcam.viewer.ui.ScanScreen

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            LocalCamTheme {
                Surface(color = CamColors.Bg) { AppRoot() }
            }
        }
    }
}

sealed interface Screen {
    data object Cameras : Screen
    data object Scan : Screen
    data object Events : Screen
    data class Edit(val id: Long?, val host: String? = null) : Screen
    data class Diagnose(val id: Long) : Screen
    data class Live(val id: Long) : Screen
    data class Recordings(val id: Long) : Screen
    data class Password(val id: Long) : Screen
}

class Navigator(private val stack: SnapshotStateList<Screen>) {
    fun go(s: Screen) {
        stack.add(s)
    }

    fun back() {
        if (stack.size > 1) stack.removeAt(stack.lastIndex)
    }

    fun replace(s: Screen) {
        stack[stack.lastIndex] = s
    }
}

@Composable
fun AppRoot() {
    val stack = remember { mutableStateListOf<Screen>(Screen.Cameras) }
    val nav = remember { Navigator(stack) }
    BackHandler(enabled = stack.size > 1) { nav.back() }
    when (val s = stack.last()) {
        Screen.Cameras -> CamerasScreen(nav)
        Screen.Scan -> ScanScreen(nav)
        Screen.Events -> EventsScreen(nav)
        is Screen.Edit -> EditCameraScreen(nav, s.id, s.host)
        is Screen.Diagnose -> DiagnoseScreen(nav, s.id)
        is Screen.Live -> LiveScreen(nav, s.id)
        is Screen.Recordings -> RecordingsScreen(nav, s.id)
        is Screen.Password -> PasswordScreen(nav, s.id)
    }
}

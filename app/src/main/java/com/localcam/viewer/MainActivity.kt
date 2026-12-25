package com.localcam.viewer

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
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
import com.localcam.viewer.util.AppUpdater
import com.localcam.viewer.util.UpdateInfo
import kotlinx.coroutines.launch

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
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val stack = remember { mutableStateListOf<Screen>(Screen.Cameras) }
    val nav = remember { Navigator(stack) }

    var availableUpdate by remember { mutableStateOf<UpdateInfo?>(null) }
    var downloading by remember { mutableStateOf(false) }
    var dlProgress by remember { mutableFloatStateOf(0f) }
    var dlError by remember { mutableStateOf<String?>(null) }

    // Silent automatic check against GitHub Releases on app open
    LaunchedEffect(Unit) {
        availableUpdate = AppUpdater.checkForUpdate(ctx)
    }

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

    availableUpdate?.let { info ->
        AlertDialog(
            onDismissRequest = { if (!downloading) availableUpdate = null },
            title = { Text("تحديث جديد متوفر (${info.version})") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (info.notes.isNotEmpty()) {
                        Text(info.notes, style = MaterialTheme.typography.bodySmall)
                    } else {
                        Text("يتوفر إصدار أحدث من تطبيق راصد مع تحسينات في الأداء.", style = MaterialTheme.typography.bodySmall)
                    }
                    if (downloading) {
                        LinearProgressIndicator(progress = { dlProgress }, modifier = Modifier.fillMaxWidth())
                        Text("${(dlProgress * 100).toInt()}%", style = MaterialTheme.typography.labelSmall)
                    }
                    dlError?.let {
                        Text(it, color = CamColors.Danger, style = MaterialTheme.typography.labelSmall)
                    }
                }
            },
            confirmButton = {
                Button(
                    enabled = !downloading,
                    onClick = {
                        downloading = true
                        dlError = null
                        dlProgress = 0f
                        scope.launch {
                            val res = AppUpdater.downloadAndInstall(ctx, info) { dlProgress = it }
                            downloading = false
                            if (res.isSuccess) {
                                availableUpdate = null
                            } else {
                                dlError = "تعذر تنزيل التحديث"
                            }
                        }
                    },
                ) { Text(if (downloading) "جارٍ التنزيل…" else "تثبيت التحديث") }
            },
            dismissButton = {
                if (!downloading) {
                    TextButton(onClick = { availableUpdate = null }) { Text("لاحقًا") }
                }
            },
        )
    }
}

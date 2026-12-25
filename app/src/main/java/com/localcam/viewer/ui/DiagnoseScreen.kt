package com.localcam.viewer.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.localcam.viewer.App
import com.localcam.viewer.Navigator
import com.localcam.viewer.Screen
import com.localcam.viewer.data.Camera
import com.localcam.viewer.data.StreamMode
import com.localcam.viewer.net.DiagnosticReport
import com.localcam.viewer.net.Diagnostics
import com.localcam.viewer.net.KnownPorts
import com.localcam.viewer.net.StreamCandidates
import com.localcam.viewer.net.Verdict
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun DiagnoseScreen(nav: Navigator, id: Long) {
    val cam = rememberCamera(id)
    AppScaffold("فحص الاتصال المحلي", onBack = nav::back) { pad ->
        if (cam == null) LoadingBox() else Column(Modifier.padding(pad)) { DiagnoseContent(nav, cam) }
    }
}

@Composable
private fun DiagnoseContent(nav: Navigator, cam: Camera) {
    val scope = rememberCoroutineScope()
    val lines = remember { mutableStateListOf<String>() }
    var report by remember { mutableStateOf<DiagnosticReport?>(null) }
    var running by remember { mutableStateOf(false) }
    var saved by remember { mutableStateOf<String?>(null) }

    fun run() {
        if (running) return
        scope.launch {
            running = true; report = null; lines.clear(); saved = null
            val r = Diagnostics.run(cam) { msg -> withContext(Dispatchers.Main) { lines.add(msg) } }
            report = r
            App.instance.events.log(cam.id, if (r.verdict == Verdict.RTSP_OK || r.dvripOk) "INFO" else "WARN", "DIAG", r.verdict.title)
            running = false
        }
    }

    fun apply(updated: Camera, label: String) {
        scope.launch {
            withContext(Dispatchers.IO) { App.instance.repo.save(updated) }
            App.instance.events.log(cam.id, "INFO", "CONFIG", label)
            saved = "تم الحفظ: $label"
        }
    }

    Column(Modifier.fillMaxSize().padding(12.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("${cam.name} — ${cam.host}", style = MaterialTheme.typography.titleMedium)
        Button(onClick = ::run, enabled = !running, modifier = Modifier.fillMaxWidth()) {
            Text(if (running) "جارٍ الفحص…" else "فحص المنافذ و RTSP و ONVIF و DVRIP")
        }
        if (lines.isNotEmpty()) {
            InfoCard("سجل الفحص", lines.joinToString("\n"), MaterialTheme.colorScheme.surfaceVariant)
        }
        report?.let { r ->
            val good = r.verdict == Verdict.RTSP_OK || r.verdict == Verdict.DVRIP_ONLY
            InfoCard(r.verdict.title, r.recommendation, if (good) Color(0xFFDCEFD9) else MaterialTheme.colorScheme.errorContainer)

            if (r.ports.isNotEmpty()) {
                InfoCard(
                    "المنافذ",
                    r.ports.toSortedMap().entries.joinToString("\n") { (p, o) -> "${if (o) "● مفتوح" else "○ مغلق"}  $p  ${KnownPorts.label(p)}" },
                )
            }
            r.workingRtsp.forEach { url ->
                Column {
                    Text(StreamCandidates.mask(url, cam.password), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = {
                            apply(cam.copy(rtspUrl = StreamCandidates.templatize(url, cam), mode = StreamMode.RTSP), "اعتماد رابط RTSP")
                        }) { Text("اعتماد هذا الرابط") }
                    }
                }
            }
            r.onvifInfo?.let { InfoCard("ONVIF", it + (r.onvifUri?.let { u -> "\n" + StreamCandidates.mask(u, cam.password) } ?: "")) }
            r.dvripInfo?.let { info ->
                InfoCard(if (r.dvripOk) "DVRIP (Xiongmai) ✓" else "DVRIP", info)
                if (r.dvripOk) OutlinedButton(onClick = { apply(cam.copy(mode = StreamMode.DVRIP), "اعتماد DVRIP") }) { Text("اعتماد DVRIP للبث والتسجيلات") }
            }
            r.warnings.forEach { InfoCard("تحذير أمني", it, MaterialTheme.colorScheme.tertiaryContainer) }
            saved?.let { Text(it, color = MaterialTheme.colorScheme.primary) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (good) Button(onClick = { nav.replace(Screen.Live(cam.id)) }) { Text("فتح البث") }
                OutlinedButton(onClick = { nav.replace(Screen.Edit(cam.id)) }) { Text("تعديل الإعدادات") }
            }
        }
    }
}

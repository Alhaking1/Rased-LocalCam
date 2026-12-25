package com.localcam.viewer.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.localcam.viewer.App
import com.localcam.viewer.Navigator
import com.localcam.viewer.Screen
import com.localcam.viewer.net.AutoConnect
import com.localcam.viewer.net.DiscoveredHost
import com.localcam.viewer.net.KnownPorts
import com.localcam.viewer.net.LanDiscovery
import com.localcam.viewer.net.ScanEvent
import kotlinx.coroutines.launch

@Composable
fun ScanScreen(nav: Navigator) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val found = remember { mutableStateListOf<DiscoveredHost>() }
    var running by remember { mutableStateOf(false) }
    var connectingIp by remember { mutableStateOf<String?>(null) }
    var progress by remember { mutableFloatStateOf(0f) }
    var statusText by remember { mutableStateOf("جارٍ البحث عن الكاميرا…") }

    fun add(h: DiscoveredHost) {
        val i = found.indexOfFirst { it.ip == h.ip }
        if (i >= 0) found[i] = found[i].merge(h) else found.add(h)
        found.sortWith(compareByDescending<DiscoveredHost> { it.likelyXiongmai || KnownPorts.RTSP in it.openPorts }.thenBy { it.ip })
    }

    fun connectAuto(h: DiscoveredHost) {
        if (connectingIp != null) return
        scope.launch {
            connectingIp = h.ip
            statusText = "جارٍ الاتصال…"
            val id = AutoConnect.setupAndSave(h.ip, h.openPorts, App.instance.repo, App.instance.events)
            connectingIp = null
            nav.replace(Screen.Live(id))
        }
    }

    fun start() {
        if (running) return
        scope.launch {
            running = true; progress = 0f; found.clear()
            val disc = LanDiscovery(ctx, App.instance.netBinder)
            if (disc.localSubnet() == null) {
                statusText = "اتصل بشبكة الكاميرا أولًا"
                running = false
                return@launch
            }
            statusText = "جارٍ البحث عن الكاميرا…"
            val gw = disc.probeGateway()
            if (gw != null) {
                add(gw)
                statusText = "تم العثور على الكاميرا"
            }
            launch { disc.wsDiscovery().forEach { add(it) } }
            disc.scanSubnet().collect { e ->
                when (e) {
                    is ScanEvent.Found -> add(e.host)
                    is ScanEvent.Progress -> progress = e.done.toFloat() / e.total
                }
            }
            if (found.isEmpty()) statusText = "لم يُعثر على كاميرا"
            running = false
        }
    }

    LaunchedEffect(Unit) { start() }

    AppScaffold("البحث عن الكاميرا", onBack = nav::back) { pad ->
        Column(
            Modifier.fillMaxSize().background(CamColors.Bg).padding(pad).padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Button(
                onClick = ::start,
                enabled = !running && connectingIp == null,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
            ) {
                Text(if (running) "جارٍ البحث…" else "إعادة البحث")
            }
            if (running) LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
            if (connectingIp != null) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            Text(statusText, style = MaterialTheme.typography.bodySmall)
            LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 16.dp)) {
                items(found, key = { it.ip }) { h ->
                    Card(
                        Modifier.fillMaxWidth()
                            .border(1.dp, CamColors.CardBorder, RoundedCornerShape(16.dp))
                            .clickable(enabled = connectingIp == null) { connectAuto(h) },
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(containerColor = CamColors.Card),
                    ) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(h.ip, style = MaterialTheme.typography.titleMedium)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    onClick = { connectAuto(h) },
                                    enabled = connectingIp == null,
                                    shape = RoundedCornerShape(10.dp),
                                ) { Text(if (connectingIp == h.ip) "جارٍ الاتصال…" else "اتصال تلقائي") }
                                OutlinedButton(
                                    onClick = { nav.replace(Screen.Edit(null, h.ip)) },
                                    enabled = connectingIp == null,
                                    shape = RoundedCornerShape(10.dp),
                                ) { Text("يدوي") }
                            }
                        }
                    }
                }
            }
        }
    }
}

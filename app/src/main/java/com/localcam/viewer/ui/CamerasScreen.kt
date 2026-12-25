package com.localcam.viewer.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.localcam.viewer.App
import com.localcam.viewer.Navigator
import com.localcam.viewer.Screen
import com.localcam.viewer.data.Camera
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun CamerasScreen(nav: Navigator) {
    var cams by remember { mutableStateOf<List<Camera>?>(null) }
    LaunchedEffect(Unit) { cams = withContext(Dispatchers.IO) { App.instance.repo.list() } }

    AppScaffold(
        title = "راصد",
        actions = {
            IconButton(onClick = { nav.go(Screen.Scan) }) { Icon(Icons.Default.Search, "البحث") }
            IconButton(onClick = { nav.go(Screen.Events) }) { Icon(Icons.AutoMirrored.Filled.List, "السجل") }
        },
        fab = {
            FloatingActionButton(
                onClick = { nav.go(Screen.Scan) },
                containerColor = CamColors.Accent,
                contentColor = CamColors.Bg,
            ) { Icon(Icons.Default.Add, "إضافة") }
        },
    ) { pad ->
        val list = cams
        Box(Modifier.fillMaxSize().background(CamColors.Bg).padding(pad)) {
            when {
                list == null -> LoadingBox()
                list.isEmpty() -> Box(Modifier.fillMaxSize().padding(28.dp), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        Box(
                            Modifier.size(72.dp).clip(CircleShape).background(CamColors.AccentSoft)
                                .border(1.dp, CamColors.Accent.copy(alpha = 0.5f), CircleShape),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(Icons.Default.Search, contentDescription = null, tint = CamColors.Accent, modifier = Modifier.size(34.dp))
                        }
                        Text("لا توجد كاميرات مضافة", style = MaterialTheme.typography.titleMedium)
                        Button(
                            onClick = { nav.go(Screen.Scan) },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                        ) { Text("بحث واتصال تلقائي") }
                        OutlinedButton(
                            onClick = { nav.go(Screen.Edit(null)) },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                        ) { Text("إضافة يدوية") }
                    }
                }
                else -> LazyColumn(
                    contentPadding = PaddingValues(12.dp, 10.dp, 12.dp, 92.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(list, key = { it.id }) { CameraCard(it, nav) }
                }
            }
        }
    }
}

@Composable
private fun CameraCard(c: Camera, nav: Navigator) {
    Card(
        Modifier.fillMaxWidth().border(1.dp, CamColors.CardBorder, RoundedCornerShape(16.dp)),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = CamColors.Card),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(Modifier.size(10.dp).clip(CircleShape).background(CamColors.Accent))
                    Column {
                        Text(c.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Text(c.host, style = MaterialTheme.typography.labelSmall)
                    }
                }
                IconButton(onClick = { nav.go(Screen.Edit(c.id)) }) {
                    Icon(Icons.Default.Settings, contentDescription = "إعدادات", tint = CamColors.TextMuted)
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { nav.go(Screen.Live(c.id)) },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp),
                ) { Text("البث المباشر (3 عدسات)", maxLines = 1) }
                OutlinedButton(
                    onClick = { nav.go(Screen.Recordings(c.id)) },
                    shape = RoundedCornerShape(12.dp),
                ) { Text("التسجيلات") }
            }
        }
    }
}

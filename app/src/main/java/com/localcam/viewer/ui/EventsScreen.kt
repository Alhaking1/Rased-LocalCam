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
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.localcam.viewer.App
import com.localcam.viewer.Navigator
import com.localcam.viewer.data.EventEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

@Composable
fun EventsScreen(nav: Navigator) {
    val scope = rememberCoroutineScope()
    var reload by remember { mutableIntStateOf(0) }
    var filter by remember { mutableStateOf("الكل") }
    var list by remember { mutableStateOf<List<EventEntry>>(emptyList()) }
    LaunchedEffect(reload) { list = withContext(Dispatchers.IO) { App.instance.events.recent() } }
    val fmt = remember {
        SimpleDateFormat("HH:mm:ss  dd/MM", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("Asia/Aden")
        }
    }

    val filtered = remember(list, filter) {
        when (filter) {
            "أخطاء" -> list.filter { it.level == "ERROR" || it.level == "WARN" }
            "البث" -> list.filter { it.type == "RTSP" || it.type == "DVRIP" }
            "التسجيلات" -> list.filter { it.type in listOf("RECORDINGS", "DOWNLOAD", "EXPORT", "IMPORT", "STORAGE") }
            else -> list
        }
    }

    fun typeLabel(t: String) = when (t) {
        "RTSP", "DVRIP" -> "البث"
        "RECORDINGS" -> "التسجيلات"
        "STORAGE" -> "الذاكرة"
        "DOWNLOAD" -> "تنزيل"
        "EXPORT" -> "تصدير"
        "IMPORT" -> "استيراد"
        "CONFIG" -> "إعدادات"
        "SCAN", "AUTO" -> "اتصال"
        "SECURITY" -> "أمان"
        else -> "النظام"
    }

    AppScaffold(
        title = "سجل الأحداث",
        onBack = nav::back,
        actions = {
            TextButton({
                scope.launch { withContext(Dispatchers.IO) { App.instance.events.clear() }; reload++ }
            }) { Text("مسح", color = CamColors.Danger) }
        },
    ) { pad ->
        Column(Modifier.fillMaxSize().background(CamColors.Bg).padding(pad).padding(horizontal = 12.dp)) {
            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("الكل", "أخطاء", "البث", "التسجيلات").forEach { f ->
                    FilterChip(selected = filter == f, onClick = { filter = f }, label = { Text(f) })
                }
            }
            if (filtered.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("لا توجد أحداث", style = MaterialTheme.typography.bodySmall)
                }
            } else {
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(bottom = 16.dp),
                ) {
                    items(filtered, key = { it.id }) { e ->
                        val color = when (e.level) {
                            "ERROR" -> CamColors.Danger
                            "WARN" -> CamColors.Warning
                            else -> CamColors.Success
                        }
                        Card(
                            Modifier.fillMaxWidth().border(1.dp, CamColors.CardBorder, RoundedCornerShape(14.dp)),
                            shape = RoundedCornerShape(14.dp),
                            colors = CardDefaults.cardColors(containerColor = CamColors.Card),
                        ) {
                            Row(
                                Modifier.fillMaxWidth().padding(12.dp),
                                verticalAlignment = Alignment.Top,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Box(Modifier.padding(top = 5.dp).size(9.dp).clip(CircleShape).background(color))
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                        Text(typeLabel(e.type), style = MaterialTheme.typography.labelMedium, color = color)
                                        Text(fmt.format(Date(e.ts)), style = MaterialTheme.typography.labelSmall)
                                    }
                                    Text(e.message, style = MaterialTheme.typography.bodySmall, color = CamColors.TextPrimary)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

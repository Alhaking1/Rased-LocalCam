package com.localcam.viewer.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.localcam.viewer.App
import com.localcam.viewer.Navigator
import com.localcam.viewer.Screen
import com.localcam.viewer.data.Camera
import com.localcam.viewer.data.StreamMode
import com.localcam.viewer.security.LanGuard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun EditCameraScreen(nav: Navigator, id: Long?, prefillHost: String?) {
    val scope = rememberCoroutineScope()
    var loaded by remember { mutableStateOf(id == null) }
    var name by remember { mutableStateOf("كاميرا 1") }
    var host by remember { mutableStateOf(prefillHost ?: "") }
    var user by remember { mutableStateOf("admin") }
    var pass by remember { mutableStateOf("") }
    var showPass by remember { mutableStateOf(false) }
    var rtspPort by remember { mutableStateOf("554") }
    var rtspUrl by remember { mutableStateOf("") }
    var onvifPort by remember { mutableStateOf("8899") }
    var dvripPort by remember { mutableStateOf("34567") }
    var channel by remember { mutableStateOf("0") }
    var mode by remember { mutableStateOf(StreamMode.AUTO) }
    var showAdvanced by remember { mutableStateOf(id == null) }
    var error by remember { mutableStateOf<String?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }

    LaunchedEffect(id) {
        if (id != null) {
            withContext(Dispatchers.IO) { App.instance.repo.get(id) }?.let { c ->
                name = c.name; host = c.host; user = c.username; pass = c.password
                rtspPort = c.rtspPort.toString(); rtspUrl = c.rtspUrl; onvifPort = c.onvifPort.toString()
                dvripPort = c.dvripPort.toString(); channel = c.channel.toString(); mode = c.mode
            }
            loaded = true
        } else {
            val count = withContext(Dispatchers.IO) { App.instance.repo.list().size }
            name = "كاميرا ${count + 1}"
        }
    }

    fun save() {
        val rp = rtspPort.toIntOrNull() ?: 554
        val op = onvifPort.toIntOrNull() ?: 8899
        val dp = dvripPort.toIntOrNull() ?: 34567
        val ch = channel.toIntOrNull() ?: 0
        if (host.isBlank()) { error = "أدخل عنوان الكاميرا"; return }
        scope.launch {
            val lanOk = withContext(Dispatchers.IO) { runCatching { LanGuard.resolveLan(host) } }
            if (lanOk.isFailure) { error = lanOk.exceptionOrNull()?.message; return@launch }
            val cam = Camera(id ?: 0, name.ifBlank { "كاميرا" }, host.trim(), rp, rtspUrl.trim(), op, dp, user.trim(), pass, mode, ch)
            val newId = withContext(Dispatchers.IO) { App.instance.repo.save(cam) }
            App.instance.events.log(newId, "INFO", "CONFIG", "تم حفظ إعدادات الكاميرا")
            if (id == null) nav.replace(Screen.Live(newId)) else nav.back()
        }
    }

    AppScaffold(if (id == null) "إضافة كاميرا" else "إعدادات الكاميرا", onBack = nav::back) { pad ->
        if (!loaded) { LoadingBox(); return@AppScaffold }
        Column(
            Modifier
                .fillMaxSize()
                .background(CamColors.Bg)
                .padding(pad)
                .padding(14.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Card(
                Modifier.fillMaxWidth().border(1.dp, CamColors.CardBorder, RoundedCornerShape(16.dp)),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = CamColors.Card),
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(name, { name = it }, label = { Text("الاسم") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(user, { user = it }, label = { Text("اسم المستخدم") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(
                        pass, { pass = it }, label = { Text("كلمة المرور") }, singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        visualTransformation = if (showPass) VisualTransformation.None else PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        trailingIcon = { TextButton({ showPass = !showPass }) { Text(if (showPass) "إخفاء" else "إظهار") } },
                    )
                }
            }

            // Confirmed technical info saved automatically — collapsed by default on existing cameras
            Card(
                Modifier.fillMaxWidth().border(1.dp, CamColors.CardBorder, RoundedCornerShape(16.dp)),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = CamColors.Card),
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        Modifier.fillMaxWidth().clickable { showAdvanced = !showAdvanced },
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column {
                            Text("بيانات الاتصال المحفوظة", style = MaterialTheme.typography.titleSmall)
                            if (host.isNotBlank() && !showAdvanced) {
                                Text("$host · RTSP $rtspPort · DVRIP $dvripPort", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                        Text(if (showAdvanced) "إخفاء" else "عرض", color = CamColors.Accent, style = MaterialTheme.typography.labelMedium)
                    }
                    AnimatedVisibility(visible = showAdvanced) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(host, { host = it }, label = { Text("عنوان IP المحلي") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedTextField(rtspPort, { v -> rtspPort = v.filter { it.isDigit() }.take(5) }, label = { Text("RTSP") }, singleLine = true, modifier = Modifier.weight(1f))
                                OutlinedTextField(dvripPort, { v -> dvripPort = v.filter { it.isDigit() }.take(5) }, label = { Text("DVRIP") }, singleLine = true, modifier = Modifier.weight(1f))
                            }
                        }
                    }
                }
            }

            error?.let { Text(it, color = CamColors.Danger, style = MaterialTheme.typography.bodySmall) }

            Button(onClick = ::save, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp)) {
                Text("حفظ")
            }

            if (id != null) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { nav.go(Screen.Password(id)) }, modifier = Modifier.weight(1f), shape = RoundedCornerShape(12.dp)) {
                        Text("تغيير كلمة المرور")
                    }
                    OutlinedButton(onClick = { confirmDelete = true }, shape = RoundedCornerShape(12.dp)) {
                        Text("حذف", color = CamColors.Danger)
                    }
                }
            }
        }
    }

    if (confirmDelete && id != null) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("حذف الكاميرا؟") },
            text = { Text("سيتم حذف الإعدادات من هذا الهاتف فقط.") },
            confirmButton = {
                TextButton({
                    scope.launch {
                        withContext(Dispatchers.IO) { App.instance.repo.delete(id) }
                        confirmDelete = false
                        nav.back()
                    }
                }) { Text("حذف", color = CamColors.Danger) }
            },
            dismissButton = { TextButton({ confirmDelete = false }) { Text("إلغاء") } },
        )
    }
}

package com.localcam.viewer.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.localcam.viewer.App
import com.localcam.viewer.Navigator
import com.localcam.viewer.data.Camera
import com.localcam.viewer.dvrip.DvripClient
import com.localcam.viewer.player.DvripStreamSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun PasswordScreen(nav: Navigator, id: Long) {
    val cam = rememberCamera(id)
    AppScaffold("تغيير كلمة مرور الكاميرا", onBack = nav::back) { pad ->
        if (cam == null) LoadingBox() else Column(Modifier.padding(pad)) { PasswordContent(nav, cam) }
    }
}

@Composable
private fun PasswordContent(nav: Navigator, cam: Camera) {
    val scope = rememberCoroutineScope()
    var newPass by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf<String?>(null) }

    fun submit() {
        if (newPass.length < 8) { msg = "استخدم 8 أحرف على الأقل"; return }
        if (newPass != confirm) { msg = "كلمتا المرور غير متطابقتين"; return }
        scope.launch {
            busy = true; msg = null
            try {
                withContext(Dispatchers.IO) {
                    DvripClient(cam.host, cam.dvripPort).use {
                        it.connect(); it.login(cam.username, cam.password)
                        it.changePassword(cam.username, cam.password, newPass)
                    }
                    // Only after the camera confirmed: store the NEW password encrypted (Keystore).
                    App.instance.repo.save(cam.copy(password = newPass))
                }
                App.instance.events.log(cam.id, "INFO", "SECURITY", "تم تغيير كلمة مرور الكاميرا وحفظها مشفرة")
                msg = "تم التغيير والحفظ مشفّرًا ✓"
                nav.back()
            } catch (e: Exception) {
                msg = "فشل: ${DvripStreamSession.friendly(e)}"
                App.instance.events.log(cam.id, "ERROR", "SECURITY", "فشل تغيير كلمة المرور")
            } finally {
                busy = false
            }
        }
    }

    Column(
        Modifier.fillMaxSize().padding(12.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        InfoCard(
            "ميزة تجريبية",
            "يتم التغيير عبر DVRIP (المنفذ ${cam.dvripPort}) مباشرة على الكاميرا. إذا لم يدعمها الفيرموير، " +
                "غيّر كلمة المرور من الكاميرا/التطبيق الرسمي على جهاز آخر معزول ثم حدّثها في شاشة «تعديل».",
            MaterialTheme.colorScheme.tertiaryContainer,
        )
        OutlinedTextField(
            newPass, { newPass = it }, label = { Text("كلمة المرور الجديدة") }, singleLine = true,
            visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        )
        OutlinedTextField(
            confirm, { confirm = it }, label = { Text("تأكيد كلمة المرور") }, singleLine = true,
            visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        )
        Button(onClick = ::submit, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text(if (busy) "جارٍ التغيير…" else "تغيير") }
        msg?.let { Text(it) }
    }
}

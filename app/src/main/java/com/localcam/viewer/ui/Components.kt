package com.localcam.viewer.ui

import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.localcam.viewer.App
import com.localcam.viewer.data.Camera
import com.localcam.viewer.player.StreamState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppScaffold(
    title: String,
    onBack: (() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
    fab: @Composable () -> Unit = {},
    content: @Composable (PaddingValues) -> Unit,
) {
    Scaffold(
        containerColor = CamColors.Bg,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = CamColors.Surface,
                    titleContentColor = CamColors.TextPrimary,
                    navigationIconContentColor = CamColors.TextPrimary,
                    actionIconContentColor = CamColors.TextPrimary,
                ),
                title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = {
                    if (onBack != null) IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "رجوع")
                    }
                },
                actions = actions,
            )
        },
        floatingActionButton = fab,
        content = content,
    )
}

@Composable
fun rememberCamera(id: Long): Camera? {
    var cam by remember(id) { mutableStateOf<Camera?>(null) }
    LaunchedEffect(id) { cam = withContext(Dispatchers.IO) { App.instance.repo.get(id) } }
    return cam
}

@Composable
fun LoadingBox() {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
}

@Composable
fun InfoCard(title: String, body: String, color: Color = MaterialTheme.colorScheme.secondaryContainer) {
    Card(
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        colors = CardDefaults.cardColors(containerColor = color),
    ) {
        Column(Modifier.padding(12.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            if (body.isNotEmpty()) {
                Spacer(Modifier.height(4.dp))
                Text(body, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

/** SurfaceView host that reports surface availability to Compose. */
@Composable
fun VideoSurface(modifier: Modifier, onSurface: (android.view.Surface?) -> Unit) {
    val cb by rememberUpdatedState(onSurface)
    AndroidView(modifier = modifier, factory = { ctx ->
        SurfaceView(ctx).apply {
            holder.addCallback(object : SurfaceHolder.Callback {
                override fun surfaceCreated(h: SurfaceHolder) = cb(h.surface)
                override fun surfaceChanged(h: SurfaceHolder, f: Int, w: Int, hh: Int) = Unit
                override fun surfaceDestroyed(h: SurfaceHolder) = cb(null)
            })
        }
    })
}

@Composable
fun BoxScope.StreamOverlay(state: StreamState) {
    val text = when (state) {
        StreamState.Idle -> "متوقف"
        is StreamState.Connecting -> "جارٍ الاتصال… (محاولة ${state.attempt})"
        is StreamState.Playing -> null
        is StreamState.Retrying -> "إعادة المحاولة ${state.attempt + 1} بعد ${state.delayMs / 1000} ث\n${state.reason}"
        is StreamState.Failed -> "فشل: ${state.reason}"
        StreamState.Ended -> "انتهى التشغيل"
    }
    if (text != null) {
        Column(Modifier.align(Alignment.Center).padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            if (state is StreamState.Connecting || state is StreamState.Retrying) CircularProgressIndicator(color = Color.White)
            Text(text, color = Color.White, textAlign = TextAlign.Center)
        }
    }
    if (state is StreamState.Playing) {
        Text(
            state.info, color = Color.White, style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.align(Alignment.TopStart).background(Color(0x88000000)).padding(4.dp)
        )
    }
}

/** Shown when no standard stream is available: explains and proposes a bridge (go2rtc / NVR). */
@Composable
fun NoStandardStreamCard(onDiagnose: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth().padding(12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
    ) {
        Column(Modifier.padding(12.dp)) {
            Text("لا يوجد بث قياسي مفتوح", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(6.dp))
            Text(
                "لم يتمكن التطبيق من تشغيل البث. الاحتمالات:\n" +
                    "• منفذ RTSP 554 / ONVIF مغلق في هذا الفيرموير.\n" +
                    "• بيانات الدخول أو المسار غير صحيح.\n\n" +
                    "الحلول المحلية (بدون سحابة):\n" +
                    "1) جرّب وضع DVRIP (منفذ 34567) من الزر أعلى الشاشة.\n" +
                    "2) وسيط go2rtc على حاسوب/Raspberry Pi يحوّل DVRIP إلى RTSP قياسي.\n" +
                    "3) NVR يدعم بروتوكول Xiongmai/XMEye ويعيد النشر عبر RTSP/ONVIF.",
                style = MaterialTheme.typography.bodySmall,
            )
            Spacer(Modifier.height(8.dp))
            Button(onClick = onDiagnose) { Text("تشغيل فحص الاتصال") }
        }
    }
}

package com.localcam.viewer.ui

import android.app.Activity
import android.content.pm.ActivityInfo
import android.view.Surface
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.ui.PlayerView
import com.localcam.viewer.App
import com.localcam.viewer.Navigator
import com.localcam.viewer.Screen
import com.localcam.viewer.data.Camera
import com.localcam.viewer.dvrip.DvripClient
import com.localcam.viewer.dvrip.PtzCommand
import com.localcam.viewer.net.StreamCandidates
import com.localcam.viewer.player.DvripStreamSession
import com.localcam.viewer.player.RtspPlayerController
import com.localcam.viewer.player.StreamState
import com.localcam.viewer.security.LanGuard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class RecBadge(val text: String, val color: Color)

@Composable
fun LiveScreen(nav: Navigator, id: Long) {
    val cam = rememberCamera(id)
    val ctx = LocalContext.current
    val activity = ctx as? Activity
    val scope = rememberCoroutineScope()

    var refreshKey by remember { mutableIntStateOf(0) }
    var focusedLens by remember { mutableStateOf<Int?>(null) }
    var useDvrip by remember { mutableStateOf(true) } // DVRIP separates channels 0, 1, 2 reliably on X3-WE20
    var zoom by remember { mutableFloatStateOf(1f) }
    var recBadge by remember { mutableStateOf<RecBadge?>(null) }
    var showOverlay by remember { mutableStateOf(true) }

    // Rotate to landscape + immersive fullscreen when a lens is tapped
    DisposableEffect(focusedLens) {
        val window = activity?.window
        if (focusedLens != null && activity != null && window != null) {
            activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            val ctrl = WindowCompat.getInsetsController(window, window.decorView)
            ctrl.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            ctrl.hide(WindowInsetsCompat.Type.systemBars())
        } else if (activity != null && window != null) {
            activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            WindowCompat.getInsetsController(window, window.decorView).show(WindowInsetsCompat.Type.systemBars())
        }
        onDispose {
            if (activity != null && window != null) {
                activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                WindowCompat.getInsetsController(window, window.decorView).show(WindowInsetsCompat.Type.systemBars())
            }
        }
    }

    // Check SD recording status automatically when opening Live screen
    LaunchedEffect(cam?.id, refreshKey) {
        val c = cam ?: return@LaunchedEffect
        val badge = withContext(Dispatchers.IO) {
            runCatching {
                DvripClient(c.host, c.dvripPort, timeoutMs = 4000).use { d ->
                    d.connect()
                    d.login(c.username, c.password)
                    val s = d.storageInfoSummary()
                    when {
                        s.contains("سليمة") -> RecBadge("تسجّل الآن · $s".replace("\n", " "), CamColors.Success)
                        s.contains("تهيئة") -> RecBadge("لا تسجّل · البطاقة تحتاج تهيئة", CamColors.Warning)
                        s.contains("حالة 15") || s.contains("0MB") ->
                            RecBadge("لا تسجّل · خلل ببطاقة الذاكرة (0 ميجا)", CamColors.Danger)
                        s.contains("غير مكتشفة") -> RecBadge("لا تسجّل · لا توجد بطاقة ذاكرة", CamColors.Danger)
                        else -> RecBadge("حالة التخزين: $s".replace("\n", " "), CamColors.Warning)
                    }
                }
            }.getOrElse {
                RecBadge("حالة التسجيل غير متاحة", CamColors.TextMuted)
            }
        }
        recBadge = badge
    }

    if (cam == null) {
        AppScaffold("البث المباشر", onBack = nav::back) { LoadingBox() }
        return
    }

    // FULLSCREEN LANDSCAPE VIEW
    if (focusedLens != null) {
        val ch = focusedLens!!
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black)
                .pointerInput(Unit) {
                    detectTransformGestures { _, _, zoomChange, _ ->
                        zoom = (zoom * zoomChange).coerceIn(1f, 4f)
                    }
                }
                .clickable { showOverlay = !showOverlay },
        ) {
            LensFeed(
                cam = cam,
                channel = ch,
                useDvrip = useDvrip,
                useSubStream = false,
                refreshKey = refreshKey,
                zoom = zoom,
                modifier = Modifier.fillMaxSize(),
            )
            if (showOverlay) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .align(Alignment.TopCenter)
                        .background(Color(0x990A101D))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = { zoom = 1f; focusedLens = null }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "رجوع", tint = Color.White)
                        }
                        Text("عدسة ${ch + 1}", color = Color.White, style = MaterialTheme.typography.titleMedium)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(1f, 2f, 3f).forEach { z ->
                            FilterChip(
                                selected = zoom == z,
                                onClick = { zoom = z },
                                label = { Text("${z.toInt()}x") },
                            )
                        }
                    }
                }
                Column(
                    Modifier
                        .fillMaxWidth()
                        .align(Alignment.BottomCenter)
                        .background(Color(0x990A101D))
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                ) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("تكبير", color = Color.White, style = MaterialTheme.typography.labelSmall)
                        Slider(
                            value = zoom,
                            onValueChange = { zoom = it },
                            valueRange = 1f..4f,
                            modifier = Modifier.weight(1f),
                        )
                        Text("%.1fx".format(zoom), color = CamColors.Accent, style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
        return
    }

    // Short, clean title (no long IP suffix)
    val shortTitle = cam.name.substringBefore(" (").trim().ifBlank { "الكاميرا" }

    AppScaffold(
        title = shortTitle,
        onBack = nav::back,
        actions = {
            TextButton(onClick = { useDvrip = !useDvrip; refreshKey++ }) {
                Text(if (useDvrip) "DVRIP" else "RTSP", color = CamColors.Accent, fontWeight = FontWeight.Bold)
            }
            IconButton(onClick = { refreshKey++ }) {
                Icon(Icons.Default.Refresh, contentDescription = "تحديث")
            }
        },
    ) { pad ->
        Column(
            Modifier
                .fillMaxSize()
                .background(CamColors.Bg)
                .padding(pad)
                .padding(horizontal = 12.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Spacer(Modifier.height(2.dp))

            // Compact live recording status pill
            recBadge?.let { b ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(CamColors.Card)
                        .border(1.dp, b.color.copy(alpha = 0.4f), RoundedCornerShape(10.dp))
                        .padding(horizontal = 10.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(Modifier.size(8.dp).clip(CircleShape).background(b.color))
                    Text(b.text, style = MaterialTheme.typography.labelMedium, color = CamColors.TextPrimary, maxLines = 1)
                }
            }

            // Main lens (large) with digital zoom
            LensTile(
                cam = cam,
                channel = 0,
                label = "الرئيسية (1)",
                useDvrip = useDvrip,
                useSubStream = false,
                refreshKey = refreshKey,
                zoom = zoom,
                modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f),
                onClick = { focusedLens = 0 },
            )

            // Lenses 2 and 3 simultaneously
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                LensTile(
                    cam = cam,
                    channel = 1,
                    label = "عدسة 2",
                    useDvrip = useDvrip,
                    useSubStream = true,
                    refreshKey = refreshKey,
                    zoom = 1f,
                    modifier = Modifier.weight(1f).aspectRatio(16f / 10f),
                    onClick = { focusedLens = 1 },
                )
                LensTile(
                    cam = cam,
                    channel = 2,
                    label = "عدسة 3",
                    useDvrip = useDvrip,
                    useSubStream = true,
                    refreshKey = refreshKey,
                    zoom = 1f,
                    modifier = Modifier.weight(1f).aspectRatio(16f / 10f),
                    onClick = { focusedLens = 2 },
                )
            }

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { nav.go(Screen.Recordings(cam.id)) },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp),
                ) { Text("التسجيلات") }
                OutlinedButton(
                    onClick = { nav.go(Screen.Edit(cam.id)) },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp),
                ) { Text("الإعدادات") }
            }

            PtzControlCard(
                cam = cam,
                zoom = zoom,
                onZoomChange = { zoom = it.coerceIn(1f, 4f) },
            )
            Spacer(Modifier.height(12.dp))
        }
    }
}

@Composable
private fun LensTile(
    cam: Camera,
    channel: Int,
    label: String,
    useDvrip: Boolean,
    useSubStream: Boolean,
    refreshKey: Int,
    zoom: Float,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    Box(
        modifier
            .clip(RoundedCornerShape(14.dp))
            .background(Color.Black)
            .border(1.dp, CamColors.CardBorder, RoundedCornerShape(14.dp))
            .clickable(onClick = onClick),
    ) {
        LensFeed(cam, channel, useDvrip, useSubStream, refreshKey, zoom, Modifier.fillMaxSize())
        Row(
            Modifier
                .align(Alignment.TopStart)
                .padding(6.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(Color(0xAA0A101D))
                .padding(horizontal = 8.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(label, color = Color.White, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun LensFeed(
    cam: Camera,
    channel: Int,
    useDvrip: Boolean,
    useSubStream: Boolean,
    refreshKey: Int,
    zoom: Float,
    modifier: Modifier,
) {
    val ctx = LocalContext.current
    val zoomMod = modifier.graphicsLayer(scaleX = zoom, scaleY = zoom)

    if (useDvrip) {
        val session = remember(cam.id, channel) { DvripStreamSession(cam.copy(channel = channel), App.instance.events) }
        DisposableEffect(session) { onDispose { session.release() } }
        var surface by remember { mutableStateOf<Surface?>(null) }
        LaunchedEffect(surface, useSubStream, refreshKey, channel) {
            val s = surface
            if (s != null) session.startLive(s, if (useSubStream) "Extra1" else "Main") else session.stop()
        }
        val state by session.state.collectAsState()
        Box(zoomMod) {
            VideoSurface(Modifier.fillMaxSize()) { surface = it }
            FeedStatusOverlay(state)
        }
    } else {
        val controller = remember(cam.id, channel) {
            RtspPlayerController(ctx.applicationContext) { lvl, msg ->
                App.instance.events.log(cam.id, lvl, "RTSP", "عدسة ${channel + 1}: $msg")
            }
        }
        DisposableEffect(controller) { onDispose { controller.release() } }
        val url = remember(cam.id, cam.host, cam.rtspPort, cam.rtspUrl, cam.username, cam.password, channel, useSubStream) {
            val base = StreamCandidates.playbackUrl(cam.copy(channel = channel))
            var u = base.replace(Regex("([&?])channel=\\d+"), "$1channel=${channel + 1}")
            if (useSubStream) u = u.replace(Regex("stream=\\d+"), "stream=1")
            u
        }
        LaunchedEffect(url, refreshKey) {
            val lan = withContext(Dispatchers.IO) { runCatching { LanGuard.requireLanUrl(url) } }
            if (lan.isSuccess) controller.play(url) else controller.fail("عنوان غير محلي")
        }
        val state by controller.state.collectAsState()
        Box(zoomMod) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { PlayerView(it).apply { useController = false; player = controller.player } },
            )
            FeedStatusOverlay(state)
        }
    }
}

@Composable
private fun FeedStatusOverlay(state: StreamState) {
    if (state is StreamState.Connecting || state is StreamState.Retrying) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(color = CamColors.Accent, modifier = Modifier.size(26.dp), strokeWidth = 2.5.dp)
        }
    } else if (state is StreamState.Failed) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(
                "غير متصل",
                color = CamColors.Danger,
                style = MaterialTheme.typography.labelSmall,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0xCC0A101D))
                    .padding(horizontal = 8.dp, vertical = 3.dp),
            )
        }
    }
}

@Composable
private fun PtzControlCard(
    cam: Camera,
    zoom: Float,
    onZoomChange: (Float) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var ptzStatus by remember { mutableStateOf<String?>(null) }

    fun send(cmd: PtzCommand, label: String) {
        scope.launch {
            ptzStatus = label
            val ret = withContext(Dispatchers.IO) {
                runCatching {
                    DvripClient(cam.host, cam.dvripPort, timeoutMs = 4000).use { c ->
                        c.connect()
                        c.login(cam.username, cam.password)
                        val r1 = c.ptzMove(0, cmd, step = 6, stop = false)
                        Thread.sleep(350)
                        c.ptzMove(0, cmd, step = -1, stop = true)
                        r1
                    }
                }.getOrDefault(-1)
            }
            App.instance.events.log(cam.id, if (ret in DvripClient.OK) "INFO" else "WARN", "PTZ", "$label (Ret=$ret)")
            ptzStatus = if (ret in DvripClient.OK) null else "غير مدعوم ($ret)"
            if (ret in DvripClient.OK) {
                delay(120)
                ptzStatus = null
            }
        }
    }

    Card(
        Modifier.fillMaxWidth().border(1.dp, CamColors.CardBorder, RoundedCornerShape(16.dp)),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = CamColors.Card),
    ) {
        Column(
            Modifier.fillMaxWidth().padding(14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("تحريك الكاميرا الرئيسية", style = MaterialTheme.typography.titleSmall)
                ptzStatus?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = CamColors.Accent) }
            }
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    PtzButton(Icons.Default.KeyboardArrowUp, "أعلى") { send(PtzCommand.UP, "أعلى") }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        PtzButton(Icons.AutoMirrored.Filled.KeyboardArrowRight, "يمين") { send(PtzCommand.RIGHT, "يمين") }
                        Box(
                            Modifier
                                .size(44.dp)
                                .clip(CircleShape)
                                .background(CamColors.AccentSoft)
                                .border(1.dp, CamColors.Accent.copy(alpha = 0.5f), CircleShape),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text("تحريك", style = MaterialTheme.typography.labelSmall, color = CamColors.Accent, fontWeight = FontWeight.Bold)
                        }
                        PtzButton(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "يسار") { send(PtzCommand.LEFT, "يسار") }
                    }
                    PtzButton(Icons.Default.KeyboardArrowDown, "أسفل") { send(PtzCommand.DOWN, "أسفل") }
                }

                // Smooth digital zoom (always works on the live video)
                Column(verticalArrangement = Arrangement.spacedBy(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Button(
                        onClick = { onZoomChange(zoom + 0.5f) },
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = CamColors.Surface, contentColor = CamColors.TextPrimary),
                    ) { Text("+ تكبير") }
                    Text("%.1fx".format(zoom), style = MaterialTheme.typography.labelSmall, color = CamColors.Accent)
                    Button(
                        onClick = { onZoomChange(zoom - 0.5f) },
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = CamColors.Surface, contentColor = CamColors.TextPrimary),
                    ) { Text("− تصغير") }
                }
            }
        }
    }
}

@Composable
private fun PtzButton(icon: ImageVector, desc: String, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = CamColors.Surface,
        modifier = Modifier.size(48.dp).border(1.dp, CamColors.CardBorder, CircleShape),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = desc, tint = CamColors.TextPrimary, modifier = Modifier.size(28.dp))
        }
    }
}

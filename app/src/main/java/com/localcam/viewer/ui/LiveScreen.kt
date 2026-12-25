package com.localcam.viewer.ui

import android.app.Activity
import android.content.pm.ActivityInfo
import android.net.Uri
import android.view.Surface
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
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
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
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
import com.localcam.viewer.util.LocalNotifier
import com.localcam.viewer.util.MediaTools
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private data class RecBadge(val text: String, val color: Color)

@Composable
fun LiveScreen(nav: Navigator, id: Long) {
    val cam = rememberCamera(id)
    val ctx = LocalContext.current
    val activity = ctx as? Activity
    val rootView = LocalView.current

    var refreshKey by remember { mutableIntStateOf(0) }
    var focusedLens by remember { mutableStateOf<Int?>(null) }
    var useDvrip by remember { mutableStateOf(true) }
    var zoom by remember { mutableFloatStateOf(1f) }
    var muted by remember { mutableStateOf(false) } // live audio ON by default
    var recBadge by remember { mutableStateOf<RecBadge?>(null) }
    var sdRecording by remember { mutableStateOf(false) }
    var snapUri by remember { mutableStateOf<Uri?>(null) }
    var snapMsg by remember { mutableStateOf<String?>(null) }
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

    // Check SD status + whether camera is currently recording
    LaunchedEffect(cam?.id, refreshKey) {
        val c = cam ?: return@LaunchedEffect
        val (badge, isRec) = withContext(Dispatchers.IO) {
            runCatching {
                DvripClient(c.host, c.dvripPort, timeoutMs = 4000).use { d ->
                    d.connect()
                    d.login(c.username, c.password)
                    // Keep the camera's burned-in timestamp synced to Yemen time (UTC+3).
                    d.syncTimeToYemen()
                    val s = d.storageInfoSummary()
                    val rec = d.isSdRecording() ?: false
                    val b = when {
                        s.contains("سليمة") -> RecBadge(
                            if (rec) "توجد ذاكرة سليمة · تسجّل الآن" else "توجد ذاكرة سليمة · التسجيل متوقف",
                            if (rec) CamColors.Success else CamColors.Warning,
                        )
                        s.contains("تهيئة") -> RecBadge("الذاكرة تحتاج تهيئة", CamColors.Warning)
                        s.contains("حالة 15") || s.contains("0MB") -> {
                            LocalNotifier.alertSdIssue(ctx, "تنبيه بطاقة الذاكرة", "خلل ببطاقة الذاكرة (0 ميجا)")
                            RecBadge("خلل ببطاقة الذاكرة (0 ميجا)", CamColors.Danger)
                        }
                        s.contains("غير مكتشفة") -> {
                            LocalNotifier.alertSdIssue(ctx, "تنبيه بطاقة الذاكرة", "لا توجد بطاقة ذاكرة داخل الكاميرا")
                            RecBadge("لا توجد بطاقة ذاكرة", CamColors.Danger)
                        }
                        else -> RecBadge("حالة التخزين: $s".replace("\n", " "), CamColors.Warning)
                    }
                    b to rec
                }
            }.getOrElse {
                RecBadge("حالة الذاكرة غير متاحة", CamColors.TextMuted) to false
            }
        }
        recBadge = badge
        sdRecording = isRec
    }

    if (cam == null) {
        AppScaffold("البث المباشر", onBack = nav::back) { LoadingBox() }
        return
    }

    // FULLSCREEN LANDSCAPE VIEW (pinch-to-zoom only)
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
            LensFeed(cam, ch, useDvrip, false, refreshKey, zoom, muted, Modifier.fillMaxSize())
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
                    TextButton(onClick = { muted = !muted }) {
                        Text(if (muted) "تشغيل الصوت" else "كتم", color = CamColors.Accent)
                    }
                }
            }
        }
        return
    }

    val shortTitle = cam.name.substringBefore(" (").trim().ifBlank { "الكاميرا" }

    AppScaffold(
        title = shortTitle,
        onBack = nav::back,
        actions = {
            TextButton(onClick = { useDvrip = !useDvrip; refreshKey++ }) {
                Text(if (useDvrip) "مباشر" else "قياسي", color = CamColors.Accent, fontWeight = FontWeight.Bold)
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

            // Compact SD & recording status pill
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
                    Text(b.text, style = MaterialTheme.typography.labelMedium, color = CamColors.TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }

            // Main lens (large) with pinch-to-zoom
            LensTile(
                cam = cam,
                channel = 0,
                label = "الرئيسية (1)",
                useDvrip = useDvrip,
                useSubStream = false,
                refreshKey = refreshKey,
                zoom = zoom,
                muted = muted,
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
                    .pointerInput(Unit) {
                        detectTransformGestures { _, _, zoomChange, _ ->
                            zoom = (zoom * zoomChange).coerceIn(1f, 4f)
                        }
                    },
                onClick = { focusedLens = 0 },
            )

            // Lenses 2 and 3 simultaneously
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                LensTile(
                    cam = cam, channel = 1, label = "عدسة 2", useDvrip = useDvrip, useSubStream = true,
                    refreshKey = refreshKey, zoom = 1f, muted = true,
                    modifier = Modifier.weight(1f).aspectRatio(16f / 10f), onClick = { focusedLens = 1 },
                )
                LensTile(
                    cam = cam, channel = 2, label = "عدسة 3", useDvrip = useDvrip, useSubStream = true,
                    refreshKey = refreshKey, zoom = 1f, muted = true,
                    modifier = Modifier.weight(1f).aspectRatio(16f / 10f), onClick = { focusedLens = 2 },
                )
            }

            // Clean single-row quick actions (no wrapping!)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Button(
                    onClick = { nav.go(Screen.Recordings(cam.id)) },
                    modifier = Modifier.weight(1.2f),
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp),
                ) { Text("التسجيلات", maxLines = 1) }
                OutlinedButton(
                    onClick = { muted = !muted },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp),
                ) { Text(if (muted) "تشغيل صوت" else "كتم", maxLines = 1) }
                OutlinedButton(
                    onClick = {
                        if (activity != null) {
                            MediaTools.captureScreenSnapshot(activity, rootView, "rased") { uri ->
                                snapUri = uri
                                snapMsg = if (uri != null) "تم حفظ اللقطة بالمعرض" else "تعذر حفظ اللقطة"
                            }
                        }
                    },
                    modifier = Modifier.weight(0.9f),
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp),
                ) { Text("لقطة", maxLines = 1) }
                OutlinedButton(
                    onClick = { nav.go(Screen.Edit(cam.id)) },
                    modifier = Modifier.weight(0.9f),
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp),
                ) { Text("إعدادات", maxLines = 1) }
            }

            if (snapMsg != null) {
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(CamColors.AccentSoft)
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(snapMsg!!, style = MaterialTheme.typography.labelMedium, color = CamColors.TextPrimary)
                    snapUri?.let { u ->
                        TextButton(onClick = { MediaTools.shareUri(ctx, u, "image/jpeg", "مشاركة اللقطة") }) {
                            Text("مشاركة", color = CamColors.Accent)
                        }
                    }
                }
            }

            // Fast PTZ + single fixed Home position + human auto-tracking
            PtzControlCard(cam = cam)

            // Camera hardware controls (SD record, Floodlight, IR Night Vision, Motion)
            CameraControlsCard(
                cam = cam,
                sdRecording = sdRecording,
                onSdRecordingChanged = { next ->
                    sdRecording = next
                    recBadge = RecBadge(
                        if (next) "توجد ذاكرة سليمة · تسجّل الآن" else "توجد ذاكرة سليمة · التسجيل متوقف",
                        if (next) CamColors.Success else CamColors.Warning,
                    )
                },
            )

            Spacer(Modifier.height(14.dp))
        }
    }
}

@Composable
private fun LensTile(
    cam: Camera, channel: Int, label: String, useDvrip: Boolean, useSubStream: Boolean,
    refreshKey: Int, zoom: Float, muted: Boolean, modifier: Modifier, onClick: () -> Unit,
) {
    Box(
        modifier.clip(RoundedCornerShape(14.dp)).background(Color.Black)
            .border(1.dp, CamColors.CardBorder, RoundedCornerShape(14.dp)).clickable(onClick = onClick),
    ) {
        LensFeed(cam, channel, useDvrip, useSubStream, refreshKey, zoom, muted, Modifier.fillMaxSize())
        Box(
            Modifier.align(Alignment.TopStart).padding(6.dp).clip(RoundedCornerShape(8.dp))
                .background(Color(0xAA0A101D)).padding(horizontal = 8.dp, vertical = 3.dp),
        ) {
            Text(label, color = Color.White, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun LensFeed(
    cam: Camera, channel: Int, useDvrip: Boolean, useSubStream: Boolean,
    refreshKey: Int, zoom: Float, muted: Boolean, modifier: Modifier,
) {
    val ctx = LocalContext.current
    val zoomMod = modifier.graphicsLayer(scaleX = zoom, scaleY = zoom)

    if (useDvrip) {
        val session = remember(cam.id, channel) { DvripStreamSession(cam.copy(channel = channel), App.instance.events) }
        DisposableEffect(session) { onDispose { session.release() } }
        var surface by remember { mutableStateOf<Surface?>(null) }
        LaunchedEffect(muted) { session.setMuted(muted) }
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
        LaunchedEffect(muted) { controller.player.volume = if (muted) 0f else 1f }
        LaunchedEffect(url, refreshKey) {
            val lan = withContext(Dispatchers.IO) { runCatching { LanGuard.requireLanUrl(url) } }
            if (lan.isSuccess) controller.play(url) else controller.fail("عنوان غير محلي")
        }
        val state by controller.state.collectAsState()
        Box(zoomMod) {
            AndroidView(modifier = Modifier.fillMaxSize(), factory = { PlayerView(it).apply { useController = false; player = controller.player } })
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
                "غير متصل", color = CamColors.Danger, style = MaterialTheme.typography.labelSmall,
                modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(Color(0xCC0A101D)).padding(horizontal = 8.dp, vertical = 3.dp),
            )
        }
    }
}

@Composable
private fun PtzControlCard(cam: Camera) {
    val scope = rememberCoroutineScope()
    val mutex = remember { Mutex() }
    var status by remember { mutableStateOf<String?>(null) }
    var trackingOn by remember { mutableStateOf(false) }

    // Persistent client for snappy PTZ response (no TCP reconnect delay per tap)
    var persistentClient by remember(cam.id) { mutableStateOf<DvripClient?>(null) }
    DisposableEffect(cam.id) {
        onDispose { runCatching { persistentClient?.close() }; persistentClient = null }
    }

    suspend fun withClient(block: (DvripClient) -> Int): Int = mutex.withLock {
        withContext(Dispatchers.IO) {
            fun connectNew(): DvripClient = DvripClient(cam.host, cam.dvripPort, timeoutMs = 4000).also {
                it.connect(); it.login(cam.username, cam.password)
                persistentClient = it
            }
            val c = persistentClient ?: runCatching { connectNew() }.getOrElse { return@withContext -1 }
            val r = runCatching { block(c) }.getOrNull()
            if (r != null && r != -1) return@withContext r
            // Retry once with fresh socket if stale
            runCatching { c.close() }
            persistentClient = null
            runCatching { block(connectNew()) }.getOrDefault(-1)
        }
    }

    fun move(cmd: PtzCommand, label: String) {
        scope.launch {
            status = label
            val ret = withClient { c ->
                val r1 = c.ptzMove(0, cmd, step = 4, stop = false)
                Thread.sleep(220)
                c.ptzMove(0, cmd, step = -1, stop = true)
                r1
            }
            status = if (ret in DvripClient.OK) null else "غير مدعوم ($ret)"
            if (ret in DvripClient.OK) { delay(100); status = null }
        }
    }

    fun homeAction(save: Boolean) {
        scope.launch {
            status = if (save) "حفظ الثابت…" else "العودة…"
            val ret = withClient { c -> if (save) c.saveHome(0) else c.goHome(0) }
            status = if (ret in DvripClient.OK) (if (save) "تم الحفظ ✓" else "تمت العودة ✓") else "غير مدعوم ($ret)"
            delay(1200); status = null
        }
    }

    fun toggleTracking() {
        val next = !trackingOn
        scope.launch {
            status = if (next) "تفعيل التتبع…" else "إيقاف التتبع…"
            val ret = withClient { c -> c.setHumanTracking(next) }
            if (ret in DvripClient.OK) {
                trackingOn = next
                status = if (next) "التتبع مفعّل ✓" else "التتبع متوقف"
            } else {
                status = "غير مدعوم ($ret)"
            }
            delay(1200); status = null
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
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("تحريك الكاميرا الرئيسية", style = MaterialTheme.typography.titleSmall)
                status?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = CamColors.Accent) }
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                PtzButton(Icons.Default.KeyboardArrowUp, "أعلى") { move(PtzCommand.UP, "أعلى") }
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    PtzButton(Icons.AutoMirrored.Filled.KeyboardArrowRight, "يمين") { move(PtzCommand.RIGHT, "يمين") }
                    Box(
                        Modifier.size(48.dp).clip(CircleShape).background(CamColors.AccentSoft)
                            .border(1.dp, CamColors.Accent.copy(alpha = 0.5f), CircleShape)
                            .clickable { homeAction(save = false) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("العودة", style = MaterialTheme.typography.labelSmall, color = CamColors.Accent, fontWeight = FontWeight.Bold)
                    }
                    PtzButton(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "يسار") { move(PtzCommand.LEFT, "يسار") }
                }
                PtzButton(Icons.Default.KeyboardArrowDown, "أسفل") { move(PtzCommand.DOWN, "أسفل") }
            }

            // Single fixed Home point + well-aligned auto-tracking row
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = { homeAction(save = true) },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                ) { Text("حفظ الموقع الثابت", maxLines = 1) }
                Button(
                    onClick = { homeAction(save = false) },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = CamColors.Surface, contentColor = CamColors.TextPrimary),
                ) { Text("العودة إليه", maxLines = 1) }
            }
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("تتبع الأشخاص تلقائيًا", style = MaterialTheme.typography.bodyMedium)
                Switch(checked = trackingOn, onCheckedChange = { toggleTracking() })
            }
        }
    }
}

@Composable
private fun CameraControlsCard(
    cam: Camera,
    sdRecording: Boolean,
    onSdRecordingChanged: (Boolean) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var msg by remember { mutableStateOf<String?>(null) }
    var lightMode by remember { mutableStateOf("Close") }
    var nightMode by remember { mutableIntStateOf(0) }
    var motionOn by remember { mutableStateOf(false) }

    fun runCmd(label: String, action: (DvripClient) -> Int, onOk: () -> Unit = {}) {
        scope.launch {
            msg = "$label…"
            val ret = withContext(Dispatchers.IO) {
                runCatching {
                    DvripClient(cam.host, cam.dvripPort, timeoutMs = 4000).use { c ->
                        c.connect(); c.login(cam.username, cam.password)
                        action(c)
                    }
                }.getOrDefault(-1)
            }
            if (ret in DvripClient.OK) {
                onOk()
                msg = "تم ✓"
            } else {
                msg = "غير مدعوم ($ret)"
            }
            delay(1200); msg = null
        }
    }

    Card(
        Modifier.fillMaxWidth().border(1.dp, CamColors.CardBorder, RoundedCornerShape(16.dp)),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = CamColors.Card),
    ) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("التحكم بالكاميرا", style = MaterialTheme.typography.titleSmall)
                msg?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = CamColors.Accent) }
            }

            // Record on camera SD card (start/stop)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = {
                        val next = !sdRecording
                        runCmd(if (next) "بدء التسجيل" else "إيقاف التسجيل", { it.setSdRecording(next) }) {
                            onSdRecordingChanged(next)
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (sdRecording) CamColors.Danger else CamColors.Accent,
                        contentColor = if (sdRecording) Color.White else CamColors.Bg,
                    ),
                ) {
                    Text(if (sdRecording) "إيقاف التسجيل على ذاكرة الكاميرا" else "بدء التسجيل على ذاكرة الكاميرا")
                }
            }

            // Floodlight (White LED)
            Text("كشاف الإضاءة", style = MaterialTheme.typography.labelMedium, color = CamColors.TextMuted)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("Close" to "إيقاف", "KeepOpen" to "تشغيل", "Intelligent" to "مع الحركة").forEach { (k, lbl) ->
                    FilterChip(
                        selected = lightMode == k,
                        onClick = { runCmd(lbl, { it.setWhiteLight(k) }) { lightMode = k } },
                        label = { Text(lbl, maxLines = 1) },
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            // Night Vision / IR
            Text("التصوير الليلي", style = MaterialTheme.typography.labelMedium, color = CamColors.TextMuted)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(0 to "تلقائي", 2 to "تحت الحمراء", 1 to "ملون").forEach { (k, lbl) ->
                    FilterChip(
                        selected = nightMode == k,
                        onClick = { runCmd(lbl, { it.setNightVision(k) }) { nightMode = k } },
                        label = { Text(lbl, maxLines = 1) },
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            // Motion detection
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("حساس كشف الحركة", style = MaterialTheme.typography.bodyMedium)
                Switch(
                    checked = motionOn,
                    onCheckedChange = {
                        val next = !motionOn
                        runCmd("كشف الحركة", { it.setMotionDetect(next) }) { motionOn = next }
                    },
                )
            }

            // Sync camera internal clock to Yemen time (UTC+3)
            OutlinedButton(
                onClick = { runCmd("مزامنة وقت اليمن", { it.syncTimeToYemen() }) },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
            ) {
                Text("ضبط وقت الكاميرا على توقيت اليمن (UTC+3)")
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
        modifier = Modifier.size(50.dp).border(1.dp, CamColors.CardBorder, CircleShape),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = desc, tint = CamColors.TextPrimary, modifier = Modifier.size(28.dp))
        }
    }
}

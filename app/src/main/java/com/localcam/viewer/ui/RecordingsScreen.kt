package com.localcam.viewer.ui

import android.app.DatePickerDialog
import android.net.Uri
import android.provider.OpenableColumns
import android.view.Surface
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.localcam.viewer.App
import com.localcam.viewer.Navigator
import com.localcam.viewer.Screen
import com.localcam.viewer.data.Camera
import com.localcam.viewer.data.RecordingStore
import com.localcam.viewer.dvrip.DvripClient
import com.localcam.viewer.dvrip.DvripException
import com.localcam.viewer.dvrip.RecordFile
import com.localcam.viewer.dvrip.XmMp4Exporter
import com.localcam.viewer.player.DvripStreamSession
import com.localcam.viewer.util.LocalNotifier
import com.localcam.viewer.util.MediaTools
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.time.LocalDate
import java.util.concurrent.atomic.AtomicBoolean

private class PlayTarget(val file: File, val growing: AtomicBoolean)

private data class SdStatus(
    val label: String,
    val color: Color,
    val detail: String? = null,
    val canFormat: Boolean = false,
)

@Composable
fun RecordingsScreen(nav: Navigator, id: Long) {
    val cam = rememberCamera(id)
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val dir = remember { RecordingStore.dir(ctx) }
    var importTrigger by remember { mutableStateOf<Uri?>(null) }

    val importPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        importTrigger = uri
    }

    AppScaffold(
        title = "التسجيلات",
        onBack = nav::back,
        actions = {
            TextButton(onClick = { importPicker.launch(arrayOf("*/*")) }) {
                Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Text(" استيراد", maxLines = 1)
            }
        },
    ) { pad ->
        if (cam == null) {
            LoadingBox()
        } else {
            Box(Modifier.fillMaxSize().background(CamColors.Bg).padding(pad)) {
                RecordingsContent(nav, cam, dir, importTrigger) { importTrigger = null }
            }
        }
    }
}

@Composable
private fun RecordingsContent(
    nav: Navigator,
    cam: Camera,
    dir: File,
    pendingImport: Uri?,
    onImportConsumed: () -> Unit,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val events = App.instance.events
    val today = remember { LocalDate.now() }

    var day by remember { mutableStateOf(today) }
    var sdStatus by remember { mutableStateOf<SdStatus?>(null) }
    var remote by remember { mutableStateOf<List<RecordFile>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    var authFailed by remember { mutableStateOf(false) }
    var locals by remember { mutableStateOf(RecordingStore.list(dir, cam.id)) }
    val progress = remember { mutableStateMapOf<String, Float>() }
    val exportProgress = remember { mutableStateMapOf<String, Float>() }
    var downloadJob by remember { mutableStateOf<Job?>(null) }
    val busy = downloadJob?.isActive == true
    var trimTarget by remember { mutableStateOf<RecordFile?>(null) }
    var formatStep by remember { mutableIntStateOf(0) } // 0 = hidden, 1 = confirm1, 2 = confirm2

    val session = remember(cam.id) { DvripStreamSession(cam, events) }
    DisposableEffect(session) { onDispose { session.release() } }
    var target by remember { mutableStateOf<PlayTarget?>(null) }
    var surface by remember { mutableStateOf<Surface?>(null) }
    var paused by remember { mutableStateOf(false) }
    var speed by remember { mutableIntStateOf(1) }
    val state by session.state.collectAsState()
    val fileProgress by session.fileProgress.collectAsState()

    LaunchedEffect(surface, target) {
        val s = surface; val t = target
        if (s != null && t != null) {
            paused = false
            session.setPaused(false)
            session.setSpeed(speed)
            session.startFile(s, t.file) { t.growing.get() }
        } else session.stop()
    }

    LaunchedEffect(pendingImport) {
        val uri = pendingImport ?: return@LaunchedEffect
        onImportConsumed()
        try {
            val imported = withContext(Dispatchers.IO) {
                val displayName = ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                    ?.use { c -> if (c.moveToFirst()) c.getString(0) else null } ?: "recording.h264"
                ctx.contentResolver.openInputStream(uri)?.use { ins ->
                    RecordingStore.importFile(dir, cam.id, displayName, ins)
                } ?: throw IllegalStateException("تعذر قراءة الملف")
            }
            locals = RecordingStore.list(dir, cam.id)
            notice = "تم استيراد الملف بنجاح"
            target = PlayTarget(imported, AtomicBoolean(false))
        } catch (e: Exception) {
            notice = "تعذر استيراد الملف"
        }
    }

    fun loadDay(selectedDay: LocalDate) {
        day = selectedDay
        scope.launch {
            loading = true; notice = null; authFailed = false
            try {
                val (sd, clips) = withContext(Dispatchers.IO) {
                    DvripClient(cam.host, cam.dvripPort).use { c ->
                        c.connect()
                        c.login(cam.username, cam.password)
                        val rawSd = c.storageInfoSummary()
                        val status = when {
                            rawSd.contains("سليمة") -> SdStatus(rawSd.replace("\n", " · "), CamColors.Success)
                            rawSd.contains("تهيئة") -> SdStatus("بطاقة الذاكرة تحتاج تهيئة", CamColors.Warning, "لن تُحفظ تسجيلات قبل التهيئة", canFormat = true)
                            rawSd.contains("حالة 15") || rawSd.contains("0MB") -> {
                                LocalNotifier.alertSdIssue(ctx, "تنبيه بطاقة الذاكرة", "خلل ببطاقة SD داخل الكاميرا (0 ميجا)")
                                SdStatus("خلل ببطاقة الذاكرة أو غير مقروءة (0 ميجا)", CamColors.Danger, "الكاميرا لا تستطيع الحفظ حاليًا؛ افحص البطاقة أو هيّئها", canFormat = true)
                            }
                            rawSd.contains("غير مكتشفة") ->
                                SdStatus("لا توجد بطاقة ذاكرة", CamColors.Danger, "ركّب بطاقة SD لتفعيل التسجيل")
                            else -> SdStatus(rawSd.replace("\n", " · "), CamColors.Warning)
                        }
                        val all = mutableListOf<RecordFile>()
                        for (ch in 0..2) {
                            all += c.listRecordingsAuto(ch, selectedDay.atStartOfDay(), selectedDay.atTime(23, 59, 59))
                        }
                        status to all.sortedBy { it.begin }
                    }
                }
                sdStatus = sd
                remote = clips
                if (clips.isEmpty()) notice = "لا توجد تسجيلات في $selectedDay"
                events.log(cam.id, "INFO", "RECORDINGS", "$selectedDay: ${clips.size} مقطع")
            } catch (e: DvripException) {
                if (e.code in DvripClient.AUTH_ERRORS) {
                    authFailed = true
                    notice = "بيانات الدخول مرفوضة"
                } else {
                    notice = e.message ?: "تعذر جلب التسجيلات"
                }
                events.log(cam.id, "ERROR", "RECORDINGS", notice!!)
            } catch (e: Exception) {
                notice = DvripStreamSession.friendly(e)
                events.log(cam.id, "ERROR", "RECORDINGS", notice!!)
            } finally {
                loading = false
            }
        }
    }

    // Automatically check SD health + load today's recordings for all 3 lenses
    LaunchedEffect(cam.id) { loadDay(today) }

    fun openDatePicker() {
        DatePickerDialog(
            ctx,
            { _, y, m, d -> loadDay(LocalDate.of(y, m + 1, d)) },
            day.year,
            day.monthValue - 1,
            day.dayOfMonth,
        ).apply {
            datePicker.maxDate = System.currentTimeMillis()
        }.show()
    }

    fun download(rec: RecordFile, play: Boolean, customBegin: String? = null, customEnd: String? = null) {
        val isTrim = customBegin != null && customEnd != null
        val targetRec = if (isTrim) rec.copy(begin = customBegin!!, end = customEnd!!, fileName = "${rec.fileName}_cut") else rec
        val final = RecordingStore.finalFile(dir, cam.id, targetRec)
        if (final.exists() && !isTrim) {
            if (play) target = PlayTarget(final, AtomicBoolean(false))
            return
        }
        if (busy) { notice = "يوجد تنزيل جارٍ"; return }
        val part = RecordingStore.partFile(dir, cam.id, targetRec)
        val growing = AtomicBoolean(true)
        if (play) target = PlayTarget(part, growing)
        progress[rec.fileName] = 0f
        downloadJob = scope.launch {
            val expected = (rec.sizeKb * 1024).coerceAtLeast(1)
            try {
                withContext(Dispatchers.IO) {
                    val job = coroutineContext[Job]
                    DvripClient(cam.host, cam.dvripPort).use { c ->
                        c.connect(); c.login(cam.username, cam.password)
                        var lastUi = 0L
                        FileOutputStream(part).use { out ->
                            if (isTrim) {
                                c.downloadTimeRange(
                                    rec.channel, customBegin!!, customEnd!!, out,
                                    onProgress = { n ->
                                        if (n - lastUi > 256 * 1024) {
                                            lastUi = n
                                            scope.launch(Dispatchers.Main) { progress[rec.fileName] = (n.toFloat() / expected).coerceAtMost(1f) }
                                        }
                                    },
                                    isCancelled = { job?.isActive == false },
                                )
                            } else {
                                c.download(
                                    rec, out,
                                    onProgress = { n ->
                                        if (n - lastUi > 256 * 1024) {
                                            lastUi = n
                                            scope.launch(Dispatchers.Main) { progress[rec.fileName] = (n.toFloat() / expected).coerceAtMost(1f) }
                                        }
                                    },
                                    isCancelled = { job?.isActive == false },
                                )
                            }
                        }
                    }
                    if (!part.renameTo(final)) part.copyTo(final, overwrite = true).also { part.delete() }
                }
                notice = if (isTrim) "تم حفظ الجزء المحدد على الهاتف" else "تم حفظ التسجيل على الهاتف"
                events.log(cam.id, "INFO", "DOWNLOAD", notice!!)
            } catch (e: CancellationException) {
                notice = "تم إلغاء التنزيل"
                part.delete()
            } catch (e: Exception) {
                notice = "فشل التنزيل: ${DvripStreamSession.friendly(e)}"
                part.delete()
            } finally {
                growing.set(false)
                progress.remove(rec.fileName)
                downloadJob = null
                locals = RecordingStore.list(dir, cam.id)
            }
        }
    }

    fun exportMp4(f: File, shareAfter: Boolean = false) {
        if (exportProgress.containsKey(f.name)) return
        exportProgress[f.name] = 0f
        scope.launch {
            try {
                val uri = withContext(Dispatchers.IO) {
                    var lastUi = 0f
                    XmMp4Exporter.exportToGallery(ctx, f, f.name) { p ->
                        if (p - lastUi >= 0.05f || p >= 1f) {
                            lastUi = p
                            scope.launch(Dispatchers.Main) { exportProgress[f.name] = p }
                        }
                    }
                }
                notice = "تم التصدير إلى المعرض (MP4)"
                events.log(cam.id, "INFO", "EXPORT", "تصدير MP4: ${f.name}")
                if (shareAfter) {
                    MediaTools.shareUri(ctx, uri, "video/mp4", "مشاركة التسجيل")
                }
            } catch (e: Exception) {
                notice = "تعذر التصدير إلى MP4"
            } finally {
                exportProgress.remove(f.name)
            }
        }
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // Inline video review player
        if (target != null) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color.Black),
            ) {
                VideoSurface(Modifier.fillMaxSize()) { surface = it }
                StreamOverlay(state)
                TextButton(onClick = { target = null }, modifier = Modifier.align(Alignment.TopEnd)) {
                    Text("إغلاق", color = Color.White)
                }
            }
            Slider(
                value = fileProgress,
                onValueChange = { frac ->
                    val s = surface; val t = target
                    if (s != null && t != null) {
                        session.seekTo(s, t.file, frac) { t.growing.get() }
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            )
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                OutlinedButton(onClick = { paused = !paused; session.setPaused(paused) }) {
                    Text(if (paused) "تشغيل" else "إيقاف")
                }
                listOf(1, 2, 4).forEach { s ->
                    FilterChip(
                        selected = speed == s,
                        onClick = { speed = s; session.setSpeed(s) },
                        label = { Text("${s}x") },
                    )
                }
            }
        }

        // Compact SD status pill
        sdStatus?.let { st ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(CamColors.Card)
                    .border(1.dp, st.color.copy(alpha = 0.4f), RoundedCornerShape(12.dp))
                    .padding(horizontal = 12.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(Modifier.size(9.dp).clip(CircleShape).background(st.color))
                Column(Modifier.weight(1f)) {
                    Text(st.label, style = MaterialTheme.typography.titleSmall, color = CamColors.TextPrimary)
                    st.detail?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = st.color) }
                }
                if (st.canFormat) {
                    TextButton(onClick = { formatStep = 1 }) {
                        Text("تهيئة", color = CamColors.Warning)
                    }
                }
            }
        }

        // Clean date selector: ONLY Today | Yesterday | Pick Date
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FilterChip(
                selected = day == today,
                onClick = { loadDay(today) },
                label = { Text("اليوم") },
            )
            FilterChip(
                selected = day == today.minusDays(1),
                onClick = { loadDay(today.minusDays(1)) },
                label = { Text("أمس") },
            )
            OutlinedButton(
                onClick = ::openDatePicker,
                shape = RoundedCornerShape(10.dp),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
            ) {
                Icon(Icons.Default.DateRange, contentDescription = null, modifier = Modifier.size(16.dp))
                Text(if (day != today && day != today.minusDays(1)) " $day" else " تاريخ", maxLines = 1)
            }
        }

        if (loading) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())

        if (authFailed) {
            Button(onClick = { nav.go(Screen.Edit(cam.id)) }, modifier = Modifier.fillMaxWidth()) {
                Text("تعديل بيانات الدخول")
            }
        }

        notice?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = CamColors.TextMuted)
        }

        // 3-lens grouped recordings list + local saved recordings
        LazyColumn(
            Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(bottom = 16.dp),
        ) {
            val grouped = remote.groupBy { it.channel }.toSortedMap()
            grouped.forEach { (ch, clips) ->
                item(key = "hdr_$ch") {
                    Text(
                        "عدسة ${ch + 1}  (${clips.size})",
                        style = MaterialTheme.typography.titleSmall,
                        color = CamColors.Accent,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
                items(clips, key = { "r_${ch}_${it.fileName}" }) { rec ->
                    Card(
                        Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        colors = CardDefaults.cardColors(containerColor = CamColors.Card),
                    ) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text("${rec.begin.substringAfter(' ')} ← ${rec.end.substringAfter(' ')}", style = MaterialTheme.typography.titleSmall)
                                Text("%.1f ميجا".format(rec.sizeKb / 1024.0), style = MaterialTheme.typography.labelSmall)
                            }
                            val p = progress[rec.fileName]
                            if (p != null) LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth())
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(onClick = { download(rec, play = true) }, shape = RoundedCornerShape(10.dp)) {
                                    Text("تشغيل")
                                }
                                if (p != null && busy) {
                                    OutlinedButton(onClick = { downloadJob?.cancel() }, shape = RoundedCornerShape(10.dp)) {
                                        Text("إلغاء")
                                    }
                                } else {
                                    OutlinedButton(onClick = { trimTarget = rec }, enabled = !busy, shape = RoundedCornerShape(10.dp)) {
                                        Text("قص وتنزيل")
                                    }
                                    OutlinedButton(onClick = { download(rec, play = false) }, enabled = !busy, shape = RoundedCornerShape(10.dp)) {
                                        Text("تنزيل")
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (locals.isNotEmpty()) {
                item {
                    HorizontalDivider(Modifier.padding(vertical = 6.dp), color = CamColors.CardBorder)
                    Text("المحفوظة على الهاتف (${locals.size})", style = MaterialTheme.typography.titleSmall, color = CamColors.Info)
                }
                items(locals, key = { "l_" + it.name }) { f ->
                    val ep = exportProgress[f.name]
                    Card(
                        Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        colors = CardDefaults.cardColors(containerColor = CamColors.Card),
                    ) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(f.name, style = MaterialTheme.typography.bodySmall, maxLines = 1)
                            Text("%.1f ميجا".format(f.length() / 1048576.0), style = MaterialTheme.typography.labelSmall)
                            if (ep != null) LinearProgressIndicator(progress = { ep }, modifier = Modifier.fillMaxWidth())
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                TextButton(onClick = { target = PlayTarget(f, AtomicBoolean(false)) }) { Text("تشغيل") }
                                TextButton(onClick = { exportMp4(f, false) }, enabled = ep == null) { Text("للمعرض") }
                                TextButton(onClick = { exportMp4(f, true) }, enabled = ep == null) { Text("مشاركة") }
                                TextButton(onClick = {
                                    if (target?.file == f) target = null
                                    f.delete(); locals = RecordingStore.list(dir, cam.id)
                                }) { Text("حذف", color = CamColors.Danger) }
                            }
                        }
                    }
                }
            }
        }
    }

    // Double-confirmation SD card format dialogs
    if (formatStep == 1) {
        AlertDialog(
            onDismissRequest = { formatStep = 0 },
            title = { Text("تهيئة بطاقة الذاكرة؟") },
            text = { Text("تحذير: التهيئة تمسح جميع التسجيلات الموجودة على بطاقة SD داخل الكاميرا.") },
            confirmButton = {
                TextButton(onClick = { formatStep = 2 }) { Text("متابعة", color = CamColors.Warning) }
            },
            dismissButton = {
                TextButton(onClick = { formatStep = 0 }) { Text("إلغاء") }
            },
        )
    } else if (formatStep == 2) {
        AlertDialog(
            onDismissRequest = { formatStep = 0 },
            title = { Text("تأكيد نهائي") },
            text = { Text("هل أنت متأكد تمامًا من تهيئة بطاقة SD؟ لا يمكن التراجع عن هذه العملية.") },
            confirmButton = {
                Button(onClick = {
                    formatStep = 0
                    scope.launch {
                        notice = "جارٍ تهيئة بطاقة الذاكرة…"
                        val ret = withContext(Dispatchers.IO) {
                            runCatching {
                                DvripClient(cam.host, cam.dvripPort).use { c ->
                                    c.connect(); c.login(cam.username, cam.password)
                                    c.formatSdCard()
                                }
                            }.getOrDefault(-1)
                        }
                        notice = if (ret in DvripClient.OK) "تم إرسال أمر التهيئة ✓ انتظر قليلًا ثم أعد الفتح" else "تعذرت التهيئة (رمز $ret)"
                        events.log(cam.id, if (ret in DvripClient.OK) "INFO" else "ERROR", "STORAGE", "تهيئة SD: Ret=$ret")
                    }
                }) { Text("نعم، تهيئة الآن") }
            },
            dismissButton = {
                TextButton(onClick = { formatStep = 0 }) { Text("إلغاء") }
            },
        )
    }

    // Time-range clip trim dialog
    trimTarget?.let { rec ->
        val datePrefix = rec.begin.substringBefore(' ')
        var startT by remember(rec) { mutableStateOf(rec.begin.substringAfter(' ')) }
        var endT by remember(rec) { mutableStateOf(rec.end.substringAfter(' ')) }
        AlertDialog(
            onDismissRequest = { trimTarget = null },
            title = { Text("تحديد جزء من التسجيل") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(startT, { startT = it }, label = { Text("من (ساعة:دقيقة:ثانية)") }, singleLine = true)
                    OutlinedTextField(endT, { endT = it }, label = { Text("إلى (ساعة:دقيقة:ثانية)") }, singleLine = true)
                }
            },
            confirmButton = {
                Button(onClick = {
                    val b = "$datePrefix ${startT.trim()}"
                    val e = "$datePrefix ${endT.trim()}"
                    trimTarget = null
                    download(rec, play = false, customBegin = b, customEnd = e)
                }) { Text("تنزيل الجزء") }
            },
            dismissButton = {
                TextButton(onClick = { trimTarget = null }) { Text("إلغاء") }
            },
        )
    }
}

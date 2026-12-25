package com.localcam.viewer.player

import android.view.Surface
import com.localcam.viewer.data.Camera
import com.localcam.viewer.data.EventLog
import com.localcam.viewer.dvrip.DvripClient
import com.localcam.viewer.dvrip.DvripException
import com.localcam.viewer.dvrip.XmFrameParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileInputStream
import java.io.IOException

/** DVRIP live view and local-file (SD recording) playback, decoded with MediaCodec. */
class DvripStreamSession(private val cam: Camera, private val events: EventLog) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null

    @Volatile
    private var activeClient: DvripClient? = null

    private val _state = MutableStateFlow<StreamState>(StreamState.Idle)
    val state: StateFlow<StreamState> = _state.asStateFlow()

    private val _fileProgress = MutableStateFlow(0f)
    val fileProgress: StateFlow<Float> = _fileProgress.asStateFlow()

    @Volatile private var activeDecoder: XmVideoDecoder? = null
    @Volatile private var activeAudio: XmAudioPlayer? = null
    @Volatile private var desiredPaused: Boolean = false
    @Volatile private var desiredSpeed: Int = 1
    @Volatile private var desiredMuted: Boolean = false
    @Volatile private var pendingSeekFraction: Float? = null

    fun setMuted(m: Boolean) {
        desiredMuted = m
        activeAudio?.muted = m
    }

    fun setPaused(p: Boolean) {
        desiredPaused = p
        activeDecoder?.paused = p
    }

    fun setSpeed(s: Int) {
        desiredSpeed = s.coerceIn(1, 8)
        activeDecoder?.speed = desiredSpeed
    }

    /** Seeks within a local recording file to [fraction] (0f..1f). */
    fun seekTo(surface: Surface, file: File, fraction: Float, growing: () -> Boolean) {
        pendingSeekFraction = fraction.coerceIn(0f, 0.99f)
        startFile(surface, file, growing)
    }

    fun startLive(surface: Surface, stream: String) {
        stop()
        job = scope.launch { retryLoop { liveOnce(surface, stream) } }
    }

    fun startFile(surface: Surface, file: File, growing: () -> Boolean) {
        stop()
        job = scope.launch {
            _state.value = StreamState.Connecting(1)
            _fileProgress.value = 0f
            val decoder = XmVideoDecoder(surface, pace = true) { _state.value = StreamState.Playing("ملف محلي · $it") }
            val audio = XmAudioPlayer().also { it.muted = desiredMuted }
            decoder.paused = desiredPaused
            decoder.speed = desiredSpeed
            activeDecoder = decoder
            activeAudio = audio
            try {
                val parser = XmFrameParser { f ->
                    if (f.isVideo) decoder.onFrame(f)
                    else if (f.type == 0xFA && !desiredPaused) audio.onFrame(f)
                }
                FileInputStream(file).use { ins ->
                    val seekFrac = pendingSeekFraction
                    pendingSeekFraction = null
                    val totalInit = file.length().coerceAtLeast(1L)
                    var readTotal = 0L
                    if (seekFrac != null && seekFrac > 0.01f && totalInit > 0L) {
                        val skipTarget = (totalInit * seekFrac).toLong()
                        var skipped = 0L
                        while (skipped < skipTarget) {
                            val s = ins.skip(skipTarget - skipped)
                            if (s <= 0) break
                            skipped += s
                        }
                        readTotal = skipped
                        _fileProgress.value = (readTotal.toFloat() / totalInit).coerceIn(0f, 1f)
                    }
                    val buf = ByteArray(64 * 1024)
                    while (currentCoroutineContext().isActive) {
                        if (desiredPaused) {
                            delay(80)
                            continue
                        }
                        val n = ins.read(buf)
                        if (n > 0) {
                            readTotal += n
                            val total = file.length().coerceAtLeast(1L)
                            _fileProgress.value = (readTotal.toFloat() / total).coerceIn(0f, 1f)
                            parser.feed(buf, 0, n)
                        } else if (growing()) delay(150) // file still downloading
                        else break
                    }
                }
                if (currentCoroutineContext().isActive) {
                    _fileProgress.value = 1f
                    _state.value = StreamState.Ended
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.value = StreamState.Failed("تعذر تشغيل الملف: ${e.message ?: e.javaClass.simpleName}")
            } finally {
                activeAudio = null
                audio.release()
                activeDecoder = null
                decoder.release()
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        activeClient?.close() // unblocks socket reads
        activeClient = null
        activeAudio?.release()
        activeAudio = null
        activeDecoder = null
        _state.value = StreamState.Idle
    }

    fun release() {
        stop()
        scope.cancel()
    }

    private var framesThisSession = 0

    private suspend fun retryLoop(block: suspend () -> Unit) {
        var attempt = 0
        while (currentCoroutineContext().isActive) {
            attempt++
            framesThisSession = 0
            _state.value = StreamState.Connecting(attempt)
            val reason = try {
                block()
                "انتهى البث"
            } catch (e: CancellationException) {
                throw e
            } catch (e: DvripException) {
                if (e.code in DvripClient.AUTH_ERRORS) {
                    _state.value = StreamState.Failed(e.message ?: "بيانات الدخول مرفوضة")
                    events.log(cam.id, "ERROR", "DVRIP", e.message ?: "auth")
                    return // never hammer the login (account lock)
                }
                e.message ?: "خطأ DVRIP"
            } catch (e: Exception) {
                friendly(e)
            }
            if (!currentCoroutineContext().isActive) return
            if (framesThisSession > 0) attempt = 1 // stream was healthy; restart the counter
            events.log(cam.id, "WARN", "DVRIP", "محاولة $attempt: $reason")
            if (attempt >= RetryPolicy.MAX_ATTEMPTS) {
                _state.value = StreamState.Failed(reason)
                return
            }
            val d = RetryPolicy.backoffMs(attempt)
            _state.value = StreamState.Retrying(attempt, d, reason)
            delay(d)
        }
    }

    private fun liveOnce(surface: Surface, stream: String) {
        val client = DvripClient(cam.host, cam.dvripPort)
        activeClient = client
        client.use { c ->
            c.connect()
            c.login(cam.username, cam.password)
            events.log(cam.id, "INFO", "DVRIP", "اتصال مباشر ($stream)")
            val decoder = XmVideoDecoder(surface, pace = false) { _state.value = StreamState.Playing("DVRIP · $it") }
            val audio = XmAudioPlayer().also { it.muted = desiredMuted }
            activeAudio = audio
            try {
                val parser = XmFrameParser { f ->
                    if (f.isVideo) {
                        framesThisSession++
                        decoder.onFrame(f)
                    } else if (f.type == 0xFA) {
                        audio.onFrame(f)
                    }
                }
                c.startMonitor(cam.channel, stream) { parser.feed(it) }
            } finally {
                activeAudio = null
                audio.release()
                decoder.release()
            }
        }
        throw IOException("انقطع الاتصال")
    }

    companion object {
        fun friendly(e: Exception): String = when (e) {
            is java.net.SocketTimeoutException -> "انتهت مهلة الاتصال"
            is java.net.ConnectException -> "المنفذ مغلق أو الكاميرا غير متاحة"
            is java.net.NoRouteToHostException -> "لا يوجد مسار للكاميرا (تحقق من الشبكة)"
            is SecurityException -> e.message ?: "مرفوض"
            is java.io.EOFException -> "أغلقت الكاميرا الاتصال"
            else -> e.message ?: e.javaClass.simpleName
        }
    }
}

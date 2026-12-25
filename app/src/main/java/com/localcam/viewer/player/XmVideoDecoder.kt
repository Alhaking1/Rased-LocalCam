package com.localcam.viewer.player

import android.media.MediaCodec
import android.media.MediaFormat
import android.view.Surface
import com.localcam.viewer.dvrip.XmFrame

/** Decodes XM-container video frames (Annex-B H.264/H.265) straight to a Surface with MediaCodec. */
class XmVideoDecoder(
    private val surface: Surface,
    private val pace: Boolean,
    private val onStarted: (String) -> Unit,
) {
    private var codec: MediaCodec? = null
    private var ptsUs = 0L
    private var nextDueNs = 0L
    private val info = MediaCodec.BufferInfo()

    @Volatile var paused: Boolean = false
    @Volatile var speed: Int = 1

    fun onFrame(f: XmFrame) {
        if (!f.isVideo) return
        if (codec == null) {
            if (!f.isKey) return // wait for an I-frame (contains SPS/PPS)
            open(f)
        }
        val c = codec ?: return
        val fps = f.fps.coerceIn(1, 120)
        if (pace) {
            while (paused) {
                Thread.sleep(60)
                nextDueNs = 0L
            }
            val effSpeed = speed.coerceIn(1, 8)
            val interval = 1_000_000_000L / (fps * effSpeed)
            val now = System.nanoTime()
            if (nextDueNs == 0L || nextDueNs < now - interval * 10) nextDueNs = now
            val wait = nextDueNs - now
            if (wait > 0) Thread.sleep(wait / 1_000_000)
            nextDueNs += interval
        }
        val idx = c.dequeueInputBuffer(100_000)
        if (idx >= 0) {
            val b = c.getInputBuffer(idx)
            if (b == null || f.data.size > b.capacity()) {
                c.queueInputBuffer(idx, 0, 0, ptsUs, 0)
            } else {
                b.clear(); b.put(f.data)
                c.queueInputBuffer(idx, 0, f.data.size, ptsUs, if (f.isKey) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                ptsUs += 1_000_000L / fps
            }
        }
        drain(c)
    }

    private fun open(f: XmFrame) {
        val hevc = f.codec == 3
        val mime = if (hevc) MediaFormat.MIMETYPE_VIDEO_HEVC else MediaFormat.MIMETYPE_VIDEO_AVC
        val w = if (f.width > 0) f.width else 1920
        val h = if (f.height > 0) f.height else 1080
        val fmt = MediaFormat.createVideoFormat(mime, w, h).apply {
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 4 * 1024 * 1024)
        }
        codec = MediaCodec.createDecoderByType(mime).also {
            it.configure(fmt, surface, null, 0)
            it.start()
        }
        onStarted("${if (hevc) "H.265" else "H.264"} ${w}x$h @${f.fps}fps")
    }

    private fun drain(c: MediaCodec) {
        while (true) {
            val o = c.dequeueOutputBuffer(info, 0)
            when {
                o >= 0 -> c.releaseOutputBuffer(o, true)
                o == MediaCodec.INFO_TRY_AGAIN_LATER -> return
                else -> Unit // format / buffers changed
            }
        }
    }

    fun release() {
        runCatching { codec?.stop() }
        runCatching { codec?.release() }
        codec = null
    }
}

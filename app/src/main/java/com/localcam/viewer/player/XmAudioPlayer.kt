package com.localcam.viewer.player

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import com.localcam.viewer.dvrip.XmFrame

/**
 * Decodes Xiongmai DVRIP G.711 A-law (PCMA / 8000 Hz mono) audio frames (type 0xFA)
 * and plays them in real time via Android AudioTrack.
 */
class XmAudioPlayer {
    private var track: AudioTrack? = null
    private var pcmBuf = ShortArray(1024)
    @Volatile var muted: Boolean = false
        set(value) {
            field = value
            runCatching { track?.setVolume(if (value) 0f else 1f) }
        }

    fun onFrame(f: XmFrame) {
        if (f.type != 0xFA || f.data.isEmpty()) return
        // Skip the 4-byte Xiongmai audio subheader if present (often 00 01 50 00)
        val off = if (f.data.size > 4 && f.data[0].toInt() == 0 && f.data[1].toInt() == 1) 4 else 0
        val count = f.data.size - off
        if (count <= 0) return
        if (track == null) open()
        val t = track ?: return
        if (pcmBuf.size < count) pcmBuf = ShortArray(count)
        for (i in 0 until count) {
            pcmBuf[i] = alawToPcm(f.data[off + i])
        }
        runCatching { t.write(pcmBuf, 0, count) }
    }

    private fun open() {
        val sampleRate = 8000
        val minBuf = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        ).coerceAtLeast(1024)
        track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(minBuf * 2)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
            .also {
                it.setVolume(if (muted) 0f else 1f)
                it.play()
            }
    }

    fun release() {
        runCatching { track?.stop() }
        runCatching { track?.release() }
        track = null
    }

    companion object {
        private val ALAW_TABLE = ShortArray(256) { i ->
            var v = i xor 0x55
            var t = (v and 0x0F) shl 4
            val seg = (v and 0x70) shr 4
            when (seg) {
                0 -> t += 8
                1 -> t += 0x108
                else -> {
                    t += 0x108
                    t = t shl (seg - 1)
                }
            }
            (if ((v and 0x80) != 0) t else -t).toShort()
        }

        fun alawToPcm(b: Byte): Short = ALAW_TABLE[b.toInt() and 0xFF]
    }
}

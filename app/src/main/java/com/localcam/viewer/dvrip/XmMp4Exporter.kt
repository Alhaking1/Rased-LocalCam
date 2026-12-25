package com.localcam.viewer.dvrip

import android.content.ContentValues
import android.content.Context
import android.media.MediaCodec
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer

/**
 * Converts a raw Xiongmai (.h264/.dav) recording into a standard .mp4 file using Android's
 * built-in MediaMuxer (no FFmpeg, no cloud, no extra dependencies).
 */
object XmMp4Exporter {

    /** Splits an Annex-B byte stream into individual NAL units (without start codes). */
    fun splitAnnexB(data: ByteArray): List<ByteArray> {
        val starts = ArrayList<Pair<Int, Int>>() // (index, startCodeLen)
        var i = 0
        while (i + 3 < data.size) {
            if (data[i].toInt() == 0 && data[i + 1].toInt() == 0) {
                if (data[i + 2].toInt() == 1) {
                    starts.add(i to 3)
                    i += 3
                    continue
                } else if (i + 4 <= data.size && data[i + 2].toInt() == 0 && data[i + 3].toInt() == 1) {
                    starts.add(i to 4)
                    i += 4
                    continue
                }
            }
            i++
        }
        if (starts.isEmpty()) return emptyList()
        val out = ArrayList<ByteArray>(starts.size)
        for (idx in starts.indices) {
            val start = starts[idx].first + starts[idx].second
            val end = if (idx + 1 < starts.size) starts[idx + 1].first else data.size
            if (end > start) out.add(data.copyOfRange(start, end))
        }
        return out
    }

    private fun withStartCode(nal: ByteArray): ByteArray {
        val out = ByteArray(4 + nal.size)
        out[3] = 1
        System.arraycopy(nal, 0, out, 4, nal.size)
        return out
    }

    /** Exports [sourceFile] to `Movies/LocalCamViewer/<displayName>.mp4` and returns its URI. */
    fun exportToGallery(
        ctx: Context,
        sourceFile: File,
        displayName: String,
        onProgress: (Float) -> Unit = {},
    ): Uri {
        val safeName = displayName.substringBeforeLast('.').replace(Regex("[^A-Za-z0-9._-]"), "_") + ".mp4"
        val tmpMp4 = File(ctx.cacheDir, "export_${System.currentTimeMillis()}.mp4")
        val totalBytes = sourceFile.length().coerceAtLeast(1L)
        var muxer: MediaMuxer? = null
        var track = -1
        var started = false
        var ptsUs = 0L
        var framesWritten = 0
        var lastProgress = 0L
        val info = MediaCodec.BufferInfo()

        try {
            muxer = MediaMuxer(tmpMp4.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val parser = XmFrameParser { f ->
                if (!f.isVideo) return@XmFrameParser
                val hevc = f.codec == 3
                val fps = f.fps.coerceIn(1, 60)

                if (!started) {
                    if (!f.isKey) return@XmFrameParser
                    val nals = splitAnnexB(f.data)
                    val w = if (f.width > 0) f.width else 1920
                    val h = if (f.height > 0) f.height else 1080
                    val fmt = if (hevc) {
                        val vps = nals.firstOrNull { ((it[0].toInt() and 0x7E) shr 1) == 32 }
                        val sps = nals.firstOrNull { ((it[0].toInt() and 0x7E) shr 1) == 33 }
                        val pps = nals.firstOrNull { ((it[0].toInt() and 0x7E) shr 1) == 34 }
                        if (vps == null || sps == null || pps == null) return@XmFrameParser
                        val csd = ByteArrayOutputStream().apply {
                            write(withStartCode(vps))
                            write(withStartCode(sps))
                            write(withStartCode(pps))
                        }.toByteArray()
                        MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_HEVC, w, h).apply {
                            setByteBuffer("csd-0", ByteBuffer.wrap(csd))
                        }
                    } else {
                        val sps = nals.firstOrNull { (it[0].toInt() and 0x1F) == 7 }
                        val pps = nals.firstOrNull { (it[0].toInt() and 0x1F) == 8 }
                        if (sps == null || pps == null) return@XmFrameParser
                        MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
                            setByteBuffer("csd-0", ByteBuffer.wrap(withStartCode(sps)))
                            setByteBuffer("csd-1", ByteBuffer.wrap(withStartCode(pps)))
                        }
                    }
                    track = muxer!!.addTrack(fmt)
                    muxer!!.start()
                    started = true
                }

                info.offset = 0
                info.size = f.data.size
                info.presentationTimeUs = ptsUs
                info.flags = if (f.isKey) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                muxer!!.writeSampleData(track, ByteBuffer.wrap(f.data), info)
                ptsUs += 1_000_000L / fps
                framesWritten++
            }

            FileInputStream(sourceFile).use { ins ->
                val buf = ByteArray(64 * 1024)
                var readTotal = 0L
                while (true) {
                    val n = ins.read(buf)
                    if (n <= 0) break
                    parser.feed(buf, 0, n)
                    readTotal += n
                    if (readTotal - lastProgress > 256 * 1024) {
                        lastProgress = readTotal
                        onProgress((readTotal.toFloat() / totalBytes).coerceIn(0f, 1f))
                    }
                }
            }

            if (!started || framesWritten == 0) {
                throw IllegalStateException("لم يُعثر على إطارات فيديو H.264/H.265 صالحة داخل الملف")
            }

            muxer.stop()
            muxer.release()
            muxer = null

            val cv = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, safeName)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/LocalCamViewer")
                    put(MediaStore.Video.Media.IS_PENDING, 1)
                }
            }
            val resolver = ctx.contentResolver
            val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, cv)
                ?: throw IllegalStateException("تعذر إنشاء ملف MP4 في المعرض")
            resolver.openOutputStream(uri)?.use { out ->
                FileInputStream(tmpMp4).use { it.copyTo(out) }
            } ?: throw IllegalStateException("تعذر الكتابة إلى المعرض")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                resolver.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
            }
            onProgress(1f)
            return uri
        } finally {
            runCatching { muxer?.release() }
            tmpMp4.delete()
        }
    }
}

package com.localcam.viewer.dvrip

/**
 * One media unit of the Xiongmai private container (used both on the DVRIP live stream and in
 * the .h264 files on the SD card).
 *  0xFC = video I-frame (16-byte header), 0xFD = video P-frame (8), 0xFA = audio (8),
 *  0xF9 = info (8), 0xFE = JPEG/picture (16). Payload of video frames is Annex-B H.264/H.265.
 */
class XmFrame(
    val type: Int,
    /** 2 = H.264, 3 = H.265 */
    val codec: Int,
    val fps: Int,
    val width: Int,
    val height: Int,
    val data: ByteArray,
) {
    val isVideo get() = type == 0xFC || type == 0xFD
    val isKey get() = type == 0xFC
}

/** Incremental, resynchronising parser: feed arbitrary chunks, get whole frames. Pure Kotlin (unit-tested). */
class XmFrameParser(private val onFrame: (XmFrame) -> Unit) {
    private var buf = ByteArray(512 * 1024)
    private var len = 0
    private var codec = 2
    private var fps = 25
    private var width = 0
    private var height = 0

    fun feed(data: ByteArray, off: Int = 0, count: Int = data.size - off) {
        if (count <= 0) return
        if (len + count > MAX_BUFFER) len = 0 // corrupted stream: drop and resync
        if (len + count > buf.size) {
            var n = buf.size
            while (n < len + count) n *= 2
            buf = buf.copyOf(n)
        }
        System.arraycopy(data, off, buf, len, count)
        len += count
        parse()
    }

    private fun isSync(p: Int): Boolean =
        p + 3 < len && buf[p].toInt() == 0 && buf[p + 1].toInt() == 0 && buf[p + 2].toInt() == 1 &&
            (buf[p + 3].toInt() and 0xFF) in 0xF8..0xFE

    private fun findSync(from: Int): Int {
        var i = from
        while (i + 3 < len) {
            if (isSync(i)) return i
            i++
        }
        return -1
    }

    private fun u32(p: Int) = (buf[p].toInt() and 0xFF) or ((buf[p + 1].toInt() and 0xFF) shl 8) or
        ((buf[p + 2].toInt() and 0xFF) shl 16) or ((buf[p + 3].toInt() and 0xFF) shl 24)

    private fun u16(p: Int) = (buf[p].toInt() and 0xFF) or ((buf[p + 1].toInt() and 0xFF) shl 8)

    private fun parse() {
        var pos = 0
        loop@ while (len - pos >= 8) {
            if (!isSync(pos)) {
                val next = findSync(pos + 1)
                if (next < 0) {
                    pos = maxOf(pos, len - 3)
                    break@loop
                }
                pos = next
                continue@loop
            }
            val type = buf[pos + 3].toInt() and 0xFF
            val header: Int
            val payload: Int
            when (type) {
                0xFC, 0xFE -> {
                    if (len - pos < 16) break@loop
                    header = 16
                    payload = u32(pos + 12)
                    if (type == 0xFC) {
                        val media = buf[pos + 4].toInt() and 0x0F
                        if (media == 2 || media == 3) codec = media
                        val f = buf[pos + 5].toInt() and 0xFF
                        if (f in 1..120) fps = f
                        width = (buf[pos + 6].toInt() and 0xFF) * 8
                        height = (buf[pos + 7].toInt() and 0xFF) * 8
                    }
                }
                0xFD -> {
                    header = 8; payload = u32(pos + 4)
                }
                0xFA, 0xF9, 0xF8 -> {
                    header = 8; payload = u16(pos + 6)
                }
                else -> {
                    pos += 4; continue@loop
                }
            }
            if (payload < 0 || payload > MAX_FRAME) {
                pos += 4; continue@loop
            }
            if (len - pos < header + payload) break@loop
            val bytes = buf.copyOfRange(pos + header, pos + header + payload)
            onFrame(XmFrame(type, codec, fps, width, height, bytes))
            pos += header + payload
        }
        if (pos > 0) {
            System.arraycopy(buf, pos, buf, 0, len - pos)
            len -= pos
        }
    }

    companion object {
        const val MAX_FRAME = 6 * 1024 * 1024
        const val MAX_BUFFER = 16 * 1024 * 1024
    }
}

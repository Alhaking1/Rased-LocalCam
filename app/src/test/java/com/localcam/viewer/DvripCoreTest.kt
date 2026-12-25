package com.localcam.viewer

import com.localcam.viewer.dvrip.SofiaHash
import com.localcam.viewer.dvrip.XmFrame
import com.localcam.viewer.dvrip.XmFrameParser
import com.localcam.viewer.dvrip.XmMp4Exporter
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class DvripCoreTest {

    @Test
    fun sofiaHash_emptyPassword_matchesKnownXiongmaiValue() {
        // Well-known hash of the empty default password on Xiongmai devices.
        assertEquals("tlJwpbo6", SofiaHash.hash(""))
    }

    private fun le32(v: Int) = byteArrayOf(v.toByte(), (v shr 8).toByte(), (v shr 16).toByte(), (v shr 24).toByte())

    private fun iFrame(payload: ByteArray): ByteArray =
        byteArrayOf(0, 0, 1, 0xFC.toByte(), 0x02, 25, (1280 / 8).toByte(), (720 / 8).toByte()) +
            le32(0) + le32(payload.size) + payload

    private fun pFrame(payload: ByteArray): ByteArray =
        byteArrayOf(0, 0, 1, 0xFD.toByte()) + le32(payload.size) + payload

    private fun audio(payload: ByteArray): ByteArray =
        byteArrayOf(0, 0, 1, 0xFA.toByte(), 0x0E, 0x02, payload.size.toByte(), 0) + payload

    @Test
    fun parser_handlesChunkedStreamAndGarbage() {
        val i = byteArrayOf(0, 0, 0, 1, 0x67, 1, 2, 3, 0, 0, 0, 1, 0x65, 9, 9)
        val p = byteArrayOf(0, 0, 0, 1, 0x41, 7, 7, 7)
        val a = ByteArray(10) { it.toByte() }
        val stream = byteArrayOf(9, 9, 9) + iFrame(i) + audio(a) + pFrame(p)

        val out = mutableListOf<XmFrame>()
        val parser = XmFrameParser { out += it }
        stream.toList().chunked(5).forEach { parser.feed(it.toByteArray()) }

        assertEquals(3, out.size)
        assertEquals(0xFC, out[0].type)
        assertEquals(2, out[0].codec)
        assertEquals(1280, out[0].width)
        assertEquals(720, out[0].height)
        assertEquals(25, out[0].fps)
        assertArrayEquals(i, out[0].data)
        assertEquals(0xFA, out[1].type)
        assertArrayEquals(a, out[1].data)
        assertEquals(0xFD, out[2].type)
        assertArrayEquals(p, out[2].data)
        assertEquals(1280, out[2].width) // inherited from last I-frame
    }

    @Test
    fun splitAnnexB_extractsMultipleNalUnits() {
        val data = byteArrayOf(
            0, 0, 0, 1, 0x67, 0x42, 0x00,
            0, 0, 0, 1, 0x68, 0xCE.toByte(),
            0, 0, 1, 0x65, 0x88.toByte(), 0x84.toByte(),
        )
        val nals = XmMp4Exporter.splitAnnexB(data)
        assertEquals(3, nals.size)
        assertArrayEquals(byteArrayOf(0x67, 0x42, 0x00), nals[0])
        assertArrayEquals(byteArrayOf(0x68, 0xCE.toByte()), nals[1])
        assertArrayEquals(byteArrayOf(0x65, 0x88.toByte(), 0x84.toByte()), nals[2])
    }
}

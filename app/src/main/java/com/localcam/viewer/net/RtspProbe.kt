package com.localcam.viewer.net

import com.localcam.viewer.security.LanGuard
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.net.URLDecoder
import java.security.MessageDigest

data class RtspResult(val url: String, val status: Int, val ok: Boolean, val info: String)

/** Minimal RTSP client: sends DESCRIBE (with Basic/Digest auth) to verify a stream URL really works. */
object RtspProbe {

    private data class Resp(val status: Int, val headers: List<Pair<String, String>>, val body: String)

    fun describe(url: String, user: String, pass: String, timeoutMs: Int = 4000): RtspResult {
        val uri = try {
            URI(url)
        } catch (e: Exception) {
            return RtspResult(url, -1, false, "رابط غير صالح")
        }
        val host = uri.host ?: return RtspResult(url, -1, false, "رابط بدون عنوان")
        val port = if (uri.port > 0) uri.port else 554
        var u = user
        var p = pass
        uri.rawUserInfo?.let { ui ->
            val parts = ui.split(":", limit = 2)
            u = URLDecoder.decode(parts[0], "UTF-8")
            p = if (parts.size > 1) URLDecoder.decode(parts[1], "UTF-8") else ""
        }
        val clean = StreamCandidates.stripUserInfo(url)
        return try {
            val addr = LanGuard.resolveLan(host)
            Socket().use { s ->
                s.connect(InetSocketAddress(addr, port), timeoutMs)
                s.soTimeout = timeoutMs
                val ins = BufferedInputStream(s.getInputStream())
                val out = s.getOutputStream()
                var r = send(out, ins, clean, 1, null)
                if (r.status == 401 && (u.isNotEmpty() || p.isNotEmpty())) {
                    val auth = buildAuth(r, clean, u, p)
                    if (auth != null) r = send(out, ins, clean, 2, auth)
                }
                val codecs = Regex("a=rtpmap:\\d+ ([A-Za-z0-9\\-]+)/").findAll(r.body)
                    .map { it.groupValues[1] }.toList()
                val info = when (r.status) {
                    200 -> "يعمل ✓ الترميز: ${codecs.joinToString().ifEmpty { "غير معروف" }}"
                    401 -> "مرفوض: بيانات الدخول غير صحيحة"
                    403 -> "ممنوع (403)"
                    404 -> "المسار غير موجود (404)"
                    454 -> "الجلسة غير موجودة (454)"
                    else -> "رد غير متوقع: ${r.status}"
                }
                RtspResult(url, r.status, r.status == 200, info)
            }
        } catch (e: LanGuard.NotLanException) {
            RtspResult(url, -1, false, e.message ?: "ليس عنوانًا محليًا")
        } catch (e: Exception) {
            RtspResult(url, -1, false, "فشل الاتصال: ${e.javaClass.simpleName}")
        }
    }

    private fun send(out: OutputStream, ins: InputStream, url: String, cseq: Int, auth: String?): Resp {
        val sb = StringBuilder()
            .append("DESCRIBE ").append(url).append(" RTSP/1.0\r\n")
            .append("CSeq: ").append(cseq).append("\r\n")
            .append("User-Agent: LocalCamViewer\r\n")
            .append("Accept: application/sdp\r\n")
        if (auth != null) sb.append("Authorization: ").append(auth).append("\r\n")
        sb.append("\r\n")
        out.write(sb.toString().toByteArray(Charsets.ISO_8859_1))
        out.flush()

        val statusLine = readLine(ins) ?: throw java.io.IOException("no response")
        val status = statusLine.split(' ').getOrNull(1)?.toIntOrNull() ?: -1
        val headers = mutableListOf<Pair<String, String>>()
        while (true) {
            val line = readLine(ins) ?: break
            if (line.isEmpty()) break
            val idx = line.indexOf(':')
            if (idx > 0) headers += line.substring(0, idx).trim() to line.substring(idx + 1).trim()
        }
        val len = headers.firstOrNull { it.first.equals("Content-Length", true) }?.second?.toIntOrNull() ?: 0
        val body = if (len in 1..65536) {
            val b = ByteArray(len)
            var off = 0
            while (off < len) {
                val n = ins.read(b, off, len - off)
                if (n < 0) break
                off += n
            }
            String(b, 0, off, Charsets.UTF_8)
        } else ""
        return Resp(status, headers, body)
    }

    private fun readLine(ins: InputStream): String? {
        val bos = ByteArrayOutputStream()
        while (true) {
            val c = ins.read()
            if (c < 0) return if (bos.size() == 0) null else bos.toString("ISO-8859-1")
            if (c == '\n'.code) return bos.toString("ISO-8859-1").trimEnd('\r')
            bos.write(c)
            if (bos.size() > 8192) return bos.toString("ISO-8859-1")
        }
    }

    private fun buildAuth(r: Resp, url: String, user: String, pass: String): String? {
        val challenges = r.headers.filter { it.first.equals("WWW-Authenticate", true) }.map { it.second }
        val digest = challenges.firstOrNull { it.startsWith("Digest", true) }
        if (digest != null) {
            val params = Regex("(\\w+)=(?:\"([^\"]*)\"|([^,\\s]*))").findAll(digest)
                .associate { it.groupValues[1].lowercase() to it.groupValues[2].ifEmpty { it.groupValues[3] } }
            val realm = params["realm"] ?: ""
            val nonce = params["nonce"] ?: ""
            val ha1 = md5("$user:$realm:$pass")
            val ha2 = md5("DESCRIBE:$url")
            val qop = params["qop"]
            return if (qop != null && qop.split(',').any { it.trim() == "auth" }) {
                val cnonce = md5(System.nanoTime().toString()).take(16)
                val nc = "00000001"
                val resp = md5("$ha1:$nonce:$nc:$cnonce:auth:$ha2")
                "Digest username=\"$user\", realm=\"$realm\", nonce=\"$nonce\", uri=\"$url\", qop=auth, nc=$nc, cnonce=\"$cnonce\", response=\"$resp\""
            } else {
                val resp = md5("$ha1:$nonce:$ha2")
                "Digest username=\"$user\", realm=\"$realm\", nonce=\"$nonce\", uri=\"$url\", response=\"$resp\""
            }
        }
        if (challenges.any { it.startsWith("Basic", true) }) {
            return "Basic " + java.util.Base64.getEncoder().encodeToString("$user:$pass".toByteArray())
        }
        return null
    }

    private fun md5(s: String): String =
        MessageDigest.getInstance("MD5").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
}

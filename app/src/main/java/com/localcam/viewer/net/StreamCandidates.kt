package com.localcam.viewer.net

import com.localcam.viewer.data.Camera
import java.net.URLEncoder

/**
 * Candidate RTSP paths. The firmware string "V5.01.R02.000A08cd.10000..." follows the
 * Xiongmai (XMEye / Sofia) firmware naming scheme, so XM URL formats are tried first.
 */
object StreamCandidates {

    fun xiongmai(host: String, port: Int, user: String, pass: String, channel: Int, stream: Int) =
        "rtsp://$host:$port/user=$user&password=$pass&channel=${channel + 1}&stream=$stream.sdp?"

    fun candidates(c: Camera, host: String = c.host): List<String> {
        val base = "rtsp://$host:${c.rtspPort}"
        return listOf(
            xiongmai(host, c.rtspPort, c.username, c.password, c.channel, 0),
            xiongmai(host, c.rtspPort, c.username, c.password, c.channel, 1),
            "$base/onvif1",
            "$base/onvif2",
            "$base/live/ch00_0",
            "$base/live/ch00_1",
            "$base/11",
            "$base/12",
            "$base/stream1",
            "$base/live",
            "$base/h264/ch1/main/av_stream",
            "$base/cam/realmonitor?channel=1&subtype=0",
            "$base/",
        )
    }

    /** URL actually handed to the player (placeholders expanded, credentials injected if needed). */
    fun playbackUrl(c: Camera): String {
        val raw = c.rtspUrl.trim()
        if (raw.isEmpty()) return xiongmai(c.host, c.rtspPort, c.username, c.password, c.channel, 0)
        val expanded = expand(raw, c)
        val hasUserInfo = Regex("^rtsp://[^/]*@", RegexOption.IGNORE_CASE).containsMatchIn(expanded)
        return if (hasUserInfo || expanded.contains("user=") || c.username.isBlank()) expanded
        else withUserInfo(expanded, c.username, c.password)
    }

    fun expand(url: String, c: Camera) =
        url.replace("{host}", c.host).replace("{user}", c.username).replace("{pass}", c.password)

    /** Converts a working URL into a template so the password is never stored in plain text. */
    fun templatize(url: String, c: Camera): String {
        var u = stripUserInfo(url)
        if (c.password.isNotEmpty()) {
            u = u.replace(enc(c.password), "{pass}").replace(c.password, "{pass}")
        }
        return u
    }

    fun withUserInfo(url: String, user: String, pass: String): String =
        url.replaceFirst(Regex("^rtsp://", RegexOption.IGNORE_CASE), "rtsp://${enc(user)}:${enc(pass)}@")

    fun stripUserInfo(url: String): String =
        url.replaceFirst(Regex("^(rtsp://)[^/@]*@", RegexOption.IGNORE_CASE), "$1")

    fun mask(url: String, pass: String): String {
        var u = url.replace(Regex("(rtsp://[^:/@]*:)[^@/]*@"), "$1••••@")
        if (pass.isNotEmpty()) u = u.replace(pass, "••••").replace(enc(pass), "••••")
        return u
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
}

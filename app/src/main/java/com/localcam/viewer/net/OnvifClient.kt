package com.localcam.viewer.net

import com.localcam.viewer.security.LanGuard
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

class OnvifException(message: String) : Exception(message)

/** Minimal ONVIF client (Device + Media services) with WS-Security UsernameToken digest. LAN only. */
class OnvifClient(
    private val host: String,
    private val port: Int,
    private val user: String,
    private val pass: String,
    private val timeoutMs: Int = 5000,
) {
    private val deviceUrl = "http://$host:$port/onvif/device_service"
    private var clockOffsetMs = 0L

    /** Cameras reject WS-Security tokens if clocks differ; align to the camera clock first. */
    fun syncClock() {
        try {
            val r = post(deviceUrl, "<tds:GetSystemDateAndTime xmlns:tds=\"http://www.onvif.org/ver10/device/wsdl\"/>", auth = false)
            val utc = SoapXml.section(r, "UTCDateTime") ?: return
            fun n(tag: String) = SoapXml.text(utc, tag)?.toIntOrNull()
            val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
                set(n("Year") ?: return, (n("Month") ?: return) - 1, n("Day") ?: return,
                    n("Hour") ?: 0, n("Minute") ?: 0, n("Second") ?: 0)
            }
            clockOffsetMs = cal.timeInMillis - System.currentTimeMillis()
        } catch (_: Exception) {
        }
    }

    fun deviceInformation(): String {
        val r = post(deviceUrl, "<tds:GetDeviceInformation xmlns:tds=\"http://www.onvif.org/ver10/device/wsdl\"/>")
        return listOf("Manufacturer", "Model", "FirmwareVersion")
            .mapNotNull { k -> SoapXml.text(r, k)?.let { "$k: $it" } }.joinToString(" · ")
    }

    fun mediaXaddr(): String {
        return try {
            val r = post(
                deviceUrl,
                "<tds:GetCapabilities xmlns:tds=\"http://www.onvif.org/ver10/device/wsdl\"><tds:Category>Media</tds:Category></tds:GetCapabilities>"
            )
            SoapXml.section(r, "Media")?.let { SoapXml.text(it, "XAddr") }?.let(::fixHost) ?: deviceUrl
        } catch (e: OnvifException) {
            deviceUrl
        }
    }

    fun profileTokens(mediaUrl: String): List<String> {
        val r = post(mediaUrl, "<trt:GetProfiles xmlns:trt=\"http://www.onvif.org/ver10/media/wsdl\"/>")
        return SoapXml.attrs(r, "Profiles", "token")
    }

    fun streamUri(mediaUrl: String, token: String): String? {
        val r = post(
            mediaUrl,
            "<trt:GetStreamUri xmlns:trt=\"http://www.onvif.org/ver10/media/wsdl\" xmlns:tt=\"http://www.onvif.org/ver10/schema\">" +
                "<trt:StreamSetup><tt:Stream>RTP-Unicast</tt:Stream><tt:Transport><tt:Protocol>RTSP</tt:Protocol></tt:Transport></trt:StreamSetup>" +
                "<trt:ProfileToken>${SoapXml.escape(token)}</trt:ProfileToken></trt:GetStreamUri>"
        )
        return SoapXml.text(r, "Uri")?.let(::fixHost)
    }

    fun firstStreamUri(): String? {
        syncClock()
        val media = mediaXaddr()
        val token = profileTokens(media).firstOrNull() ?: return null
        return streamUri(media, token)
    }

    /** Camera may advertise another IP (e.g. before DHCP change). Always talk to the configured host. */
    private fun fixHost(url: String) = url.replaceFirst(Regex("^(\\w+://)([^/:@]+)"), "$1$host")

    private fun post(url: String, body: String, auth: Boolean = true): String {
        val u = URL(url)
        LanGuard.resolveLan(u.host)
        val envelope = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>" +
            "<s:Envelope xmlns:s=\"http://www.w3.org/2003/05/soap-envelope\">" +
            (if (auth && user.isNotEmpty()) securityHeader() else "") +
            "<s:Body>$body</s:Body></s:Envelope>"
        val conn = u.openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = timeoutMs
            conn.readTimeout = timeoutMs
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.instanceFollowRedirects = false
            conn.setRequestProperty("Content-Type", "application/soap+xml; charset=utf-8")
            conn.outputStream.use { it.write(envelope.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val text = (if (code < 400) conn.inputStream else conn.errorStream)
                ?.bufferedReader()?.use { it.readText() } ?: ""
            if (code == 401) throw OnvifException("ONVIF رفض بيانات الدخول (401)")
            if (text.contains(":Fault>") || text.contains("<Fault>")) {
                throw OnvifException("SOAP Fault: " + (SoapXml.text(text, "Text") ?: SoapXml.text(text, "Value") ?: "HTTP $code"))
            }
            if (code >= 400) throw OnvifException("HTTP $code")
            return text
        } finally {
            conn.disconnect()
        }
    }

    private fun securityHeader(): String {
        val nonce = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val created = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
            .apply { timeZone = TimeZone.getTimeZone("UTC") }
            .format(Date(System.currentTimeMillis() + clockOffsetMs))
        val sha1 = MessageDigest.getInstance("SHA-1")
        sha1.update(nonce); sha1.update(created.toByteArray()); sha1.update(pass.toByteArray())
        val b64 = Base64.getEncoder()
        return "<s:Header><Security s:mustUnderstand=\"1\" xmlns=\"http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-wssecurity-secext-1.0.xsd\">" +
            "<UsernameToken><Username>${SoapXml.escape(user)}</Username>" +
            "<Password Type=\"http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-username-token-profile-1.0#PasswordDigest\">${b64.encodeToString(sha1.digest())}</Password>" +
            "<Nonce EncodingType=\"http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-soap-message-security-1.0#Base64Binary\">${b64.encodeToString(nonce)}</Nonce>" +
            "<Created xmlns=\"http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-wssecurity-utility-1.0.xsd\">$created</Created>" +
            "</UsernameToken></Security></s:Header>"
    }
}

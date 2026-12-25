package com.localcam.viewer.dvrip

import com.localcam.viewer.security.LanGuard
import org.json.JSONException
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.IOException
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.Timer
import kotlin.concurrent.timerTask

class DvripException(val code: Int, message: String) : IOException(message)

enum class DvripAuthMode(val label: String) {
    MD5("MD5 (افتراضي)"),
    NONE("نصي (None)"),
}

data class RecordFile(
    val fileName: String,
    val begin: String,
    val end: String,
    val sizeKb: Long,
    val channel: Int = 0,
)

enum class PtzCommand(val wire: String) {
    UP("DirectionUp"),
    DOWN("DirectionDown"),
    LEFT("DirectionLeft"),
    RIGHT("DirectionRight"),
    ZOOM_IN("ZoomTile"),
    ZOOM_OUT("ZoomWide"),
}

/**
 * Client for the Xiongmai DVRIP/"Sofia" protocol (TCP 34567) — the LOCAL protocol that the
 * vendor app itself uses on the LAN. Open-source, reverse-engineered implementations exist
 * (e.g. OpenIPC python-dvr, go2rtc dvrip source). No cloud, no vendor SDK.
 *
 * Packet: 20-byte little-endian header [0xFF, ver, 0, 0][session u32][seq u32][0, 0][msgId u16][len u32]
 * followed by JSON + "\n\0" (control) or raw media (msg 1412 live / 1426 playback).
 */
class DvripClient(
    private val host: String,
    private val port: Int = 34567,
    private val timeoutMs: Int = 6000,
) : Closeable {
    private var socket: Socket? = null
    private lateinit var input: DataInputStream
    private lateinit var output: OutputStream
    private val writeLock = Any()

    @Volatile
    private var session = 0
    private var seq = 0
    var aliveIntervalSec = 20
        private set

    private val sid get() = String.format(Locale.US, "0x%08X", session)

    fun connect() {
        val addr = LanGuard.resolveLan(host)
        val s = Socket()
        s.connect(InetSocketAddress(addr, port), timeoutMs)
        s.soTimeout = timeoutMs
        s.tcpNoDelay = true
        socket = s
        input = DataInputStream(BufferedInputStream(s.getInputStream(), 256 * 1024))
        output = s.getOutputStream()
    }

    fun login(user: String, pass: String, authMode: DvripAuthMode = DvripAuthMode.MD5) {
        val encryptType = if (authMode == DvripAuthMode.NONE) "None" else "MD5"
        val passwordValue = if (authMode == DvripAuthMode.NONE) pass else SofiaHash.hash(pass)
        val r = request(
            MSG_LOGIN, JSONObject()
                .put("EncryptType", encryptType)
                .put("LoginType", "DVRIP-Web")
                .put("PassWord", passwordValue)
                .put("UserName", user)
        )
        checkRet(r, "تسجيل الدخول")
        session = parseSession(r.optString("SessionID"))
        aliveIntervalSec = r.optInt("AliveInterval", 20).coerceIn(5, 120)
    }

    fun systemInfo(): JSONObject {
        val r = request(MSG_SYSINFO, JSONObject().put("Name", "SystemInfo").put("SessionID", sid))
        checkRet(r, "معلومات النظام")
        return r.optJSONObject("SystemInfo") ?: JSONObject()
    }

    /** Queries SD card mount status and capacity (msg 1020 StorageInfo). */
    fun storageInfoSummary(): String {
        return try {
            val r = request(MSG_SYSINFO, JSONObject().put("Name", "StorageInfo").put("SessionID", sid))
            val arr = r.optJSONArray("StorageInfo")
            if (arr == null || arr.length() == 0) {
                return "بطاقة SD: غير مكتشفة (Ret=${r.optInt("Ret", -1)})"
            }
            val sb = mutableListOf<String>()
            for (i in 0 until arr.length()) {
                val disk = arr.optJSONObject(i) ?: continue
                val parts = disk.optJSONArray("Partition") ?: continue
                for (j in 0 until parts.length()) {
                    val p = parts.optJSONObject(j) ?: continue
                    val total = parseHexOrDec(p.optString("TotalSpace"))
                    val free = parseHexOrDec(p.optString("RemainSpace"))
                    val status = p.optInt("Status", -1)
                    val sText = when (status) {
                        0 -> "سليمة"
                        1 -> "غير مهيّأة"
                        else -> "حالة $status"
                    }
                    sb += "قسم ${j + 1}: $sText · الإجمالي ${total}MB · المتاح ${free}MB"
                }
            }
            if (sb.isEmpty()) "بطاقة SD: موجودة لكن بدون أقسام مقروءة" else sb.joinToString("\n")
        } catch (e: Exception) {
            "تعذر فحص البطاقة: ${e.message}"
        }
    }

    /** Queries the camera's internal clock (msg 1452 OPTimeQuery). */
    fun timeQuery(): String? {
        return try {
            val r = request(MSG_TIME_QUERY, JSONObject().put("Name", "OPTimeQuery").put("SessionID", sid))
            r.optString("OPTimeQuery").takeIf { it.isNotBlank() }
        } catch (_: Exception) {
            null
        }
    }

    /** Sets the camera's internal clock to Yemen time (Asia/Aden, UTC+3) so recordings match local time. */
    fun syncTimeToYemen(): Int {
        return try {
            val yemenNow = java.time.ZonedDateTime.now(java.time.ZoneId.of("Asia/Aden"))
            val formatted = yemenNow.format(FMT)
            val body = JSONObject()
                .put("Name", "OPTimeSetting")
                .put("SessionID", sid)
                .put("OPTimeSetting", formatted)
            request(MSG_TIME_SET, body).optInt("Ret", -1)
        } catch (_: Exception) {
            -1
        }
    }

    fun keepAlive() {
        sendPacket(MSG_KEEPALIVE, JSONObject().put("Name", "KeepAlive").put("SessionID", sid).toString())
    }

    /** Tries standard Xiongmai query types and stream masks for firmware variants. */
    fun listRecordingsAuto(
        channel: Int,
        from: LocalDateTime,
        to: LocalDateTime,
        onDebug: ((String) -> Unit)? = null,
    ): List<RecordFile> {
        val combos = listOf(
            "h264" to "0x00000000",
            "*" to "0x00000000",
            "mp4" to "0x00000000",
        )
        for ((type, streamType) in combos) {
            val res = listFiles(channel, from, to, type, streamType, onDebug)
                .filter { !it.fileName.endsWith(".jpg", true) }
            if (res.isNotEmpty()) return res
        }
        return emptyList()
    }

    /** Lists recordings on the SD card (paged by 64 entries as the firmware does). */
    fun listFiles(
        channel: Int,
        from: LocalDateTime,
        to: LocalDateTime,
        type: String = "h264",
        streamType: String = "0x00000000",
        onDebug: ((String) -> Unit)? = null,
    ): List<RecordFile> {
        val out = LinkedHashMap<String, RecordFile>()
        var begin = from
        repeat(60) { page ->
            val r = request(
                MSG_FILE_QUERY, JSONObject()
                    .put("Name", "OPFileQuery")
                    .put("SessionID", sid)
                    .put(
                        "OPFileQuery", JSONObject()
                            .put("BeginTime", FMT.format(begin))
                            .put("EndTime", FMT.format(to))
                            .put("Channel", channel)
                            .put("DriverTypeMask", "0x0000FFFF")
                            .put("Event", "*")
                            .put("StreamType", streamType)
                            .put("Type", type)
                    )
            )
            val arr = r.optJSONArray("OPFileQuery")
            if (page == 0) {
                onDebug?.invoke("OPFileQuery(ch=$channel,type=$type,st=$streamType) Ret=${r.optInt("Ret", -1)} n=${arr?.length() ?: 0}")
            }
            if (arr == null || arr.length() == 0) return out.values.toList()
            var last: RecordFile? = null
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val f = RecordFile(
                    fileName = o.optString("FileName"),
                    begin = o.optString("BeginTime"),
                    end = o.optString("EndTime"),
                    sizeKb = parseHexOrDec(o.optString("FileLength")),
                    channel = channel,
                )
                if (f.fileName.isNotEmpty()) {
                    out[f.fileName] = f; last = f
                }
            }
            if (arr.length() < 64 || last == null) return out.values.toList()
            val next = runCatching { LocalDateTime.parse(last!!.end, FMT) }.getOrNull() ?: return out.values.toList()
            if (!next.isAfter(begin)) return out.values.toList()
            begin = next
        }
        return out.values.toList()
    }

    /**
     * Live stream. Blocks, calling [onMedia] with raw XM-container bytes, until the socket closes.
     * [stream] = "Main" or "Extra1" (sub stream).
     */
    fun startMonitor(channel: Int, stream: String, onMedia: (ByteArray) -> Unit) {
        val params = JSONObject().put("Channel", channel).put("CombinMode", "NONE")
            .put("StreamType", stream).put("TransMode", "TCP")
        val claim = request(
            MSG_MONITOR_CLAIM, JSONObject().put("Name", "OPMonitor").put("SessionID", sid)
                .put("OPMonitor", JSONObject().put("Action", "Claim").put("Parameter", params))
        )
        checkRet(claim, "طلب البث المباشر")
        sendPacket(
            MSG_MONITOR_START, JSONObject().put("Name", "OPMonitor").put("SessionID", sid)
                .put("OPMonitor", JSONObject().put("Action", "Start").put("Parameter", params)).toString()
        )
        socket?.soTimeout = 10_000
        val ka = startKeepAlive()
        try {
            while (true) {
                val p = readPacket()
                if (p.msgId == MSG_MONITOR_DATA) {
                    if (p.data.isNotEmpty()) onMedia(p.data)
                } else {
                    val js = parseJson(p.data)
                    if (js == null) {
                        if (p.data.isNotEmpty()) onMedia(p.data)
                    } else if (js.has("Ret") && js.optInt("Ret") !in OK) {
                        throw DvripException(js.optInt("Ret"), "رفضت الكاميرا البث: ${describeRet(js.optInt("Ret"))}")
                    }
                }
            }
        } finally {
            ka.cancel()
        }
    }

    /** Downloads a recording (raw XM .h264 container) to [out]. */
    fun download(rec: RecordFile, out: OutputStream, onProgress: (Long) -> Unit, isCancelled: () -> Boolean) {
        val param = JSONObject().put("PlayMode", "ByName").put("FileName", rec.fileName)
            .put("StreamType", 0).put("Value", 0).put("TransMode", "TCP")
        fun body(action: String) = JSONObject().put("Name", "OPPlayBack").put("SessionID", sid)
            .put(
                "OPPlayBack", JSONObject().put("Action", action).put("Parameter", param)
                    .put("StartTime", rec.begin).put("EndTime", rec.end)
            )
        checkRet(request(MSG_PLAYBACK_CLAIM, body("Claim")), "حجز التسجيل")
        sendPacket(MSG_PLAYBACK_START, body("DownloadStart").toString())
        socket?.soTimeout = 8_000
        var total = 0L
        val ka = startKeepAlive()
        try {
            while (!isCancelled()) {
                val p = try {
                    readPacket()
                } catch (e: SocketTimeoutException) {
                    if (total > 0) break else throw e // idle after data = end of file on some firmwares
                }
                if (p.msgId == MSG_PLAYBACK_DATA) {
                    if (p.data.isEmpty()) break // end-of-file marker
                    out.write(p.data); total += p.data.size; onProgress(total)
                } else {
                    val js = parseJson(p.data)
                    if (js == null) {
                        if (p.data.isNotEmpty()) {
                            out.write(p.data); total += p.data.size; onProgress(total)
                        }
                    } else if (js.has("Ret") && js.optInt("Ret") !in OK) {
                        throw DvripException(js.optInt("Ret"), "فشل التنزيل: ${describeRet(js.optInt("Ret"))}")
                    }
                }
            }
        } finally {
            ka.cancel()
            runCatching { sendPacket(MSG_PLAYBACK_START, body("DownloadStop").toString()) }
            out.flush()
        }
    }

    /** Sends a PTZ movement command (msg 1400 OPPTZControl) and returns the camera's Ret code. */
    fun ptzMove(channel: Int, cmd: PtzCommand, step: Int = 5, stop: Boolean = false): Int {
        val param = JSONObject()
            .put("AUX", JSONObject().put("Number", 0).put("Status", "On"))
            .put("Channel", channel)
            .put("MenuOpts", "Enter")
            .put("POINT", JSONObject().put("bottom", 0).put("left", 0).put("right", 0).put("top", 0))
            .put("Pattern", "SetBegin")
            .put("Preset", if (stop) -1 else 65535)
            .put("Step", if (stop) -1 else step.coerceIn(1, 8))
            .put("Tour", 0)
        val body = JSONObject()
            .put("Name", "OPPTZControl")
            .put("SessionID", sid)
            .put(
                "OPPTZControl", JSONObject()
                    .put("Command", cmd.wire)
                    .put("Parameter", param)
            )
        return try {
            val r = request(MSG_PTZ_CONTROL, body)
            r.optInt("Ret", -1)
        } catch (_: Exception) {
            -1
        }
    }

    /** Moves to or saves a PTZ preset position (1-based index). */
    fun ptzPreset(channel: Int, index: Int, save: Boolean): Int {
        val param = JSONObject()
            .put("AUX", JSONObject().put("Number", 0).put("Status", "On"))
            .put("Channel", channel)
            .put("MenuOpts", "Enter")
            .put("POINT", JSONObject().put("bottom", 0).put("left", 0).put("right", 0).put("top", 0))
            .put("Pattern", "SetBegin")
            .put("Preset", index.coerceIn(1, 255))
            .put("Step", 5)
            .put("Tour", 0)
        val body = JSONObject()
            .put("Name", "OPPTZControl")
            .put("SessionID", sid)
            .put(
                "OPPTZControl", JSONObject()
                    .put("Command", if (save) "SetPreset" else "GotoPreset")
                    .put("Parameter", param)
            )
        return try {
            request(MSG_PTZ_CONTROL, body).optInt("Ret", -1)
        } catch (_: Exception) {
            -1
        }
    }

    /** Formats the camera's SD card (msg 1460 OPStorageManager). WARNING: erases all SD recordings. */
    fun formatSdCard(): Int {
        val body = JSONObject()
            .put("Name", "OPStorageManager")
            .put("SessionID", sid)
            .put(
                "OPStorageManager", JSONObject()
                    .put("Action", "Clear")
                    .put("PartNo", 0)
                    .put("SerialNo", 0)
                    .put("Type", "Data")
            )
        return try {
            request(MSG_STORAGE_MANAGER, body).optInt("Ret", -1)
        } catch (_: Exception) {
            -1
        }
    }

    /**
     * Enables/disables Xiongmai human auto-tracking via standard DVRIP config (msg 1042/1040).
     * Returns the camera's Ret code (100/515 = accepted; other = unsupported by firmware).
     */
    fun setHumanTracking(enabled: Boolean): Int {
        return try {
            val getReq = JSONObject().put("Name", "Camera.ParamEx.[0]").put("SessionID", sid)
            val resp = request(MSG_CONFIG_GET, getReq)
            val param = resp.optJSONObject("Camera.ParamEx.[0]") ?: return -1
            param.put("IntelligentTrack", if (enabled) 1 else 0)
            val setReq = JSONObject()
                .put("Name", "Camera.ParamEx.[0]")
                .put("SessionID", sid)
                .put("Camera.ParamEx.[0]", param)
            request(MSG_CONFIG_SET, setReq).optInt("Ret", -1)
        } catch (_: Exception) {
            -1
        }
    }

    /** Moves the camera smoothly back to its saved Home preset (Preset 1). */
    fun goHome(channel: Int = 0): Int = ptzPreset(channel, 1, save = false)

    /** Saves the current position as the Home preset (Preset 1). */
    fun saveHome(channel: Int = 0): Int = ptzPreset(channel, 1, save = true)

    /** Generic Xiongmai config get/set helpers (msg 1042 / 1040). */
    fun getConfig(name: String): JSONObject? {
        return try {
            val r = request(MSG_CONFIG_GET, JSONObject().put("Name", name).put("SessionID", sid))
            r.optJSONObject(name)
        } catch (_: Exception) {
            null
        }
    }

    fun setConfig(name: String, obj: JSONObject): Int {
        return try {
            request(MSG_CONFIG_SET, JSONObject().put("Name", name).put("SessionID", sid).put(name, obj))
                .optInt("Ret", -1)
        } catch (_: Exception) {
            -1
        }
    }

    /**
     * Controls the camera's white floodlight LED:
     * "KeepOpen" = always ON, "Close" = OFF, "Intelligent" = auto ON when motion detected.
     */
    fun setWhiteLight(mode: String): Int {
        val cfg = getConfig("Camera.WhiteLight") ?: JSONObject()
        cfg.put("WorkMode", mode)
        return setConfig("Camera.WhiteLight", cfg)
    }

    /**
     * Controls night vision / IR mode (Camera.Param.[0] DayNightColor):
     * 0 = Auto, 2 = IR (B&W), 1 = Color night.
     */
    fun setNightVision(mode: Int): Int {
        val cfg = getConfig("Camera.Param.[0]") ?: return -1
        cfg.put("DayNightColor", mode)
        return setConfig("Camera.Param.[0]", cfg)
    }

    /** Enables/disables motion detection on the camera (Detect.MotionDetect.[0]). */
    fun setMotionDetect(enabled: Boolean): Int {
        val cfg = getConfig("Detect.MotionDetect.[0]") ?: return -1
        cfg.put("Enable", enabled)
        return setConfig("Detect.MotionDetect.[0]", cfg)
    }

    /**
     * Starts/stops continuous recording onto the camera's SD card (Record.[0]).
     * Never writes to the phone.
     */
    fun setSdRecording(enabled: Boolean): Int {
        val cfg = getConfig("Record.[0]") ?: return -1
        cfg.put("RecordMode", if (enabled) "ConfigRecord" else "ClosedRecord")
        return setConfig("Record.[0]", cfg)
    }

    /** Reads whether the camera is currently configured to record onto SD. */
    fun isSdRecording(): Boolean? {
        val cfg = getConfig("Record.[0]") ?: return null
        val mode = cfg.optString("RecordMode", "")
        return if (mode.isEmpty()) null else !mode.equals("ClosedRecord", true)
    }

    /** Downloads a selected time segment from the SD card (PlayMode: ByTime). */
    fun downloadTimeRange(
        channel: Int,
        begin: String,
        end: String,
        out: java.io.OutputStream,
        onProgress: (Long) -> Unit,
        isCancelled: () -> Boolean,
    ) {
        val param = JSONObject()
            .put("PlayMode", "ByTime")
            .put("Channel", channel)
            .put("FileName", "")
            .put("StreamType", 0)
            .put("Value", 0)
            .put("TransMode", "TCP")
        fun body(action: String) = JSONObject()
            .put("Name", "OPPlayBack")
            .put("SessionID", sid)
            .put(
                "OPPlayBack", JSONObject()
                    .put("Action", action)
                    .put("Parameter", param)
                    .put("StartTime", begin)
                    .put("EndTime", end)
            )
        checkRet(request(MSG_PLAYBACK_CLAIM, body("Claim")), "حجز المقطع")
        sendPacket(MSG_PLAYBACK_START, body("DownloadStart").toString())
        socket?.soTimeout = 8_000
        var total = 0L
        val ka = startKeepAlive()
        try {
            while (!isCancelled()) {
                val p = try {
                    readPacket()
                } catch (e: SocketTimeoutException) {
                    if (total > 0) break else throw e
                }
                if (p.msgId == MSG_PLAYBACK_DATA) {
                    if (p.data.isEmpty()) break
                    out.write(p.data); total += p.data.size; onProgress(total)
                } else {
                    val js = parseJson(p.data)
                    if (js == null) {
                        if (p.data.isNotEmpty()) {
                            out.write(p.data); total += p.data.size; onProgress(total)
                        }
                    } else if (js.has("Ret") && js.optInt("Ret") !in OK) {
                        throw DvripException(js.optInt("Ret"), "فشل تنزيل المقطع: ${describeRet(js.optInt("Ret"))}")
                    }
                }
            }
        } finally {
            ka.cancel()
            runCatching { sendPacket(MSG_PLAYBACK_START, body("DownloadStop").toString()) }
            out.flush()
        }
    }

    /** EXPERIMENTAL: change the device password over DVRIP (msg 1488, as used by python-dvr). */
    fun changePassword(user: String, oldPass: String, newPass: String) {
        val r = request(
            MSG_CHANGE_PASSWORD, JSONObject()
                .put("EncryptType", "MD5")
                .put("NewPassWord", SofiaHash.hash(newPass))
                .put("PassWord", SofiaHash.hash(oldPass))
                .put("SessionID", sid)
                .put("UserName", user)
        )
        checkRet(r, "تغيير كلمة المرور")
    }

    override fun close() {
        runCatching { socket?.close() }
        socket = null
    }

    // ---------------------------------------------------------------- low level

    private fun startKeepAlive(): Timer {
        val period = (aliveIntervalSec * 1000L / 2).coerceAtLeast(3000L)
        return Timer("dvrip-keepalive", true).also {
            it.schedule(timerTask { runCatching { keepAlive() } }, period, period)
        }
    }

    private fun sendPacket(msgId: Int, json: String) {
        val payload = json.toByteArray(Charsets.UTF_8) + byteArrayOf(0x0a, 0x00)
        synchronized(writeLock) {
            val bb = ByteBuffer.allocate(20 + payload.size).order(ByteOrder.LITTLE_ENDIAN)
            bb.put(0xFF.toByte()).put(0).put(0).put(0)
            bb.putInt(session)
            bb.putInt(seq++)
            bb.put(0).put(0)
            bb.putShort(msgId.toShort())
            bb.putInt(payload.size)
            bb.put(payload)
            output.write(bb.array())
            output.flush()
        }
    }

    private class Packet(val msgId: Int, val data: ByteArray)

    private fun readPacket(): Packet {
        val h = ByteArray(20)
        input.readFully(h)
        val bb = ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN)
        if ((bb.get().toInt() and 0xFF) != 0xFF) throw IOException("ترويسة DVRIP غير صالحة")
        bb.position(14)
        val msg = bb.short.toInt() and 0xFFFF
        val len = bb.int
        if (len < 0 || len > 16 * 1024 * 1024) throw IOException("طول حزمة غير صالح: $len")
        val d = ByteArray(len)
        input.readFully(d)
        return Packet(msg, d)
    }

    private fun request(msgId: Int, obj: JSONObject): JSONObject {
        sendPacket(msgId, obj.toString())
        repeat(64) {
            val p = readPacket()
            parseJson(p.data)?.let { return it }
        }
        throw IOException("لم يصل رد JSON من الكاميرا")
    }

    private fun parseJson(d: ByteArray): JSONObject? {
        var end = d.size
        while (end > 0 && (d[end - 1].toInt() == 0 || d[end - 1].toInt() == 0x0a)) end--
        if (end == 0 || d[0] != '{'.code.toByte()) return null
        return try {
            JSONObject(String(d, 0, end, Charsets.UTF_8))
        } catch (e: JSONException) {
            null
        }
    }

    private fun checkRet(r: JSONObject, op: String) {
        val ret = r.optInt("Ret", -1)
        if (ret !in OK) throw DvripException(ret, "$op: ${describeRet(ret)}")
    }

    companion object {
        const val MSG_LOGIN = 1000
        const val MSG_KEEPALIVE = 1006
        const val MSG_SYSINFO = 1020
        const val MSG_CONFIG_SET = 1040
        const val MSG_CONFIG_GET = 1042
        const val MSG_PTZ_CONTROL = 1400
        const val MSG_MONITOR_START = 1410
        const val MSG_MONITOR_DATA = 1412
        const val MSG_MONITOR_CLAIM = 1413
        const val MSG_PLAYBACK_START = 1420
        const val MSG_PLAYBACK_CLAIM = 1424
        const val MSG_PLAYBACK_DATA = 1426
        const val MSG_FILE_QUERY = 1440
        const val MSG_TIME_SET = 1450
        const val MSG_TIME_QUERY = 1452
        const val MSG_STORAGE_MANAGER = 1460
        const val MSG_CHANGE_PASSWORD = 1488
        val OK = setOf(100, 515)
        val FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.US)

        val AUTH_ERRORS = setOf(106, 203, 205, 206)

        fun describeRet(code: Int): String = when (code) {
            100 -> "تم"
            101 -> "خطأ غير معروف"
            102 -> "إصدار غير مدعوم"
            103 -> "طلب غير مسموح"
            104 -> "المستخدم مسجّل دخول بالفعل"
            105 -> "المستخدم غير مسجّل دخول"
            106, 203 -> "اسم المستخدم أو كلمة المرور غير صحيحة"
            107 -> "لا توجد صلاحية"
            108 -> "انتهت المهلة"
            109 -> "فشل البحث"
            205 -> "رفض الدخول (رمز 205: بيانات غير مطابقة أو قفل مؤقت للـ IP/الحساب)"
            206 -> "الحساب مقفل مؤقتًا بعد محاولات خاطئة"
            -1 -> "رد غير مفهوم"
            else -> "رمز $code"
        }

        private fun parseSession(s: String): Int =
            s.removePrefix("0x").removePrefix("0X").toLongOrNull(16)?.toInt() ?: 0

        private fun parseHexOrDec(s: String): Long =
            if (s.startsWith("0x", true)) s.substring(2).toLongOrNull(16) ?: 0 else s.toLongOrNull() ?: 0
    }
}

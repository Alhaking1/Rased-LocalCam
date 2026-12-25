package com.localcam.viewer.net

import com.localcam.viewer.data.Camera
import com.localcam.viewer.dvrip.DvripClient
import com.localcam.viewer.dvrip.DvripException
import com.localcam.viewer.security.LanGuard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

enum class Verdict(val title: String) {
    RTSP_OK("✓ يوجد بث RTSP قياسي يعمل"),
    DVRIP_ONLY("لا يوجد بث قياسي — متاح البروتوكول المحلي DVRIP فقط"),
    AUTH_FAILED("الكاميرا تستجيب لكن بيانات الدخول مرفوضة"),
    NO_STANDARD_STREAM("لا يوجد بث قياسي مفتوح"),
    UNREACHABLE("الكاميرا غير قابلة للوصول على الشبكة المحلية"),
}

data class DiagnosticReport(
    val ip: String?,
    val ports: Map<Int, Boolean>,
    val rtspResults: List<RtspResult>,
    val onvifInfo: String?,
    val onvifUri: String?,
    val dvripOk: Boolean,
    val dvripInfo: String?,
    val warnings: List<String>,
    val verdict: Verdict,
    val recommendation: String,
) {
    val workingRtsp get() = rtspResults.filter { it.ok }.map { it.url }.distinct()
}

object Diagnostics {

    suspend fun run(cam: Camera, progress: suspend (String) -> Unit): DiagnosticReport = withContext(Dispatchers.IO) {
        val addr = try {
            LanGuard.resolveLan(cam.host)
        } catch (e: Exception) {
            progress("✗ ${e.message}")
            return@withContext report(null, emptyMap(), emptyList(), null, null, false, e.message, emptyList(), Verdict.UNREACHABLE)
        }
        val ip = addr.hostAddress!!
        progress("فحص المنافذ على $ip …")
        val ports = PortScanner.scan(addr, KnownPorts.ALL + cam.rtspPort + cam.onvifPort + cam.dvripPort, 900)
        val open = ports.filterValues { it }.keys.sorted()
        progress(if (open.isEmpty()) "لا توجد منافذ مفتوحة" else "المنافذ المفتوحة: " + open.joinToString { "$it (${KnownPorts.label(it)})" })

        val warnings = mutableListOf<String>()
        if (ports[23] == true) warnings += "منفذ Telnet (23) مفتوح — خطر أمني كبير؛ اعزل الكاميرا وامنع وصولها للإنترنت."
        if (ports[9530] == true) warnings += "منفذ تصحيح Xiongmai (9530) مفتوح — قد يسمح بتفعيل Telnet؛ اعزل الكاميرا."
        if (cam.password.isEmpty()) warnings += "كلمة المرور فارغة (افتراضي XM). غيّرها من شاشة «تغيير كلمة المرور» أو من الكاميرا."
        if (ports[6668] == true) warnings += "منفذ Tuya (6668) مفتوح — الجهاز قد يتواصل مع سحابة؛ امنع الإنترنت عنه من الراوتر."

        // ---- RTSP
        val rtsp = mutableListOf<RtspResult>()
        val camForIp = cam.copy(host = ip)
        if (ports[cam.rtspPort] == true) {
            val cands = buildList {
                if (cam.rtspUrl.isNotBlank()) add(StreamCandidates.expand(cam.rtspUrl, camForIp))
                addAll(StreamCandidates.candidates(cam, ip))
            }.distinct()
            for (u in cands) {
                progress("RTSP DESCRIBE ${StreamCandidates.mask(u, cam.password)}")
                val r = RtspProbe.describe(u, cam.username, cam.password)
                rtsp += r
                progress("   → ${r.info}")
                if (rtsp.count { it.ok } >= 2) break
            }
        } else progress("منفذ RTSP ${cam.rtspPort} مغلق")

        // ---- ONVIF
        var onvifInfo: String? = null
        var onvifUri: String? = null
        for (p in listOf(cam.onvifPort, 8899, 80, 8080, 8000).distinct().filter { ports[it] == true }) {
            try {
                progress("ONVIF على المنفذ $p …")
                val oc = OnvifClient(ip, p, cam.username, cam.password)
                oc.syncClock()
                onvifInfo = runCatching { oc.deviceInformation() }.getOrNull()
                onvifUri = oc.firstStreamUri()
                progress("   → ONVIF: ${onvifInfo ?: "-"} | ${onvifUri?.let { StreamCandidates.mask(it, cam.password) } ?: "لا يوجد رابط"}")
                onvifUri?.let { u ->
                    val r = RtspProbe.describe(u, cam.username, cam.password)
                    rtsp += r
                    progress("   → اختبار رابط ONVIF: ${r.info}")
                }
                break
            } catch (e: Exception) {
                progress("   → ONVIF غير متاح على $p: ${e.message}")
            }
        }

        // ---- DVRIP (Xiongmai local protocol)
        var dvripOk = false
        var dvripInfo: String? = null
        var authFailed = rtsp.any { it.status == 401 }
        if (ports[cam.dvripPort] == true) {
            progress("DVRIP: تسجيل الدخول على ${cam.dvripPort} …")
            try {
                DvripClient(ip, cam.dvripPort).use { c ->
                    c.connect(); c.login(cam.username, cam.password)
                    val si = c.systemInfo()
                    val serial = si.optString("SerialNo")
                    val maskedSerial = if (serial.length > 6) serial.take(4) + "****" + serial.takeLast(2) else serial
                    dvripInfo = listOfNotNull(
                        si.optString("HardWare").takeIf { it.isNotEmpty() }?.let { "الطراز: $it" },
                        si.optString("SoftWareVersion").takeIf { it.isNotEmpty() }?.let { "الفيرموير: $it" },
                        si.optString("BuildTime").takeIf { it.isNotEmpty() }?.let { "البناء: $it" },
                        maskedSerial.takeIf { it.isNotEmpty() }?.let { "SN: $it" },
                    ).joinToString("\n")
                    dvripOk = true
                }
                progress("   → DVRIP يعمل ✓")
            } catch (e: DvripException) {
                dvripInfo = e.message
                if (e.code in DvripClient.AUTH_ERRORS) authFailed = true
                progress("   → DVRIP: ${e.message}")
            } catch (e: Exception) {
                dvripInfo = "فشل: ${e.javaClass.simpleName}"
                progress("   → DVRIP فشل: ${e.javaClass.simpleName}")
            }
        }

        val verdict = when {
            rtsp.any { it.ok } -> Verdict.RTSP_OK
            dvripOk -> Verdict.DVRIP_ONLY
            authFailed -> Verdict.AUTH_FAILED
            open.isEmpty() && !runCatching { addr.isReachable(1500) }.getOrDefault(false) -> Verdict.UNREACHABLE
            else -> Verdict.NO_STANDARD_STREAM
        }
        report(ip, ports, rtsp, onvifInfo, onvifUri, dvripOk, dvripInfo, warnings, verdict)
    }

    private fun report(
        ip: String?, ports: Map<Int, Boolean>, rtsp: List<RtspResult>, onvifInfo: String?, onvifUri: String?,
        dvripOk: Boolean, dvripInfo: String?, warnings: List<String>, verdict: Verdict,
    ) = DiagnosticReport(ip, ports, rtsp, onvifInfo, onvifUri, dvripOk, dvripInfo, warnings, verdict, recommendation(verdict, ip))

    fun recommendation(v: Verdict, ip: String?): String {
        val h = ip ?: "IP_الكاميرا"
        return when (v) {
            Verdict.RTSP_OK ->
                "اعتمد الرابط العامل من القائمة أدناه. سيُحفظ كقالب ({pass}) دون كلمة المرور نصيًا."
            Verdict.DVRIP_ONLY ->
                "لا يوجد RTSP/ONVIF مفتوح، لكن التطبيق يستطيع العرض المباشر وتصفح وتنزيل تسجيلات بطاقة SD " +
                    "عبر البروتوكول المحلي DVRIP (34567) — اضغط «اعتماد DVRIP».\n\n" +
                    "للحصول على بث قياسي (RTSP) لأي مشغل أو NVR: شغّل go2rtc على حاسوب/Raspberry Pi في نفس الشبكة المعزولة:\n" +
                    "streams:\n  cam1: dvrip://admin:PASSWORD@$h:34567?channel=0&subtype=0\n" +
                    "ثم استخدم في التطبيق الرابط: rtsp://IP_الوسيط:8554/cam1"
            Verdict.AUTH_FAILED ->
                "الكاميرا تعمل لكن اسم المستخدم/كلمة المرور خطأ. افتراضي Xiongmai: admin بكلمة مرور فارغة. " +
                    "تنبيه: محاولات خاطئة متكررة قد تقفل الحساب مؤقتًا (رمز 206)."
            Verdict.NO_STANDARD_STREAM ->
                "لا يوجد بث قياسي مفتوح (لا RTSP ولا ONVIF ولا DVRIP).\n" +
                    "• تأكد أن الكاميرا ليست في وضع «سحابي فقط» (بعض الفيرموير يغلق المنافذ المحلية).\n" +
                    "• جرّب تفعيل RTSP/ONVIF من إعدادات الكاميرا إن وُجدت، أو عبر ترقية فيرموير رسمية من المصنع.\n" +
                    "• بديل: NVR يدعم بروتوكول Xiongmai (XMEye) أو go2rtc كوسيط، ويعيد نشر البث عبر RTSP/ONVIF."
            Verdict.UNREACHABLE ->
                "تحقق من: نفس الشبكة الفرعية، تعطيل «عزل العملاء/AP Isolation» في الراوتر بين الهاتف والكاميرا، " +
                    "وأن العنوان صحيح (راجع قائمة DHCP في الراوتر). إن كانت الكاميرا في وضع AP اتصل بشبكتها مباشرة."
        }
    }
}

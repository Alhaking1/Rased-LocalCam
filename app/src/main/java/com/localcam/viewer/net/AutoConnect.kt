package com.localcam.viewer.net

import com.localcam.viewer.data.Camera
import com.localcam.viewer.data.CameraRepository
import com.localcam.viewer.data.EventLog
import com.localcam.viewer.data.StreamMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Zero-form automatic onboarding: given a discovered LAN IP and open ports, probes RTSP
 * first (falling back to DVRIP), saves the camera to SQLite, and returns its ID for live view.
 */
object AutoConnect {
    suspend fun setupAndSave(
        host: String,
        openPorts: List<Int>,
        repo: CameraRepository,
        events: EventLog,
    ): Long = withContext(Dispatchers.IO) {
        val all = repo.list()
        val existing = all.firstOrNull { it.host == host }
        var cam = existing ?: Camera(
            name = "كاميرا ${all.size + 1}",
            host = host,
            username = "admin",
            password = "",
            rtspPort = if (554 in openPorts) 554 else if (8554 in openPorts) 8554 else 554,
            onvifPort = if (8899 in openPorts) 8899 else 80,
            dvripPort = if (34567 in openPorts) 34567 else 34567,
            mode = StreamMode.AUTO,
        )

        var resolved = false
        if (cam.rtspPort in openPorts || openPorts.isEmpty()) {
            for (u in StreamCandidates.candidates(cam, host)) {
                val r = RtspProbe.describe(u, cam.username, cam.password, timeoutMs = 2500)
                if (r.ok) {
                    cam = cam.copy(
                        rtspUrl = StreamCandidates.templatize(u, cam),
                        mode = StreamMode.RTSP,
                    )
                    resolved = true
                    events.log(null, "INFO", "AUTO", "تم اكتشاف بث RTSP تلقائيًا على $host")
                    break
                }
            }
        }
        if (!resolved && KnownPorts.DVRIP in openPorts) {
            cam = cam.copy(mode = StreamMode.DVRIP)
            events.log(null, "INFO", "AUTO", "تم اعتماد DVRIP تلقائيًا على $host")
        }

        repo.save(cam)
    }
}

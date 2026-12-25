package com.localcam.viewer.data

enum class StreamMode(val label: String) {
    AUTO("تلقائي"),
    RTSP("RTSP قياسي"),
    DVRIP("DVRIP محلي (34567)")
}

/** Password is held decrypted only in memory; it is stored encrypted (Keystore) in SQLite. */
data class Camera(
    val id: Long = 0,
    val name: String = "X3-WE20",
    val host: String = "",
    val rtspPort: Int = 554,
    /** Optional manually-confirmed RTSP URL. May contain {host} {user} {pass} placeholders. */
    val rtspUrl: String = "",
    val onvifPort: Int = 8899,
    val dvripPort: Int = 34567,
    val username: String = "admin",
    val password: String = "",
    val mode: StreamMode = StreamMode.AUTO,
    val channel: Int = 0,
)

data class EventEntry(
    val id: Long,
    val cameraId: Long?,
    val ts: Long,
    val level: String,
    val type: String,
    val message: String,
)

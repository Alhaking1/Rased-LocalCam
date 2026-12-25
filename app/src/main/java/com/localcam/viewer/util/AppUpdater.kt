package com.localcam.viewer.util

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

data class UpdateInfo(
    val version: String,
    val apkUrl: String,
    val notes: String,
)

/**
 * Checks GitHub Releases (ONLY api.github.com / github.com — completely separate from
 * LanGuard, which keeps all camera traffic 100% LAN-only).
 */
object AppUpdater {
    private const val LATEST_API = "https://api.github.com/repos/Alhaking1/Rased-LocalCam/releases/latest"
    private const val PERMANENT_APK = "https://github.com/Alhaking1/Rased-LocalCam/releases/latest/download/Rased.apk"

    suspend fun checkForUpdate(ctx: Context): UpdateInfo? = withContext(Dispatchers.IO) {
        runCatching {
            val current = ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "0.0.0"
            val conn = (URL(LATEST_API).openConnection() as HttpURLConnection).apply {
                connectTimeout = 5000
                readTimeout = 5000
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "Rased-Android/$current")
            }
            try {
                if (conn.responseCode != 200) return@runCatching null
                val json = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
                val tag = json.optString("tag_name").removePrefix("v").trim()
                if (tag.isEmpty() || !isNewer(tag, current)) return@runCatching null
                val assets = json.optJSONArray("assets")
                var apkUrl = PERMANENT_APK
                if (assets != null) {
                    for (i in 0 until assets.length()) {
                        val a = assets.optJSONObject(i) ?: continue
                        val name = a.optString("name")
                        if (name.equals("Rased.apk", true) || name.endsWith(".apk", true)) {
                            apkUrl = a.optString("browser_download_url", PERMANENT_APK)
                            if (name.equals("Rased.apk", true)) break
                        }
                    }
                }
                UpdateInfo(tag, apkUrl, json.optString("body").take(240).trim())
            } finally {
                conn.disconnect()
            }
        }.getOrNull()
    }

    suspend fun downloadAndInstall(
        ctx: Context,
        info: UpdateInfo,
        onProgress: (Float) -> Unit,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val dir = File(ctx.cacheDir, "updates").apply { mkdirs() }
            val outFile = File(dir, "Rased.apk")
            var urlStr = info.apkUrl
            var conn: HttpURLConnection
            var redirects = 0
            while (true) {
                conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 8000
                    readTimeout = 20000
                    instanceFollowRedirects = false
                    setRequestProperty("User-Agent", "Rased-Android")
                }
                val code = conn.responseCode
                if (code in 301..308 && redirects < 5) {
                    val loc = conn.getHeaderField("Location") ?: error("تحويل غير صالح")
                    conn.disconnect()
                    urlStr = loc
                    redirects++
                    continue
                }
                if (code != 200) {
                    conn.disconnect()
                    error("HTTP $code")
                }
                break
            }
            try {
                val total = conn.contentLengthLong.coerceAtLeast(1L)
                conn.inputStream.use { ins ->
                    FileOutputStream(outFile).use { out ->
                        val buf = ByteArray(16 * 1024)
                        var readTotal = 0L
                        var lastUi = 0L
                        while (true) {
                            val n = ins.read(buf)
                            if (n <= 0) break
                            out.write(buf, 0, n)
                            readTotal += n
                            if (readTotal - lastUi > 128 * 1024) {
                                lastUi = readTotal
                                withContext(Dispatchers.Main) {
                                    onProgress((readTotal.toFloat() / total).coerceIn(0f, 1f))
                                }
                            }
                        }
                    }
                }
                withContext(Dispatchers.Main) {
                    onProgress(1f)
                    val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", outFile)
                    val intent = Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(uri, "application/vnd.android.package-archive")
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    ctx.startActivity(intent)
                }
            } finally {
                conn.disconnect()
            }
        }
    }

    private fun isNewer(remote: String, current: String): Boolean {
        val r = remote.split('.').map { it.toIntOrNull() ?: 0 }
        val c = current.split('.').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(r.size, c.size)) {
            val rv = r.getOrElse(i) { 0 }
            val cv = c.getOrElse(i) { 0 }
            if (rv != cv) return rv > cv
        }
        return false
    }
}

package com.localcam.viewer.util

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat

/** Local-only notifications for SD card faults or camera alerts (zero cloud). */
object LocalNotifier {
    private const val CHANNEL_ID = "rased_alerts"
    private var lastAlertMs = 0L

    fun ensureChannel(ctx: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL_ID, "تنبيهات راصد", NotificationManager.IMPORTANCE_DEFAULT)
                )
            }
        }
    }

    fun alertSdIssue(ctx: Context, title: String, text: String) {
        val now = System.currentTimeMillis()
        if (now - lastAlertMs < 10 * 60 * 1000L) return // avoid spamming
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        ensureChannel(ctx)
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        val n = NotificationCompat.Builder(ctx, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setContentTitle(title)
            .setContentText(text)
            .setAutoCancel(true)
            .build()
        nm.notify(1001, n)
        lastAlertMs = now
    }
}

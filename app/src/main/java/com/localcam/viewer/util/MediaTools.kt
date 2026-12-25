package com.localcam.viewer.util

import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.view.PixelCopy
import android.view.View

/** Snapshot capture to Gallery (Pictures/Rased) and native Android share sheet helpers. */
object MediaTools {

    fun captureScreenSnapshot(activity: Activity, targetView: View, name: String, onDone: (Uri?) -> Unit) {
        val w = targetView.width
        val h = targetView.height
        if (w <= 0 || h <= 0) {
            onDone(null)
            return
        }
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val loc = IntArray(2)
        targetView.getLocationInWindow(loc)
        val rect = android.graphics.Rect(loc[0], loc[1], loc[0] + w, loc[1] + h)
        try {
            PixelCopy.request(
                activity.window,
                rect,
                bmp,
                { code ->
                    if (code == PixelCopy.SUCCESS) {
                        val uri = runCatching { saveBitmapToGallery(activity, bmp, name) }.getOrNull()
                        onDone(uri)
                    } else {
                        onDone(null)
                    }
                },
                Handler(Looper.getMainLooper()),
            )
        } catch (_: Exception) {
            onDone(null)
        }
    }

    fun saveBitmapToGallery(ctx: Context, bmp: Bitmap, name: String): Uri {
        val fileName = "${name}_${System.currentTimeMillis()}.jpg"
        val cv = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Rased")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
        }
        val resolver = ctx.contentResolver
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv)
            ?: throw IllegalStateException("تعذر حفظ الصورة")
        resolver.openOutputStream(uri)?.use { out ->
            bmp.compress(Bitmap.CompressFormat.JPEG, 92, out)
        } ?: throw IllegalStateException("تعذر الكتابة إلى المعرض")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
        }
        return uri
    }

    fun shareUri(ctx: Context, uri: Uri, mime: String, title: String = "مشاركة") {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        ctx.startActivity(Intent.createChooser(intent, title))
    }
}

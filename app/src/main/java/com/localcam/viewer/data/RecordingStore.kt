package com.localcam.viewer.data

import android.content.Context
import com.localcam.viewer.dvrip.RecordFile
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream

/** Downloaded SD-card recordings, kept in app-private external storage (not shared, not uploaded). */
object RecordingStore {
    private val supportedExt = listOf(".h264", ".264", ".dav")

    fun dir(ctx: Context): File =
        (ctx.getExternalFilesDir("recordings") ?: File(ctx.filesDir, "recordings")).apply { mkdirs() }

    private fun base(camId: Long, rec: RecordFile): String {
        val stamp = rec.begin.replace(Regex("[^0-9]"), "")
        val name = rec.fileName.substringAfterLast('/').substringBeforeLast('.')
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
        return "cam${camId}_${stamp}_$name"
    }

    fun finalFile(dir: File, camId: Long, rec: RecordFile) = File(dir, base(camId, rec) + ".h264")
    fun partFile(dir: File, camId: Long, rec: RecordFile) = File(dir, base(camId, rec) + ".part")

    /** Copies an offline recording (e.g. pulled directly from the SD card) into local storage. */
    fun importFile(dir: File, camId: Long, originalName: String, input: InputStream): File {
        val ext = supportedExt.firstOrNull { originalName.endsWith(it, true) } ?: ".h264"
        val clean = originalName.substringBeforeLast('.').replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { "imported" }
        val target = File(dir, "cam${camId}_imp_${System.currentTimeMillis()}_$clean$ext")
        FileOutputStream(target).use { out -> input.copyTo(out) }
        return target
    }

    fun list(dir: File, camId: Long): List<File> =
        dir.listFiles { f ->
            f.name.startsWith("cam${camId}_") && supportedExt.any { f.name.endsWith(it, true) }
        }?.sortedByDescending { it.name } ?: emptyList()
}

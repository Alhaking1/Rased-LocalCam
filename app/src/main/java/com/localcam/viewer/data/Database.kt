package com.localcam.viewer.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.localcam.viewer.security.CredentialVault
import java.util.concurrent.Executors

class AppDatabase(ctx: Context) : SQLiteOpenHelper(ctx, "localcam.db", null, 1) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE cameras(
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                name TEXT NOT NULL,
                host TEXT NOT NULL,
                rtsp_port INTEGER NOT NULL DEFAULT 554,
                rtsp_url TEXT NOT NULL DEFAULT '',
                onvif_port INTEGER NOT NULL DEFAULT 8899,
                dvrip_port INTEGER NOT NULL DEFAULT 34567,
                username TEXT NOT NULL DEFAULT 'admin',
                password_enc TEXT NOT NULL DEFAULT '',
                mode TEXT NOT NULL DEFAULT 'AUTO',
                channel INTEGER NOT NULL DEFAULT 0,
                created_at INTEGER NOT NULL)"""
        )
        db.execSQL(
            """CREATE TABLE events(
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                camera_id INTEGER,
                ts INTEGER NOT NULL,
                level TEXT NOT NULL,
                type TEXT NOT NULL,
                message TEXT NOT NULL)"""
        )
        db.execSQL("CREATE INDEX idx_events_ts ON events(ts DESC)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
}

class CameraRepository(private val db: AppDatabase, private val vault: CredentialVault) {

    fun list(): List<Camera> =
        db.readableDatabase.rawQuery("SELECT * FROM cameras ORDER BY name", null).use { c ->
            buildList { while (c.moveToNext()) add(read(c)) }
        }

    fun get(id: Long): Camera? =
        db.readableDatabase.rawQuery("SELECT * FROM cameras WHERE id=?", arrayOf(id.toString())).use { c ->
            if (c.moveToFirst()) read(c) else null
        }

    fun save(cam: Camera): Long {
        val v = ContentValues().apply {
            put("name", cam.name)
            put("host", cam.host.trim())
            put("rtsp_port", cam.rtspPort)
            put("rtsp_url", cam.rtspUrl.trim())
            put("onvif_port", cam.onvifPort)
            put("dvrip_port", cam.dvripPort)
            put("username", cam.username)
            put("password_enc", vault.encrypt(cam.password))
            put("mode", cam.mode.name)
            put("channel", cam.channel)
        }
        val w = db.writableDatabase
        return if (cam.id == 0L) {
            v.put("created_at", System.currentTimeMillis())
            w.insertOrThrow("cameras", null, v)
        } else {
            w.update("cameras", v, "id=?", arrayOf(cam.id.toString()))
            cam.id
        }
    }

    fun delete(id: Long) {
        db.writableDatabase.delete("cameras", "id=?", arrayOf(id.toString()))
    }

    private fun read(c: Cursor): Camera {
        fun s(n: String) = c.getString(c.getColumnIndexOrThrow(n))
        fun i(n: String) = c.getInt(c.getColumnIndexOrThrow(n))
        val pw = try {
            vault.decrypt(s("password_enc"))
        } catch (e: Exception) {
            "" // key invalidated (e.g. device reset) -> user must re-enter
        }
        return Camera(
            id = c.getLong(c.getColumnIndexOrThrow("id")),
            name = s("name"),
            host = s("host"),
            rtspPort = i("rtsp_port"),
            rtspUrl = s("rtsp_url"),
            onvifPort = i("onvif_port"),
            dvripPort = i("dvrip_port"),
            username = s("username"),
            password = pw,
            mode = runCatching { StreamMode.valueOf(s("mode")) }.getOrDefault(StreamMode.AUTO),
            channel = i("channel"),
        )
    }
}

/** Local audit log (connections, failures, downloads, diagnostics). Never stores passwords. */
class EventLog(private val db: AppDatabase) {
    private val exec = Executors.newSingleThreadExecutor()
    private var inserts = 0

    fun log(cameraId: Long?, level: String, type: String, message: String) {
        val ts = System.currentTimeMillis()
        exec.execute {
            runCatching {
                val w = db.writableDatabase
                w.insert("events", null, ContentValues().apply {
                    if (cameraId != null) put("camera_id", cameraId) else putNull("camera_id")
                    put("ts", ts); put("level", level); put("type", type); put("message", message.take(1000))
                })
                if (++inserts % 100 == 0) {
                    w.execSQL("DELETE FROM events WHERE id NOT IN (SELECT id FROM events ORDER BY id DESC LIMIT 3000)")
                }
            }
        }
    }

    fun recent(limit: Int = 500): List<EventEntry> =
        db.readableDatabase.rawQuery("SELECT * FROM events ORDER BY id DESC LIMIT $limit", null).use { c ->
            buildList {
                while (c.moveToNext()) {
                    val camIdx = c.getColumnIndexOrThrow("camera_id")
                    add(
                        EventEntry(
                            id = c.getLong(c.getColumnIndexOrThrow("id")),
                            cameraId = if (c.isNull(camIdx)) null else c.getLong(camIdx),
                            ts = c.getLong(c.getColumnIndexOrThrow("ts")),
                            level = c.getString(c.getColumnIndexOrThrow("level")),
                            type = c.getString(c.getColumnIndexOrThrow("type")),
                            message = c.getString(c.getColumnIndexOrThrow("message")),
                        )
                    )
                }
            }
        }

    fun clear() {
        db.writableDatabase.delete("events", null, null)
    }
}

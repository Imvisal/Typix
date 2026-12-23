package app.typix

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore

/**
 * Optional (Settings > Clipboard > Screenshot suggestion, off by default): offers a screenshot you just took on the Paste chip.
 * A screenshot is not put on the clipboard by Android, so this looks at the newest "Screenshot..." picture in the gallery.
 * Needs the photo permission; nothing else in your gallery is read, and nothing leaves the phone.
 */
object ShotWatcher {
    private var obs: ContentObserver? = null
    private var lastId = -1L

    fun hasPermission(c: Context): Boolean =
        c.checkSelfPermission(if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

    fun enabled(c: Context) = Prefs.bool(c, "shotchip", false) && hasPermission(c)

    /** Watch the gallery while the keyboard service runs, so a screenshot taken with the keyboard open shows up at once. */
    fun start(c: Context) {
        if (obs != null) return
        val app = c.applicationContext
        if (!enabled(app)) return
        val o = object : ContentObserver(Handler(Looper.getMainLooper())) { override fun onChange(selfChange: Boolean) { check(app) } }
        app.contentResolver.registerContentObserver(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true, o)
        obs = o
    }

    fun stop(c: Context) {
        obs?.let { c.applicationContext.contentResolver.unregisterContentObserver(it) }
        obs = null
    }

    /** Is there a screenshot from the last 10 minutes? If so, put it on the chip. Runs in the background. */
    fun check(c: Context) {
        val app = c.applicationContext
        if (!enabled(app) || !Prefs.bool(app, "pastechip", true)) return
        Thread {
            try {
                val img = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                val proj = arrayOf(
                    MediaStore.Images.Media._ID, MediaStore.Images.Media.DISPLAY_NAME, MediaStore.Images.Media.MIME_TYPE, MediaStore.Images.Media.DATE_ADDED,
                    if (Build.VERSION.SDK_INT >= 29) MediaStore.Images.Media.RELATIVE_PATH else MediaStore.Images.Media.DATA
                )
                val since = (System.currentTimeMillis() / 1000 - 600).toString()
                app.contentResolver.query(img, proj, "${MediaStore.Images.Media.DATE_ADDED} >= ?", arrayOf(since), "${MediaStore.Images.Media.DATE_ADDED} DESC")?.use { cur ->
                    while (cur.moveToNext()) {
                        val id = cur.getLong(0)
                        val name = cur.getString(1) ?: ""
                        val mime = cur.getString(2) ?: "image/png"
                        val added = cur.getLong(3)
                        val path = cur.getString(4) ?: ""
                        if (!(name + " " + path).contains("screenshot", ignoreCase = true)) continue
                        if (id != lastId) {
                            val now = System.currentTimeMillis()
                            val t = if (now - added * 1000 < 60_000) now else added * 1000     // just taken: it is the newest thing there is
                            if (ClipStore.addShot(app, ContentUris.withAppendedId(img, id), mime, t)) lastId = id
                        }
                        break
                    }
                }
            } catch (e: Exception) { }
        }.apply { priority = Thread.MIN_PRIORITY; start() }
    }
}

package app.typix

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.FileProvider
import java.io.File

/**
 * Clipboard history. Recent text lives in memory only; pins are saved in app-private storage.
 * Copied pictures are kept as private files in the app cache (last 12, never backed up). Sensitive clips are skipped.
 */
object ClipStore {
    private val recent = ArrayDeque<String>()
    private var ctx: Context? = null
    private var cm: ClipboardManager? = null
    private val main = Handler(Looper.getMainLooper())
    private val listener = ClipboardManager.OnPrimaryClipChangedListener { read() }

    /** The newest copy (text, or a picture / screenshot) for the "Paste" chip. Kept in memory only. */
    class Clip(val time: Long, val text: String?, val uri: Uri?, val mime: String?) {
        @Volatile var used = false          // dismissed with the little cross
        @Volatile var opensLeft = 1         // how many more times the keyboard may be opened with this copy still on the chip
        @Volatile var shown = inSession     // may the chip show in the keyboard session that is open now?
        @Volatile var file: File? = null    // our own private copy of the picture, when there is one
    }
    @Volatile
    var latest: Clip? = null
        private set
    /** Called (on the main thread) when the chip's clip changed. */
    var onChange: (() -> Unit)? = null
    const val CHIP_MS = 10 * 60_000L
    private const val MAX_PICS = 12
    private const val MAX_PIC_BYTES = 12L * 1024 * 1024
    private var selfSetAt = 0L
    private val saved = HashMap<String, File>()

    fun start(c: Context) {
        stop(); ctx = c.applicationContext
        cm = ctx!!.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm!!.addPrimaryClipChangedListener(listener)
    }
    fun stop() { cm?.removePrimaryClipChangedListener(listener); cm = null }

    /** The copy that the Paste chip should offer right now, or null (nothing new, dismissed, too old, or the chip is switched off). */
    fun fresh(c: Context): Clip? {
        val l = latest ?: return null
        if (l.used || !l.shown || System.currentTimeMillis() - l.time >= CHIP_MS) return null
        return if (Prefs.bool(c, "pastechip", true)) l else null
    }
    fun consume() { latest?.used = true }
    /** A text offered to the chip without being on the clipboard (a code read from a message). Kept in memory only. */
    fun offerText(t: String) { latest = Clip(System.currentTimeMillis(), t, null, null); fire() }

    /**
     * Keyboard sessions (open ... close). A copy made while the keyboard is open shows now and once more on the next open;
     * a copy made while it was closed shows on the first open only.
     */
    @Volatile var inSession = false
        private set
    fun openSession() {
        if (inSession) return
        sync()                                   // something copied while the keyboard was closed becomes the chip's copy now (not shown yet)
        inSession = true
        latest?.let { if (it.opensLeft > 0) { it.opensLeft--; it.shown = true } else it.shown = false }
    }
    fun closeSession() { inSession = false }
    private fun fire() { main.post { onChange?.invoke() } }

    /** Clip timestamp -> wall clock (it is epoch-based on some phones and boot-based on others). */
    private fun wallOf(ts: Long): Long {
        val now = System.currentTimeMillis()
        if (ts <= 0) return now
        if (Math.abs(now - ts) < 7L * 86_400_000L) return ts.coerceAtMost(now)
        return (now - (SystemClock.elapsedRealtime() - ts)).coerceAtMost(now)
    }

    // Which copy was already taken into the chip (compared as-is, so it does not matter how the timestamp is counted).
    private var seenRaw = Long.MIN_VALUE
    private var seenSig = ""
    private fun sigOf(clip: ClipData): String {
        val x = clip.getItemAt(0)
        val v = x.uri?.toString() ?: x.text?.toString() ?: ""
        return v.length.toString() + ":" + v.hashCode()
    }
    private fun rawStamp(clip: ClipData): Long = if (Build.VERSION.SDK_INT >= 26) (clip.description?.timestamp ?: 0L) else 0L

    /** Keyboard opened: pick up whatever is on the clipboard now (copied while the keyboard was not running, or before it started). */
    fun sync() {
        val clip = try { cm?.primaryClip } catch (e: Exception) { null } ?: return
        if (clip.itemCount == 0) return
        if (rawStamp(clip) == seenRaw && sigOf(clip) == seenSig) return      // the same copy as before: nothing new
        read()
    }

    private fun read() {
        val c = ctx ?: return
        val clip = cm?.primaryClip ?: return
        if (clip.itemCount == 0) return
        val rawTs = rawStamp(clip); val sig = sigOf(clip)
        if (rawTs == seenRaw && sig == seenSig) return              // already taken
        seenRaw = rawTs; seenSig = sig
        if (System.currentTimeMillis() - selfSetAt < 1500) return   // we put a picture on the clipboard ourselves (pasting from the panel)
        if (clip.description?.extras?.getBoolean("android.content.extra.IS_SENSITIVE") == true) { latest = null; fire(); return }
        val stamp = wallOf(rawTs)
        val item = clip.getItemAt(0) ?: return
        val u = item.uri
        val image = imageMime(c, clip, item)
        val raw = if (image == null) item.coerceToText(c)?.toString() else null      // a picture is a link, never typed as text

        if (Prefs.bool(c, "pastechip", true)) {
            latest = when {
                image != null && u != null -> Clip(stamp, null, u, image)
                !raw.isNullOrBlank() && raw.length <= 5000 -> Clip(stamp, raw, null, null)
                else -> null
            }
            fire()
        }

        if (image != null && u != null) {
            if (Prefs.bool(c, "clipboard", true)) {
                val mine = latest
                Thread { val f = savePic(c, u, image); if (mine != null && mine.uri == u) mine.file = f }.start()
            }
            return
        }
        if (!Prefs.bool(c, "clipboard", true)) return
        val t = raw?.trim() ?: return
        if (t.isEmpty() || t.length > 500) return
        recent.remove(t); recent.addFirst(t)
        while (recent.size > 20) recent.removeLast()
    }

    private fun imageMime(c: Context, clip: ClipData, item: ClipData.Item): String? {
        val d = clip.description
        var textual = false
        if (d != null) for (i in 0 until d.mimeTypeCount) {
            val m = d.getMimeType(i)
            if (m.startsWith("image/")) return m
            if (m.startsWith("text/plain") || m.startsWith("text/html")) textual = true
        }
        val u = item.uri ?: return null
        val t = try { c.contentResolver.getType(u) } catch (e: Exception) { null }
        if (t != null && t.startsWith("image/")) return t
        if (!textual && item.text == null) {                         // the provider would not tell us: judge by the file name
            val n = (u.lastPathSegment ?: "").lowercase()
            for ((ext, mime) in listOf("png" to "image/png", "jpg" to "image/jpeg", "jpeg" to "image/jpeg", "webp" to "image/webp", "gif" to "image/gif", "heic" to "image/heic"))
                if (n.endsWith(".$ext")) return mime
        }
        return null
    }

    // ---------- saved pictures ----------
    private fun dir(c: Context) = File(c.cacheDir, "clips").apply { mkdirs() }

    /** Copy a picture into our private cache (only while we are allowed to read it). Returns the saved file. */
    @Synchronized
    fun savePic(c: Context, src: Uri, mime: String): File? {
        saved[src.toString()]?.let { if (it.exists()) return it }
        val ext = when { mime.contains("png") -> "png"; mime.contains("webp") -> "webp"; mime.contains("gif") -> "gif"; else -> "jpg" }
        val f = File(dir(c), "c_${System.currentTimeMillis()}.$ext")
        try {
            val ins = c.contentResolver.openInputStream(src) ?: return null
            ins.use { i -> f.outputStream().use { o ->
                val buf = ByteArray(16384); var n = 0L
                while (true) { val r = i.read(buf); if (r < 0) break; n += r; if (n > MAX_PIC_BYTES) throw java.io.IOException("too big"); o.write(buf, 0, r) }
            } }
        } catch (e: Exception) { f.delete(); return null }
        if (saved.size > 40) saved.clear()
        saved[src.toString()] = f
        pictures(c).drop(MAX_PICS).forEach { it.delete() }
        return f
    }

    /** A screenshot found by ShotWatcher: keep a copy and offer it on the chip (unless something newer was copied). */
    fun addShot(c: Context, src: Uri, mime: String, time: Long): Boolean {
        val f = savePic(c, src, mime) ?: return false        // not readable yet (still being written): try again later
        val cur = latest
        if (cur != null && cur.time > time) return true      // something newer was copied since
        latest = Clip(time, null, picUri(c, f), mime).also { it.file = f }
        fire()
        return true
    }

    fun pictures(c: Context): List<File> =
        (dir(c).listFiles() ?: emptyArray()).filter { it.isFile }.sortedByDescending { it.lastModified() }.take(MAX_PICS + 4)
    fun picUri(c: Context, f: File): Uri = FileProvider.getUriForFile(c, c.packageName + ".clips", f)
    fun mimeOf(f: File) = when (f.extension.lowercase()) { "png" -> "image/png"; "webp" -> "image/webp"; "gif" -> "image/gif"; else -> "image/jpeg" }
    fun removePic(f: File) { f.delete() }

    /** Put a saved picture back on the clipboard, so an app that pastes from the clipboard can take it. */
    fun putOnClipboard(c: Context, f: File) {
        val m = cm ?: return
        selfSetAt = System.currentTimeMillis()
        m.setPrimaryClip(ClipData.newUri(c.contentResolver, "Typix picture", picUri(c, f)))
    }

    fun recent(c: Context): List<String> { val p = Prefs.pins(c); return recent.filter { it !in p } }
    fun clearRecent(c: Context? = ctx) {
        recent.clear()
        if (c != null) (dir(c).listFiles() ?: emptyArray()).forEach { it.delete() }
        saved.clear()
    }
    fun togglePin(c: Context, s: String) {
        val p = Prefs.pins(c).toMutableList()
        if (!p.remove(s)) p.add(0, s)
        Prefs.setPins(c, p)
    }
}

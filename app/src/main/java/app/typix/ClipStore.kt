package app.typix

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri

/** Clipboard history. Recent items live in memory only; pins are saved in app-private storage. Sensitive clips are skipped. */
object ClipStore {
    private val recent = ArrayDeque<String>()
    private var ctx: Context? = null
    private var cm: ClipboardManager? = null
    private val listener = ClipboardManager.OnPrimaryClipChangedListener { read() }

    /** The newest copy (text, or an image such as a screenshot), kept in memory only, for the "Paste" chip on the toolbar. */
    class Clip(val time: Long, val text: String?, val uri: Uri?, val mime: String?) { @Volatile var used = false }
    @Volatile var latest: Clip? = null
        private set
    /** Called (on the main thread) when something new was copied. */
    var onChange: (() -> Unit)? = null
    const val CHIP_MS = 120_000L

    fun start(c: Context) {
        stop(); ctx = c.applicationContext
        cm = ctx!!.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm!!.addPrimaryClipChangedListener(listener)
    }
    fun stop() { cm?.removePrimaryClipChangedListener(listener); cm = null }

    /** The copy that the Paste chip should offer right now, or null (nothing new, already pasted, too old, or the chip is switched off). */
    fun fresh(c: Context): Clip? {
        val l = latest ?: return null
        if (l.used || System.currentTimeMillis() - l.time >= CHIP_MS) return null
        return if (Prefs.bool(c, "pastechip", true)) l else null
    }
    fun consume() { latest?.used = true }

    private fun read() {
        val c = ctx ?: return
        val clip = cm?.primaryClip ?: return
        if (clip.itemCount == 0) return
        if (clip.description?.extras?.getBoolean("android.content.extra.IS_SENSITIVE") == true) { latest = null; onChange?.invoke(); return }
        val item = clip.getItemAt(0) ?: return
        val image = imageMime(c, clip, item)
        val raw = if (image == null) item.coerceToText(c)?.toString() else null      // an image clip is a link, never typed as text

        if (Prefs.bool(c, "pastechip", true)) {
            val now = System.currentTimeMillis()
            latest = when {
                image != null && item.uri != null -> Clip(now, null, item.uri, image)
                !raw.isNullOrBlank() && raw.length <= 5000 -> Clip(now, raw, null, null)
                else -> null
            }
            onChange?.invoke()
        }

        if (!Prefs.bool(c, "clipboard", true)) return
        val t = raw?.trim() ?: return
        if (t.isEmpty() || t.length > 500) return
        recent.remove(t); recent.addFirst(t)
        while (recent.size > 20) recent.removeLast()
    }

    private fun imageMime(c: Context, clip: ClipData, item: ClipData.Item): String? {
        val d = clip.description
        if (d != null) for (i in 0 until d.mimeTypeCount) if (d.getMimeType(i).startsWith("image/")) return d.getMimeType(i)
        val u = item.uri ?: return null
        return try { c.contentResolver.getType(u)?.takeIf { it.startsWith("image/") } } catch (e: Exception) { null }
    }

    fun recent(c: Context): List<String> { val p = Prefs.pins(c); return recent.filter { it !in p } }
    fun clearRecent() = recent.clear()
    fun togglePin(c: Context, s: String) {
        val p = Prefs.pins(c).toMutableList()
        if (!p.remove(s)) p.add(0, s)
        Prefs.setPins(c, p)
    }
}

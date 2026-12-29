package app.typix

import android.content.ClipDescription
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.net.Uri
import android.graphics.drawable.GradientDrawable
import android.inputmethodservice.InputMethodService
import android.os.SystemClock
import android.text.InputType
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewOutlineProvider
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputContentInfo
import android.view.inputmethod.InputMethodManager
import android.widget.*

class TypixIME : InputMethodService(), TypixKeyboardView.Listener {
    private var sinhala = true
    private var secure = false
    private var otpKeyword = false; private var otpNumeric = false      // the box says it wants a code / it is a number box
    private var numeric = false      // number / phone field, or a passcode / OTP / PIN field: show the number pad
    private var selecting = false
    private val buf = StringBuilder()      // Singlish being composed
    private val enBuf = StringBuilder()    // English word being typed (for completions)
    private lateinit var th: Theme
    private var keys: TypixKeyboardView? = null
    private lateinit var body: FrameLayout
    private lateinit var strip: LinearLayout
    private lateinit var topBar: LinearLayout
    private var panelOn = false
    private var rootView: LinearLayout? = null
    private fun applyHand() {
        val r = rootView ?: return
        val side = (resources.displayMetrics.widthPixels * 0.18f).toInt()
        val h = Prefs.int(this, "onehand", 0)
        r.setPadding(dp(4) + (if (h == 2) side else 0), 0, dp(4) + (if (h == 1) side else 0), dp(2))
    }
    private lateinit var emojiRow: LinearLayout
    private val sug = arrayOfNulls<TextView>(3)
    private val sugDiv = arrayOfNulls<View>(2)
    private val emojiCells = ArrayList<TextView>()
    private var suggestions: List<String> = emptyList()
    private var stripMode = 0                // 0 = Singlish word, 1 = English word, 2 = starter words
    private lateinit var tabEn: TabView
    private lateinit var tabSi: TabView
    private var prefEn = true; private var prefEmojiRow = true; private var prefAutoCap = true
    private var prefDblSpace = true; private var prefAutocorrect = true
    private var lastStartLang = -1
    private var lastSpaceAt = 0L
    private var inputType = 0
    private var imeAction = 0

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun lpw(w: Float) = LinearLayout.LayoutParams(0, -1, w).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) }
    private fun lpv(w: Float) = LinearLayout.LayoutParams(-1, 0, w).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) }

    override fun onCreate() {
        super.onCreate()
        ClipStore.start(this)
        ClipStore.onChange = { refreshChip() }
        Otp.onCode = { tryAutoFillOtp() }
        ShotWatcher.start(this)
        VoiceInput.restoreBeeps(this)
        // heavy loading off the UI thread: dictionaries + emoji glyph checks, so the first keystroke never waits
        Thread {
            Dict.load(this); EnDict.load(this)
            Emojis.smileys; Emojis.people; Emojis.animals; Emojis.food; Emojis.activities; Emojis.travel; Emojis.objects; Emojis.symbols; Emojis.flags
        }.apply { priority = Thread.MIN_PRIORITY; start() }
    }
    override fun onDestroy() { voice?.destroy(); ClipStore.onChange = null; Otp.onCode = null; ClipStore.closeSession(); ShotWatcher.stop(this); chipHandler.removeCallbacksAndMessages(null); ClipStore.stop(); super.onDestroy() }
    override fun onEvaluateFullscreenMode() = false

    // ---------- views ----------
    private fun cell(t: String, size: Float, color: Int, bg: Int = 0, onClick: () -> Unit) = TextView(this).apply {
        text = t; textSize = size; setTextColor(color); gravity = Gravity.CENTER; typeface = Fonts.get(this@TypixIME, 500)
        if (bg != 0) background = GradientDrawable().apply { cornerRadius = dp(12).toFloat(); setColor(bg) }
        setOnClickListener { onClick() }
    }
    private fun btn(t: String, accent: Boolean = false, onClick: () -> Unit) =
        cell(t, 14f, if (accent) th.onAccent else th.text, if (accent) th.accent else th.key, onClick)
    private fun hrow(vararg v: View) = LinearLayout(this).apply { v.forEach { addView(it, lpw(1f)) } }

    private var panel = 0
    private val iconPanels = ArrayList<Pair<IconView, Int>>()   // icon -> panel it opens (0 = none)
    private val iconBoxes = ArrayList<FrameLayout>()
    private fun bodyH() = dp((4 * Prefs.rowDp(this) + 8).toInt())

    private fun loadPrefs() {
        prefEn = Prefs.bool(this, "ensugg", true); prefEmojiRow = Prefs.bool(this, "emojirow", true)
        prefAutoCap = Prefs.bool(this, "autocap", true); prefDblSpace = Prefs.bool(this, "dblspace", true)
        prefAutocorrect = Prefs.bool(this, "autocorrect", true)
        val sl = Prefs.int(this, "startlang", 2)          // 0 = Sinhala, 1 = English, 2 = last used
        if (sl == 2) {
            val last = Prefs.int(this, "lastlang", 0) == 0   // saved every time the language is switched, so it survives the keyboard being closed / restarted
            lastStartLang = sl
            if (last != sinhala) { sinhala = last; keys?.sinhala = sinhala }
        } else if (sl != lastStartLang) { lastStartLang = sl; sinhala = sl == 0; keys?.sinhala = sinhala }
    }

    override fun onCreateInputView(): View {
        th = Prefs.theme(this); loadPrefs()
        window?.window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
        val r = 0f
        val root = object : LinearLayout(this) {
            override fun onDraw(c: Canvas) { super.onDraw(c); KbBackground.draw(c, this@TypixIME, th, width.toFloat(), height.toFloat(), r) }
        }.apply {
            setWillNotDraw(false)
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply { setColor(th.bg); cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f) }
            setPadding(dp(4), 0, dp(4), dp(2)); clipToPadding = false; clipChildren = false
        }
        iconPanels.clear(); iconBoxes.clear(); emojiCells.clear()
        val bar = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        tabEn = TabView(this, "En", 16f) { setLang(false) }
        tabSi = TabView(this, "සිං", 17f) { setLang(true) }
        bar.addView(tabEn, LinearLayout.LayoutParams(dp(58), dp(42)).apply { setMargins(dp(8), 0, dp(3), 0) })
        bar.addView(tabSi, LinearLayout.LayoutParams(dp(64), dp(42)).apply { setMargins(dp(3), 0, dp(8), 0) })
        fun tool(kind: Int, panelId: Int, onLong: (() -> Unit)? = null, action: () -> Unit) {
            val iv = IconView(this, kind, th.text)
            val fl = FrameLayout(this).apply {
                addView(iv, FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER))
                setOnClickListener { action() }
                if (onLong != null) setOnLongClickListener { onLong(); true }
            }
            iconPanels.add(iv to panelId); iconBoxes.add(fl)
            if (kind == IconView.MIC) { micIv = iv; micBox = fl }
            if (kind == IconView.CLIP) clipBox = fl
            bar.addView(fl, LinearLayout.LayoutParams(dp(42), dp(40)))
        }
        tool(IconView.EMOJI, 1) { togglePanel(1) }
        tool(IconView.MIC, 0, onLong = { startVoiceKeyboard() }) { toggleVoice() }
        tool(IconView.CLIP, 2) { togglePanel(2) }
        voiceHint = TextView(this).apply {
            textSize = 13f; maxLines = 1; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(8), 0, dp(8), 0)
            ellipsize = android.text.TextUtils.TruncateAt.END; typeface = Fonts.get(this@TypixIME, 500); setTextColor(th.accent)
        }
        // middle of the toolbar: voice status text, or the "Paste" chip right after something was copied
        val mid = FrameLayout(this)
        mid.addView(voiceHint, FrameLayout.LayoutParams(-1, -1))
        mid.addView(buildChip(), FrameLayout.LayoutParams(-2, dp(32), Gravity.CENTER))
        autoBar = LinearLayout(this).apply { gravity = Gravity.CENTER; visibility = View.GONE }
        mid.addView(autoBar, FrameLayout.LayoutParams(-2, -1, Gravity.CENTER))
        mid.addOnLayoutChangeListener { _, l, _, r, _, _, _, _, _ -> if (r - l != midW) { midW = r - l; fitChip() } }
        bar.addView(mid, LinearLayout.LayoutParams(0, -1, 1f))
        tool(IconView.TUNE, 0, onLong = { togglePanel(4) }) { openApp() }     // long-press: tools menu (clipboard / text editor / settings)
        topBar = bar

        // 3 suggestion slots with thin dividers (views are created once and only re-texted while typing)
        strip = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        for (i in 0 until 3) {
            val t = TextView(this).apply {
                textSize = 19f; gravity = Gravity.CENTER; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
                setTextColor(th.text); typeface = Fonts.get(this@TypixIME, 500); setPadding(dp(6), 0, dp(6), 0)
                setOnClickListener { onSuggestion(i) }
            }
            sug[i] = t; strip.addView(t, LinearLayout.LayoutParams(0, -1, 1f))
            if (i < 2) { val dv = View(this).apply { setBackgroundColor(th.key) }; sugDiv[i] = dv; strip.addView(dv, LinearLayout.LayoutParams(dp(1), dp(22))) }
        }
        val top = FrameLayout(this)
        top.addView(topBar, FrameLayout.LayoutParams(-1, -1))
        top.addView(strip, FrameLayout.LayoutParams(-1, -1).apply { setMargins(dp(4), 0, dp(4), 0) })
        val q = 0f
        top.background = GradientDrawable().apply { setColor(mixColor(th.bg, th.text, if (lumaOf(th.bg) < 128) 0.07f else 0.06f)); cornerRadii = floatArrayOf(q, q, q, q, 0f, 0f, 0f, 0f) }
        root.addView(top, LinearLayout.LayoutParams(-1, dp(46)).apply { setMargins(-dp(4), 0, -dp(4), dp(4)) })
        emojiRow = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        for (i in 0 until 7) {
            val t = TextView(this).apply { textSize = 22f; gravity = Gravity.CENTER; setOnClickListener { commit(text.toString()) } }
            emojiCells.add(t); emojiRow.addView(t, LinearLayout.LayoutParams(0, -1, 1f))
        }
        root.addView(emojiRow, LinearLayout.LayoutParams(-1, dp(40)))
        body = FrameLayout(this)
        root.addView(body, LinearLayout.LayoutParams(-1, bodyH()))
        keys = TypixKeyboardView(this, this).also { it.sinhala = sinhala; it.enterKind = enterKind() }
        showKeys(); refreshTabs(); refreshEmojiRow(); updateStrip(); rootView = root; applyNav(); applyHand(); refreshChip()
        root.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) { clearBehind(v) }
            override fun onViewDetachedFromWindow(v: View) {}
        })
        return root
    }

    /** Make every view behind the rounded keyboard transparent, so no white shows in the two top corners. */
    private fun clearBehind(v: View) {
        var p: android.view.ViewParent? = v.parent
        while (p != null) { (p as? View)?.setBackgroundColor(android.graphics.Color.TRANSPARENT); p = p.parent }
        window?.window?.let {
            it.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
            it.decorView.setBackgroundColor(android.graphics.Color.TRANSPARENT)
            it.clearFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        }
    }

    private fun enterKind() = when (imeAction) {
        EditorInfo.IME_ACTION_SEARCH -> 1; EditorInfo.IME_ACTION_SEND -> 2
        EditorInfo.IME_ACTION_GO, EditorInfo.IME_ACTION_NEXT -> 3; EditorInfo.IME_ACTION_DONE -> 4; else -> 0
    }

    // ---------- voice typing ----------
    private var voice: VoiceInput? = null
    private var voiceOn = false
    private var micIv: IconView? = null
    private var micBox: FrameLayout? = null
    private var voiceHint: TextView? = null
    private var hasPartial = false
    private val hintHandler = android.os.Handler(android.os.Looper.getMainLooper())

    private fun voiceLang() = if (sinhala) "si-LK" else "en-US"
    private fun voiceLabel() = if (sinhala) "සිංහල" else "English"

    private fun micAllowed() = android.os.Build.VERSION.SDK_INT < 23 ||
        checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED

    private fun hint(t: String, ms: Long = 0) {
        voiceHint?.text = t
        hintHandler.removeCallbacksAndMessages(null)
        if (ms > 0) hintHandler.postDelayed({ if (!voiceOn) { voiceHint?.text = ""; refreshChip() } }, ms)
        refreshChip()
    }

    // ---------- "Paste" chip (text, or a picture / screenshot that was copied) ----------
    private lateinit var pasteChip: LinearLayout
    private lateinit var chipLabel: TextView
    private lateinit var chipThumb: ImageView
    private lateinit var chipClose: TextView
    private var clipBox: FrameLayout? = null          // the toolbar's clipboard icon: hidden while the chip is showing, the chip takes its place
    private var chipShown: ClipStore.Clip? = null
    private var midW = 0
    private var editorMimes: List<String> = emptyList()
    private val chipHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val chipExpire = Runnable { refreshChip() }

    private fun roundOutline(r: Int) = object : ViewOutlineProvider() {
        override fun getOutline(v: View, o: android.graphics.Outline) { o.setRoundRect(0, 0, v.width, v.height, dp(r).toFloat()) }
    }

    private fun buildChip(): View {
        chipThumb = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP; visibility = View.GONE
            background = GradientDrawable().apply { cornerRadius = dp(6).toFloat(); setColor(mixColor(th.key, th.text, 0.2f)) }
            outlineProvider = roundOutline(6); clipToOutline = true
        }
        chipLabel = TextView(this).apply {
            text = "Paste"; textSize = 13f; maxLines = 1; gravity = Gravity.CENTER_VERTICAL
            ellipsize = android.text.TextUtils.TruncateAt.END
            setTextColor(th.text); typeface = Fonts.get(this@TypixIME, 600)
        }
        chipClose = TextView(this).apply {
            text = "✕"; textSize = 12f; gravity = Gravity.CENTER
            setTextColor(mixColor(th.text, th.key, 0.4f))
            setOnClickListener { ClipStore.consume(); refreshChip() }      // hide the chip (the next copy brings it back)
        }
        pasteChip = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL; setPadding(dp(10), 0, dp(2), 0); visibility = View.GONE
            background = GradientDrawable().apply { cornerRadius = dp(16).toFloat(); setColor(th.key); setStroke(dp(1), mixColor(th.key, th.accent, 0.6f)) }
            addView(chipThumb, LinearLayout.LayoutParams(dp(22), dp(22)).apply { rightMargin = dp(6) })
            addView(chipLabel, LinearLayout.LayoutParams(-2, -1))
            addView(chipClose, LinearLayout.LayoutParams(dp(28), -1))
            setOnClickListener { pasteFromChip() }
        }
        return pasteChip
    }

    // ---------- autofill suggestions (one-time codes from messages, saved passwords ...) on the toolbar ----------
    private var autoBar: LinearLayout? = null
    private var autoOn = false

    private fun clearAutofill() {
        autoBar?.removeAllViews()
        if (autoOn) { autoOn = false; refreshChip() }
    }

    /** Ask the phone's autofill service (Google, Samsung Pass ...) to send its suggestions to the keyboard (Android 11+). */
    @androidx.annotation.RequiresApi(30)
    override fun onCreateInlineSuggestionsRequest(uiExtras: android.os.Bundle): android.view.inputmethod.InlineSuggestionsRequest? {
        if (!Prefs.bool(this, "autofillsug", true)) return null
        return try {
            val styles = androidx.autofill.inline.UiVersions.newStylesBuilder()
                .addStyle(androidx.autofill.inline.v1.InlineSuggestionUi.newStyleBuilder().build()).build()
            val spec = android.widget.inline.InlinePresentationSpec.Builder(android.util.Size(dp(40), dp(30)), android.util.Size(dp(260), dp(40)))
                .setStyle(styles).build()
            android.view.inputmethod.InlineSuggestionsRequest.Builder(listOf(spec)).setMaxSuggestionCount(2).build()
        } catch (e: Exception) { null }
    }

    @androidx.annotation.RequiresApi(30)
    override fun onInlineSuggestionsResponse(response: android.view.inputmethod.InlineSuggestionsResponse): Boolean {
        val bar = autoBar ?: return false
        val list = response.inlineSuggestions
        bar.removeAllViews()
        if (list.isEmpty()) { clearAutofill(); return false }
        var shown = 0
        for (sug in list.take(2)) {
            val cb = java.util.function.Consumer<android.widget.inline.InlineContentView?> { v ->
                if (v != null) {
                    bar.addView(v, LinearLayout.LayoutParams(-2, -1).apply { leftMargin = dp(4); rightMargin = dp(4) })
                    if (!autoOn) { autoOn = true; refreshChip() }
                }
            }
            val wrap = android.view.ViewGroup.LayoutParams.WRAP_CONTENT
            try {
                sug.inflate(this, android.util.Size(wrap, wrap), mainExecutor, cb)
                shown++
            } catch (e: Exception) {
                try { sug.inflate(this, android.util.Size(dp(160), dp(36)), mainExecutor, cb); shown++ } catch (e2: Exception) { }
            }
        }
        if (shown == 0) clearAutofill()
        return shown > 0
    }

    /** Give the chip's text all the room the toolbar has left. */
    private fun fitChip() {
        if (!::chipLabel.isInitialized || midW <= 0) return
        val used = dp(10) + dp(2) + dp(28) + dp(4) + (if (chipThumb.visibility == View.VISIBLE) dp(28) else 0)
        chipLabel.maxWidth = (midW - used).coerceAtLeast(dp(24))
    }

    /**
     * Show the chip for the newest copy: it stays (also when the keyboard is closed and opened again) until you tap its cross,
     * copy something else, or 30 minutes pass. Not in password fields, not while the voice status is showing.
     */
    private fun refreshChip() {
        if (!::pasteChip.isInitialized) return
        chipHandler.removeCallbacks(chipExpire)
        autoBar?.visibility = if (autoOn && panel != 2) View.VISIBLE else View.GONE
        val c = if (autoOn || secure || voiceOn || !voiceHint?.text.isNullOrEmpty()) null else ClipStore.fresh(this)
        clipBox?.visibility = if ((c != null || autoOn) && panel != 2) View.GONE else View.VISIBLE
        if (c == null) { pasteChip.visibility = View.GONE; chipShown = null; return }
        if (chipShown !== c) {
            chipShown = c
            val u = c.uri
            chipThumb.setImageDrawable(null)
            chipThumb.visibility = if (u != null) View.VISIBLE else View.GONE
            // text: what was copied (one line, as much as fits); picture: its thumbnail and "Paste"
            chipLabel.text = if (u != null) "Paste" else (c.text ?: "").trim().replace(Regex("\\s+"), " ").take(60)
            fitChip()
            if (u != null) Thread {
                val bmp = loadThumb(u)
                chipHandler.post { if (chipShown === c && bmp != null) chipThumb.setImageBitmap(bmp) }
            }.start()
        }
        pasteChip.visibility = View.VISIBLE
        chipHandler.postDelayed(chipExpire, (ClipStore.CHIP_MS - (System.currentTimeMillis() - c.time)).coerceAtLeast(0L) + 200)
    }

    private fun loadThumb(uri: Uri): Bitmap? = try {
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            try { contentResolver.loadThumbnail(uri, android.util.Size(96, 96), null) } catch (e: Exception) { decodeSmall(uri) }
        } else decodeSmall(uri)
    } catch (e: Exception) { null }

    private fun decodeSmall(uri: Uri): Bitmap? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, o) }
        var s = 1
        while (o.outWidth / (s * 2) >= 96 && o.outHeight / (s * 2) >= 96) s *= 2
        return contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = s }) }
    }

    private fun decodeFile(f: java.io.File): Bitmap? = try {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, o)
        var s = 1
        while (o.outWidth / (s * 2) >= 160 && o.outHeight / (s * 2) >= 160) s *= 2
        BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = s })
    } catch (e: Throwable) { null }

    private fun pasteFromChip() {
        val c = ClipStore.fresh(this) ?: run { refreshChip(); return }
        val ic = currentInputConnection ?: return
        stopVoice(); flush(); enBuf.setLength(0)
        val u = c.uri
        if (u != null) pasteImage(ic, u, c.mime ?: "image/png", c.file) else ic.commitText(c.text ?: "", 1)
        updateStrip()
    }

    /** A picture saved in the clipboard panel. */
    private fun pastePicture(f: java.io.File) {
        val ic = currentInputConnection ?: return
        stopVoice(); flush(); enBuf.setLength(0)
        pasteImage(ic, ClipStore.picUri(this, f), ClipStore.mimeOf(f), f)
    }

    /**
     * Pictures go in as content, but only into a field that says it takes pictures (chat apps, Claude ...): a plain text box would
     * just get the picture's link as text. [file] = our saved copy; it is put back on the clipboard if the app needs a normal paste.
     */
    private fun pasteImage(ic: InputConnection, uri: Uri, mime: String, file: java.io.File?) {
        if (editorMimes.none { mimeMatches(it, mime) }) {
            Toast.makeText(this, "This field doesn't accept pictures", Toast.LENGTH_SHORT).show(); return
        }
        var ok = false
        if (android.os.Build.VERSION.SDK_INT >= 25) {
            ok = try {
                ic.commitContent(InputContentInfo(uri, ClipDescription("image", arrayOf(mime))), InputConnection.INPUT_CONTENT_GRANT_READ_URI_PERMISSION, null)
            } catch (e: Exception) { false }
        }
        if (!ok) { if (file != null) ClipStore.putOnClipboard(this, file); ic.performContextMenuAction(android.R.id.paste) }
    }

    private fun mimeMatches(pattern: String, mime: String) =
        pattern == "*/*" || pattern.equals(mime, true) || (pattern.endsWith("/*") && mime.startsWith(pattern.dropLast(1), true))

    /** Picture types the focused field accepts: the editor's list (hidden field, read by name) and the extras that AndroidX apps fill in. */
    private fun mimesOf(info: EditorInfo?): List<String> {
        if (info == null) return emptyList()
        val out = ArrayList<String>()
        try { (EditorInfo::class.java.getField("contentMimeTypes").get(info) as? Array<*>)?.forEach { (it as? String)?.let { s -> out.add(s) } } } catch (e: Throwable) { }
        val ex = info.extras
        if (ex != null) for (k in arrayOf("androidx.core.view.inputmethod.EditorInfoCompat.CONTENT_MIME_TYPES", "android.support.v13.view.inputmethod.EditorInfoCompat.CONTENT_MIME_TYPES"))
            ex.getStringArray(k)?.let { out.addAll(it) }
        return out
    }

    private val voiceCb = object : VoiceInput.Callback {
        override fun onPartial(text: String) {
            val ic = currentInputConnection ?: return
            if (text.isEmpty()) { if (hasPartial) { ic.setComposingText("", 1); ic.finishComposingText() }; hasPartial = false; return }
            ic.setComposingText(voiceText(text, !hasPartial), 1); hasPartial = true
        }
        override fun onFinal(text: String) {
            val ic = currentInputConnection ?: return
            ic.beginBatchEdit()
            ic.setComposingText(voiceText(text, !hasPartial), 1); ic.finishComposingText(); ic.commitText(" ", 1)
            ic.endBatchEdit()
            hasPartial = false; enBuf.setLength(0); lastSpaceAt = 0; updateStrip()
        }
        override fun onListening(on: Boolean) {
            voiceOn = on
            if (on) { hint("Listening · ${voiceLabel()}") } else { micIv?.scaleX = 1f; micIv?.scaleY = 1f; hint("") }
            refreshIcons()
        }
        override fun onLevel(level: Float) { micIv?.let { val s = 1f + 0.35f * level; it.scaleX = s; it.scaleY = s } }
        override fun onMessage(msg: String, fatal: Boolean) {
            hint(msg, 3500)
            if (fatal) Toast.makeText(this@TypixIME, msg, Toast.LENGTH_SHORT).show()
        }
    }

    /** Spoken text -> what gets typed: capital letter at sentence start (English) and a space if we are glued to a previous word. */
    private fun voiceText(t: String, first: Boolean): String {
        var s = t
        if (!first) return s
        val ic = currentInputConnection ?: return s
        val before = ic.getTextBeforeCursor(1, 0)?.toString().orEmpty()
        if (!sinhala && prefAutoCap && s.isNotEmpty() && wantsCaps(ic)) s = s.substring(0, 1).uppercase() + s.substring(1)
        if (before.isNotEmpty() && !before[0].isWhitespace() && before[0] !in "([{\"'") s = " $s"
        return s
    }

    /** Mic tap: start / stop built-in voice typing (asks for the microphone the first time). */
    private fun toggleVoice() {
        val v = voice
        if (v != null && v.active) { v.stop(); return }
        flush(); enBuf.setLength(0); updateStrip()
        if (secure) { Toast.makeText(this, "Voice typing is off for password fields", Toast.LENGTH_SHORT).show(); return }
        if (!micAllowed()) {
            startActivity(Intent(this, MicPermissionActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return
        }
        val vi = v ?: VoiceInput(this, voiceCb).also { voice = it }
        if (!vi.available()) { startVoiceKeyboard(); return }     // no recogniser on the phone: use its voice keyboard instead
        if (panel != 0) showKeys()
        vi.start(voiceLang())
    }

    private fun stopVoice() { voice?.let { if (it.active) it.stop() } }

    /** Long-press on the mic: hand over to the phone's own voice-typing keyboard (e.g. Google voice typing) if one is enabled. */
    private fun startVoiceKeyboard() {
        stopVoice(); flush()
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        if (android.os.Build.VERSION.SDK_INT >= 28) {
            for (info in imm.enabledInputMethodList) for (st in imm.getEnabledInputMethodSubtypeList(info, true)) {
                if (st.mode == "voice") { try { switchInputMethod(info.id, st); return } catch (e: Exception) { } }
            }
        }
        Toast.makeText(this, "No voice keyboard is enabled on this phone", Toast.LENGTH_SHORT).show()
    }

    /** Paint the system navigation bar the same colour as the keyboard (no black strip at the bottom). */
    private fun applyNav() {
        val w = window?.window ?: return
        w.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))   // no white corners behind the rounded keyboard
        w.navigationBarColor = th.bg
        if (android.os.Build.VERSION.SDK_INT >= 28) w.navigationBarDividerColor = th.bg
        val r = (th.bg shr 16) and 255; val g = (th.bg shr 8) and 255; val b = th.bg and 255
        val light = r * 0.299 + g * 0.587 + b * 0.114 > 150
        val dv = w.decorView
        dv.systemUiVisibility = if (light) dv.systemUiVisibility or 0x10 else dv.systemUiVisibility and 0x10.inv()
    }

    private fun togglePanel(n: Int) {
        if (panel == n) showKeys() else when (n) { 1 -> showEmoji(); 2 -> showClip(); 3 -> showEditor(); else -> showMenu() }
    }

    private fun refreshIcons() {
        if (iconPanels.isEmpty()) return
        val dim = mixColor(th.text, th.bg, 0.30f)
        iconPanels.forEachIndexed { i, (v, pn) ->
            val on = pn != 0 && panel == pn
            v.tint(if (on) th.accent else dim)
            iconBoxes[i].background = if (on) GradientDrawable().apply { cornerRadius = dp(12).toFloat(); setColor(th.key) } else null
        }
        if (voiceOn) micIv?.let { it.tint(th.accent); micBox?.background = GradientDrawable().apply { cornerRadius = dp(12).toFloat(); setColor(th.key) } }
    }

    private fun refreshTabs() { tabEn.setActive(!sinhala, th); tabSi.setActive(sinhala, th) }

    private val quickEmoji = listOf("😂", "❤️", "😊", "🙏", "👍", "😍", "😭")
    private val sinhalaStarters = listOf("මම", "ඔයා", "අපි")
    private val englishStarters = listOf("I", "The", "And")

    /** Re-text the 3 suggestion slots. Cheap: nothing is created or removed. */
    private val stripRun = Runnable { doUpdateStrip() }
    /** Suggestions refresh once per frame instead of on every key, so rapid typing is never delayed by UI work. */
    private fun updateStrip() {
        if (!::strip.isInitialized) return
        strip.removeCallbacks(stripRun); strip.post(stripRun)
    }

    private fun doUpdateStrip() {
        if (!::strip.isInitialized) return
        val list: List<String>
        if (secure) { list = emptyList(); stripMode = 2 }
        else if (sinhala && buf.isNotEmpty()) { list = Dict.suggest(buf.toString()); stripMode = 0 }
        else if (!sinhala && enBuf.isNotEmpty() && prefEn) {
            val typed = enBuf.toString()
            val l = ArrayList<String>(EnDict.suggest(typed, 2))
            if (l.none { it == typed }) l.add(typed)
            list = l; stripMode = 1
        } else { list = emptyList(); stripMode = 2 }
        suggestions = list
        val typing = stripMode != 2
        for (i in 0 until 3) {
            val t = sug[i] ?: continue
            val w = list.getOrNull(i) ?: ""
            if (t.text.toString() != w) t.text = w
            val tf = Fonts.get(this, if (i == 0 && typing) 600 else 500)
            if (t.typeface !== tf) t.typeface = tf
        }
        for (i in 0 until 2) sugDiv[i]?.visibility = if (list.size > i + 1) View.VISIBLE else View.INVISIBLE
        syncTop()
    }

    /** Suggestions replace the toolbar row while typing (like Gboard); the toolbar comes back otherwise. */
    private fun syncTop() {
        if (!::strip.isInitialized || !::topBar.isInitialized) return
        val s = stripMode != 2 && !panelOn
        val sv = if (s) View.VISIBLE else View.GONE; val bv = if (s) View.GONE else View.VISIBLE
        if (strip.visibility != sv) strip.visibility = sv
        if (topBar.visibility != bv) topBar.visibility = bv
    }

    private fun onSuggestion(i: Int) {
        val w = suggestions.getOrNull(i) ?: return
        when (stripMode) { 0 -> pick(w); 1 -> pickEn(w); else -> commit("$w ") }
    }

    private fun refreshEmojiRow() {
        if (emojiCells.isEmpty()) return
        val l = (Prefs.recent(this) + quickEmoji).distinct().take(7)
        for (i in 0 until 7) emojiCells[i].text = l.getOrNull(i) ?: ""
    }

    private fun setPanelMode(on: Boolean) {
        val showEmojiRow = prefEmojiRow && !secure && !on
        panelOn = on; syncTop()
        emojiRow.visibility = if (showEmojiRow) View.VISIBLE else View.GONE
        val extra = if (on && prefEmojiRow && !secure) dp(40) else 0
        val bh = bodyH() + extra
        if (body.layoutParams?.height != bh) body.layoutParams = LinearLayout.LayoutParams(-1, bh)      // same height: no new layout pass
    }
    private fun showKeys() {
        panel = 0; setPanelMode(false)
        val k = keys
        if (!(k != null && body.childCount == 1 && body.getChildAt(0) === k)) { body.removeAllViews(); k?.let { body.addView(it) } }   // keys already showing: leave them alone
        refreshIcons()
    }
    private fun panelBase() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPanelMode(true); body.removeAllViews(); body.addView(this, FrameLayout.LayoutParams(-1, -1)) }
    private fun bottom(vararg extra: Pair<String, () -> Unit>) = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        addView(cell("ABC", 15f, th.text, th.key) { showKeys() }, LinearLayout.LayoutParams(dp(72), -1).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) })
        addView(View(this@TypixIME), LinearLayout.LayoutParams(0, 1, 1f))
        for ((t, a) in extra) addView(cell(t, 15f, th.text, th.key, a), LinearLayout.LayoutParams(dp(96), -1).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) })
    }

    // ---------- panels ----------
    /** Tools menu (opened from the logo): clipboard, text editor, settings. Keeps the toolbar identical to the design. */
    private fun showMenu() {
        panel = 4; refreshIcons()
        val col = panelBase()
        val row = LinearLayout(this).apply { gravity = Gravity.CENTER }
        fun tile(kind: Int, name: String, act: () -> Unit) = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            background = GradientDrawable().apply { cornerRadius = dp(18).toFloat(); setColor(th.key) }
            addView(IconView(this@TypixIME, kind, th.accent), LinearLayout.LayoutParams(dp(32), dp(32)).apply { bottomMargin = dp(10) })
            addView(TextView(this@TypixIME).apply { text = name; textSize = 15f; gravity = Gravity.CENTER; setTextColor(th.text); typeface = Fonts.get(this@TypixIME, 500) },
                LinearLayout.LayoutParams(-1, -2))
            setOnClickListener { act() }
        }
        fun lp() = LinearLayout.LayoutParams(0, dp(120), 1f).apply { setMargins(dp(6), dp(10), dp(6), dp(10)) }
        row.addView(tile(IconView.CLIP, "Clipboard") { showClip() }, lp())
        row.addView(tile(IconView.EDIT, "Text editor") { showEditor() }, lp())
        row.addView(tile(IconView.TUNE, "Settings") { openApp() }, lp())
        col.addView(row, LinearLayout.LayoutParams(-1, 0, 1f))
        col.addView(bottom(), LinearLayout.LayoutParams(-1, dp(44)))
    }

    private var emojiCat = -1
    private class EmojiCat(val kind: Int, val name: String, val list: () -> List<String>)

    private fun showEmoji() {
        panel = 1; refreshIcons()
        val col = panelBase()
        val cats = listOf(
            EmojiCat(IconView.CLOCK, "Recent") { Prefs.recent(this) }, EmojiCat(IconView.EMOJI, "Smileys") { Emojis.smileys },
            EmojiCat(IconView.PERSON, "People") { Emojis.people }, EmojiCat(IconView.FLOWER, "Animals") { Emojis.animals },
            EmojiCat(IconView.CUP, "Food") { Emojis.food }, EmojiCat(IconView.BALL, "Activities") { Emojis.activities },
            EmojiCat(IconView.CAR, "Travel") { Emojis.travel }, EmojiCat(IconView.BULB, "Objects") { Emojis.objects },
            EmojiCat(IconView.HEART, "Symbols") { Emojis.symbols }, EmojiCat(IconView.FLAG, "Flags") { Emojis.flags }
        )
        if (emojiCat < 0) emojiCat = if (Prefs.recent(this).isNotEmpty()) 0 else 1
        val dim = mixColor(th.text, th.bg, 0.40f)
        val grid = EmojiGridView(this, th) { e -> commit(e); Prefs.addRecent(this, e); refreshEmojiRow() }
        val title = TextView(this).apply { textSize = 13f; setTextColor(dim); typeface = Fonts.get(this@TypixIME, 500); setPadding(dp(12), dp(6), 0, dp(2)) }
        val icons = ArrayList<IconView>(); val boxes = ArrayList<FrameLayout>()
        fun select(i: Int) {
            emojiCat = i
            for (j in icons.indices) {
                icons[j].tint(if (j == i) th.accent else dim)
                boxes[j].background = if (j == i) GradientDrawable().apply { cornerRadius = dp(12).toFloat(); setColor(th.key) } else null
            }
            title.text = cats[i].name.uppercase()
            val list = cats[i].list()
            grid.setItems(list, if (list.isEmpty()) "No recent emojis yet\nEmojis you use will show up here" else "")
        }
        val tabs = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        val back = FrameLayout(this).apply { addView(IconView(this@TypixIME, IconView.BACK, dim), FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER)); setOnClickListener { showKeys() } }
        tabs.addView(back, LinearLayout.LayoutParams(0, dp(38), 1f).apply { setMargins(dp(1), 0, dp(1), 0) })
        cats.forEachIndexed { i, c ->
            val iv = IconView(this, c.kind, dim)
            val fl = FrameLayout(this).apply { addView(iv, FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER)); setOnClickListener { select(i) } }
            icons.add(iv); boxes.add(fl)
            tabs.addView(fl, LinearLayout.LayoutParams(0, dp(38), 1f).apply { setMargins(dp(1), 0, dp(1), 0) })
        }
        // delete key lives in the category bar (hold to repeat), so the grid gets the freed space: 3 full rows of emojis
        val delRun = object : Runnable { override fun run() { onBackspace(); tabs.postDelayed(this, 55) } }
        val del = FrameLayout(this).apply {
            addView(TextView(this@TypixIME).apply { text = "⌫"; textSize = 20f; setTextColor(th.text); gravity = Gravity.CENTER }, FrameLayout.LayoutParams(-1, -1))
            background = GradientDrawable().apply { cornerRadius = dp(12).toFloat(); setColor(th.key) }
            setOnTouchListener { _, e ->
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { onBackspace(); tabs.postDelayed(delRun, 400) }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> tabs.removeCallbacks(delRun)
                }
                true
            }
        }
        tabs.addView(del, LinearLayout.LayoutParams(0, dp(38), 1.3f).apply { setMargins(dp(3), 0, dp(1), 0) })
        col.addView(tabs, LinearLayout.LayoutParams(-1, dp(42)).apply { setMargins(dp(4), 0, dp(4), 0) })
        col.addView(View(this).apply { setBackgroundColor(th.key) }, LinearLayout.LayoutParams(-1, dp(1)).apply { setMargins(dp(8), dp(3), dp(8), dp(2)) })
        col.addView(grid, LinearLayout.LayoutParams(-1, 0, 1f))
        select(emojiCat)
    }

    private fun showClip() {
        panel = 2; refreshIcons()
        val col = panelBase()
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun label(t: String) = TextView(this).apply { text = t; textSize = 14f; setTextColor(th.accent); setPadding(dp(8), dp(8), 0, dp(4)) }
        fun row(s: String, pinned: Boolean, refresh: () -> Unit) = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL; setPadding(dp(12), dp(10), dp(12), dp(10))
            background = GradientDrawable().apply { cornerRadius = dp(10).toFloat(); setColor(th.key) }
            addView(TextView(this@TypixIME).apply { text = s; textSize = 15f; maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END; setTextColor(th.text)
                setOnClickListener { commit(s) } }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(TextView(this@TypixIME).apply { text = "📌"; textSize = 18f; alpha = if (pinned) 1f else 0.35f; setPadding(dp(10), 0, 0, 0)
                setOnClickListener { ClipStore.togglePin(this@TypixIME, s); refresh() } })
        }
        fun picsRow(files: List<java.io.File>, refresh: () -> Unit): View {
            val strip = LinearLayout(this).apply { setPadding(dp(4), 0, dp(4), dp(4)) }
            for (f in files) {
                val iv = ImageView(this).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    background = GradientDrawable().apply { cornerRadius = dp(10).toFloat(); setColor(th.key) }
                    outlineProvider = roundOutline(10); clipToOutline = true
                    setOnClickListener { pastePicture(f) }
                    setOnLongClickListener { ClipStore.removePic(f); refresh(); true }
                }
                strip.addView(iv, LinearLayout.LayoutParams(dp(76), dp(76)).apply { setMargins(dp(3), 0, dp(3), 0) })
                Thread { val b = decodeFile(f); iv.post { if (b != null) iv.setImageBitmap(b) } }.start()
            }
            return HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(strip) }
        }
        fun refresh() {
            list.removeAllViews()
            val pins = Prefs.pins(this); val rec = ClipStore.recent(this); val pics = ClipStore.pictures(this)
            if (pins.isEmpty() && rec.isEmpty() && pics.isEmpty()) list.addView(label("Copy something and it shows up here"))
            if (pics.isNotEmpty()) {
                list.addView(label("🖼 Pictures · tap to paste, hold to delete"))
                list.addView(picsRow(pics) { refresh() }, LinearLayout.LayoutParams(-1, -2))
            }
            if (pins.isNotEmpty()) list.addView(label("📌 Pinned"))
            for (s in pins) list.addView(row(s, true) { refresh() }, lpv(0f).apply { height = -2 })
            if (rec.isNotEmpty()) list.addView(label("🕘 Recent"))
            for (s in rec) list.addView(row(s, false) { refresh() }, lpv(0f).apply { height = -2 })
        }
        refresh()
        col.addView(ScrollView(this).apply { addView(list) }, LinearLayout.LayoutParams(-1, 0, 1f))
        col.addView(bottom("Editor" to { showEditor() }, "Clear" to { ClipStore.clearRecent(); refresh() }), LinearLayout.LayoutParams(-1, dp(40)))
    }

    private fun showEditor() {
        panel = 3; refreshIcons()
        selecting = false
        val col = panelBase()
        fun key(code: Int) {
            flush(); val ic = currentInputConnection ?: return
            val t = SystemClock.uptimeMillis(); val m = if (selecting) KeyEvent.META_SHIFT_ON else 0
            ic.sendKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_DOWN, code, 0, m)); ic.sendKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_UP, code, 0, m))
        }
        fun act(id: Int) { flush(); currentInputConnection?.performContextMenuAction(id) }
        lateinit var sel: TextView
        sel = btn("SELECT") {
            selecting = !selecting
            sel.setTextColor(if (selecting) th.onAccent else th.text)
            (sel.background as? GradientDrawable)?.setColor(if (selecting) th.accent else th.key)
        }
        val pad = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL
            addView(hrow(View(this@TypixIME), btn("⌃") { key(KeyEvent.KEYCODE_DPAD_UP) }, View(this@TypixIME)), lpv(1f))
            addView(hrow(btn("‹") { key(KeyEvent.KEYCODE_DPAD_LEFT) }, sel, btn("›") { key(KeyEvent.KEYCODE_DPAD_RIGHT) }), lpv(1f))
            addView(hrow(View(this@TypixIME), btn("⌄") { key(KeyEvent.KEYCODE_DPAD_DOWN) }, View(this@TypixIME)), lpv(1f)) }
        val acts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL
            addView(btn("CUT") { act(android.R.id.cut) }, lpv(1f)); addView(btn("COPY") { act(android.R.id.copy) }, lpv(1f))
            addView(btn("PASTE", true) { act(android.R.id.paste) }, lpv(1f)); addView(btn("SELECT ALL") { act(android.R.id.selectAll) }, lpv(1f)) }
        val top = LinearLayout(this)
        top.addView(pad, LinearLayout.LayoutParams(0, -1, 1f)); top.addView(acts, LinearLayout.LayoutParams(dp(110), -1))
        col.addView(top, LinearLayout.LayoutParams(-1, 0, 1f))
        col.addView(hrow(btn("⇤") { key(KeyEvent.KEYCODE_MOVE_HOME) }, btn("⇥") { key(KeyEvent.KEYCODE_MOVE_END) }, btn("⌫") { onBackspace() }), LinearLayout.LayoutParams(-1, dp(44)))
        col.addView(bottom(), LinearLayout.LayoutParams(-1, dp(40)))
    }

    /**
     * A one-time code arrived by text message. It is always offered on the Paste button; only if "Type the code in for me" is on
     * it is also typed into an empty box that asks for a code (or a number box right after the message came).
     */
    private fun tryAutoFillOtp() {
        if (!ClipStore.inSession || !Otp.enabled(this) || !Prefs.bool(this, "otpfill", false)) return      // by default the code only waits on the Paste button
        val c = Otp.fresh() ?: return
        if (!(otpKeyword || (otpNumeric && System.currentTimeMillis() - c.at < Otp.NUMERIC_FIELD_MS))) return
        val ic = currentInputConnection ?: return
        if (!ic.getTextBeforeCursor(1, 0).isNullOrEmpty() || !ic.getTextAfterCursor(1, 0).isNullOrEmpty()) return
        ic.commitText(c.code, 1)
        c.used = true; ClipStore.consume(); refreshChip()
        hint("Code filled", 2500)
    }

    private fun openApp() = startActivity(Intent(this, SettingsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    private fun switchKeyboard() = (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).showInputMethodPicker()

    // ---------- input ----------
    override fun onStartInput(info: EditorInfo?, restarting: Boolean) {
        super.onStartInput(info, restarting)
        if (!restarting) stopVoice()
        hasPartial = false
        buf.setLength(0); enBuf.setLength(0); selecting = false
        val t = info?.inputType ?: 0
        inputType = t
        val cls = t and InputType.TYPE_MASK_CLASS
        val v = t and InputType.TYPE_MASK_VARIATION
        secure = (cls == InputType.TYPE_CLASS_TEXT && (v == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                v == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD || v == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD)) ||
                (cls == InputType.TYPE_CLASS_NUMBER && v == InputType.TYPE_NUMBER_VARIATION_PASSWORD)
        editorMimes = mimesOf(info)
        otpKeyword = Otp.looksLikeCodeField(listOfNotNull(info?.hintText, info?.label).joinToString(" "))
        otpNumeric = cls == InputType.TYPE_CLASS_NUMBER
        numeric = wantsNumpad(info)
        val io = info?.imeOptions ?: 0
        imeAction = if (io and EditorInfo.IME_FLAG_NO_ENTER_ACTION != 0) 0 else io and EditorInfo.IME_MASK_ACTION
    }

    private val codeHint = Regex("\\b(otp|pin|passcode|pass code|verification code|security code|one[- ]time|cvv|cvc)\\b", RegexOption.IGNORE_CASE)

    /** Number pad for number / phone / date fields, and for text fields whose hint or label says passcode, OTP, PIN, verification code ... ("ABC" is always there for letters). */
    private fun wantsNumpad(info: EditorInfo?): Boolean {
        if (info == null) return false
        val t = info.inputType
        when (t and InputType.TYPE_MASK_CLASS) {
            InputType.TYPE_CLASS_NUMBER, InputType.TYPE_CLASS_PHONE, InputType.TYPE_CLASS_DATETIME -> return true
            InputType.TYPE_CLASS_TEXT -> {
                if (t and InputType.TYPE_TEXT_FLAG_MULTI_LINE != 0) return false
                return codeHint.containsMatchIn("${info.hintText ?: ""} ${info.label ?: ""}")
            }
        }
        return false
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        ClipStore.openSession()
        if (::th.isInitialized && Prefs.theme(this).name != th.name) { setInputView(onCreateInputView()); return }
        if (::th.isInitialized) applyNav()
        rootView?.let { clearBehind(it) }
        loadPrefs(); applyHand()
        if (::body.isInitialized) {
            showKeys(); keys?.numpad = numeric; keys?.applySettings(); keys?.sinhala = sinhala; keys?.enterKind = enterKind()
            refreshTabs(); refreshEmojiRow(); updateStrip(); autoShift()
            ShotWatcher.start(this); ShotWatcher.check(this); refreshChip(); chipHandler.post { tryAutoFillOtp() }
        }
    }

    /** The editor moved the cursor away from the word we were composing (user tapped elsewhere): forget that word, never re-insert it. */
    override fun onUpdateSelection(oldSelStart: Int, oldSelEnd: Int, newSelStart: Int, newSelEnd: Int, candidatesStart: Int, candidatesEnd: Int) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        // cursor is at the very start of the field (new field, message just sent, everything deleted): next English letter is a capital
        if (newSelStart == 0 && newSelEnd == 0 && !sinhala && !secure && prefAutoCap) autoShift()
        if (buf.isNotEmpty() && candidatesStart >= 0 && (newSelStart < candidatesStart || newSelStart > candidatesEnd)) { buf.setLength(0); updateStrip() }
    }

    override fun onFinishInputView(finishingInput: Boolean) { stopVoice(); clearAutofill(); super.onFinishInputView(finishingInput) }

    /** The keyboard was closed: the next open is a new session for the paste chip. */
    override fun onWindowHidden() { ClipStore.closeSession(); clearAutofill(); super.onWindowHidden() }
    override fun onFinishInput() { stopVoice(); buf.setLength(0); enBuf.setLength(0); super.onFinishInput() }

    /** English: start of sentence / field asks for capitals -> one-shot Shift, like a normal keyboard. */
    private fun autoShift() {
        val k = keys ?: return
        if (sinhala || secure || numeric || !prefAutoCap) { k.setAutoShift(false); return }
        val ic = currentInputConnection
        k.setAutoShift(ic != null && wantsCaps(ic))
    }

    /** Start of a field or sentence? Asked with the sentence flag forced on, so it also works in chat / search boxes that never ask for capitals. Not in email, web address or filter fields. */
    private fun wantsCaps(ic: InputConnection): Boolean {
        var req = inputType
        val v = inputType and InputType.TYPE_MASK_VARIATION
        if ((inputType and InputType.TYPE_MASK_CLASS) == InputType.TYPE_CLASS_TEXT &&
            v != InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS && v != InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS &&
            v != InputType.TYPE_TEXT_VARIATION_URI && v != InputType.TYPE_TEXT_VARIATION_FILTER) req = req or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        return ic.getCursorCapsMode(req) != 0
    }

    private fun setLang(s: Boolean) {
        Prefs.setInt(this, "lastlang", if (s) 0 else 1)      // remembered, so the keyboard opens in this language next time
        flush(); enBuf.setLength(0); sinhala = s; keys?.sinhala = s
        if (panel != 0) showKeys()
        keys?.showLetters()
        refreshTabs(); updateStrip(); autoShift()
        voice?.let { if (it.active) { it.setLanguage(voiceLang()); hint("Listening · ${voiceLabel()}") } }
    }
    private fun flush() { if (buf.isNotEmpty()) { currentInputConnection?.finishComposingText(); buf.setLength(0); updateStrip() } }
    private fun commit(s: String) { stopVoice(); flush(); enBuf.setLength(0); currentInputConnection?.commitText(s, 1); updateStrip() }

    private fun pick(w: String) {
        stopVoice()
        val ic = currentInputConnection ?: return
        ic.beginBatchEdit()
        ic.setComposingText(w, 1); ic.finishComposingText(); ic.commitText(" ", 1)
        ic.endBatchEdit()
        buf.setLength(0); lastSpaceAt = 0; updateStrip()
    }

    /** Replace the English word being typed with the chosen completion (only if the text before the cursor really is that word). */
    private fun pickEn(w: String) {
        stopVoice()
        val ic = currentInputConnection ?: return
        val n = enBuf.length
        ic.beginBatchEdit()
        val before = ic.getTextBeforeCursor(n, 0)
        if (n > 0 && before != null && before.toString().equals(enBuf.toString(), ignoreCase = true)) ic.deleteSurroundingText(n, 0)
        ic.commitText("$w ", 1)
        ic.endBatchEdit()
        enBuf.setLength(0); lastSpaceAt = 0; updateStrip(); autoShift()
    }

    override fun onKey(c: Char) {
        stopVoice()
        val ic = currentInputConnection ?: return
        if (sinhala && !secure && c.isLetter()) {
            buf.append(c); ic.setComposingText(Transliterator.transliterate(buf.toString()), 1); updateStrip(); return
        }
        flush()
        if (!sinhala && !secure && (c.isLetter() || (c == '\'' && enBuf.isNotEmpty()))) enBuf.append(c) else enBuf.setLength(0)
        ic.commitText(c.toString(), 1)
        updateStrip()
        if (!sinhala && (c == '.' || c == '!' || c == '?')) autoShift()
    }

    override fun onSpace() {
        stopVoice()
        val ic = currentInputConnection ?: return
        ic.beginBatchEdit()
        if (buf.isNotEmpty()) {
            if (prefAutocorrect) Dict.exact(buf.toString())?.let { ic.setComposingText(it, 1) }
            ic.finishComposingText(); buf.setLength(0)
        }
        val now = SystemClock.uptimeMillis()
        var dot = false
        if (prefDblSpace && now - lastSpaceAt < 450) {          // double space -> ". "
            val before = ic.getTextBeforeCursor(2, 0)
            if (before != null && before.length == 2 && before[1] == ' ' && !before[0].isWhitespace() && before[0] !in ".,!?;:") {
                ic.deleteSurroundingText(1, 0); ic.commitText(". ", 1); dot = true
            }
        }
        if (!dot) ic.commitText(" ", 1)
        ic.endBatchEdit()
        lastSpaceAt = if (dot) 0 else now
        enBuf.setLength(0); updateStrip(); autoShift()
    }

    override fun onBackspace() {
        stopVoice()
        val ic = currentInputConnection ?: return
        if (buf.isNotEmpty()) {
            buf.deleteCharAt(buf.length - 1)
            if (buf.isEmpty()) ic.commitText("", 1) else ic.setComposingText(Transliterator.transliterate(buf.toString()), 1)
            updateStrip()
        } else {
            if (enBuf.isNotEmpty()) enBuf.setLength(enBuf.length - 1)
            sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL)
            updateStrip()
            if (!sinhala && enBuf.isEmpty()) autoShift()      // deleted back to a sentence start: capital letter again
        }
    }

    override fun onEnter() {
        stopVoice(); flush(); enBuf.setLength(0)
        val ic = currentInputConnection ?: return
        if (imeAction != 0 && imeAction != EditorInfo.IME_ACTION_NONE && imeAction != EditorInfo.IME_ACTION_UNSPECIFIED) ic.performEditorAction(imeAction)
        else sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER)
        updateStrip(); autoShift()
    }

    override fun onCursor(dir: Int) {
        stopVoice(); flush(); enBuf.setLength(0)
        sendDownUpKeyEvents(if (dir < 0) KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_RIGHT)
        updateStrip()
    }

    override fun onLang() = setLang(!sinhala)
    override fun onPicker() = switchKeyboard()
}

/** Language tab: label, tinted pill and a thin accent underline when active (matches the design). */
class TabView(ctx: Context, label: String, size: Float, private val onTap: () -> Unit) : TextView(ctx) {
    private var active = false
    private var accent = 0
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val d = ctx.resources.displayMetrics.density
    init { text = label; textSize = size; gravity = Gravity.CENTER; typeface = Fonts.get(ctx, 600); setOnClickListener { onTap() } }
    fun setActive(on: Boolean, th: Theme) {
        active = on; accent = th.accent
        setTextColor(if (on) th.text else mixColor(th.text, th.bg, 0.45f))
        background = if (on) GradientDrawable().apply { cornerRadii = floatArrayOf(12 * d, 12 * d, 12 * d, 12 * d, 4 * d, 4 * d, 4 * d, 4 * d); setColor(th.key) } else null
        invalidate()
    }
    override fun onDraw(c: Canvas) {
        super.onDraw(c)
        if (active) { p.color = accent; c.drawRoundRect(width * 0.16f, height - 3 * d, width * 0.84f, height.toFloat(), 1.5f * d, 1.5f * d, p) }
    }
}

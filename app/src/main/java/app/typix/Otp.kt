package app.typix

import android.content.Context

/**
 * One-time codes you copy (for example with "Copy code" on a text message notification).
 * Opt-in: Settings > Clipboard > "Type a copied code in for me". The code is kept in memory for a few minutes only; nothing leaves the phone.
 */
object Otp {
    class Code(val code: String, val at: Long) { @Volatile var used = false }

    @Volatile var latest: Code? = null
        private set
    /** Called on the main thread when a new code arrived. */
    @Volatile var onCode: (() -> Unit)? = null
    const val KEEP_MS = 5 * 60_000L
    const val NUMERIC_FIELD_MS = 2 * 60_000L

    fun enabled(c: Context): Boolean = Prefs.bool(c, "otpfill", false)

    fun offer(code: String) {
        latest = Code(code, System.currentTimeMillis())
        android.os.Handler(android.os.Looper.getMainLooper()).post { onCode?.invoke() }
    }

    fun fresh(): Code? {
        val l = latest ?: return null
        return if (l.used || System.currentTimeMillis() - l.at > KEEP_MS) null else l
    }

    /** A copied text that is a code: just digits (4-8), or a short message that talks about a code. */
    fun fromCopy(text: String): String? {
        val t = text.trim()
        if (t.matches(Regex("\\d{4,8}"))) return t
        return if (t.length <= 200) parse(t) else null
    }

    // ---------- reading a code out of a message ----------
    private val keyword = Regex("(\\botp\\b|one[- ]?time|verification|verify|passcode|pass code|security code|auth(entication)? code|login code|confirmation code|activation code|\\bcode\\b|\\bpin\\b|2fa|කේත)", RegexOption.IGNORE_CASE)
    private val split = Regex("\\b(\\d{3})[ -](\\d{3})\\b")
    private val digits = Regex("(?<![\\d.,])(\\d{4,8})(?!\\d)(?![.,]\\d)")

    /** The code in a message that talks about a code / OTP / PIN, or null. The digits nearest to that word win. */
    fun parse(text: String): String? {
        val kw = keyword.find(text) ?: return null
        val t = split.replace(text) { it.groupValues[1] + it.groupValues[2] }
        val k = keyword.find(t)?.range?.first ?: kw.range.first
        return digits.findAll(t).minByOrNull { Math.abs(it.range.first - k) }?.groupValues?.get(1)
    }

    // ---------- is this text box asking for a code? ----------
    private val fieldWord = Regex("(\\botp\\b|one[- ]?time|verif|passcode|pass code|security code|sms|authenticat|2fa|confirmation code|activation|\\bcode\\b)", RegexOption.IGNORE_CASE)
    private val notCode = Regex("(promo|coupon|zip|postal|post code|country|area|referral|invite|voucher|gift)", RegexOption.IGNORE_CASE)
    fun looksLikeCodeField(label: String): Boolean = fieldWord.containsMatchIn(label) && !notCode.containsMatchIn(label)
}

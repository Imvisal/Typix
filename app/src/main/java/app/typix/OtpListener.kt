package app.typix

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/**
 * Only runs when you switch on "Fill codes from messages" and give Notification access.
 * Looks at message notifications for a one-time code and hands just the digits to the keyboard; nothing is stored or sent.
 */
class OtpListener : NotificationListenerService() {
    private val smsApps = setOf(
        "com.google.android.apps.messaging", "com.samsung.android.messaging", "com.android.mms", "com.android.messaging",
        "com.miui.mms", "com.oneplus.mms", "com.coloros.mms", "com.vivo.mms", "com.sonyericsson.conversations", "com.motorola.messaging"
    )

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        try {
            val n = sbn?.notification ?: return
            if (sbn.packageName == packageName) return
            if (!Prefs.bool(this, "otpauto", false)) return
            if (n.category != Notification.CATEGORY_MESSAGE && sbn.packageName !in smsApps) return
            val x = n.extras ?: return
            val text = listOfNotNull(x.getCharSequence(Notification.EXTRA_TEXT), x.getCharSequence(Notification.EXTRA_BIG_TEXT))
                .joinToString("\n") { it.toString() }
            val code = Otp.parse(text) ?: return
            ClipStore.offerText(code)           // also on the Paste button, in case the box is not recognised as a code box
            Otp.offer(code)
        } catch (e: Exception) { }
    }
}

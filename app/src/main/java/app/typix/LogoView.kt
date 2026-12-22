package app.typix

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.view.View

/** The Typix toolbar logo: the app icon (blue speech-bubble keyboard). Always the same, whatever the theme. */
class LogoView(ctx: Context, @Suppress("UNUSED_PARAMETER") accent: Int) : View(ctx) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val src = Rect(); private val dst = Rect()
    override fun onDraw(c: Canvas) {
        val b = bmp ?: BitmapFactory.decodeResource(resources, R.drawable.typix_logo).also { bmp = it } ?: return
        src.set(0, 0, b.width, b.height); dst.set(0, 0, width, height)
        c.drawBitmap(b, src, dst, p)
    }
    companion object { @Volatile private var bmp: Bitmap? = null }
}

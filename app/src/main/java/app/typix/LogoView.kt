package app.typix

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.view.View

/** The Typix mark (speech-bubble keyboard) without any background: white on dark surfaces, blue on light ones. */
class LogoView(ctx: Context, private val onLight: Boolean) : View(ctx) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val src = Rect(); private val dst = Rect()
    override fun onDraw(c: Canvas) {
        val b = (if (onLight) blue else white) ?: BitmapFactory.decodeResource(resources, if (onLight) R.drawable.typix_mark_blue else R.drawable.typix_mark_white)
            .also { if (onLight) blue = it else white = it } ?: return
        src.set(0, 0, b.width, b.height); dst.set(0, 0, width, height)
        c.drawBitmap(b, src, dst, p)
    }
    companion object { @Volatile private var white: Bitmap? = null; @Volatile private var blue: Bitmap? = null }
}

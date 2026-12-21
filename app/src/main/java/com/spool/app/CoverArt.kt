package com.spool.app

import android.graphics.*
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import java.io.ByteArrayOutputStream

/** A clean cover made from the title, for playlists whose source has no artwork. */
object CoverArt {
    fun generate(title: String): ByteArray {
        val size = 600
        val bm = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(bm)
        val hue = ((title.hashCode() and 0x7fffffff) % 360).toFloat()
        val top = Color.HSVToColor(floatArrayOf(hue, 0.55f, 0.82f))
        val bottom = Color.HSVToColor(floatArrayOf((hue + 45f) % 360f, 0.65f, 0.45f))
        val bg = Paint().apply { shader = LinearGradient(0f, 0f, size.toFloat(), size.toFloat(), top, bottom, Shader.TileMode.CLAMP) }
        c.drawRect(0f, 0f, size.toFloat(), size.toFloat(), bg)

        val text = title.trim().ifBlank { "Playlist" }
        val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; typeface = Typeface.DEFAULT_BOLD }
        var ts = 88f
        var layout: StaticLayout
        do {
            tp.textSize = ts
            layout = StaticLayout.Builder.obtain(text, 0, text.length, tp, size - 120)
                .setAlignment(Layout.Alignment.ALIGN_CENTER).setMaxLines(5).setEllipsize(TextUtils.TruncateAt.END).build()
            ts -= 6f
        } while (layout.height > size - 160 && ts > 30f)
        c.save()
        c.translate(60f, (size - layout.height) / 2f)
        layout.draw(c)
        c.restore()

        val out = ByteArrayOutputStream()
        bm.compress(Bitmap.CompressFormat.JPEG, 90, out)
        return out.toByteArray()
    }
}

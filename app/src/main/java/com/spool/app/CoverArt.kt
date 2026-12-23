package com.spool.app

import android.graphics.*
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import java.io.ByteArrayOutputStream

/** A clean cover made from the title, for playlists whose source has no artwork. */
object CoverArt {
    fun generate(title: String, style: Int = 0): ByteArray {
        val size = 600
        val bm = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(bm)
        val hue = ((title.hashCode() and 0x7fffffff) % 360).toFloat()
        val top = Color.HSVToColor(floatArrayOf(hue, 0.55f, 0.82f))
        val bottom = Color.HSVToColor(floatArrayOf((hue + 45f) % 360f, 0.65f, 0.45f))
        val bg = Paint().apply { shader = LinearGradient(0f, 0f, size.toFloat(), size.toFloat(), top, bottom, Shader.TileMode.CLAMP) }
        c.drawRect(0f, 0f, size.toFloat(), size.toFloat(), bg)
        val s = size.toFloat()
        when (style) {
            1 -> { // solid colour with a soft circle
                c.drawColor(Color.HSVToColor(floatArrayOf((hue + 20f) % 360f, 0.6f, 0.55f)))
                c.drawCircle(s * 0.82f, s * 0.18f, s * 0.38f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(60, 255, 255, 255) })
                c.drawCircle(s * 0.1f, s * 0.95f, s * 0.3f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(40, 0, 0, 0) })
            }
            2 -> { // diagonal stripes
                c.drawColor(Color.HSVToColor(floatArrayOf(hue, 0.5f, 0.78f)))
                val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(50, 255, 255, 255); strokeWidth = 46f }
                var x = -s
                while (x < s * 2) { c.drawLine(x, s, x + s, 0f, p); x += 110f }
            }
            3 -> { // two tones, split across the middle
                c.drawColor(Color.HSVToColor(floatArrayOf((hue + 180f) % 360f, 0.55f, 0.35f)))
                val path = Path().apply { moveTo(0f, 0f); lineTo(s, 0f); lineTo(0f, s); close() }
                c.drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.HSVToColor(floatArrayOf(hue, 0.6f, 0.85f)) })
            }
        }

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

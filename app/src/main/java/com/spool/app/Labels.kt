package com.spool.app

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Printable labels for Make Your Own cards. A Yoto card is 54 x 85.6 mm. */
object Labels {
    const val CARD_W = 54f
    const val CARD_H = 85.6f
    const val SMALL_W = 51f   // slightly smaller, leaves a thin white edge that is easier to cut and stick
    const val SMALL_H = 82.6f

    val PALETTE = intArrayOf(
        0xFF3F3A74.toInt(), 0xFFC9531F.toInt(), 0xFF2F7773.toInt(), 0xFFE4B83A.toInt(), 0xFFD14D72.toInt(),
        0xFF4A8FD6.toInt(), 0xFF55A361.toInt(), 0xFFFFFFFF.toInt(), 0xFF222222.toInt()
    )

    /** textPos 0 bottom, 1 top, 2 none. fit 0 fill the label (crops), 1 fit inside. */
    data class Style(
        val title: String, val textPos: Int = 0, val lightText: Boolean = true,
        val bg: Int = 0, val fit: Int = 0, val small: Boolean = false, val guides: Boolean = true, val copies: Int = 1
    )

    /** Draws one label into the box x, y, w, h. Works on any canvas, in any unit. */
    fun draw(c: Canvas, x: Float, y: Float, w: Float, h: Float, cover: Bitmap?, st: Style) {
        c.save()
        c.clipRect(x, y, x + w, y + h)
        c.drawRect(x, y, x + w, y + h, Paint().apply { color = PALETTE[st.bg.coerceIn(0, PALETTE.size - 1)] })
        if (cover != null && cover.width > 0 && cover.height > 0) {
            val s = if (st.fit == 0) maxOf(w / cover.width, h / cover.height) else minOf(w / cover.width, h / cover.height)
            val dw = cover.width * s
            val dh = cover.height * s
            c.drawBitmap(
                cover, null,
                RectF(x + (w - dw) / 2, y + (h - dh) / 2, x + (w + dw) / 2, y + (h + dh) / 2),
                Paint(Paint.FILTER_BITMAP_FLAG)
            )
        }
        if (st.textPos != 2 && st.title.isNotBlank()) {
            val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                textSize = w * 0.105f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                color = if (st.lightText) 0xFFFFFFFF.toInt() else 0xFF000000.toInt()
            }
            val tw = (w * 0.86f).toInt().coerceAtLeast(1)
            val layout = StaticLayout.Builder.obtain(st.title, 0, st.title.length, tp, tw)
                .setAlignment(Layout.Alignment.ALIGN_CENTER)
                .setMaxLines(4).setEllipsize(TextUtils.TruncateAt.END).build()
            val pad = w * 0.05f
            val bandH = layout.height + pad * 2
            val by = if (st.textPos == 0) y + h - bandH else y
            c.drawRect(x, by, x + w, by + bandH, Paint().apply {
                color = if (st.lightText) 0xB3000000.toInt() else 0xB3FFFFFF.toInt()
            })
            c.save()
            c.translate(x + (w - tw) / 2f, by + pad)
            layout.draw(c)
            c.restore()
        }
        c.restore()
    }

    fun preview(cover: Bitmap?, st: Style, widthPx: Int = 540): Bitmap {
        val w = widthPx
        val h = (widthPx * CARD_H / CARD_W).toInt()
        val bm = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bm)
        c.drawColor(0xFFFFFFFF.toInt())
        val lw = if (st.small) w * SMALL_W / CARD_W else w.toFloat()
        val lh = if (st.small) h * SMALL_H / CARD_H else h.toFloat()
        draw(c, (w - lw) / 2, (h - lh) / 2, lw, lh, cover, st)
        return bm
    }

    /** An A4 sheet, three labels across and three down, as many sheets as copies need. */
    fun pdf(ctx: Context, cover: Bitmap?, st: Style, name: String): File {
        val pt = 72f / 25.4f
        val pageW = 595
        val pageH = 842
        val cw = CARD_W * pt
        val ch = CARD_H * pt
        val gap = 4f * pt
        val cols = 3
        val rows = 3
        val left = (pageW - (cols * cw + (cols - 1) * gap)) / 2
        val top = (pageH - (rows * ch + (rows - 1) * gap)) / 2
        val perPage = cols * rows
        val pages = (st.copies + perPage - 1) / perPage
        val doc = PdfDocument()
        try {
            for (p in 0 until pages) {
                val page = doc.startPage(PdfDocument.PageInfo.Builder(pageW, pageH, p + 1).create())
                val c = page.canvas
                for (i in 0 until minOf(perPage, st.copies - p * perPage)) {
                    val cx = left + (i % cols) * (cw + gap)
                    val cy = top + (i / cols) * (ch + gap)
                    val lw = if (st.small) SMALL_W * pt else cw
                    val lh = if (st.small) SMALL_H * pt else ch
                    val lx = cx + (cw - lw) / 2
                    val ly = cy + (ch - lh) / 2
                    draw(c, lx, ly, lw, lh, cover, st)
                    if (st.guides) c.drawRect(lx - 0.3f, ly - 0.3f, lx + lw + 0.3f, ly + lh + 0.3f, Paint().apply {
                        style = Paint.Style.STROKE
                        strokeWidth = 0.4f
                        color = 0xFFBBBBBB.toInt()
                    })
                }
                doc.finishPage(page)
            }
            val dir = File(ctx.cacheDir, "labels").apply { mkdirs() }
            val file = File(dir, name.replace(Regex("[^A-Za-z0-9 ._-]"), "").trim().ifBlank { "label" } + " label.pdf")
            file.outputStream().use { doc.writeTo(it) }
            return file
        } finally {
            doc.close()
        }
    }

    private fun uri(ctx: Context, f: File) = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", f)

    fun share(ctx: Context, f: File) {
        val send = Intent(Intent.ACTION_SEND).setType("application/pdf")
            .putExtra(Intent.EXTRA_STREAM, uri(ctx, f))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        ctx.startActivity(Intent.createChooser(send, "Save or share label").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    fun open(ctx: Context, f: File) {
        val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri(ctx, f), "application/pdf")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        ctx.startActivity(Intent.createChooser(view, "Open label").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

@Composable
internal fun LabelDialog(title: String, coverUrl: String?, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var cover by remember { mutableStateOf<Bitmap?>(null) }
    var style by remember { mutableStateOf(Labels.Style(title)) }
    var busy by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(coverUrl) {
        if (!coverUrl.isNullOrBlank()) cover = withContext(Dispatchers.IO) {
            runCatching { ImageCache.bytes(coverUrl).let { BitmapFactory.decodeByteArray(it, 0, it.size) } }.getOrNull()
        }
    }
    val preview = remember(cover, style) { Labels.preview(cover, style).asImageBitmap() }

    fun make(then: (File) -> Unit) {
        busy = true
        note = null
        scope.launch {
            try {
                val f = withContext(Dispatchers.IO) { Labels.pdf(ctx, cover, style, title) }
                then(f)
            } catch (e: Exception) {
                note = "Couldn't make the PDF: ${e.message}"
            }
            busy = false
        }
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            Modifier.widthIn(max = 640.dp).fillMaxWidth(0.96f).fillMaxHeight(0.92f),
            shape = MaterialTheme.shapes.extraLarge, tonalElevation = 6.dp
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Card label", style = MaterialTheme.typography.titleMedium)
                Column(
                    Modifier.weight(1f).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        Image(
                            bitmap = preview, contentDescription = "Label preview",
                            modifier = Modifier.height(280.dp).border(1.dp, MaterialTheme.colorScheme.outlineVariant)
                        )
                    }
                    Hint("Yoto cards are 54 × 85.6 mm. Sheets are A4, three labels across and three down.")
                    OutlinedTextField(
                        value = style.title, onValueChange = { style = style.copy(title = it) },
                        label = { Text("Title on the label") }, singleLine = true, modifier = Modifier.fillMaxWidth()
                    )
                    Text("Title position", style = MaterialTheme.typography.labelLarge)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("Bottom", "Top", "No title").forEachIndexed { i, l ->
                            FilterChip(selected = style.textPos == i, onClick = { style = style.copy(textPos = i) }, label = { Text(l) })
                        }
                    }
                    Text("Title colour", style = MaterialTheme.typography.labelLarge)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = style.lightText, onClick = { style = style.copy(lightText = true) }, label = { Text("White") })
                        FilterChip(selected = !style.lightText, onClick = { style = style.copy(lightText = false) }, label = { Text("Black") })
                    }
                    Text("Picture", style = MaterialTheme.typography.labelLarge)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = style.fit == 0, onClick = { style = style.copy(fit = 0) }, label = { Text("Fill the label") })
                        FilterChip(selected = style.fit == 1, onClick = { style = style.copy(fit = 1) }, label = { Text("Fit inside") })
                    }
                    Text("Background colour", style = MaterialTheme.typography.labelLarge)
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Labels.PALETTE.forEachIndexed { i, col ->
                            Box(
                                Modifier.size(36.dp)
                                    .background(androidx.compose.ui.graphics.Color(col), CircleShape)
                                    .border(
                                        if (style.bg == i) 3.dp else 1.dp,
                                        if (style.bg == i) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                                        CircleShape
                                    )
                                    .clickable { style = style.copy(bg = i) }
                            )
                        }
                    }
                    Hint("Shows behind the picture when it is set to Fit inside, or when there is no picture.")
                    Text("Copies: ${style.copies}", style = MaterialTheme.typography.labelLarge)
                    Slider(
                        value = style.copies.toFloat(), onValueChange = { style = style.copy(copies = it.toInt()) },
                        valueRange = 1f..9f, steps = 7
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Cut-friendly size")
                            Hint("51 × 82.6 mm, a little smaller than the card, so a hand cut doesn't have to be exact.")
                        }
                        Switch(checked = style.small, onCheckedChange = { style = style.copy(small = it) })
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Cut guides")
                            Hint("A thin grey line around each label. Turn off for pre-cut sticker sheets.")
                        }
                        Switch(checked = style.guides, onCheckedChange = { style = style.copy(guides = it) })
                    }
                    note?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                    TextButton(onClick = onDismiss) { Text("Close") }
                    OutlinedButton(onClick = { make { Labels.open(ctx, it) } }, enabled = !busy) { Text("Open to print") }
                    Button(onClick = { make { Labels.share(ctx, it) } }, enabled = !busy) { Text(if (busy) "Making…" else "Save PDF") }
                }
            }
        }
    }
}

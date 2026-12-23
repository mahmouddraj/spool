package com.spool.app

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.ui.draw.shadow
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
    const val CORNER_MM = 3.18f

    val PALETTE = intArrayOf(
        0xFF3F3A74.toInt(), 0xFFC9531F.toInt(), 0xFF2F7773.toInt(), 0xFFE4B83A.toInt(), 0xFFD14D72.toInt(),
        0xFF4A8FD6.toInt(), 0xFF55A361.toInt(), 0xFFFFFFFF.toInt(), 0xFF222222.toInt()
    )

    /** textPos 0 bottom, 1 top, 2 none. fit 0 fill the label (crops), 1 fit inside. frame 0 none, 1 thin line, 2 thick border. */
    data class Style(
        val title: String, val textPos: Int = 2, val lightText: Boolean = true,
        val bg: Int = 0, val fit: Int = 0, val frame: Int = 0,
        val zoom: Float = 1f, val panX: Float = 0f, val panY: Float = 0f
    )

    class Slot(val style: Style, val cover: Bitmap?, val original: Bitmap?)

    /** paper 0 A4, 1 US Letter */
    data class Sheet(val paper: Int = 0, val small: Boolean = false, val guides: Boolean = true, val rounded: Boolean = false, val bleed: Boolean = false)

    val THEMES: List<Pair<String, (Style) -> Style>> = listOf(
        "Classic" to { s: Style -> s.copy(lightText = true, fit = 0, frame = 0, zoom = 1f, panX = 0f, panY = 0f) },
        "Bold" to { s: Style -> s.copy(bg = 1, fit = 1, lightText = true, frame = 1) },
        "Night" to { s: Style -> s.copy(bg = 8, fit = 1, lightText = true, frame = 1) },
        "Sunshine" to { s: Style -> s.copy(bg = 3, fit = 1, lightText = false, frame = 2) },
        "Ocean" to { s: Style -> s.copy(bg = 5, fit = 1, lightText = true, frame = 2) },
        "Minimal" to { s: Style -> s.copy(bg = 7, fit = 1, lightText = false, frame = 0) }
    )

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("label_designs", Context.MODE_PRIVATE)

    /** Remembers how a playlist's label was styled (not the picture), plus the last sheet settings. */
    fun saveDesign(ctx: Context, st: Style) {
        if (st.title.isBlank()) return
        prefs(ctx).edit().putString("s:" + st.title.trim().lowercase(),
            listOf(st.textPos, if (st.lightText) 1 else 0, st.bg, st.fit, st.frame, st.zoom, st.panX, st.panY).joinToString(",")).apply()
    }

    fun loadDesign(ctx: Context, title: String): Style {
        val base = Style(title)
        val p = prefs(ctx).getString("s:" + title.trim().lowercase(), null)?.split(",") ?: return base
        return runCatching {
            base.copy(
                textPos = p[0].toInt(), lightText = p[1] == "1", bg = p[2].toInt(), fit = p[3].toInt(), frame = p[4].toInt(),
                zoom = p[5].toFloat(), panX = p[6].toFloat(), panY = p[7].toFloat()
            )
        }.getOrDefault(base)
    }

    fun saveSheet(ctx: Context, s: Sheet) {
        prefs(ctx).edit().putString("sheet", listOf(s.paper, s.small, s.guides, s.rounded, s.bleed).joinToString(",")).apply()
    }

    fun loadSheet(ctx: Context): Sheet {
        val p = prefs(ctx).getString("sheet", null)?.split(",") ?: return Sheet()
        return runCatching { Sheet(p[0].toInt(), p[1].toBoolean(), p[2].toBoolean(), p[3].toBoolean(), p[4].toBoolean()) }.getOrDefault(Sheet())
    }

    /** Size the picture is drawn at inside a w x h label. */
    fun pictureSize(cover: Bitmap, w: Float, h: Float, st: Style): Pair<Float, Float> {
        val base = if (st.fit == 0) maxOf(w / cover.width, h / cover.height) * st.zoom else minOf(w / cover.width, h / cover.height)
        return cover.width * base to cover.height * base
    }

    /** Draws one label into the box x, y, w, h. Works on any canvas, in any unit. */
    fun draw(c: Canvas, x: Float, y: Float, w: Float, h: Float, cover: Bitmap?, st: Style, rounded: Boolean) {
        c.save()
        if (rounded) {
            val r = w * CORNER_MM / CARD_W
            c.clipPath(Path().apply { addRoundRect(RectF(x, y, x + w, y + h), r, r, Path.Direction.CW) })
        } else c.clipRect(x, y, x + w, y + h)
        c.drawRect(x, y, x + w, y + h, Paint().apply { color = PALETTE[st.bg.coerceIn(0, PALETTE.size - 1)] })
        if (cover != null && cover.width > 0 && cover.height > 0) {
            val (dw, dh) = pictureSize(cover, w, h, st)
            val ox = if (st.fit == 0) st.panX * maxOf(0f, dw - w) / 2f else 0f
            val oy = if (st.fit == 0) st.panY * maxOf(0f, dh - h) / 2f else 0f
            c.drawBitmap(
                cover, null,
                RectF(x + (w - dw) / 2 + ox, y + (h - dh) / 2 + oy, x + (w + dw) / 2 + ox, y + (h + dh) / 2 + oy),
                Paint(Paint.FILTER_BITMAP_FLAG)
            )
        }
        val ink = if (st.lightText) 0xFFFFFFFF.toInt() else 0xFF000000.toInt()
        if (st.frame == 1) c.drawRect(x + w * 0.04f, y + w * 0.04f, x + w * 0.96f, y + h - w * 0.04f, Paint().apply {
            style = Paint.Style.STROKE; strokeWidth = w * 0.012f; color = ink; isAntiAlias = true
        })
        if (st.frame == 2) c.drawRect(x + w * 0.02f, y + w * 0.02f, x + w * 0.98f, y + h - w * 0.02f, Paint().apply {
            style = Paint.Style.STROKE; strokeWidth = w * 0.04f; color = ink; isAntiAlias = true
        })
        if (st.textPos != 2 && st.title.isNotBlank()) {
            val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                textSize = w * 0.105f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                color = ink
            }
            val tw = (w * 0.80f).toInt().coerceAtLeast(1)
            val layout = StaticLayout.Builder.obtain(st.title, 0, st.title.length, tp, tw)
                .setAlignment(Layout.Alignment.ALIGN_CENTER)
                .setMaxLines(4).setEllipsize(TextUtils.TruncateAt.END).build()
            val pad = w * 0.06f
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

    fun preview(cover: Bitmap?, st: Style, sheet: Sheet, widthPx: Int = 540): Bitmap {
        val w = widthPx
        val h = (widthPx * CARD_H / CARD_W).toInt()
        val bm = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bm)
        c.drawColor(0xFFFFFFFF.toInt())
        val lw = if (sheet.small) w * SMALL_W / CARD_W else w.toFloat()
        val lh = if (sheet.small) h * SMALL_H / CARD_H else h.toFloat()
        draw(c, (w - lw) / 2, (h - lh) / 2, lw, lh, cover, st, sheet.rounded)
        return bm
    }

    /** Sheets of three labels across and three down, on A4 or US Letter, as many pages as the labels need. */
    fun pdf(ctx: Context, slots: List<Slot>, sheet: Sheet, name: String): File {
        val pt = 72f / 25.4f
        val pageW = if (sheet.paper == 1) 612 else 595
        val pageH = if (sheet.paper == 1) 792 else 842
        val cw = CARD_W * pt
        val ch = CARD_H * pt
        val gap = 4f * pt
        val cols = 3
        val rows = 3
        val left = (pageW - (cols * cw + (cols - 1) * gap)) / 2
        val top = (pageH - (rows * ch + (rows - 1) * gap)) / 2
        val perPage = cols * rows
        val pages = (slots.size + perPage - 1) / perPage
        val bleed = if (sheet.bleed && !sheet.small) 1f * pt else 0f
        val doc = PdfDocument()
        try {
            for (p in 0 until pages) {
                val page = doc.startPage(PdfDocument.PageInfo.Builder(pageW, pageH, p + 1).create())
                val c = page.canvas
                for (i in 0 until minOf(perPage, slots.size - p * perPage)) {
                    val slot = slots[p * perPage + i]
                    val cx = left + (i % cols) * (cw + gap)
                    val cy = top + (i / cols) * (ch + gap)
                    val lw = if (sheet.small) SMALL_W * pt else cw
                    val lh = if (sheet.small) SMALL_H * pt else ch
                    val lx = cx + (cw - lw) / 2
                    val ly = cy + (ch - lh) / 2
                    if (bleed > 0f) draw(c, lx - bleed, ly - bleed, lw + 2 * bleed, lh + 2 * bleed, slot.cover, slot.style, false)
                    else draw(c, lx, ly, lw, lh, slot.cover, slot.style, sheet.rounded)
                    if (sheet.guides) {
                        val g = Paint().apply { style = Paint.Style.STROKE; strokeWidth = 0.4f; color = 0xFFBBBBBB.toInt() }
                        if (sheet.rounded) {
                            val r = lw * CORNER_MM / CARD_W
                            c.drawRoundRect(RectF(lx - 0.3f, ly - 0.3f, lx + lw + 0.3f, ly + lh + 0.3f), r, r, g)
                        } else c.drawRect(lx - 0.3f, ly - 0.3f, lx + lw + 0.3f, ly + lh + 0.3f, g)
                    }
                }
                doc.finishPage(page)
            }
            val dir = File(ctx.cacheDir, "labels").apply { mkdirs() }
            val file = File(dir, name.replace(Regex("[^A-Za-z0-9 ._-]"), "").trim().ifBlank { "labels" } + " label.pdf")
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

    /** Decodes a picture, shrunk so a big photo doesn't use too much memory. */
    fun decode(bytes: ByteArray, maxSide: Int = 1600): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > maxSide * 2) sample *= 2
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
    }
}

class LabelSource(val title: String, val coverUrl: String?)

@Composable
internal fun LabelDialog(sources: List<LabelSource>, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var slots by remember { mutableStateOf(sources.map { Labels.Slot(Labels.loadDesign(ctx, it.title), null, null) }) }
    var sel by remember { mutableStateOf(0) }
    var sheet by remember { mutableStateOf(Labels.loadSheet(ctx)) }
    var page by remember { mutableStateOf(0) }
    var tab by remember { mutableStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf<String?>(null) }
    val perPage = 9

    LaunchedEffect(Unit) {
        sources.forEachIndexed { i, src ->
            if (!src.coverUrl.isNullOrBlank()) {
                val bm = withContext(Dispatchers.IO) { runCatching { Labels.decode(ImageCache.bytes(src.coverUrl)) }.getOrNull() }
                if (bm != null) slots = slots.toMutableList().also { l ->
                    if (i < l.size) l[i] = Labels.Slot(l[i].style, bm, bm)
                } else note = "Couldn't load a cover picture. You can choose a photo or make one from the title."
            }
        }
    }
    val undoStack = remember { mutableStateListOf<List<Labels.Slot>>() }
    val redoStack = remember { mutableStateListOf<List<Labels.Slot>>() }
    var lastSnap by remember { mutableStateOf(0L) }
    var zoomed by remember { mutableStateOf(false) }
    /** Saves the current labels for Undo. Quick bursts of edits (a slider drag) count as one step. */
    fun snap(force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (force || now - lastSnap > 700) {
            undoStack.add(slots)
            if (undoStack.size > 30) undoStack.removeAt(0)
            redoStack.clear()
        }
        lastSnap = now
    }
    fun update(f: (Labels.Slot) -> Labels.Slot) {
        if (sel in slots.indices) { snap(); slots = slots.toMutableList().also { it[sel] = f(it[sel]) } }
    }
    fun style(f: (Labels.Style) -> Labels.Style) = update { Labels.Slot(f(it.style), it.cover, it.original) }

    val photo = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) scope.launch {
            val bm = withContext(Dispatchers.IO) { runCatching { Labels.decode(readBytes(ctx, uri)) }.getOrNull() }
            if (bm != null) update { Labels.Slot(it.style.copy(zoom = 1f, panX = 0f, panY = 0f), bm, it.original) }
            else note = "Couldn't read that picture."
        }
    }

    fun make(then: (File) -> Unit) {
        busy = true
        note = null
        scope.launch {
            try {
                val name = slots.firstOrNull()?.style?.title.orEmpty()
                slots.forEach { Labels.saveDesign(ctx, it.style) }
                ctx.getSharedPreferences("prefs", 0).edit().putBoolean("label_made", true).apply()
                Labels.saveSheet(ctx, sheet)
                val f = withContext(Dispatchers.IO) { Labels.pdf(ctx, slots, sheet, if (slots.size > 1) "Labels" else name) }
                then(f)
            } catch (e: Exception) {
                note = "Couldn't make the PDF: ${e.message}"
            }
            busy = false
        }
    }

    if (zoomed && slots.getOrNull(sel) != null) Dialog(onDismissRequest = { zoomed = false }) {
        val c0 = slots[sel]
        val big = remember(c0, sheet) { Labels.preview(c0.cover, c0.style, sheet, 900).asImageBitmap() }
        Image(big, contentDescription = "Label, full size. Tap to close.", modifier = Modifier.fillMaxWidth().clickable { zoomed = false })
    }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            BoxWithConstraints {
                val wide = maxWidth >= 700.dp
                val cur = slots.getOrNull(sel)

                // ---- the pieces ----
                val header: @Composable () -> Unit = {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, contentDescription = "Close") }
                        Column(Modifier.weight(1f)) {
                            Text("Card labels", style = MaterialTheme.typography.titleLarge)
                            val pages = (slots.size + perPage - 1) / perPage
                            Hint("${slots.size} label${if (slots.size == 1) "" else "s"} · $pages page${if (pages == 1) "" else "s"} · ${if (sheet.paper == 1) "US Letter" else "A4"}")
                        }
                        TextButton(onClick = {
                            if (undoStack.isNotEmpty()) { redoStack.add(slots); slots = undoStack.removeAt(undoStack.size - 1); sel = sel.coerceIn(0, slots.size - 1) }
                        }, enabled = undoStack.isNotEmpty()) { Text("Undo") }
                        TextButton(onClick = {
                            if (redoStack.isNotEmpty()) { undoStack.add(slots); slots = redoStack.removeAt(redoStack.size - 1); sel = sel.coerceIn(0, slots.size - 1) }
                        }, enabled = redoStack.isNotEmpty()) { Text("Redo") }
                        OutlinedButton(onClick = { make { Labels.open(ctx, it) } }, enabled = !busy) { Text("Print") }
                        Spacer(Modifier.width(8.dp))
                        Button(onClick = { make { Labels.share(ctx, it) } }, enabled = !busy) { Text(if (busy) "…" else "Save") }
                        Spacer(Modifier.width(8.dp))
                    }
                }

                val strip: @Composable () -> Unit = {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(horizontal = 16.dp)) {
                            itemsIndexed(slots) { i, sl ->
                                val thumb = remember(sl, sheet.rounded) {
                                    Labels.preview(sl.cover, sl.style, Labels.Sheet(rounded = sheet.rounded), 150).asImageBitmap()
                                }
                                Image(
                                    bitmap = thumb, contentDescription = "Label ${i + 1}",
                                    modifier = Modifier.height(72.dp)
                                        .border(if (i == sel) 3.dp else 1.dp, if (i == sel) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant)
                                        .clickable { sel = i }
                                )
                            }
                        }
                        Row(Modifier.padding(horizontal = 8.dp)) {
                            TextButton(onClick = { if (cur != null) { snap(true); slots = slots + slots[sel]; sel = slots.size - 1 } }) { Text("Duplicate") }
                            TextButton(onClick = {
                                if (cur != null) {
                                    snap(true)
                                    val fill = if (slots.size % perPage == 0) slots.size + perPage else ((slots.size + perPage - 1) / perPage) * perPage
                                    val base = slots
                                    // one label: repeat it. Several: cycle through all of them
                                    slots = slots + List(fill - base.size) { if (base.size == 1) base[sel] else base[it % base.size] }
                                }
                            }) { Text("Fill the sheet") }
                            TextButton(onClick = {
                                if (slots.size > 1) { snap(true); slots = slots.toMutableList().also { it.removeAt(sel) }; sel = sel.coerceAtMost(slots.size - 1) }
                            }, enabled = slots.size > 1) { Text("Remove") }
                        }
                    }
                }

                val previewBox: @Composable (Modifier) -> Unit = { mod ->
                    Box(mod.fillMaxWidth().padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
                        if (cur != null) {
                            val big = remember(cur, sheet) { Labels.preview(cur.cover, cur.style, sheet).asImageBitmap() }
                            Image(
                                bitmap = big, contentDescription = "Label preview",
                                modifier = Modifier.fillMaxHeight().aspectRatio(Labels.CARD_W / Labels.CARD_H)
                                    .shadow(6.dp)
                                    .clickable(onClickLabel = "Enlarge preview") { zoomed = true }
                                    .pointerInput(sel, cur.cover) {
                                        detectTransformGestures { _, pan, zoom, _ ->
                                            val c0 = cur.cover
                                            if (c0 != null && cur.style.fit == 0) {
                                                val w = size.width.toFloat()
                                                val h = size.height.toFloat()
                                                val z = (cur.style.zoom * zoom).coerceIn(1f, 4f)
                                                val (dw, dh) = Labels.pictureSize(c0, w, h, cur.style.copy(zoom = z))
                                                style {
                                                    it.copy(
                                                        zoom = z,
                                                        panX = (it.panX + pan.x / maxOf(1f, (dw - w) / 2f)).coerceIn(-1f, 1f),
                                                        panY = (it.panY + pan.y / maxOf(1f, (dh - h) / 2f)).coerceIn(-1f, 1f)
                                                    )
                                                }
                                            }
                                        }
                                    }
                            )
                        }
                    }
                }

                val controls: @Composable ColumnScope.() -> Unit = {
                    ScrollableTabRow(selectedTabIndex = tab, edgePadding = 8.dp) {
                        listOf("Style", "Picture", "Text", "Sheet").forEachIndexed { i, l ->
                            Tab(selected = tab == i, onClick = { tab = i }, text = { Text(l) })
                        }
                    }
                    Column(
                        Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 120.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        when (tab) {
                            0 -> if (cur != null) {
                                Text("Themes", style = MaterialTheme.typography.titleSmall)
                                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Labels.THEMES.forEach { (n, f) ->
                                        val t = remember(cur, sheet.rounded) {
                                            Labels.preview(cur.cover, f(cur.style), Labels.Sheet(rounded = sheet.rounded), 160).asImageBitmap()
                                        }
                                        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.clickable { style(f) }) {
                                            Image(t, contentDescription = n, modifier = Modifier.height(110.dp).border(1.dp, MaterialTheme.colorScheme.outlineVariant))
                                            Text(n, style = MaterialTheme.typography.labelMedium)
                                        }
                                    }
                                }
                                Text("Frame", style = MaterialTheme.typography.titleSmall)
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    listOf("None", "Thin line", "Thick border").forEachIndexed { i, l ->
                                        FilterChip(selected = cur.style.frame == i, onClick = { style { it.copy(frame = i) } }, label = { Text(l) })
                                    }
                                }
                                Text("Background colour", style = MaterialTheme.typography.titleSmall)
                                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Labels.PALETTE.forEachIndexed { i, col ->
                                        Box(
                                            Modifier.size(40.dp)
                                                .background(androidx.compose.ui.graphics.Color(col), CircleShape)
                                                .border(
                                                    if (cur.style.bg == i) 3.dp else 1.dp,
                                                    if (cur.style.bg == i) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                                                    CircleShape
                                                )
                                                .clickable { style { it.copy(bg = i) } }
                                        )
                                    }
                                }
                                Hint("Shows behind the picture when it is set to Fit inside, or when there is no picture.")
                            }
                            1 -> if (cur != null) {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(onClick = { photo.launch("image/*") }) { Text("Choose photo") }
                                    if (cur.original != null && cur.cover !== cur.original) OutlinedButton(onClick = {
                                        update { Labels.Slot(it.style.copy(zoom = 1f, panX = 0f, panY = 0f), it.original, it.original) }
                                    }) { Text("Playlist cover") }
                                    if (cur.cover != null) TextButton(onClick = { update { Labels.Slot(it.style, null, it.original) } }) { Text("Remove") }
                                }
                                if (cur.cover == null) {
                                    Hint("This label has no picture yet.")
                                    OutlinedButton(onClick = {
                                        scope.launch {
                                            val bm = withContext(Dispatchers.IO) {
                                                runCatching { Labels.decode(CoverArt.generate(cur.style.title.ifBlank { "Playlist" })) }.getOrNull()
                                            }
                                            if (bm != null) update { Labels.Slot(it.style, bm, it.original) }
                                        }
                                    }) { Text("Make a picture from the title") }
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    FilterChip(selected = cur.style.fit == 0, onClick = { style { it.copy(fit = 0) } }, label = { Text("Fill the label") })
                                    FilterChip(selected = cur.style.fit == 1, onClick = { style { it.copy(fit = 1) } }, label = { Text("Fit inside") })
                                }
                                if (cur.style.fit == 0 && cur.cover != null) {
                                    Text("Zoom", style = MaterialTheme.typography.titleSmall)
                                    Slider(value = cur.style.zoom, onValueChange = { z -> style { it.copy(zoom = z) } }, valueRange = 1f..4f)
                                    OutlinedButton(onClick = { style { it.copy(zoom = 1f, panX = 0f, panY = 0f) } }) { Text("Reset position") }
                                    Hint("You can also drag the label preview to move the picture, and pinch to zoom.")
                                }
                            }
                            2 -> if (cur != null) {
                                OutlinedTextField(
                                    value = cur.style.title, onValueChange = { v -> style { it.copy(title = v) } },
                                    label = { Text("Title on the label") }, singleLine = true, modifier = Modifier.fillMaxWidth()
                                )
                                Text("Position", style = MaterialTheme.typography.titleSmall)
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    listOf("Bottom", "Top", "No title").forEachIndexed { i, l ->
                                        FilterChip(selected = cur.style.textPos == i, onClick = { style { it.copy(textPos = i) } }, label = { Text(l) })
                                    }
                                }
                                Text("Colour", style = MaterialTheme.typography.titleSmall)
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    FilterChip(selected = cur.style.lightText, onClick = { style { it.copy(lightText = true) } }, label = { Text("White") })
                                    FilterChip(selected = !cur.style.lightText, onClick = { style { it.copy(lightText = false) } }, label = { Text("Black") })
                                }
                            }
                            else -> {
                                val pages = maxOf(1, (slots.size + perPage - 1) / perPage)
                                val pg = page.coerceIn(0, pages - 1)
                                if (pages > 1) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    (0 until pages).forEach { i ->
                                        FilterChip(selected = pg == i, onClick = { page = i }, label = { Text("Page ${i + 1}") })
                                    }
                                }
                                val ratio = if (sheet.paper == 1) 612f / 792f else 595f / 842f
                                Column(
                                    Modifier.fillMaxWidth(0.8f).aspectRatio(ratio).shadow(4.dp)
                                        .background(androidx.compose.ui.graphics.Color.White).padding(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    for (r in 0 until 3) Row(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.weight(1f, fill = false)) {
                                        for (c in 0 until 3) {
                                            val idx = pg * perPage + r * 3 + c
                                            val sl = slots.getOrNull(idx)
                                            val cellMod = Modifier.weight(1f).aspectRatio(Labels.CARD_W / Labels.CARD_H)
                                            if (sl != null) {
                                                val t = remember(sl, sheet.rounded) {
                                                    Labels.preview(sl.cover, sl.style, Labels.Sheet(rounded = sheet.rounded), 120).asImageBitmap()
                                                }
                                                Image(
                                                    t, contentDescription = "Label ${idx + 1}",
                                                    modifier = cellMod.border(if (idx == sel) 2.dp else 0.dp, if (idx == sel) MaterialTheme.colorScheme.primary else androidx.compose.ui.graphics.Color.Transparent)
                                                        .clickable { sel = idx }
                                                )
                                            } else Box(cellMod.border(1.dp, androidx.compose.ui.graphics.Color(0xFFCCCCCC)))
                                        }
                                    }
                                }
                                val empty = pages * perPage - slots.size
                                Hint(if (empty > 0) "$empty empty slot${if (empty == 1) "" else "s"} on the last page. Use Fill the sheet above to use them." else "Every slot is used. Tap a label to edit it.")
                                Text("Paper", style = MaterialTheme.typography.titleSmall)
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    FilterChip(selected = sheet.paper == 0, onClick = { sheet = sheet.copy(paper = 0) }, label = { Text("A4") })
                                    FilterChip(selected = sheet.paper == 1, onClick = { sheet = sheet.copy(paper = 1) }, label = { Text("US Letter") })
                                }
                                Hint("Nine labels to a page, three across and three down. Print at 100% or actual size.")
                                SheetSwitch("Rounded corners", "Matches the card's corners, 3.18 mm.", sheet.rounded) { sheet = sheet.copy(rounded = it) }
                                SheetSwitch("Cut-friendly size", "51 × 82.6 mm, a little smaller than the card, so a hand cut doesn't have to be exact.", sheet.small) { sheet = sheet.copy(small = it) }
                                SheetSwitch("Bleed", "Pictures run 1 mm past the cut line, so a slightly off cut shows no white edge. Corners stay square.", sheet.bleed, enabled = !sheet.small) { sheet = sheet.copy(bleed = it) }
                                SheetSwitch("Cut guides", "A thin grey line around each label. Turn off for pre-cut sticker sheets.", sheet.guides) { sheet = sheet.copy(guides = it) }
                            }
                        }
                        note?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                    }
                }

                if (wide) {
                    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                        header()
                        Row(Modifier.weight(1f)) {
                            Column(Modifier.weight(1f)) {
                                previewBox(Modifier.weight(1f))
                                strip()
                            }
                            HorizontalDivider(Modifier.fillMaxHeight().width(1.dp))
                            Column(Modifier.weight(1f)) { controls() }
                        }
                    }
                } else {
                    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                        header()
                        previewBox(Modifier.fillMaxWidth().fillMaxHeight(0.32f))
                        strip()
                        Column(Modifier.weight(1f)) { controls() }
                    }
                }
            }
        }
    }
}

@Composable
private fun SheetSwitch(title: String, hint: String, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title)
            Hint(hint)
        }
        Switch(checked = checked, onCheckedChange = onChange, enabled = enabled)
    }
}

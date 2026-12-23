package com.spool.app

import android.app.Activity
import android.content.Context
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.clickable
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.sp
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.zIndex
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.AnnotatedString
import androidx.core.view.WindowCompat
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// ---------- theme ----------

private val SpoolColors = lightColorScheme(
    primary = Color(0xFF3F3A74), onPrimary = Color.White,
    primaryContainer = Color(0xFFE4E1FA), onPrimaryContainer = Color(0xFF1D1A47),
    secondary = Color(0xFFC9531F), onSecondary = Color.White,
    secondaryContainer = Color(0xFFFFE0D2), onSecondaryContainer = Color(0xFF3A1200),
    tertiary = Color(0xFF2F7773), onTertiary = Color.White,
    background = Color(0xFFFBF8F3), onBackground = Color(0xFF1C1B1F),
    surface = Color(0xFFFBF8F3), onSurface = Color(0xFF1C1B1F),
    surfaceVariant = Color(0xFFEFEAE0), onSurfaceVariant = Color(0xFF4A463F),
    outline = Color(0xFF8A8478), outlineVariant = Color(0xFFD6D0C4)
)

private val SpoolDarkColors = darkColorScheme(
    primary = Color(0xFFC6C1F5), onPrimary = Color(0xFF2A2559),
    primaryContainer = Color(0xFF413C75), onPrimaryContainer = Color(0xFFE4E1FA),
    secondary = Color(0xFFFFB59A), onSecondary = Color(0xFF561F00),
    secondaryContainer = Color(0xFF7A3414), onSecondaryContainer = Color(0xFFFFE0D2),
    tertiary = Color(0xFF7DD3CD), onTertiary = Color(0xFF00201E),
    background = Color(0xFF16151F), onBackground = Color(0xFFE6E1E9),
    surface = Color(0xFF16151F), onSurface = Color(0xFFE6E1E9),
    surfaceVariant = Color(0xFF35323F), onSurfaceVariant = Color(0xFFC9C4D0),
    outline = Color(0xFF938F9C), outlineVariant = Color(0xFF47444F)
)

/** The chosen look: 0 follow the phone, 1 light, 2 dark. */
object ThemePrefs {
    var mode by mutableStateOf(0)
    /** Material You colours from the wallpaper (Android 12+). */
    var dynamic by mutableStateOf(true)
    /** Accent colour used when wallpaper colours are off. */
    var accent by mutableStateOf(0)
    /** Pure black backgrounds in dark mode, easier on OLED screens. */
    var black by mutableStateOf(false)
    /** Turns off fades and buzzes. Starts on if the phone's animations are off. */
    var reduceMotion by mutableStateOf(false)
    val ACCENTS = listOf("Indigo" to 0xFF5B54A6, "Orange" to 0xFFC9531F, "Teal" to 0xFF2F7773, "Pink" to 0xFFD14D72, "Blue" to 0xFF3B7BC4, "Green" to 0xFF4B8F57)

    fun load(ctx: Context) {
        val p = ctx.getSharedPreferences("prefs", 0)
        mode = p.getInt("theme", 0)
        dynamic = p.getBoolean("dynamic", true)
        accent = p.getInt("accent", 0)
        black = p.getBoolean("black", false)
        val sysOff = runCatching {
            android.provider.Settings.Global.getFloat(ctx.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
        }.getOrDefault(false)
        reduceMotion = p.getBoolean("reduce_motion", sysOff)
    }

    fun setReduceMotion(ctx: Context, on: Boolean) {
        reduceMotion = on
        ctx.getSharedPreferences("prefs", 0).edit().putBoolean("reduce_motion", on).apply()
    }

    fun setAccent(ctx: Context, i: Int) {
        accent = i
        ctx.getSharedPreferences("prefs", 0).edit().putInt("accent", i).apply()
    }

    fun setBlack(ctx: Context, on: Boolean) {
        black = on
        ctx.getSharedPreferences("prefs", 0).edit().putBoolean("black", on).apply()
    }

    fun setDynamic(ctx: Context, on: Boolean) {
        dynamic = on
        ctx.getSharedPreferences("prefs", 0).edit().putBoolean("dynamic", on).apply()
    }

    fun set(ctx: Context, m: Int) {
        mode = m
        ctx.getSharedPreferences("prefs", 0).edit().putInt("theme", m).apply()
    }
}

@Composable
fun AppTheme(content: @Composable () -> Unit) {
    val dark = when (ThemePrefs.mode) {
        1 -> false
        2 -> true
        else -> isSystemInDarkTheme()
    }
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window
            if (window != null) {
                val c = WindowCompat.getInsetsController(window, view)
                c.isAppearanceLightStatusBars = !dark
                c.isAppearanceLightNavigationBars = !dark
            }
        }
    }
    val ctx = LocalView.current.context
    val scheme = when {
        ThemePrefs.dynamic && android.os.Build.VERSION.SDK_INT >= 31 ->
            if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
        dark -> SpoolDarkColors
        else -> SpoolColors
    }.let { base ->
        // a chosen accent only applies to Spool's own colours, not the wallpaper ones
        if (ThemePrefs.dynamic && android.os.Build.VERSION.SDK_INT >= 31 || ThemePrefs.accent == 0) base
        else {
            val c = Color(ThemePrefs.ACCENTS[ThemePrefs.accent.coerceIn(0, ThemePrefs.ACCENTS.lastIndex)].second)
            base.copy(
                primary = c, onPrimary = if (dark) Color.Black else Color.White,
                primaryContainer = androidx.compose.ui.graphics.lerp(base.surface, c, if (dark) 0.35f else 0.18f),
                onPrimaryContainer = if (dark) Color.White else Color.Black
            )
        }
    }.let { s ->
        if (dark && ThemePrefs.black) s.copy(
            background = Color.Black, surface = Color.Black,
            surfaceVariant = Color(0xFF1A1A1A), surfaceContainer = Color(0xFF0D0D0D),
            surfaceContainerLow = Color(0xFF080808), surfaceContainerHigh = Color(0xFF141414), surfaceContainerHighest = Color(0xFF1A1A1A)
        ) else s
    }
    MaterialTheme(colorScheme = scheme, content = content)
}

/** A titled card that groups related controls. "Step 1 · Title" gets a numbered badge. Collapsible ones fold away to a single row. */
@Composable
fun Section(title: String? = null, collapsible: Boolean = false, startOpen: Boolean = true, content: @Composable ColumnScope.() -> Unit) {
    var open by androidx.compose.runtime.saveable.rememberSaveable(title) { mutableStateOf(startOpen || !collapsible) }
    Card(
        Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (title != null) {
                val step = Regex("^Step (\\d) · (.*)$").find(title)
                Row(
                    Modifier.fillMaxWidth().then(if (collapsible) Modifier.clickable { open = !open } else Modifier),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (step != null) Box(Modifier.size(28.dp).background(MaterialTheme.colorScheme.primary, CircleShape), contentAlignment = Alignment.Center) {
                        Text(step.groupValues[1], color = MaterialTheme.colorScheme.onPrimary, style = MaterialTheme.typography.labelLarge)
                    }
                    Text(step?.groupValues?.get(2) ?: title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    if (collapsible) Text(if (open) "▴" else "▾", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (open) content()
        }
    }
}

/** A one-time tip. Shows until the person taps Got it. */
@Composable
internal fun Tip(key: String, text: String) {
    val ctx = LocalContext.current
    val prefs = remember { ctx.getSharedPreferences("tips", 0) }
    var seen by remember { mutableStateOf(prefs.getBoolean(key, false)) }
    if (seen) return
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
        Row(Modifier.padding(start = 12.dp, top = 4.dp, bottom = 4.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(text, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSecondaryContainer)
            TextButton(onClick = { prefs.edit().putBoolean(key, true).apply(); seen = true }) { Text("Got it") }
        }
    }
}

@Composable
internal fun Hint(text: String) =
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
private fun ProgressBlock(status: String, progress: Float, onCancel: () -> Unit) {
    Section {
        Text(status)
        if (progress < 0f) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        else LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
        OutlinedButton(onClick = onCancel, modifier = Modifier.fillMaxWidth()) { Text("Cancel") }
    }
}

private fun clock(ms: Long): String {
    val sec = (ms / 1000).coerceAtLeast(0)
    return "%d:%02d".format(sec / 60, sec % 60)
}

/** Step tracker for the one-click pipeline: which step it is on, how far along, and how long it has taken. */
@Composable
private fun SpoolProgress(onCancel: () -> Unit) {
    val s = SpoolState
    val y = YotoState
    val uploading = !s.busy && y.busy
    val stage = if (uploading) 4 else s.stage
    val within = if (uploading) y.progress else s.progress
    val text = if (uploading) y.status else s.status
    val overall = s.overall(stage, within.coerceAtLeast(0f))

    val localStart = remember { System.currentTimeMillis() }
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            kotlinx.coroutines.delay(1000)
            now = System.currentTimeMillis()
        }
    }
    val elapsed = now - (if (s.startedMs > 0) s.startedMs else localStart)

    Section {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("Step ${stage + 1} of ${s.STAGES.size}: ${s.STAGES[stage]}", style = MaterialTheme.typography.titleSmall)
            Text("${(overall * 100).toInt()}%  ·  ${clock(elapsed)}", style = MaterialTheme.typography.titleSmall)
        }
        // One segment per step: done, current, or still to come
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            s.STAGES.forEachIndexed { i, _ ->
                Box(
                    Modifier.weight(1f).height(6.dp).background(
                        if (i <= stage) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.surfaceVariant,
                        RoundedCornerShape(3.dp)
                    )
                )
            }
        }
        Text(text, style = MaterialTheme.typography.bodyMedium)
        if (overall > 0.08f && elapsed > 10_000) {
            val left = (elapsed * (1 - overall) / overall / 60_000.0)
            Hint(if (left < 1) "Less than a minute left" else "About ${Math.ceil(left).toInt()} min left")
        }
        if (within < 0f) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        else LinearProgressIndicator(progress = { within.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
        OutlinedButton(onClick = onCancel, modifier = Modifier.fillMaxWidth()) { Text("Cancel") }
    }
}

private fun lengthOf(ctx: Context, uri: android.net.Uri): String {
    val r = android.media.MediaMetadataRetriever()
    return try {
        r.setDataSource(ctx, uri)
        val sec = (r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L) / 1000
        if (sec >= 3600) "%d:%02d:%02d".format(sec / 3600, sec % 3600 / 60, sec % 60)
        else "%d:%02d".format(sec / 60, sec % 60)
    } catch (_: Exception) {
        ""
    } finally {
        runCatching { r.release() }
    }
}

private fun squareJpeg(ctx: Context, uri: android.net.Uri): ByteArray {
    val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
    ctx.contentResolver.openInputStream(uri)!!.use { android.graphics.BitmapFactory.decodeStream(it, null, bounds) }
    val opts = android.graphics.BitmapFactory.Options().apply {
        inSampleSize = if (maxOf(bounds.outWidth, bounds.outHeight) > 3000) 4 else 1
    }
    val bm = ctx.contentResolver.openInputStream(uri)!!.use { android.graphics.BitmapFactory.decodeStream(it, null, opts) }
        ?: error("Couldn't read that image")
    val side = minOf(bm.width, bm.height)
    val crop = android.graphics.Bitmap.createBitmap(bm, (bm.width - side) / 2, (bm.height - side) / 2, side, side)
    val out = minOf(side, 1024)
    val scaled = android.graphics.Bitmap.createScaledBitmap(crop, out, out, true)
    val bytes = java.io.ByteArrayOutputStream()
    scaled.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, bytes)
    return bytes.toByteArray()
}

private fun hms(sec: Int) =
    if (sec >= 3600) "%d:%02d:%02d".format(sec / 3600, sec % 3600 / 60, sec % 60) else "%d:%02d".format(sec / 60, sec % 60)

private fun durationMs(ctx: Context, uri: android.net.Uri): Long {
    val r = android.media.MediaMetadataRetriever()
    return try {
        r.setDataSource(ctx, uri)
        r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
    } catch (_: Exception) {
        0L
    } finally {
        runCatching { r.release() }
    }
}

/** After splitting: check the tracks, tidy them up, then send them to Yoto. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ReviewBlock() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val y = YotoState
    val s = SpoolState
    var iconTarget by remember { mutableStateOf<YotoFile?>(null) }
    var showAlbums by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf<String?>(null) }
    var renameAll by remember { mutableStateOf(false) }
    var findT by remember { mutableStateOf("") }
    var replaceT by remember { mutableStateOf("") }
    val player = remember { TrackPlayer.get(ctx) }
    DisposableEffect(Unit) { onDispose { player.stop() } }
    if (renameAll) AlertDialog(
        onDismissRequest = { renameAll = false },
        title = { Text("Rename all tracks") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(findT, { findT = it }, label = { Text("Find (blank adds to the start)") }, singleLine = true)
                OutlinedTextField(replaceT, { replaceT = it }, label = { Text("Replace with") }, singleLine = true)
                Hint("Example: find \"Ep. \" and leave the replacement empty to remove it from every title.")
            }
        },
        confirmButton = {
            TextButton(onClick = {
                y.files.forEach { f ->
                    val t = if (findT.isBlank()) replaceT + f.title else f.title.replace(findT, replaceT, ignoreCase = true)
                    if (t.isNotBlank()) f.title = t.trim()
                }
                renameAll = false
            }) { Text("Rename") }
        },
        dismissButton = { TextButton(onClick = { renameAll = false }) { Text("Cancel") } }
    )

    iconTarget?.let { f ->
        IconPickerDialog(f.title, { id, url -> f.setLibraryIcon(id, url) }) { iconTarget = null }
    }
    if (showAlbums) AlbumDialog(y.title, { b -> y.setCover(b, "image/jpeg") }) { showAlbums = false }
    val photo = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) note = runCatching { y.setCover(squareJpeg(ctx, uri), "image/jpeg"); null }
            .getOrElse { "Couldn't use that picture: ${it.message}" }
    }

    if (y.target == null) Section("Cover") {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            val cv = y.coverPreview
            if (cv != null) Image(bitmap = cv, contentDescription = null, modifier = Modifier.size(72.dp))
            else Box(Modifier.size(72.dp).background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(8.dp)))
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { photo.launch("image/*") }) { Text("Photo") }
                    OutlinedButton(onClick = { showAlbums = true }) { Text("Album art") }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = {
                        runCatching { y.setCover(CoverArt.generate(y.title.ifBlank { "Playlist" }), "image/jpeg") }
                    }) { Text("From title") }
                    if (cv != null) TextButton(onClick = { y.clearCover() }) { Text("Remove") }
                }
            }
        }
        note?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        Hint("Photos are cropped to a square.")
    }

    Section("Check your tracks") {
        // Totals against Yoto's limits for one card
        val keys = y.files.map { it.uri.toString() }
        val sum by produceState<Triple<Long, Int, List<String>>?>(null, keys) {
            value = withContext(Dispatchers.IO) {
                val (bytes, secs) = YotoChecks.summary(ctx, y.files.toList())
                Triple(bytes, secs, YotoChecks.warnings(ctx, y.files.toList(), emptyList()))
            }
        }
        sum?.let { (bytes, secs, warns) ->
            val over = y.files.size > 100 || secs > 5 * 3600 || bytes > 500L * 1024 * 1024
            Text(
                "${y.files.size} tracks · ${hms(secs)} · ${"%.0f".format(bytes / 1048576.0)} MB",
                style = MaterialTheme.typography.titleSmall,
                color = if (over) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
            )
            Hint("A Yoto card holds up to 100 tracks, 5 hours and 500 MB.")
            warns.forEach { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { TitleClean.addNumbers(y.files) }) { Text("Add numbers") }
            OutlinedButton(onClick = { TitleClean.removeNumbers(y.files) }) { Text("Remove numbers") }
            OutlinedButton(onClick = { renameAll = true }) { Text("Rename all") }
            OutlinedButton(onClick = {
                val sorted = y.files.sortedWith { a, b -> TitleClean.naturalCompare(a.title, b.title) }
                y.files.clear()
                y.files.addAll(sorted)
            }) { Text("Sort A–Z") }
        }
        Hint("Tap an icon to change it. Play a track to check it, or trim off a bad start or end.")

        y.files.toList().forEachIndexed { i, f ->
            key(f) {
                val durMs by produceState(0L, f.uri) { value = withContext(Dispatchers.IO) { durationMs(ctx, f.uri) } }
                var trimOpen by remember { mutableStateOf(false) }
                val trimmed = f.trimStartMs > 0 || f.trimEndMs > 0
                val swipe = rememberSwipeToDismissBoxState(confirmValueChange = { v ->
                    if (v == SwipeToDismissBoxValue.Settled) false
                    else {
                        val at = y.files.indexOf(f)
                        if (player.current === f) player.stop()
                        y.files.remove(f)
                        Snack.scope.launch {
                            val r = Snack.host.showSnackbar("Removed \"${f.title}\"", actionLabel = "Undo", duration = SnackbarDuration.Short)
                            if (r == SnackbarResult.ActionPerformed && at >= 0 && f !in y.files) y.files.add(at.coerceAtMost(y.files.size), f)
                        }
                        true
                    }
                })
                SwipeToDismissBox(
                    state = swipe,
                    backgroundContent = {
                        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.errorContainer, RoundedCornerShape(12.dp)).padding(horizontal = 20.dp), contentAlignment = Alignment.CenterEnd) {
                            Text("Remove", color = MaterialTheme.colorScheme.onErrorContainer)
                        }
                    }
                ) {
                OutlinedCard(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface)) {
                    Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.Top) {
                        Box(Modifier.padding(top = 8.dp).size(40.dp).clickable { iconTarget = f }) {
                            val pv = f.iconPreview
                            if (pv != null) Image(
                                bitmap = pv, contentDescription = null,
                                modifier = Modifier.fillMaxSize(), filterQuality = FilterQuality.None
                            ) else RemoteImage(f.iconUrl, 40.dp, crisp = true)
                        }
                        Spacer(Modifier.width(8.dp))
                        Column(Modifier.weight(1f)) {
                            OutlinedTextField(
                                value = f.title, onValueChange = { f.title = it },
                                singleLine = true, label = { Text("Track ${i + 1}") },
                                modifier = Modifier.fillMaxWidth()
                            )
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(if (durMs > 0) clock(durMs) else "", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                                TextButton(onClick = { if (i > 0) y.files.add(i - 1, y.files.removeAt(i)) }, enabled = i > 0) { Text("↑") }
                                TextButton(
                                    onClick = { if (i < y.files.size - 1) y.files.add(i + 1, y.files.removeAt(i)) },
                                    enabled = i < y.files.size - 1
                                ) { Text("↓") }
                                TextButton(onClick = { if (player.current === f) player.stop(); y.files.remove(f) }) { Text("Remove") }
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                TextButton(onClick = {
                                    player.toggle(f, f.trimStartMs.toInt(), if (f.trimEndMs > 0) f.trimEndMs.toInt() else null)
                                }) { Text(if (player.current === f) "⏹ Stop" else "▶ Play") }
                                TextButton(onClick = { trimOpen = !trimOpen }) {
                                    Text(if (trimOpen) "Hide trim" else if (trimmed) "Trim ✓" else "Trim")
                                }
                            }
                            if (trimOpen && durMs > 0) {
                                val end = if (f.trimEndMs < 0) durMs else f.trimEndMs
                                RangeSlider(
                                    value = f.trimStartMs.toFloat()..end.toFloat(),
                                    onValueChange = { r ->
                                        f.trimStartMs = r.start.toLong()
                                        f.trimEndMs = if (r.endInclusive >= durMs - 500) -1L else r.endInclusive.toLong()
                                    },
                                    valueRange = 0f..durMs.toFloat()
                                )
                                Text(
                                    "Keeps ${clock(f.trimStartMs)} to ${clock(end)}. Applied when you upload.",
                                    style = MaterialTheme.typography.bodySmall
                                )
                                TextButton(onClick = { f.trimStartMs = 0; f.trimEndMs = -1 }) { Text("Reset trim") }
                            }
                        }
                    }
                }
                }
            }
        }
        OutlinedButton(
            onClick = { scope.launch(Dispatchers.IO) { YotoIcons.autoAssign(y.files, overwrite = true, numberOffset = s.reviewOffset) } },
            modifier = Modifier.fillMaxWidth()
        ) { Text("Pick icons again from the titles") }
        Button(
            onClick = { player.stop(); SpoolService.confirm(ctx) }, enabled = y.files.isNotEmpty(),
            modifier = Modifier.fillMaxWidth().height(52.dp)
        ) { Text("Upload ${y.files.size} tracks") }
        TextButton(onClick = { player.stop(); s.discardReview(ctx) }, modifier = Modifier.fillMaxWidth()) { Text("Discard") }
    }
}

/** Copies a text report (build, device, recent steps, last crash) for sending to whoever is fixing the app. */
@Composable
internal fun CopyReportButton() {
    val ctx = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var done by remember { mutableStateOf(false) }
    TextButton(onClick = {
        clipboard.setText(AnnotatedString(Diag.report(ctx)))
        done = true
    }) { Text(if (done) "Report copied" else "Copy error report") }
}

@Composable
internal fun NeedYoto(goToSettings: () -> Unit) {
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Connect your Yoto account to get started.", color = MaterialTheme.colorScheme.onSecondaryContainer)
            Button(onClick = goToSettings) { Text("Connect in Settings") }
        }
    }
}

// ---------- update dialog ----------

object UpdateUi {
    var release by mutableStateOf<Updater.Release?>(null)
    var progress by mutableStateOf<Int?>(null)
    var error by mutableStateOf<String?>(null)
    var note by mutableStateOf<String?>(null)
}

@Composable
private fun UpdateDialog() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val u = UpdateUi
    u.release?.let { r ->
        AlertDialog(
            onDismissRequest = { if (u.progress == null) u.release = null },
            title = { Text("Update available") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(r.title.ifBlank { "A new version of Spool is ready." })
                    if (r.notes.isNotEmpty()) {
                        Text("What's new", style = MaterialTheme.typography.labelLarge)
                        Column(
                            Modifier.heightIn(max = 220.dp).verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            r.notes.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
                        }
                    }
                    u.progress?.let { Text("Downloading… $it%") }
                    u.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = {
                TextButton(enabled = u.progress == null, onClick = {
                    u.error = null
                    u.progress = 0
                    scope.launch(Dispatchers.IO) {
                        try {
                            val f = Updater.download(ctx, r) { u.progress = it }
                            u.progress = null
                            if (Updater.install(ctx, f)) u.release = null
                            else u.error = "Allow installs from Spool, then tap Update again."
                        } catch (e: Exception) {
                            u.progress = null
                            u.error = Friendly.of(e, "Update failed")
                        }
                    }
                }) { Text("Update") }
            },
            dismissButton = {
                TextButton(enabled = u.progress == null, onClick = { u.release = null }) { Text("Later") }
            }
        )
    }
}

// ---------- app shell ----------

/** One snackbar for the whole app, plus things waiting out their Undo time. */
object Snack {
    val host = SnackbarHostState()
    val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.Main)
    val hidden = mutableStateListOf<String>()
}

/** Library selection lives here so the top app bar can show its actions. action: 1 rename, 2 merge, 3 delete. */
object LibSel {
    val ids = mutableStateListOf<String>()
    var action by mutableStateOf(0)
    var busy by mutableStateOf(false)
}


private val NAV = listOf("Discover", "Spool", "Library", "Auto-add", "Settings")

@Composable
fun Screen(vm: MainViewModel) {
    val ctx = LocalContext.current
    var welcomed by remember { mutableStateOf(ctx.getSharedPreferences("prefs", 0).getBoolean("welcomed", false)) }
    if (!welcomed) {
        Welcome(vm) {
            ctx.getSharedPreferences("prefs", 0).edit().putBoolean("welcomed", true).apply()
            welcomed = true
        }
    } else MainShell(vm)
}

/** First-run tour: three short pages, then connect to Yoto. */
@Composable
private fun Welcome(vm: MainViewModel, onDone: () -> Unit) {
    var page by remember { mutableIntStateOf(0) }
    val pages = listOf(
        Triple("Discover", "Find kids' stories, songs and podcasts from free, legal sources. Tap a card for details and a preview, then add it to Spool.", "1"),
        Triple("Spool", "Paste a link or pick files. Spool downloads, splits the audio into tracks, adds covers and icons, and sends it to your Yoto.", "2"),
        Triple("Library", "Your Yoto playlists in one place. Reorder, rename, merge, and print labels for your cards.", "3")
    )
    val last = page == pages.lastIndex
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.safeDrawingPadding().padding(24.dp).widthIn(max = 560.dp), verticalArrangement = Arrangement.SpaceBetween) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = onDone) { Text("Skip") }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                Box(
                    Modifier.size(96.dp).background(MaterialTheme.colorScheme.primaryContainer, CircleShape),
                    contentAlignment = Alignment.Center
                ) { Text(pages[page].third, style = MaterialTheme.typography.displaySmall, color = MaterialTheme.colorScheme.onPrimaryContainer) }
                Spacer(Modifier.height(24.dp))
                Text(pages[page].first, style = MaterialTheme.typography.headlineMedium)
                Spacer(Modifier.height(12.dp))
                Text(pages[page].second, style = MaterialTheme.typography.bodyLarge, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    pages.indices.forEach { i ->
                        Box(Modifier.size(if (i == page) 10.dp else 8.dp).background(
                            if (i == page) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant, CircleShape))
                    }
                }
                if (!last) Button(onClick = { page++ }, modifier = Modifier.fillMaxWidth()) { Text("Next") }
                else {
                    if (!vm.yotoLoggedIn) Button(onClick = { vm.yotoLogin(); onDone() }, modifier = Modifier.fillMaxWidth()) { Text("Connect to Yoto") }
                    OutlinedButton(onClick = onDone, modifier = Modifier.fillMaxWidth()) { Text(if (vm.yotoLoggedIn) "Get started" else "Not now") }
                }
                Spacer(Modifier.height(8.dp))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MainShell(vm: MainViewModel) {
    val ctx = LocalContext.current
    var tab by remember { mutableIntStateOf(0) }       // 0 Discover, 1 Spool, 2 Library, 3 Auto-add, 4 Settings
    var history by remember { mutableStateOf(false) }  // History is a page inside Settings

    LaunchedEffect(Unit) {
        YotoState.loadOptions(ctx)
        withContext(Dispatchers.IO) { try { UpdateUi.release = Updater.check(ctx) } catch (_: Exception) { } }
    }
    UpdateDialog()
    if (Yoto.expired) {
        LaunchedEffect(Unit) { vm.yotoLogout() }
        AlertDialog(
            onDismissRequest = { Yoto.expired = false },
            title = { Text("Reconnect to Yoto") },
            text = { Text("Yoto signed you out, so Spool can't add playlists until you connect again. Your playlists and settings are safe.") },
            confirmButton = { TextButton(onClick = { Yoto.expired = false; vm.yotoLogin() }) { Text("Reconnect") } },
            dismissButton = { TextButton(onClick = { Yoto.expired = false }) { Text("Later") } }
        )
    }
    var interrupted by remember { mutableStateOf(ctx.getSharedPreferences("prefs", 0).getString("interrupted_link", null)) }
    interrupted?.let { link ->
        if (!SpoolState.busy) AlertDialog(
            onDismissRequest = { ctx.getSharedPreferences("prefs", 0).edit().remove("interrupted_link").apply(); interrupted = null },
            title = { Text("Spool was interrupted") },
            text = { Text("Android closed Spool while it was working on:\n" + link.removePrefix("https://").removePrefix("www.").take(80) + "\n\nStart it again?") },
            confirmButton = {
                TextButton(onClick = {
                    ctx.getSharedPreferences("prefs", 0).edit().remove("interrupted_link").apply()
                    SpoolState.link = link; SpoolState.fileUri = null; tab = 1; interrupted = null
                }) { Text("Start again") }
            },
            dismissButton = {
                TextButton(onClick = { ctx.getSharedPreferences("prefs", 0).edit().remove("interrupted_link").apply(); interrupted = null }) { Text("No thanks") }
            }
        )
    }
    LaunchedEffect(vm.pendingSpool) {
        if (vm.pendingSpool) {
            tab = 1
            vm.pendingSpool = false
        }
    }
    BackHandler(enabled = history) { history = false }
    LaunchedEffect(vm.pendingTab) {
        if (vm.pendingTab in 0..4) { tab = vm.pendingTab; history = false }
        vm.pendingTab = -1
    }
    LaunchedEffect(tab) { LibSel.ids.clear() }
    val snackbar = Snack.host
    val y = YotoState
    LaunchedEffect(Unit) { LiveNet.start(ctx) }
    var crashed by remember { mutableStateOf(java.io.File(ctx.filesDir, "last_crash.txt").exists()) }
    if (crashed) {
        AlertDialog(
            onDismissRequest = { },
            title = { Text("Spool closed unexpectedly") },
            text = { Text("It stopped last time you used it. Sending the report helps get it fixed. It has no passwords or login tokens.") },
            confirmButton = {
                TextButton(onClick = {
                    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, Diag.report(ctx))
                    ctx.startActivity(Intent.createChooser(send, "Send report").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }) { Text("Send report") }
            },
            dismissButton = { TextButton(onClick = { Diag.clear(ctx); crashed = false }) { Text("Dismiss") } }
        )
    }
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
    var wasBusy by remember { mutableStateOf(false) }
    LaunchedEffect(y.busy) {
        if (wasBusy && !y.busy && y.success) {
            if (!ThemePrefs.reduceMotion) haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
            if (ctx.getSharedPreferences("prefs", 0).getBoolean("chime", false)) runCatching {
                android.media.RingtoneManager.getRingtone(
                    ctx, android.media.RingtoneManager.getDefaultUri(android.media.RingtoneManager.TYPE_NOTIFICATION)
                ).play()
            }
        }
        wasBusy = y.busy
    }
    LaunchedEffect(y.message, y.success, y.busy) {
        val msg = y.message
        if (msg != null && y.success && !y.busy) {
            val r = snackbar.showSnackbar(msg, actionLabel = "Library", duration = SnackbarDuration.Long)
            if (r == SnackbarResult.ActionPerformed) tab = 2
            y.message = null
        }
    }
    val selecting = tab == 2 && LibSel.ids.isNotEmpty()
    BackHandler(enabled = selecting) { LibSel.ids.clear() }

    fun navIcon(i: Int) = when (i) {
        0 -> Icons.Default.Search
        1 -> Icons.Default.Add
        2 -> Icons.AutoMirrored.Filled.List
        3 -> Icons.Default.Notifications
        else -> Icons.Default.Settings
    }
    // Wide windows (a Pixel Fold opened up, landscape) get a side rail instead of a bottom bar
    BoxWithConstraints(Modifier.fillMaxSize()) {
    val wide = maxWidth >= 600.dp
    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        when {
                            selecting -> "${LibSel.ids.size} selected"
                            history -> "History"
                            tab == 0 -> "Discover"
                            tab == 1 -> "Spool"
                            tab == 2 -> "Library"
                            tab == 3 -> "Auto-add"
                            else -> "Settings"
                        }
                    )
                },
                actions = {
                    if (selecting) {
                        var more by remember { mutableStateOf(false) }
                        TextButton(onClick = { more = true }, enabled = !LibSel.busy) { Text("More") }
                        if (more) ModalBottomSheet(onDismissRequest = { more = false }) {
                            Column(Modifier.padding(bottom = 24.dp)) {
                                SheetItem("Rename") { more = false; LibSel.action = 1 }
                                if (LibSel.ids.size >= 2) SheetItem("Merge into one playlist") { more = false; LibSel.action = 2 }
                                SheetItem("Make labels") { more = false; LibSel.action = 4 }
                                SheetItem("Select all") { more = false; LibSel.action = 5 }
                                SheetItem("Invert selection") { more = false; LibSel.action = 6 }
                            }
                        }
                        IconButton(onClick = { LibSel.action = 3 }, enabled = !LibSel.busy) {
                            Icon(Icons.Default.Delete, contentDescription = "Delete")
                        }
                    }
                },
                navigationIcon = {
                    if (selecting) IconButton(onClick = { LibSel.ids.clear() }) {
                        Icon(Icons.Default.Close, contentDescription = "Clear selection")
                    } else if (history) IconButton(onClick = { history = false }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        },
        bottomBar = {
            Column {
                if (!LiveNet.online) Surface(color = MaterialTheme.colorScheme.errorContainer, modifier = Modifier.fillMaxWidth()) {
                    Text(
                        "You're offline. Downloads and uploads need a connection.",
                        Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onErrorContainer
                    )
                }
                MiniPlayerBar()
                if (!wide) NavigationBar {
                    NAV.forEachIndexed { i, label ->
                        NavigationBarItem(
                            selected = tab == i,
                            onClick = { tab = i; history = false },
                            icon = { Icon(navIcon(i), contentDescription = null) },
                            label = { Text(label) }
                        )
                    }
                }
            }
        }
    ) { inner ->
      Row(Modifier.padding(inner).fillMaxSize()) {
        if (wide) NavigationRail {
            Spacer(Modifier.weight(1f))
            NAV.forEachIndexed { i, label ->
                NavigationRailItem(
                    selected = tab == i,
                    onClick = { tab = i; history = false },
                    icon = { Icon(navIcon(i), contentDescription = null) },
                    label = { Text(label) }
                )
            }
            Spacer(Modifier.weight(1f))
        }
        Box(Modifier.weight(1f), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = if ((tab == 2 || tab == 0) && wide) 1200.dp else 640.dp).fillMaxSize().padding(horizontal = 16.dp).padding(top = 4.dp)) {
            androidx.compose.animation.Crossfade(
                targetState = if (tab == 4 && history) 5 else tab, label = "tab",
                animationSpec = if (ThemePrefs.reduceMotion) androidx.compose.animation.core.snap() else androidx.compose.animation.core.tween(300)
            ) { t ->
                when (t) {
                    5 -> HistoryScreen()
                    0 -> DiscoverScreen(goToSpool = { tab = 1 })
                    1 -> SpoolScreen(vm, goToSettings = { tab = 4 }, goToLibrary = { tab = 2 })
                    2 -> LibraryTab(vm, goToYoto = { tab = 1 }, goToSettings = { tab = 4 })
                    3 -> FollowScreen(vm, goToSpool = { tab = 1 })
                    else -> SettingsScreen(vm, openHistory = { history = true })
                }
            }
        }
        }
      }
    }
    }
}

@Composable
internal fun SheetItem(text: String, color: Color = Color.Unspecified, onClick: () -> Unit) {
    ListItem(
        headlineContent = { Text(text, color = color) },
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
        colors = ListItemDefaults.colors(containerColor = Color.Transparent)
    )
}

/** Small bar shown while a preview is playing, so it can be stopped from any tab. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MiniPlayerBar() {
    val player = TrackPlayer.get(LocalContext.current)
    var open by remember { mutableStateOf(false) }
    if (player.playingKey == null && player.current == null) return
    if (open) ModalBottomSheet(onDismissRequest = { open = false }) {
        Column(Modifier.padding(horizontal = 24.dp).padding(bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Now playing", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            Text(player.title.ifBlank { "Playing" }, style = MaterialTheme.typography.titleLarge, maxLines = 3)
            if (player.durationMs > 0) {
                var drag by remember { mutableStateOf<Float?>(null) }
                Slider(
                    value = drag ?: player.positionMs.toFloat().coerceAtMost(player.durationMs.toFloat()),
                    onValueChange = { drag = it },
                    onValueChangeFinished = { drag?.let { player.seekTo(it.toInt()) }; drag = null },
                    valueRange = 0f..player.durationMs.toFloat()
                )
                Row(Modifier.fillMaxWidth()) {
                    Text(clock((drag ?: player.positionMs.toFloat()).toLong()), style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.weight(1f))
                    Text(clock(player.durationMs.toLong()), style = MaterialTheme.typography.bodySmall)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(onClick = { player.pauseResume() }) { Text(if (player.paused) "Resume" else "Pause") }
                OutlinedButton(onClick = { player.stop(); open = false }) { Text("Stop") }
            }
        }
    }
    Surface(color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.fillMaxWidth().clickable { open = true }) {
        Column {
            Row(Modifier.padding(start = 16.dp, end = 8.dp, top = 2.dp, bottom = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    player.title.ifBlank { "Playing" }, Modifier.weight(1f),
                    maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyMedium
                )
                TextButton(onClick = { player.pauseResume() }) { Text(if (player.paused) "Resume" else "Pause") }
                TextButton(onClick = { player.stop() }) { Text("Stop") }
            }
            if (player.durationMs > 0) LinearProgressIndicator(
                progress = { (player.positionMs.toFloat() / player.durationMs).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

// ---------- Spool (home) ----------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SpoolScreen(vm: MainViewModel, goToSettings: () -> Unit, goToLibrary: () -> Unit) {
    val ctx = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val s = SpoolState
    val y = YotoState
    var showPick by remember { mutableStateOf(false) }
    var showOptions by remember { mutableStateOf(false) }
    var moreSplit by remember { mutableStateOf(false) }
    val working = s.busy || y.busy

    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        uris.forEach {
            try {
                ctx.contentResolver.takePersistableUriPermission(it, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: Exception) {
            }
        }
        if (uris.size == 1) {
            s.fileUri = uris[0]
            s.fileName = displayName(ctx, uris[0])
            s.link = ""
        } else if (uris.size > 1) {
            // Several files: each becomes a track, untouched, and goes straight to the check screen
            s.link = ""
            s.fileUri = null
            if (y.target == null && s.title.isBlank()) s.title = displayName(ctx, uris[0]).substringBeforeLast('.')
            uris.forEach { u ->
                if (y.files.none { it.uri == u }) y.files.add(YotoFile(displayName(ctx, u).substringBeforeLast('.'), u))
            }
            s.reviewOffset = 0
            s.review = true
        }
    }
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        if (tree != null) {
            runCatching { ctx.contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            val dir = androidx.documentfile.provider.DocumentFile.fromTreeUri(ctx, tree)
            val found = dir?.listFiles().orEmpty()
                .filter { it.isFile && ((it.type ?: "").startsWith("audio/") || (it.name ?: "").substringAfterLast('.', "").lowercase() in WebAudio.AUDIO_EXT) }
                .sortedWith { a, b -> TitleClean.naturalCompare(a.name.orEmpty(), b.name.orEmpty()) }
            if (found.isEmpty()) s.message = "No audio files found in that folder."
            else {
                s.message = null
                s.link = ""
                s.fileUri = null
                if (y.target == null && s.title.isBlank()) s.title = dir?.name.orEmpty()
                found.forEach { d -> if (y.files.none { it.uri == d.uri }) y.files.add(YotoFile((d.name ?: "Track").substringBeforeLast('.'), d.uri)) }
                s.reviewOffset = 0
                s.review = true
            }
        }
    }
    if (showPick) PickPlaylistDialog(onPick = { y.target = it; showPick = false }) { showPick = false }

    val kind = when {
        s.fileUri != null -> "File: ${s.fileName}"
        s.webPicks[s.link] != null -> "Web audio: ${s.webPicks[s.link]!!.title} · ${s.webPicks[s.link]!!.files.size} track(s)"
        s.picks[s.link] != null -> "Search result: ${s.picks[s.link]!!.name} · ${s.picks[s.link]!!.tracks.size} track(s)"
        s.link.isBlank() -> null
        Regex("youtube\\.com|youtu\\.be").containsMatchIn(s.link) -> "YouTube video"
        s.link.contains("spotify") && SpotifyScraper.parseLink(s.link) != null ->
            "Spotify ${SpotifyScraper.parseLink(s.link)!!.first}"
        WebAudio.archiveId(s.link) != null -> "Internet Archive item"
        WebAudio.direct(s.link) != null -> "Audio file link"
        else -> "That isn't a Spotify, YouTube, Internet Archive or audio file link"
    }
    val sourceKey = when {
        kind == null -> null
        kind.startsWith("File") -> "file"
        kind.startsWith("YouTube") -> "youtube"
        kind.startsWith("Spotify") || kind.startsWith("Search result") -> "spotify"
        kind.startsWith("Internet Archive") || kind.startsWith("Audio file") || kind.startsWith("Web audio") -> "web"
        else -> null
    }
    LaunchedEffect(sourceKey) { sourceKey?.let { s.loadFor(ctx, it) } }
    val splitName = listOf("Auto split", "Songs only", "Every ${s.chunkMinutes.toInt()} min", "No split")[s.splitMode]

    val canGo = vm.yotoLoggedIn && (s.link.isNotBlank() || s.fileUri != null || s.queue.isNotEmpty())
    val showGo = !s.busy && !y.busy && !(s.review && y.files.isNotEmpty())
    Column(Modifier.fillMaxSize()) {
    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (!vm.yotoLoggedIn) NeedYoto(goToSettings)

        Section("Step 1 · What to put on Yoto") {
            OutlinedTextField(
                value = s.link,
                onValueChange = { s.link = it; if (it.isNotBlank()) s.fileUri = null },
                label = { Text("Link: Spotify, YouTube, Internet Archive or audio file") },
                singleLine = true, enabled = !working,
                trailingIcon = {
                    TextButton(
                        onClick = { clipboard.getText()?.text?.let { s.link = it; s.fileUri = null } },
                        enabled = !working
                    ) { Text("Paste") }
                },
                modifier = Modifier.fillMaxWidth()
            )
            val copied = clipboard.getText()?.text?.trim().orEmpty()
            if (s.link.isBlank() && s.fileUri == null && Regex("^https?://\\S+$").matches(copied) && copied != s.lastPasted) {
                AssistChip(
                    onClick = { s.link = copied; s.fileUri = null; s.lastPasted = copied },
                    label = { Text("Paste copied link: " + copied.removePrefix("https://").removePrefix("www.").take(36), maxLines = 1) },
                    enabled = !working
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = { filePicker.launch(arrayOf("audio/*", "application/octet-stream")) },
                    enabled = !working, modifier = Modifier.weight(1f)
                ) { Text(if (s.fileUri == null) "📁 Audio files" else "📁 Change file", maxLines = 1) }
                OutlinedButton(
                    onClick = { folderPicker.launch(null) },
                    enabled = !working, modifier = Modifier.weight(1f)
                ) { Text("🗂 A folder", maxLines = 1) }
            }
            kind?.let {
                Text(
                    it, style = MaterialTheme.typography.labelLarge,
                    color = if (it.startsWith("That")) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.tertiary
                )
            }
            var preview by remember { mutableStateOf<LinkPreview.Preview?>(null) }
            LaunchedEffect(s.link, s.fileUri) {
                preview = null
                val l = s.link.trim()
                if (s.fileUri == null && l.startsWith("http")) {
                    kotlinx.coroutines.delay(500)
                    preview = withContext(Dispatchers.IO) { runCatching { LinkPreview.fetch(l) }.getOrNull() }
                }
            }
            preview?.let { pv ->
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    RemoteImage(pv.thumb, 56.dp)
                    Text(pv.title, maxLines = 2, style = MaterialTheme.typography.bodyMedium)
                }
            }
            if (s.fileUri == null && s.link.isNotBlank() && sourceKey != null) {
                OutlinedButton(
                    onClick = { s.queue.add(s.link.trim()); s.link = "" },
                    enabled = !s.busy, modifier = Modifier.fillMaxWidth()
                ) { Text("Add to queue and paste another") }
            }
            if (s.queue.isNotEmpty()) {
                Text("Queue (${s.queue.size})", style = MaterialTheme.typography.labelLarge)
                var dragLink by remember { mutableStateOf<String?>(null) }
                var dragOff by remember { mutableStateOf(0f) }
                val rowH = remember { androidx.compose.runtime.mutableStateMapOf<String, Int>() }
                Hint("Press and hold a link, then drag to change the order.")
                s.queue.toList().forEachIndexed { i, l ->
                    val occurrence = s.queue.toList().take(i).count { it == l }
                    val rowKey = "$l#$occurrence"
                    key(rowKey) {
                        val dragging = dragLink == rowKey
                        Row(
                            Modifier.fillMaxWidth()
                                .onSizeChanged { rowH[rowKey] = it.height }
                                .zIndex(if (dragging) 1f else 0f)
                                .graphicsLayer { translationY = if (dragging) dragOff else 0f }
                                .background(if (dragging) MaterialTheme.colorScheme.surfaceVariant else Color.Transparent)
                                .semantics {
                                    customActions = listOf(
                                        CustomAccessibilityAction("Move up") {
                                            val at = s.queue.indexOf(l); if (at > 0) { s.queue.add(at - 1, s.queue.removeAt(at)); true } else false
                                        },
                                        CustomAccessibilityAction("Move down") {
                                            val at = s.queue.indexOf(l); if (at in 0 until s.queue.size - 1) { s.queue.add(at + 1, s.queue.removeAt(at)); true } else false
                                        }
                                    )
                                }
                                .pointerInput(rowKey, s.busy) {
                                    if (!s.busy) detectDragGesturesAfterLongPress(
                                        onDragStart = { dragLink = rowKey; dragOff = 0f },
                                        onDrag = { change, d ->
                                            change.consume()
                                            dragOff += d.y
                                            val at = s.queue.indexOf(l)
                                            val h = (rowH[rowKey] ?: 48).toFloat()
                                            if (dragOff > h * 0.6f && at in 0 until s.queue.size - 1) {
                                                s.queue.add(at + 1, s.queue.removeAt(at)); dragOff -= h
                                            } else if (dragOff < -h * 0.6f && at > 0) {
                                                s.queue.add(at - 1, s.queue.removeAt(at)); dragOff += h
                                            }
                                        },
                                        onDragEnd = { dragLink = null; dragOff = 0f },
                                        onDragCancel = { dragLink = null; dragOff = 0f }
                                    )
                                },
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("⠿", Modifier.padding(end = 8.dp), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(
                                "${s.queue.indexOf(l) + 1}. " + l.removePrefix("https://").removePrefix("www."),
                                Modifier.weight(1f), maxLines = 1, style = MaterialTheme.typography.bodySmall
                            )
                            TextButton(onClick = { s.queue.remove(l) }, enabled = !s.busy) { Text("Remove") }
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = !s.combine, onClick = { s.combine = false },
                        enabled = !working, label = { Text("Separate playlists") }
                    )
                    FilterChip(
                        selected = s.combine, onClick = { s.combine = true },
                        enabled = !working, label = { Text("One playlist") }
                    )
                }
                Hint(
                    if (s.combine) "Every link is added to the same playlist, in this order."
                    else "Each link becomes its own playlist, one after another."
                )
            }
        }

        val destination = y.target?.let { "Add to ${it.title}" } ?: "New playlist"
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(Modifier.size(28.dp).background(MaterialTheme.colorScheme.primary, CircleShape), contentAlignment = Alignment.Center) {
                Text("2", color = MaterialTheme.colorScheme.onPrimary, style = MaterialTheme.typography.labelLarge)
            }
            Text("Where it goes", style = MaterialTheme.typography.titleMedium)
        }
        Tip("spool_options", "Tap the card below to choose a playlist, how to split the audio, and other options.")
        Card(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).clickable(enabled = !working) { showOptions = true },
            shape = RoundedCornerShape(20.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
        ) {
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(destination, style = MaterialTheme.typography.titleMedium, maxLines = 1)
                    Hint(splitName + (if (y.evenVolume) " · even volume" else "") + (if (s.reviewFirst) " · check first" else ""))
                }
                Icon(Icons.Default.Settings, contentDescription = "Options")
            }
        }

        if (showOptions) ModalBottomSheet(onDismissRequest = { showOptions = false }) {
            Column(
                Modifier.padding(horizontal = 20.dp).padding(bottom = 24.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text("Where it goes", style = MaterialTheme.typography.titleMedium)
                val target = y.target
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = target == null, onClick = { y.target = null },
                        label = { Text("New playlist") }
                    )
                    FilterChip(
                        selected = target != null, onClick = { showPick = true },
                        label = { Text(if (target == null) "Existing playlist" else "Existing: ${target.title}", maxLines = 1) }
                    )
                }
                if (target == null) {
                    OutlinedTextField(
                        value = s.title, onValueChange = { s.title = it },
                        label = { Text("Title (optional)") }, singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                } else {
                    Hint("New tracks are added to the end of this playlist.")
                }

                Text("Split into tracks", style = MaterialTheme.typography.titleMedium)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val labels = listOf("Auto", "Songs only", "Fixed length", "Don't split")
                    val shown = if (moreSplit || s.splitMode == 1) listOf(0, 1, 2, 3) else listOf(0, 2, 3)
                    shown.forEach { i ->
                        FilterChip(
                            selected = s.splitMode == i,
                            onClick = { s.splitMode = i; sourceKey?.let { k -> s.saveFor(ctx, k) } },
                            label = { Text(labels[i]) }
                        )
                    }
                    if (shown.size < 4) FilterChip(
                        selected = false, onClick = { moreSplit = true }, label = { Text("More") }
                    )
                }
                Hint(
                    when (s.splitMode) {
                        0 -> "Uses chapter markers if the file has them, then spoken titles like \"Chapter 3\" (English), then cuts songs at the silences. Under 8 minutes stays whole."
                        1 -> "Cuts a long recording into songs at the silences."
                        2 -> "Cuts every ${s.chunkMinutes.toInt()} minutes."
                        else -> "One track. Over 58 minutes is still cut up, because Yoto allows 60 per track."
                    }
                )
                if (s.splitMode == 2) Slider(
                    value = s.chunkMinutes, onValueChange = { s.chunkMinutes = it.toInt().toFloat() },
                    onValueChangeFinished = { sourceKey?.let { k -> s.saveFor(ctx, k) } },
                    valueRange = 1f..60f, steps = 58
                )
                sourceKey?.let { Hint("Remembered for ${if (it == "file") "files" else "$it links"}.") }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Check tracks before upload")
                        Hint("Rename, reorder, trim or remove tracks first.")
                    }
                    Switch(checked = s.reviewFirst, onCheckedChange = { s.reviewFirst = it; s.saveReview(ctx) })
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Even out volume")
                        Hint("More audio options are in Settings.")
                    }
                    Switch(checked = y.evenVolume, onCheckedChange = { y.evenVolume = it; y.saveOptions(ctx) })
                }
                Button(onClick = { showOptions = false }, modifier = Modifier.fillMaxWidth()) { Text("Done") }
            }
        }

        when {
            s.busy -> SpoolProgress { SpoolService.cancel(ctx) }
            y.busy -> SpoolProgress { YotoService.cancel(ctx) }
            s.review && y.files.isNotEmpty() -> ReviewBlock()
            else -> {}
        }

        s.message?.let {
            Text(it, color = MaterialTheme.colorScheme.error)
            CopyReportButton()
        }
        if (s.failed.isNotEmpty() && !working) Card(
            Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    if (s.failed.size == 1) "1 link didn't work" else "${s.failed.size} links didn't work",
                    style = MaterialTheme.typography.titleSmall
                )
                s.failed.forEach { l ->
                    Text(l.removePrefix("https://").removePrefix("www."), maxLines = 1, style = MaterialTheme.typography.bodySmall)
                }
                Hint("Parts that already downloaded are kept, so Retry carries on where it stopped.")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = {
                        s.queue.addAll(0, s.failed.toList())
                        s.failed.clear()
                        s.link = ""
                        s.fileUri = null
                        s.message = null
                        SpoolService.start(ctx)
                    }, enabled = vm.yotoLoggedIn) { Text("Retry") }
                    TextButton(onClick = { s.failed.clear() }) { Text("Dismiss") }
                }
            }
        }
        if (!working && !y.success) y.message?.let {
            Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                Text(it, Modifier.padding(16.dp))
            }
        }
        Spacer(Modifier.height(8.dp))
    }
    if (showGo && !canGo) Hint(
        if (!vm.yotoLoggedIn) "Connect your Yoto account in Settings to continue."
        else "Paste a link or choose audio files to continue."
    )
    var dupeDate by remember { mutableStateOf<Long?>(null) }
    var lowSpace by remember { mutableStateOf<Long?>(null) }
    fun startSpool() {
        Spooled.record(ctx, (if (s.fileUri == null) listOf(s.link) else emptyList()) + s.queue.toList())
        SpoolService.start(ctx)
    }
    lowSpace?.let { free ->
        AlertDialog(
            onDismissRequest = { lowSpace = null },
            title = { Text("Low on storage") },
            text = { Text("Only about ${free / 1_000_000} MB is free. Long downloads can fail. Free some space first, or continue anyway.") },
            confirmButton = { TextButton(onClick = { lowSpace = null; startSpool() }) { Text("Continue") } },
            dismissButton = { TextButton(onClick = { lowSpace = null }) { Text("Cancel") } }
        )
    }
    dupeDate?.let { t ->
        AlertDialog(
            onDismissRequest = { dupeDate = null },
            title = { Text("Already added?") },
            text = { Text("You spooled this link on ${java.text.SimpleDateFormat("d MMM", java.util.Locale.getDefault()).format(java.util.Date(t))}. Add it again?") },
            confirmButton = { TextButton(onClick = { dupeDate = null; startSpool() }) { Text("Add again") } },
            dismissButton = { TextButton(onClick = { dupeDate = null }) { Text("Cancel") } }
        )
    }
    if (showGo && !LiveNet.online) Hint("You're offline. Connect to the internet to continue.")
    if (showGo) Button(
        onClick = {
            val past = if (s.fileUri == null && s.link.isNotBlank()) Spooled.whenAdded(ctx, s.link) else null
            val free = ctx.cacheDir.usableSpace
            if (past != null) dupeDate = past else if (free < 300_000_000L) lowSpace = free else startSpool()
        },
        enabled = canGo && LiveNet.online,
        modifier = Modifier.fillMaxWidth().height(52.dp).padding(vertical = 0.dp)
    ) {
        Text(
            "Spool it" + if (s.queue.isNotEmpty()) " (+${s.queue.size} queued)" else "",
            style = MaterialTheme.typography.titleMedium
        )
    }
    Spacer(Modifier.height(8.dp))
    }
}

// ---------- Settings ----------

@Composable
private fun SettingsScreen(vm: MainViewModel, openHistory: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val y = YotoState
    var page by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<String?>(null) }
    BackHandler(enabled = page != null) { page = null }

    /** On the home list a group is one tappable row. Opened, it shows its controls. */
    @Composable
    fun Group(name: String, emoji: String, summary: String, featured: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
        if (page == null) {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = if (featured) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).clickable { page = name }
            ) {
                Row(Modifier.padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    Box(
                        Modifier.size(44.dp).background(if (featured) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.primaryContainer, CircleShape),
                        contentAlignment = Alignment.Center
                    ) { Text(emoji, fontSize = 22.sp) }
                    Column(Modifier.weight(1f)) {
                        Text(name, style = MaterialTheme.typography.titleMedium)
                        Text(summary, style = MaterialTheme.typography.bodySmall, color = if (featured) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                    }
                    Text("›", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        } else if (page == name) Section(null) { content() }
    }
    @Composable
    fun Label(text: String) { if (page == null) Text(text, Modifier.padding(start = 8.dp, top = 8.dp), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary) }

    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        page?.let { name ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { page = null }) { Icon(androidx.compose.material.icons.Icons.Default.ArrowBack, contentDescription = "Back to Settings") }
                Text(name, style = MaterialTheme.typography.titleLarge)
            }
        } ?: Text("Settings", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(start = 4.dp, bottom = 4.dp))
        Group("Yoto account", "🔗", if (vm.yotoLoggedIn) "Connected" else "Not connected. Tap to connect", featured = true) {
            if (vm.yotoLoggedIn) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Connected", Modifier.weight(1f), color = MaterialTheme.colorScheme.tertiary)
                    OutlinedButton(onClick = vm::yotoLogout) { Text("Log out") }
                }
            } else {
                // With a built-in ID the ID field stays hidden, and only appears if a login attempt fails
                val loginFailed = vm.yotoNote?.let { it != "Logged in to Yoto" } == true
                val advanced = !Yoto.hasBuiltInId || loginFailed
                Button(onClick = vm::yotoLogin, enabled = LiveNet.online, modifier = Modifier.fillMaxWidth()) { Text("Connect to Yoto") }
                if (advanced) {
                    OutlinedTextField(
                        value = vm.yotoClientId, onValueChange = { vm.yotoClientId = it },
                        label = { Text("Yoto client ID") }, singleLine = true, modifier = Modifier.fillMaxWidth()
                    )
                    val clip = LocalClipboardManager.current
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { clip.getText()?.text?.trim()?.takeIf { it.isNotEmpty() }?.let { vm.yotoClientId = it } }) { Text("Paste ID") }
                        OutlinedButton(onClick = {
                            ctx.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://dashboard.yoto.dev")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        }) { Text("Open Yoto dashboard") }
                    }
                    Hint("One-time setup: 1) Open the Yoto dashboard and create an app (public client). 2) Add the callback address below as an allowed callback. 3) Copy its Client ID and tap Paste ID.")
                    OutlinedButton(onClick = { clip.setText(androidx.compose.ui.text.AnnotatedString(Yoto.REDIRECT)) }) { Text("Copy callback address") }
                    Hint(Yoto.REDIRECT + if (Yoto.hasBuiltInId) "\nLeave the ID as it is to use the one built into Spool." else "")
                }
            }
            vm.yotoNote?.let { Hint(it) }
        }

        if (page == null) Surface(
            shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerLow,
            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).clickable(onClick = openHistory)
        ) {
            Row(Modifier.padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Box(Modifier.size(44.dp).background(MaterialTheme.colorScheme.primaryContainer, CircleShape), contentAlignment = Alignment.Center) { Text("🕘", fontSize = 22.sp) }
                Column(Modifier.weight(1f)) {
                    Text("History", style = MaterialTheme.typography.titleMedium)
                    Text("What was uploaded and when, with any errors", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                }
                Text("›", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }

        Label("Make it yours")
        Group("Appearance", "🎨", "Theme, colours and app icon") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("Match phone", "Light", "Dark").forEachIndexed { i, label ->
                    FilterChip(
                        selected = ThemePrefs.mode == i,
                        onClick = { ThemePrefs.set(ctx, i) },
                        label = { Text(label) }
                    )
                }
            }
            if (android.os.Build.VERSION.SDK_INT >= 31) Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Match wallpaper colours")
                    Hint("Material You colours.")
                }
                Switch(checked = ThemePrefs.dynamic, onCheckedChange = { ThemePrefs.setDynamic(ctx, it) })
            }
            if (!(ThemePrefs.dynamic && android.os.Build.VERSION.SDK_INT >= 31)) {
                Text("Accent colour", style = MaterialTheme.typography.titleSmall)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    ThemePrefs.ACCENTS.forEachIndexed { i, (name, col) ->
                        Box(
                            Modifier.size(40.dp).background(Color(col), CircleShape)
                                .border(
                                    if (ThemePrefs.accent == i) 3.dp else 1.dp,
                                    if (ThemePrefs.accent == i) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outline,
                                    CircleShape
                                )
                                .semantics { contentDescription = name }
                                .clickable { ThemePrefs.setAccent(ctx, i) }
                        )
                    }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Reduce motion")
                    Hint("No fades between tabs and no buzzes.")
                }
                Switch(checked = ThemePrefs.reduceMotion, onCheckedChange = { ThemePrefs.setReduceMotion(ctx, it) })
            }
            Text("App icon", style = MaterialTheme.typography.titleSmall)
            run {
                val names = listOf("IconDefault" to "Original", "IconTeal" to "Teal", "IconOrange" to "Orange", "IconPink" to "Pink")
                var chosen by remember {
                    mutableStateOf(names.firstOrNull { (n, _) ->
                        ctx.packageManager.getComponentEnabledSetting(android.content.ComponentName(ctx, "com.spool.app.$n")) ==
                            android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                    }?.first ?: "IconDefault")
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
                    names.forEach { (n, label) ->
                        FilterChip(selected = chosen == n, onClick = {
                            if (chosen != n) {
                                names.forEach { (m, _) ->
                                    ctx.packageManager.setComponentEnabledSetting(
                                        android.content.ComponentName(ctx, "com.spool.app.$m"),
                                        if (m == n) android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                                        else android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                                        android.content.pm.PackageManager.DONT_KILL_APP
                                    )
                                }
                                chosen = n
                            }
                        }, label = { Text(label) })
                    }
                }
                Hint("The launcher may take a moment to show the new icon. On some phones the app closes when you switch.")
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("True black in dark mode")
                    Hint("Saves battery on OLED screens.")
                }
                Switch(checked = ThemePrefs.black, onCheckedChange = { ThemePrefs.setBlack(ctx, it) })
            }
        }

        Group("Data", "📶", "Wi-Fi only downloads") {
            var wifi by remember { mutableStateOf(Net.wifiOnly(ctx)) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Wi-Fi only")
                    Hint("Downloads and Auto-add checks wait for Wi-Fi, so they don't use mobile data.")
                }
                Switch(checked = wifi, onCheckedChange = { wifi = it; ctx.getSharedPreferences("prefs", 0).edit().putBoolean("wifi_only", it).apply() })
            }
        }

        Group("When it's done", "🔔", "Sound and notifications") {
            var chime by remember { mutableStateOf(ctx.getSharedPreferences("prefs", 0).getBoolean("chime", false)) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Play a sound")
                    Hint("A short sound when a playlist finishes uploading. The phone also buzzes once.")
                }
                Switch(checked = chime, onCheckedChange = { chime = it; ctx.getSharedPreferences("prefs", 0).edit().putBoolean("chime", it).apply() })
            }
        }

        Label("How Spool works")
        Group("Auto-add", "🔄", "How often to check for new items") {
            var h by remember { mutableStateOf(Follows.hours(ctx)) }
            Text("Check followed playlists and podcasts", style = MaterialTheme.typography.titleSmall)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(168 to "Once a week", 720 to "Once a month", 0 to "Never").forEach { (v, label) ->
                    FilterChip(selected = h == v, onClick = { h = v; Follows.load(ctx); Follows.setHours(ctx, v) }, label = { Text(label) })
                }
            }
            Hint(if (h == 0) "Spool won't check by itself. Use Check now on the Auto-add tab whenever you like." else "Android may check a little later than this to save battery. It keeps working after a restart.")
        }

        Group("Audio", "🎧", "Splitting and quality") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Even out volume")
                    Hint("Yoto matches loudness across tracks.")
                }
                Switch(checked = y.evenVolume, onCheckedChange = { y.evenVolume = it; y.saveOptions(ctx) })
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Trim silence")
                    Hint("Cuts quiet bits at the start and end. Slower.")
                }
                Switch(checked = y.trimSilence, onCheckedChange = { y.trimSilence = it; y.saveOptions(ctx) })
            }
            Text("Fade out")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(0f to "Off", 2f to "2 s", 5f to "5 s").forEach { (v, label) ->
                    FilterChip(
                        selected = y.fadeOutSec == v,
                        onClick = { y.fadeOutSec = v; y.saveOptions(ctx) },
                        label = { Text(label) }
                    )
                }
            }
        }

        Group("Titles", "🔤", "How track names are tidied") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Tidy track titles")
                    Hint("Removes things like (Official Video), [HD], track numbers and a repeated artist name.")
                }
                Switch(checked = SpoolState.cleanTitles, onCheckedChange = { SpoolState.cleanTitles = it; SpoolState.saveClean(ctx) })
            }
        }

        Group("Storage", "💾", "Space used on this phone") {
            fun size(f: java.io.File): Long = if (f.isFile) f.length() else f.listFiles()?.sumOf { size(it) } ?: 0L
            fun fmt(b: Long) = if (b >= 1_000_000) "%.1f MB".format(b / 1e6) else "%d KB".format(b / 1000)
            var temp by remember { mutableStateOf(0L) }
            var model by remember { mutableStateOf(0L) }
            fun measure() {
                scope.launch {
                    withContext(Dispatchers.IO) {
                        temp = size(ctx.cacheDir)
                        model = ctx.filesDir.listFiles()?.filter { it.name.startsWith("vosk-model") }?.sumOf { size(it) } ?: 0L
                    }
                }
            }
            LaunchedEffect(Unit) { measure() }
            val inUse = SpoolState.busy || YotoState.busy || SpoolState.review
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Temporary files: ${fmt(temp)}")
                    Hint(if (inUse) "In use right now." else "Downloads and half-finished work. Safe to clear.")
                }
                OutlinedButton(enabled = !inUse && temp > 0, onClick = {
                    scope.launch {
                        withContext(Dispatchers.IO) {
                            ctx.cacheDir.listFiles()?.forEach { it.deleteRecursively() }
                            Yoto.clearUploadCache(ctx)
                        }
                        measure()
                    }
                }) { Text("Clear") }
            }
            if (model > 0) Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Speech model: ${fmt(model)}")
                    Hint("Used to hear chapter titles. It downloads again (~40 MB) when needed.")
                }
                OutlinedButton(enabled = !inUse, onClick = {
                    scope.launch {
                        withContext(Dispatchers.IO) {
                            ctx.filesDir.listFiles()?.filter { it.name.startsWith("vosk-model") }?.forEach { it.deleteRecursively() }
                        }
                        measure()
                    }
                }) { Text("Delete") }
            }
        }

        Group("Icons", "🖼", "Pixel icons for tracks") {
            Text("When no picture fits a title")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("Music note", "Number", "Letter").forEachIndexed { i, label ->
                    FilterChip(
                        selected = y.iconFallback == i,
                        onClick = { y.iconFallback = i; y.saveOptions(ctx) },
                        label = { Text(label) }
                    )
                }
            }
            Hint("Spool matches icons to titles automatically. Numbers and letters are drawn as 16×16 pixel icons.")
        }

        Group("YouTube downloader", "▶️", "Keep it up to date") {
            var version by remember { mutableStateOf("…") }
            var note by remember { mutableStateOf<String?>(null) }
            var checking by remember { mutableStateOf(false) }
            LaunchedEffect(Unit) {
                version = withContext(Dispatchers.IO) { runCatching { AudioSource.version(ctx) }.getOrDefault("not loaded yet") }
            }
            Hint("Version $version. Spool checks once a week, and again whenever a download fails because YouTube changed.")
            Hint("Last check: " + AudioSource.lastCheckInfo(ctx))
            OutlinedButton(
                enabled = !checking,
                onClick = {
                    checking = true
                    note = null
                    scope.launch {
                        note = withContext(Dispatchers.IO) {
                            runCatching { AudioSource.updateNow(ctx) }.getOrElse { "Couldn't check: ${it.message}" }
                        }
                        version = withContext(Dispatchers.IO) { runCatching { AudioSource.version(ctx) }.getOrDefault(version) }
                        checking = false
                    }
                },
                modifier = Modifier.fillMaxWidth()
            ) { Text(if (checking) "Checking…" else "Check for update") }
            note?.let { Hint(it) }
        }

        Label("Look after your stuff")
        Group("Backup", "🗄", "Save and restore your settings") {
            var note by remember { mutableStateOf<String?>(null) }
            val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
                if (uri != null) {
                    note = runCatching { Backup.export(ctx, uri); "Settings saved." }
                        .getOrElse { "Couldn't save: ${it.message}" }
                }
            }
            val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                if (uri != null) {
                    note = runCatching { "Restored ${Backup.import(ctx, uri)} settings." }
                        .getOrElse { "Couldn't restore: ${it.message}" }
                }
            }
            Hint("Saves theme, audio options and remembered split choices. Your Yoto login and folder aren't included, so you sign in again after a reinstall.")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { exporter.launch("spool-settings.json") }) { Text("Export") }
                OutlinedButton(onClick = { importer.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) }) { Text("Import") }
            }
            note?.let { Hint(it) }
        }

        Group("Support", "🛟", "Help and error reports") {
            Hint("If something goes wrong, copy the report and send it to whoever is fixing Spool. It has your build, phone model and the last steps, and no passwords or login tokens.")
            var copied by remember { mutableStateOf(false) }
            val clipboard = LocalClipboardManager.current
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    clipboard.setText(AnnotatedString(Diag.report(ctx)))
                    copied = true
                }) { Text(if (copied) "Copied" else "Copy debug info") }
                OutlinedButton(onClick = {
                    val send = Intent(Intent.ACTION_SEND).setType("text/plain")
                        .putExtra(Intent.EXTRA_TEXT, Diag.report(ctx))
                    ctx.startActivity(Intent.createChooser(send, "Send report").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }) { Text("Share") }
                TextButton(onClick = { Diag.clear(ctx); copied = false }) { Text("Clear") }
            }
        }

        Group("About", "ℹ️", "Version, updates and release notes") {
            Text("Spool build ${Updater.installedCode(ctx)}")
            OutlinedButton(onClick = {
                UpdateUi.note = "Checking…"
                scope.launch(Dispatchers.IO) {
                    try {
                        val r = Updater.check(ctx)
                        if (r != null) {
                            UpdateUi.note = null
                            UpdateUi.release = r
                        } else {
                            UpdateUi.note = "You're up to date."
                        }
                    } catch (e: Exception) {
                        UpdateUi.note = "Couldn't check: ${e.message}"
                    }
                }
            }) { Text("Check for updates") }
            UpdateUi.note?.let { Hint(it) }
            TextButton(onClick = {
                ctx.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://github.com/mahmouddraj/spool/releases")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }) { Text("Release notes") }
        }
        Spacer(Modifier.height(8.dp))
    }
}

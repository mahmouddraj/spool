package com.spool.app

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.URLEncoder

/** Finds things to spool without leaving the app. */
object Search {
    class Hit(val title: String, val subtitle: String, val kind: String, val ref: String, val track: TrackInfo? = null)

    fun youtube(ctx: Context, q: String): List<Hit> =
        AudioSource.search(ctx, q).map { p ->
            val clean = { i: Int -> p.getOrElse(i) { "" }.takeIf { it != "NA" && it != "None" }.orEmpty() }
            Hit(p[1], listOf(clean(2), clean(3)).filter { it.isNotBlank() }.joinToString(" · "), "yt", "https://www.youtube.com/watch?v=${p[0]}")
        }
}

@Composable
internal fun SearchDialog(onLink: (String) -> Unit, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var hits by remember { mutableStateOf<List<Search.Hit>>(emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }
    var searched by remember { mutableStateOf(false) }

    fun go() {
        if (query.isBlank() || busy) return
        busy = true
        error = null
        scope.launch {
            try {
                hits = withContext(Dispatchers.IO) { Search.youtube(ctx, query.trim()) }
                searched = true
            } catch (e: Exception) {
                error = e.message ?: "Search failed"
            }
            busy = false
        }
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxWidth(0.95f).heightIn(max = 620.dp), shape = RoundedCornerShape(16.dp)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Search YouTube", style = MaterialTheme.typography.titleMedium)
                OutlinedTextField(
                    value = query, onValueChange = { query = it }, singleLine = true,
                    label = { Text("Search YouTube") },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { go() }),
                    trailingIcon = { TextButton(onClick = { go() }, enabled = !busy) { Text(if (busy) "…" else "Go") } },
                    modifier = Modifier.fillMaxWidth()
                )
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                if (searched && hits.isEmpty() && error == null) Hint("Nothing found.")
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    hits.forEach { h ->
                        OutlinedCard(
                            Modifier.fillMaxWidth().clickable(enabled = !busy) {
                                onLink(h.ref)
                                onDismiss()
                            }
                        ) {
                            Column(Modifier.padding(12.dp)) {
                                Text(h.title, maxLines = 2, style = MaterialTheme.typography.titleSmall)
                                if (h.subtitle.isNotBlank()) Hint(h.subtitle)
                            }
                        }
                    }
                }
                TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.End)) { Text("Close") }
            }
        }
    }
}

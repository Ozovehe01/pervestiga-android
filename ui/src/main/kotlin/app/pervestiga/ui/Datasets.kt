package app.pervestiga.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.pervestiga.core.DATA_FILE_MAX
import app.pervestiga.core.DATA_QUOTA
import app.pervestiga.core.DATA_SOURCES
import app.pervestiga.core.DataPlaces
import app.pervestiga.core.FoundDataset
import app.pervestiga.core.FoundFile
import app.pervestiga.core.FriendlyException
import app.pervestiga.core.openLine
import app.pervestiga.core.readableSize
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Results shown at a time, and a dataset's files shown before "Show all". */
private const val PAGE = 6
private const val FILES_PAGE = 5

private fun dayOf(iso: String): String = runCatching {
    val d = java.time.Instant.parse(iso).atZone(java.time.ZoneId.systemDefault()).toLocalDate()
    val today = java.time.LocalDate.now()
    when (d) { today -> "Today"; today.minusDays(1) -> "Yesterday"; else -> d.format(java.time.format.DateTimeFormatter.ofPattern("d MMM")) }
}.getOrDefault("")

/** A file of the user's: its name, and the line that opens it in a cell. */
@Composable
fun FileRow(name: String, size: Long, changed: String, code: String, onRemove: (() -> Unit)?) {
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    var copied by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(name, style = Type.output, color = t.fg, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(listOf(readableSize(size), dayOf(changed)).filter { it.isNotEmpty() }.joinToString(" · "), style = Type.xs, color = t.faint)
        }
        TextBtn(if (copied) "Copied" else "Copy code", {
            clipboard.setText(AnnotatedString(code)); copied = true
            scope.launch { delay(1500); copied = false }
        }, style = Type.xs)
        if (onRemove != null) Box(Modifier.size(tap(44.dp)).clickable(onClick = onRemove).semantics { contentDescription = "Remove $name" }, contentAlignment = Alignment.Center) { BjIcon(Icons.Trash, tint = t.faint, size = 16.dp) }
    }
}

/**
 * One search across Hugging Face, Zenodo, OpenML, Harvard Dataverse and figshare. [add] brings a file in; over [most]
 * bytes it can't be.
 */
@Composable
fun DatasetSearch(places: DataPlaces, said: (Throwable, String?) -> String, about: String, most: Long, before: (() -> Unit) -> Unit = { it() }, add: suspend (FoundFile) -> Unit) {
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    var asked by remember { mutableStateOf("") }
    var searching by remember { mutableStateOf(false) }
    var results by remember { mutableStateOf<List<FoundDataset>?>(null) }
    var missed by remember { mutableStateOf(listOf<String>()) }
    var error by remember { mutableStateOf<String?>(null) }
    var only by remember { mutableStateOf<String?>(null) }
    var open by remember { mutableStateOf<String?>(null) }
    /** Results shown: a few at a time, more on request, so the list never takes the whole screen. */
    var limit by remember { mutableStateOf(PAGE) }
    val names = DATA_SOURCES.values.toList()

    fun search() {
        val q = query.trim()
        if (q.isEmpty() || searching) return
        before {
        searching = true; error = null; open = null; only = null; asked = q; limit = PAGE
        scope.launch {
            try { val r = places.search(q); results = r.results; missed = r.missed } catch (e: Exception) { error = said(e, "load"); results = null } finally { searching = false }
        }
        }
    }

    Column(Modifier.padding(top = 40.dp)) {
        Eyebrow("Find datasets")
        Muted("One search across ${names.dropLast(1).joinToString(", ")} and ${names.last()}. $about", Modifier.padding(top = 4.dp))
        Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            UnderlineField(query, { query = it }, "iris, titanic, air quality…", Modifier.weight(1f), keyboard = KeyboardOptions(imeAction = ImeAction.Search), actions = KeyboardActions(onSearch = { search() }))
            TextBtn("Search", { search() }, enabled = query.isNotBlank() && !searching)
        }
        if (searching) Working("Searching ${names.size} platforms…", Modifier.padding(top = 12.dp))
        error?.let { Notice(it, Modifier.padding(top = 16.dp), onDismiss = { error = null }) }
        val all = results
        if (all != null && !searching) {
            if (missed.isNotEmpty()) Muted("${missed.joinToString(", ") { DATA_SOURCES[it] ?: it }} didn’t answer this time; showing the others.", Modifier.padding(top = 10.dp), style = Type.xs, color = t.faint)
            if (all.isEmpty()) Muted("No dataset titles match “$asked”. Try fewer or other words. OpenML matches exact dataset names only, such as iris or mnist_784.", Modifier.padding(top = 12.dp))
            else {
                Row(Modifier.padding(top = 12.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Chip("All ${all.size}", only == null) { only = null; limit = PAGE }
                    for ((id, name) in DATA_SOURCES) {
                        val n = all.count { it.source == id }
                        if (n > 0) Chip("$name $n", only == id) { only = id; limit = PAGE }
                    }
                }
                val matching = all.filter { only == null || it.source == only }
                val shown = matching.take(limit)
                Column(Modifier.padding(top = 10.dp).fillMaxWidth().card()) {
                    shown.forEachIndexed { i, d ->
                        val key = "${d.source}:${d.id}"
                        Row(Modifier.fillMaxWidth().clickable { open = if (open == key) null else key }.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(d.title, style = Type.sm, color = t.fg, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(listOf(DATA_SOURCES[d.source] ?: d.source, d.detail).filter { it.isNotEmpty() }.joinToString(" · "), style = Type.xs, color = t.faint, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Text(if (open == key) "Hide" else "Files", style = Type.xs, color = t.muted)
                        }
                        if (open == key) DatasetFiles(d, places, said, most, add)
                        if (i < shown.lastIndex) Hairline()
                    }
                }
                if (matching.size > shown.size) TextBtn("Show ${minOf(PAGE, matching.size - shown.size)} more · ${shown.size} of ${matching.size}", { limit += PAGE }, Modifier.padding(top = 4.dp), style = Type.sm)
            }
        }
    }
}

@Composable
private fun Chip(label: String, on: Boolean, onClick: () -> Unit) {
    Text(
        label, style = Type.xs, color = if (on) t.bg else t.muted,
        modifier = Modifier.background(if (on) t.fg else t.tint, Stud).clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 7.dp),
    )
}

@Composable
private fun DatasetFiles(d: FoundDataset, places: DataPlaces, said: (Throwable, String?) -> String, most: Long, add: suspend (FoundFile) -> Unit) {
    val scope = rememberCoroutineScope()
    val uri = LocalUriHandler.current
    var files by remember(d.id) { mutableStateOf<List<FoundFile>?>(null) }
    var error by remember(d.id) { mutableStateOf<String?>(null) }
    var adding by remember { mutableStateOf<String?>(null) }
    var added by remember { mutableStateOf(setOf<String>()) }
    var problem by remember { mutableStateOf<String?>(null) }
    var allFiles by remember(d.id) { mutableStateOf(false) }
    LaunchedEffect(d.source, d.id) {
        runCatching { places.files(d.source, d.id) }.onSuccess { files = it }.onFailure { error = said(it, "load") }
    }
    Column(Modifier.fillMaxWidth().background(t.tint.copy(alpha = 0.4f)).padding(horizontal = 16.dp, vertical = 10.dp)) {
        val list = files
        when {
            error != null -> Muted(error!!, style = Type.xs)
            list == null -> Working("Reading its files…")
            list.isEmpty() -> Muted("No data files here (tables, arrays or data archives).", style = Type.xs)
            else -> (if (allFiles) list else list.take(FILES_PAGE)).forEach { f ->
                val tooBig = f.size > most
                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(f.name, style = Type.output, color = t.fg, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text((if (f.size > 0) readableSize(f.size) else "Size not given") + if (tooBig) " · over ${readableSize(most)}" else "", style = Type.xs, color = t.faint)
                    }
                    when {
                        f.url in added -> Text("Added", style = Type.xs, color = t.ok)
                        tooBig -> Text("Server cell", style = Type.xs, color = t.faint)
                        else -> TextBtn(if (adding == f.url) "Adding…" else "Add", {
                            adding = f.url; problem = null
                            scope.launch {
                                try { add(f); added = added + f.url } catch (e: Exception) { problem = said(e, "upload") } finally { adding = null }
                            }
                        }, enabled = adding == null, style = Type.xs)
                    }
                }
            }
        }
        if (!allFiles && (files?.size ?: 0) > FILES_PAGE) TextBtn("Show all ${files!!.size} files", { allFiles = true }, style = Type.xs)
        problem?.let { Text(it, Modifier.padding(top = 6.dp), style = Type.xs, color = t.fail) }
        if (d.page.startsWith("https://")) TextBtn("More about it on ${DATA_SOURCES[d.source] ?: d.source}", { uri.openUri(d.page) }, style = Type.xs, underline = true)
    }
}

package app.pervestiga.ui

import app.pervestiga.core.readableSize
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.pervestiga.core.DATA_FILE_MAX
import app.pervestiga.core.DATA_QUOTA
import app.pervestiga.core.FriendlyException
import app.pervestiga.core.openLine
import app.pervestiga.data.Accounts
import app.pervestiga.data.DataLibrary
import app.pervestiga.data.Dataset
import app.pervestiga.data.WebApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.InputStream

// Data (the web's components/lab/data.tsx): the user's datasets, which any cell opens by name on the
// phone or the server; one search across public data platforms; and Sources, the
// accounts runs read from (Hugging Face).

/** Reads a stream up to [limit] bytes, throwing before allocating past it (guards against OOM on huge picks). */
private fun readBounded(stream: InputStream, limit: Long): ByteArray {
    val out = ByteArrayOutputStream()
    val buf = ByteArray(64 * 1024)
    var total = 0L
    while (true) {
        val n = stream.read(buf)
        if (n < 0) break
        total += n
        if (total > limit) throw FriendlyException("That file is over ${readableSize(limit)}, the most one dataset can be.")
        out.write(buf, 0, n)
    }
    return out.toByteArray()
}

@Composable
fun DataScreen(onHome: () -> Unit, onSettings: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val files by DataLibrary.files.collectAsState()
    var busy by remember { mutableStateOf<String?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    var url by remember { mutableStateOf("") }
    var removing by remember { mutableStateOf<Dataset?>(null) }
    val signedIn = LocalSignedIn.current
    LaunchedEffect(signedIn) { if (signedIn) runCatching { DataLibrary.refresh() }.onFailure { problem = Accounts.message(it, "load") } }

    fun act(label: String, work: suspend () -> Unit) {
        busy = label; problem = null
        scope.launch {
            try { work() } catch (e: Exception) { problem = Accounts.message(e, "upload") } finally { busy = null }
        }
    }

    fun addAll(uris: List<android.net.Uri>) {
        act("Adding…") {
            for (u in uris) {
                val (name, bytes) = withContext(Dispatchers.IO) {
                    var n = "data"
                    var size = -1L
                    context.contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                        if (c.moveToFirst()) {
                            c.getString(0)?.let { n = it }
                            if (!c.isNull(1)) size = c.getLong(1)
                        }
                    }
                    if (size > DATA_FILE_MAX) throw FriendlyException("That file is over ${readableSize(DATA_FILE_MAX)}, the most one dataset can be.")
                    val data = context.contentResolver.openInputStream(u)?.use { readBounded(it, DATA_FILE_MAX) } ?: ByteArray(0)
                    n to data
                }
                DataLibrary.add(name, bytes)
            }
        }
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris -> if (uris.isNotEmpty()) addAll(uris) }
    // Files shared to Pervestiga from another app: added when the user says so.
    val shared by app.pervestiga.data.SharedIn.files.collectAsState()

    PageColumn(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        TopBar(onHome = onHome) { AccountButton(onSettings) }
        Text("Data", Modifier.padding(top = 8.dp), style = Type.h1, color = t.fg)
        Muted("Your datasets. Any cell opens one by its name.", Modifier.padding(top = 8.dp))

        if (!signedIn) {
            NeedsAccount(app.pervestiga.data.SignIn.DATA, "They are kept in your account, for cells here and in the cloud. A file in a note’s own data folder needs none.", Modifier.padding(top = 28.dp))
            PhoneFolders()
            Box(Modifier.height(64.dp))
            return@PageColumn
        }

        // Add
        Row(Modifier.padding(top = 24.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            FilledBtn("Upload files", { pick.launch(arrayOf("*/*")) }, enabled = busy == null, variant = ButtonVariant.Soft, icon = Icons.Upload, small = true)
        }
        Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            UnderlineField(
                url, { url = it }, "Or paste a file’s https address", Modifier.weight(1f),
                keyboard = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
                actions = KeyboardActions(onDone = { if (url.isNotBlank()) act("Downloading…") { WebApi.dataFetch(url.trim()); url = ""; DataLibrary.refresh() } }),
            )
            TextBtn("Add", { act("Downloading…") { WebApi.dataFetch(url.trim()); url = ""; DataLibrary.refresh() } }, enabled = url.isNotBlank() && busy == null)
        }
        busy?.let { Working(it, Modifier.padding(top = 12.dp)) }
        problem?.let { Notice(it, Modifier.padding(top = 16.dp), onDismiss = { problem = null }) }

        // Files
        val list = files
        val used = list.orEmpty().sumOf { it.size }
        Row(Modifier.fillMaxWidth().padding(top = 32.dp), verticalAlignment = Alignment.Bottom) {
            Eyebrow("Files", Modifier.weight(1f))
            if (list != null) Text("${readableSize(used)} of ${readableSize(DATA_QUOTA)} · up to ${readableSize(DATA_FILE_MAX)} a file", style = Type.xs, color = t.faint)
        }
        if (list != null) Channel((used.toFloat() / DATA_QUOTA), Modifier.padding(top = 8.dp).fillMaxWidth(), color = if (used >= DATA_QUOTA) t.fail else t.fg)
        when {
            list == null -> Working("Loading…", Modifier.padding(top = 12.dp))
            list.isEmpty() -> Muted("No datasets yet. Upload a CSV, Excel, Parquet or any file, paste an address, or search the platforms below. The Assistant saves what it downloads here too.", Modifier.padding(top = 12.dp).fillMaxWidth().card().padding(16.dp))
            else -> Column(Modifier.padding(top = 12.dp).fillMaxWidth().card()) {
                list.forEachIndexed { i, f ->
                    FileRow(f.name, f.size, f.updatedAt, openLine(f.name), onRemove = { removing = f })
                    if (i < list.lastIndex) Hairline()
                }
            }
        }

        PhoneFolders()

        DatasetSearch(app.pervestiga.data.CloudLab, { e, action -> Accounts.message(e, action) }, "Public datasets, no sign-in. Add a file and every cell can open it.", DATA_FILE_MAX) {
            WebApi.dataFetch(it.url, it.name.substringAfterLast('/'))
            scope.launch { runCatching { DataLibrary.refresh() } }
        }

        // Sources
        Column(Modifier.padding(top = 40.dp)) {
            Eyebrow("Sources")
            Muted("Data platforms your runs read from directly, with your own account. Public data needs none.", Modifier.padding(top = 4.dp))
            Column(Modifier.padding(top = 10.dp).fillMaxWidth().card().padding(horizontal = 16.dp)) { ConnectionsBlock() }
        }
        Box(Modifier.height(64.dp))
    }

    if (shared.isNotEmpty() && !signedIn) LaunchedEffect(Unit) { app.pervestiga.data.SignIn.with(app.pervestiga.data.SignIn.DATA) }
    else if (shared.isNotEmpty()) {
        val n = shared.size
        ConfirmDialog("Any cell can open ${if (n == 1) "it" else "them"} by name, and so can the Assistant. A file of the same name is replaced.", title = if (n == 1) "Add the shared file to Data?" else "Add $n shared files to Data?", confirmLabel = "Add") { ok ->
            val uris = app.pervestiga.data.SharedIn.take()
            if (ok) addAll(uris)
        }
    }
    removing?.let { f ->
        ConfirmDialog("Cells that open it will say it’s missing.", title = "Remove ${f.name}?", confirmLabel = "Remove") { ok ->
            removing = null
            if (ok) act("Removing…") { DataLibrary.remove(f.name) }
        }
    }
}

/** The folders on this phone the Assistant and cells can work in (data/PhoneStore.kt): connect one, or let it go. */
@Composable
private fun PhoneFolders() {
    val folders by app.pervestiga.data.PhoneStore.connected.collectAsState()
    var problem by remember { mutableStateOf<String?>(null) }
    var letGo by remember { mutableStateOf<String?>(null) }
    val connect = rememberFolderConnector({ problem = it }) { problem = null }
    Column(Modifier.padding(top = 40.dp)) {
        Eyebrow("Phone files")
        Muted("Choose a folder on this phone and the Assistant can read, create and change the files in it, and cells can open them. Undo puts back what it changed.", Modifier.padding(top = 4.dp))
        if (folders.isNotEmpty()) Column(Modifier.padding(top = 10.dp).fillMaxWidth().card()) {
            folders.forEachIndexed { i, f ->
                Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    BjIcon(Icons.Folder, tint = t.muted, size = 16.dp)
                    Column(Modifier.weight(1f)) {
                        Text(f.name, style = Type.sm, color = t.fg, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (!f.canEdit) Text("Read only", style = Type.xs, color = t.faint)
                    }
                    TextBtn("Disconnect", { letGo = f.name }, style = Type.xs)
                }
                if (i < folders.lastIndex) Hairline()
            }
        }
        FilledBtn(if (folders.isEmpty()) "Choose a folder" else "Add another folder", { problem = null; connect() }, Modifier.padding(top = 12.dp), variant = ButtonVariant.Soft, icon = Icons.Folder, small = true)
        problem?.let { Notice(it, Modifier.padding(top = 16.dp), onDismiss = { problem = null }) }
        Muted("Android doesn’t offer the whole storage or the whole Download folder here. The Terminal reaches them in /sdcard, once you allow it. Changes made there can’t be undone.", Modifier.padding(top = 8.dp), style = Type.xs, color = t.faint)
    }
    letGo?.let { name ->
        ConfirmDialog("The files stay on your phone. The Assistant and cells won’t reach them until you choose the folder again. What you saved to GitHub stays there.", title = "Disconnect $name?", confirmLabel = "Disconnect") { ok ->
            letGo = null
            if (ok) app.pervestiga.data.PhoneStore.disconnect(name)
        }
    }
}

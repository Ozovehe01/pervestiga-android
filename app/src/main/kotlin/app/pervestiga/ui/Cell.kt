package app.pervestiga.ui

import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import app.pervestiga.core.Autosaver
import app.pervestiga.core.Cell
import app.pervestiga.core.FixRequest
import app.pervestiga.core.EdgeState
import app.pervestiga.core.LastRun
import app.pervestiga.core.Outcome
import app.pervestiga.core.RunHandle
import app.pervestiga.core.RunOutcome
import app.pervestiga.core.SaveRegistry
import app.pervestiga.core.SavedOutputs
import app.pervestiga.core.codeHash
import app.pervestiga.core.commandsFor
import app.pervestiga.core.detectLanguage
import app.pervestiga.core.diffHunks
import app.pervestiga.core.downloadName
import app.pervestiga.core.fixableCount
import app.pervestiga.core.isLanguageId
import app.pervestiga.core.languageChosen
import app.pervestiga.core.languageConfig
import app.pervestiga.core.lineDiff
import app.pervestiga.core.outputText
import app.pervestiga.core.runsOnDevice
import app.pervestiga.core.runsOnServer
import app.pervestiga.data.Accounts
import app.pervestiga.data.Backend
import app.pervestiga.data.OutputStore
import app.pervestiga.data.WebApi
import app.pervestiga.run.CellControls
import app.pervestiga.run.CellRun
import app.pervestiga.run.CellRuns
import app.pervestiga.run.DeviceRunner
import app.pervestiga.run.formatSource
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// One code block, as the web's cell-block.tsx: language, Run (on the device,
// free) / Run on server (every account; Python runs in the background, up to an hour), the editor, its output, Fix, Copy, Download, Remove.

private data class CodeValue(val language: String, val content: String)

private data class Fix(val before: String, val code: String, val summary: String)

/**
 * `before` / `after` are shown directly above the cell and directly below its run output (the cell's
 * notes; the block knows nothing of what they are). `onBeforeRemove` runs before the row is deleted.
 */
/** Runs a command a cell was given by mistake in the note's terminal; null where there is none. */
val LocalRunInTerminal = androidx.compose.runtime.staticCompositionLocalOf<((String) -> Unit)?> { null }

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun CellBlock(
    cell: Cell,
    index: Int,
    outcome: Outcome?,
    registry: SaveRegistry,
    before: @Composable () -> Unit = {},
    after: @Composable () -> Unit = {},
    onBeforeRemove: suspend () -> Unit = {},
    onOpenOutput: (cellId: String, index: Int) -> Unit = { _, _ -> },
    /** Hands the screen this cell's controls while it is shown (null once it's gone), for the voice agent. */
    onControls: (String, CellControls?) -> Unit = { _, _ -> },
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    val download = rememberDownloader()
    val downloadBytes = rememberBytesDownloader("application/zip")
    val initial = if (isLanguageId(cell.language)) cell.language else "text"
    var language by remember(cell.id) { mutableStateOf(initial) }
    val code = remember(cell.id) { CodeState(cell.content) }
    // A language counts as chosen once the user picks it, or once the block was saved with code in it.
    var chosen by remember(cell.id) { mutableStateOf(languageChosen(initial, cell.content)) }
    var copied by remember { mutableStateOf(false) }
    // The cell's run, shown here and kept elsewhere (run/CellRun.kt): one the Assistant started goes on
    // when the note is left, and is picked up as it is when the note is opened again.
    val cellRun = remember(cell.id) { CellRuns.of(cell.id) ?: CellRun(context.applicationContext, cell) }
    val running by cellRun::running
    val status by cellRun::status
    val liveRun by cellRun::liveRun
    val output = cellRun.output
    var hasOutput by cellRun::hasOutput
    var result by cellRun::result
    var ranHash by cellRun::ranHash
    var saveError by cellRun::saveError
    var live by cellRun::live
    var savedOutputs by cellRun::savedOutputs
    val hideSaved by cellRun::hideSaved
    val loggedNow by cellRun::loggedNow
    val handle by cellRun::handle
    DisposableEffect(cellRun) { onDispose { cellRun.leave() } }
    var fix by remember { mutableStateOf<Fix?>(null) }
    var fixError by remember { mutableStateOf<String?>(null) }
    var fixing by remember { mutableStateOf(false) }
    var confirmRemove by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf(false) }
    var cellMenu by remember { mutableStateOf(false) }
    var ranCode by remember { mutableStateOf(false) }
    var placing by remember { mutableStateOf(false) }
    var findOpen by remember(cell.id) { mutableStateOf(false) }
    // Lint starts once the block is touched, so just reading a note never runs Ruff (as the web).
    var touched by remember(cell.id) { mutableStateOf(false) }
    var diagnostics by remember(cell.id) { mutableStateOf<List<app.pervestiga.core.RuffDiagnostic>>(emptyList()) }
    val fixable = remember(diagnostics) { fixableCount(diagnostics) }
    val ruff = remember { DeviceRunner.ruff(context) }

    // The user is in the middle of the code until they go elsewhere, or put the keyboard away: until then it doesn't run by itself.
    var inside by remember(cell.id) { mutableStateOf(false) }
    var writing by remember(cell.id) { mutableStateOf(false) }
    val keyboard = WindowInsets.isImeVisible
    var typed by remember(cell.id) { mutableStateOf(false) }
    LaunchedEffect(inside, keyboard, writing) {
        if (!writing) typed = false else if (keyboard) typed = true
        if (writing && (!inside || (typed && !keyboard))) { delay(400); writing = false; app.pervestiga.run.AutoRuns.writing -= cell.id }
    }
    DisposableEffect(cell.id) { onDispose { app.pervestiga.run.AutoRuns.writing -= cell.id } }

    // What this editor last sent to be saved: that coming back is no change made elsewhere.
    val sent = remember(cell.id) { arrayOfNulls<String>(1) }
    val saver = remember(cell.id) {
        Autosaver(Backend.scope, CodeValue(initial, cell.content), registry, describe = { Accounts.message(it, "save_note") }) { v -> sent[0] = v.content; Backend.updateCellCode(cell.id, v.language, v.content) }
    }
    // Written from elsewhere (its file in the note's folder, another device): taken in when the code here
    // is still what it replaced; what was typed since is never overwritten.
    val seen = remember(cell.id) { arrayOf(cell.content, cell.language) }
    LaunchedEffect(cell.content, cell.language) {
        val (wasCode, wasLanguage) = seen
        seen[0] = cell.content
        seen[1] = cell.language
        if ((cell.content == wasCode && cell.language == wasLanguage) || cell.content == sent[0] || code.text != wasCode) return@LaunchedEffect
        if (language == wasLanguage && isLanguageId(cell.language)) language = cell.language
        if (cell.content != wasCode) code.replaceAll(cell.content)
        sent[0] = null // that text can come back from elsewhere too
        saver.taken(CodeValue(language, code.text))
    }
    DisposableEffect(saver) { onDispose { Backend.scope.launch { saver.flush(); registry.remove(saver) } } }

    val runnable = runsOnDevice(language)
    val serverable = runsOnServer(language)
    val canFormat = (language == "python" && ruff.available) || language == "json"
    val content = code.text
    val lastError = if (result?.outcome == RunOutcome.Error) result?.error?.text.orEmpty() else ""
    val stale = !running && hasOutput && ranHash != null && ranHash != codeHash(content)

    fun persist(run: LastRun?) {
        saveError = null
        Backend.scope.launch {
            try { Backend.saveLastRun(cell.id, run) } catch (e: Exception) { saveError = Accounts.message(e, "save_output") }
        }
    }

    fun edited() {
        touched = true
        if (inside) { writing = true; app.pervestiga.run.AutoRuns.writing += cell.id }
        if (!chosen) language = detectLanguage(code.text) ?: initial
        saver.update(CodeValue(language, code.text))
    }

    fun formatCode() {
        val before = code.text
        val lang = language
        scope.launch {
            val formatted = formatSource(context, lang, before)
            if (formatted != before && code.text == before) { code.replaceAll(formatted); edited() }
        }
    }

    fun clearOutput() {
        val previous = savedOutputs
        output.clear(); hasOutput = false; result = null; fix = null; fixError = null; ranHash = null
        live = null; savedOutputs = null
        persist(null)
        Backend.scope.launch { OutputStore.delete(previous) }
    }

    fun downloadRunZip() {
        val chunksSnap = output.toList()
        val resSnap = result
        val liveSnap = live
        val savedSnap = savedOutputs.takeUnless { hideSaved }
        val base = downloadName(cell.filename, language, index).substringBeforeLast('.')
        scope.launch {
            val bytes = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                val out = java.io.ByteArrayOutputStream()
                java.util.zip.ZipOutputStream(out).use { zip ->
                    fun entry(name: String, data: ByteArray) {
                        zip.putNextEntry(java.util.zip.ZipEntry(name))
                        zip.write(data)
                        zip.closeEntry()
                    }
                    val txt = outputText(chunksSnap, resSnap?.error?.text)
                    if (txt.isNotEmpty()) entry("output.txt", txt.toByteArray())
                    val filesSource: OutputFiles? = liveSnap?.let { LiveFiles(it) } ?: savedSnap?.let { SavedFiles(it) }
                    val items = liveSnap?.manifest?.items ?: savedSnap?.items.orEmpty()
                    if (filesSource != null) {
                        items.forEachIndexed { idx, item ->
                            val preferred = item.files["png"] ?: item.files["svg"] ?: item.files["csv"] ?: item.files["mp4"] ?: item.files["gif"] ?: item.files.values.firstOrNull()
                            if (preferred != null) {
                                runCatching { filesSource.bytes(preferred) }.getOrNull()?.let { b ->
                                    val ext = preferred.substringAfterLast('.', "bin")
                                    entry("output-${idx + 1}.$ext", b)
                                }
                            }
                        }
                    }
                }
                out.toByteArray()
            }
            downloadBytes("$base-run.zip", bytes)
        }
    }

    /** Runs the cell where it was asked to. */
    fun run(asked: String, ask: Boolean = app.pervestiga.run.CloudQuestions.on) {
        fix = null; fixError = null
        cellRun.start(language, code.text, asked, ask)
    }

    // The agent's way in: the same edit and run the user's taps make, through the latest composition's functions.
    val editLatest = rememberUpdatedState<(String) -> Unit> { c -> code.replaceAll(c); edited() }
    androidx.compose.runtime.SideEffect { cellRun.onChosen = { editLatest.value(it) } }
    DisposableEffect(cell.id) {
        onControls(cell.id, object : CellControls {
            override suspend fun setCode(code: String) {
                editLatest.value(formatSource(context, language, code))
                saver.flush()
            }
            override suspend fun run(where: String?): RunOutcome {
                fix = null; fixError = null
                return cellRun.runNow(language, code.text, where)
            }
            override suspend fun runAgain() {
                fix = null; fixError = null
                cellRun.runNow(language, code.text, null, auto = true)
            }
            override fun inCloud() = cellRun.inCloud(language, code.text)
            override fun stop() = cellRun.stop()
            override fun putBack(code: String) = editLatest.value(code)
        })
        onDispose { onControls(cell.id, null) }
    }

    // A background run of this cell still going, or finished while the app was closed: follow it / show it.
    LaunchedEffect(cell.id) {
        if (cellRun.handle != null) return@LaunchedEffect
        val pending = runCatching { Backend.pendingServerRun(cell.id) }.getOrNull() ?: return@LaunchedEffect
        if (cellRun.handle == null) cellRun.follow(pending, cell.content)
    }

    // Ruff diagnostics, 700 ms after the last change (matching the web's lint delay).
    LaunchedEffect(content, language, touched) {
        if (language != "python" || !touched || !ruff.available) { diagnostics = emptyList(); return@LaunchedEffect }
        delay(700)
        diagnostics = runCatching { ruff.check(content) }.getOrDefault(emptyList())
    }

    fun autofix() {
        val before = code.text
        scope.launch {
            val fixed = runCatching { ruff.fixAll(before) }.getOrNull() ?: return@launch
            if (fixed != before && code.text == before) { code.replaceAll(fixed); edited() }
        }
    }

    fun applySingleDiagFix(d: app.pervestiga.core.RuffDiagnostic) {
        val edits = d.fix?.edits.orEmpty()
        if (edits.isEmpty()) return
        val next = app.pervestiga.core.applyRuffEdits(code.text, edits)
        if (next != code.text) { code.replaceAll(next); edited() }
    }

    fun proposeFix() {
        fixing = true
        fixError = null
        val before = code.text
        scope.launch {
            try {
                val a = WebApi.fix(FixRequest(language, before, lastError, outcome?.value))
                fix = Fix(before, a.code.replace("\r\n", "\n"), a.summary)
            } catch (e: Exception) {
                fixError = Accounts.message(e, "fix")
            } finally {
                fixing = false
            }
        }
    }

    // At a glance, on the cell's edge: running, how its last run ended, or that the code changed since (as on the web).
    val ended = result?.outcome ?: if (hideSaved) null else cell.lastRun?.outcome
    val edge = when {
        running -> EdgeState.Running
        stale -> EdgeState.Stale
        ended == app.pervestiga.core.RunOutcome.Ok -> EdgeState.Ok
        ended == app.pervestiga.core.RunOutcome.Error || ended == app.pervestiga.core.RunOutcome.Timeout -> EdgeState.Failed
        else -> EdgeState.None
    }
    Column(Modifier.fillMaxWidth().padding(top = 32.dp).cellEdge(edge)) {
        before()
        CellHeader(index + 1, cell.filename, language = {
            Box {
                TextBtn(languageConfig(language).label, { picking = true }, style = beside)
                DropdownMenu(expanded = picking, onDismissRequest = { picking = false }, containerColor = t.bg) {
                    app.pervestiga.core.pickerLanguages().forEach { l ->
                        DropdownMenuItem(text = { Text(l.label, style = Type.sm, color = if (l.id == language) t.fg else t.muted) }, onClick = {
                            picking = false
                            language = l.id
                            chosen = true
                            saver.update(CodeValue(language, code.text))
                        })
                    }
                }
            }
            val place = if (serverable) app.pervestiga.core.readPlace(language, code.text).let { if (it.kind == app.pervestiga.core.PlaceKind.Server) "Cloud" else app.pervestiga.core.placeLabel(it) } else ""
            if (place.isNotEmpty()) TextBtn(place, { placing = true }, style = beside)
        }) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (running) {
                    FilledBtn("Stop", { handle?.stop?.invoke() }, variant = ButtonVariant.Neutral, small = true, icon = Icons.Stop)
                } else {
                    if (runnable) FilledBtn("Run", { run("browser") }, small = true, icon = Icons.Play)
                    else if (serverable) FilledBtn("Run in cloud", { run("server") }, small = true, icon = Icons.Server)
                }
                Box {
                    Box(
                        Modifier.heightIn(min = 44.dp).width(36.dp).plainClick { cellMenu = true }
                            .semantics { contentDescription = "Cell options" },
                        contentAlignment = Alignment.Center,
                    ) { BjIcon(Icons.More, tint = t.muted, size = 18.dp) }
                    DropdownMenu(expanded = cellMenu, onDismissRequest = { cellMenu = false }, containerColor = t.bg) {
                        if (!running && serverable && code.text.isNotBlank()) {
                            DropdownMenuItem(text = { Text("Run in cloud…", style = Type.sm, color = t.fg) }, onClick = { cellMenu = false; run("server", ask = true) })
                        }
                        if (!running && serverable) {
                            DropdownMenuItem(text = { Text("Where it runs…", style = Type.sm, color = t.fg) }, onClick = { cellMenu = false; placing = true })
                        }
                        DropdownMenuItem(text = { Text(if (findOpen) "Close find" else "Find & replace", style = Type.sm, color = t.fg) }, onClick = { cellMenu = false; findOpen = !findOpen })
                        DropdownMenuItem(text = { Text(if (copied) "Copied" else "Copy code", style = Type.sm, color = t.fg) }, onClick = {
                            cellMenu = false
                            clipboard.setText(AnnotatedString(code.text)); copied = true
                            scope.launch { delay(1500); copied = false }
                        })
                        DropdownMenuItem(text = { Text("Download code", style = Type.sm, color = t.fg) }, onClick = {
                            cellMenu = false
                            download(downloadName(cell.filename, language, index), code.text)
                        })
                        if (canFormat) {
                            DropdownMenuItem(text = { Text("Format code", style = Type.sm, color = t.fg) }, onClick = { cellMenu = false; formatCode() })
                        }
                        if (language == "python" && fixable > 0) {
                            DropdownMenuItem(text = { Text("Tidy ($fixable ${if (fixable == 1) "fix" else "fixes"})", style = Type.sm, color = t.fg) }, onClick = { cellMenu = false; autofix() })
                        }
                        if (hasOutput || cell.lastRun != null) {
                            DropdownMenuItem(text = { Text("Code that ran", style = Type.sm, color = t.fg) }, onClick = { cellMenu = false; ranCode = true })
                        }
                        DropdownMenuItem(text = { Text("Remove cell", style = Type.sm, color = t.fail) }, onClick = {
                            cellMenu = false
                            if (code.text.isNotBlank()) confirmRemove = true else remove(cell, saver, onBeforeRemove, handle, savedOutputs)
                        })
                    }
                }
            }
        }

        Box(Modifier.onFocusChanged { inside = it.hasFocus }) { FoldedCode(code.text) {
            CodeEditor(
                state = code,
                language = language,
                label = "Code ${index + 1}",
                errorLine = if (stale) null else result?.error?.line,
                onChange = ::edited,
                diagnostics = diagnostics,
                onApplyDiagFix = ::applySingleDiagFix,
                findOpen = findOpen,
                onCloseFind = { findOpen = false },
                onToggleFind = { findOpen = !findOpen },
                onRunShortcut = { if (!running) { if (runnable) run("browser") else if (serverable) run("server") } },
                onFormatShortcut = if (canFormat) ::formatCode else null,
            )
        } }

        if (hasOutput) RunOutput(output, status, running, result, stale, saveError, onClear = ::clearOutput, onDownload = ::downloadRunZip)
        if (running) liveRun?.let { LiveTraining(it) }

        val shownSaved = savedOutputs.takeUnless { hideSaved }
        live?.let { l -> RunOutputs(l.manifest.items, l.manifest.notes, remember(l) { LiveFiles(l) }, onOpen = null) }
            ?: shownSaved?.let { o -> RunOutputs(o.items, o.notes, remember(o) { SavedFiles(o) }, onOpen = { i -> onOpenOutput(cell.id, i) }) }
        loggedNow?.let { LoggedValues(it) }

        after()

        fix?.let { f ->
            FixDiff(f, onAccept = { code.replaceAll(f.code); fix = null; edited() }, onReject = { fix = null })
        }
        fixError?.let { err ->
            Notice(err, Modifier.padding(vertical = 6.dp), actions = listOf(NoticeAction("Try again", ::proposeFix)), onDismiss = { fixError = null })
        }

        if (lastError.isNotEmpty() && !running && fix == null && fixError == null) {
            Row(Modifier.padding(bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                val given = if (language == "python") commandsFor(content, lastError) else null
                val toTerminal = LocalRunInTerminal.current
                if (fixing) Working("Fixing…")
                else {
                    if (given != null && toTerminal != null) TextBtn("Run in Terminal", { toTerminal(given) }, strong = true)
                    TextBtn("Suggest a fix", ::proposeFix, strong = true)
                }
            }
        }
    }
    if (placing) RunPlaceDialog(language, code.text, onDevice = runnable, onChange = { editLatest.value(it) }, onClose = { placing = false })
    if (ranCode) RanCodeDialog(cell.id, cell.filename?.trim()?.ifEmpty { null } ?: "Code ${index + 1}", code.text, onPutBack = { editLatest.value(it) }, onClose = { ranCode = false })
    if (confirmRemove) ConfirmDialog("Remove this code?") { ok -> confirmRemove = false; if (ok) remove(cell, saver, onBeforeRemove, handle, savedOutputs) }
}

/** Saves the cell's pending code (and, by `onBeforeRemove`, its notes) first, then deletes the row. */
private fun remove(cell: Cell, saver: Autosaver<*>, onBeforeRemove: suspend () -> Unit, handle: RunHandle?, outputs: SavedOutputs?) {
    handle?.stop?.invoke()
    Backend.scope.launch {
        saver.flush()
        onBeforeRemove()
        if (runCatching { Backend.deleteCell(cell.id) }.isSuccess) OutputStore.delete(outputs)
    }
}

/** The proposed fix as a minimal line diff. Accept replaces the code; Reject drops it. */
@Composable
private fun FixDiff(fix: Fix, onAccept: () -> Unit, onReject: () -> Unit) {
    val hunks = remember(fix) { diffHunks(lineDiff(fix.before, fix.code)) }
    Column(Modifier.fillMaxWidth().topLine(t.line).padding(top = 8.dp)) {
        if (fix.summary.isNotEmpty()) Text(fix.summary, style = Type.sm, color = t.muted)
        if (hunks.isEmpty()) {
            Text("No change suggested.", Modifier.padding(vertical = 8.dp), style = Type.sm, color = t.muted)
        } else {
            DiffLines(fix.before, fix.code)
        }
        Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            if (hunks.isNotEmpty()) FilledBtn("Accept fix", onAccept)
            TextBtn(if (hunks.isNotEmpty()) "Reject" else "Close", onReject)
        }
    }
}

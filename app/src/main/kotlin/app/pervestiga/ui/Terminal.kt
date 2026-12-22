package app.pervestiga.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import app.pervestiga.core.JobEnd
import app.pervestiga.core.Machine
import app.pervestiga.core.Machines
import app.pervestiga.core.TerminalJob
import app.pervestiga.core.commandShown
import app.pervestiga.core.plainOutput
import app.pervestiga.core.shortFolder
import app.pervestiga.data.Accounts
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// The workspace's terminal (the web's terminal.tsx): the same shell the Assistant works in, on this phone
// or on the cloud's computer. Every command is a block of its own, whoever gave it: what was typed, what
// it printed, how it ended. The folder and the variables carry over from one to the next.

/** How a command ended, in a word or two; nothing when it simply worked. */
private fun ended(done: JobEnd?): String = when {
    done == null -> ""
    done.why.isNotEmpty() -> when (done.why) { "stopped" -> "stopped"; "limit" -> "out of time"; else -> "ended" }
    done.exit == 0 -> ""
    else -> "failed (${done.exit})"
}

/** One command and what it printed. [live]: still going. */
@Composable
fun TerminalBlock(command: String, output: String, status: String = "", live: Boolean = false, cut: Boolean = false, onStop: (() -> Unit)? = null) {
    val faint = t.faint
    Column(Modifier.fillMaxWidth().leftLine(t.line).padding(start = 12.dp)) {
        Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                buildAnnotatedString { withStyle(SpanStyle(color = faint)) { append("$ ") }; append(commandShown(command)) },
                Modifier.weight(1f), style = Type.code, color = t.fg,
            )
            if (live) Arc(t.run, 14.dp, Modifier.padding(top = 2.dp))
            if (status.isNotEmpty()) Text(status, style = Type.code, color = if (status.startsWith("failed")) t.fail else t.faint)
            if (onStop != null) Row(
                Modifier.offset(y = (-6).dp).height(32.dp).clip(CutMd).chargeClick(onClick = onStop).padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                BjIcon(Icons.Stop, tint = t.muted, size = 12.dp)
                Text("Stop", style = Type.xs, color = t.muted)
            }
        }
        if (cut) Text("Earlier output not shown", style = Type.code, color = t.faint)
        if (output.isNotBlank()) Box(Modifier.padding(top = 4.dp).fillMaxWidth().heightIn(max = 320.dp).verticalScroll(rememberScrollState(), reverseScrolling = live)) {
            Text(output.trimEnd(), style = Type.code, color = t.muted)
        }
    }
}

private val TRY = listOf("See my files" to "ls -lh", "Check Python" to "python3 --version && pip list | wc -l")
/** The phone's Linux starts small: Python is one tap away. */
private val TRY_PHONE = listOf("See my files" to "ls -lh", "Get Python" to "apk add python3 py3-pip")

/** What a phone's keyboard hides away, above the box while something is typed. */
private val KEYS = listOf("/", "-", "|", ">", "*", "~", "\"", "$", "&&")

/** The user's own terminal, on the note's machine. [busy]: the Assistant is working, so it may be typing here too. */
@Composable
fun ColumnScope.Terminal(machines: Machines, busy: Boolean, title: suspend () -> String = { "" }) {
    val both = machines.phone != null && machines.cloud != null
    var place by remember { mutableStateOf(if (machines.phone != null) Machines.PHONE else Machines.CLOUD) }
    if (machines.at(place) == null) place = if (machines.phone != null) Machines.PHONE else Machines.CLOUD
    val machine = machines.at(place) ?: return
    if (both) Row(Modifier.fillMaxWidth()) {
        Segmented(listOf(Machines.PHONE to "This phone", Machines.CLOUD to "Cloud"), place, { place = it }, name = { "Terminal: $it" })
    }
    key(place) { Shell(machine, place, busy, title) }
}

@Composable
private fun ColumnScope.Shell(machine: Machine, place: String, busy: Boolean, title: suspend () -> String) {
    /** The GitHub part is open, with the note's title. */
    var github by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    var jobs by remember { mutableStateOf<List<TerminalJob>?>(null) }
    var cwd by remember { mutableStateOf("") }
    var asleep by remember { mutableStateOf(false) }
    var input by remember { mutableStateOf(TextFieldValue()) }
    var sending by remember { mutableStateOf<String?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    val typed = remember { mutableStateListOf<String>() }
    var at by remember { mutableIntStateOf(-1) }
    fun set(text: String) { input = TextFieldValue(text, TextRange(text.length)) }

    suspend fun look() {
        try {
            val now = machine.jobs()
            jobs = now.jobs
            cwd = now.cwd
            asleep = now.asleep
            problem = null
        } catch (e: CancellationException) { throw e } catch (e: Exception) { problem = Accounts.message(e, "run_server") }
    }

    val going = sending != null || jobs?.any { it.done == null } == true
    // Read again while something runs, and less often while the Assistant works; still otherwise.
    LaunchedEffect(going, busy) {
        look()
        while (going || busy) { delay(if (going) 1_000 else 3_000); look() }
    }
    val scroll = rememberScrollState()
    val last = jobs?.lastOrNull()
    LaunchedEffect(jobs?.size, last?.text?.length, sending) { delay(30); scroll.animateScrollTo(scroll.maxValue) }

    fun run(command: String) {
        val c = command.trim()
        if (c.isEmpty() || sending != null) return
        set("")
        problem = null
        typed.remove(c); typed += c
        if (typed.size > 50) typed.removeAt(0)
        at = -1
        sending = c
        scope.launch {
            try {
                machine.run(c, wait = 0.3)
                look()
            } catch (e: CancellationException) { throw e } catch (e: Exception) {
                set(c) // not lost: it can be sent again
                problem = Accounts.message(e, "run_server")
            } finally { sending = null }
        }
    }
    fun stop(job: String) {
        scope.launch {
            try { machine.stop(job) } catch (e: CancellationException) { throw e } catch (e: Exception) { problem = Accounts.message(e, "run_server") }
            look()
        }
    }
    /** Up and down go through what was typed, as in any terminal. */
    fun recall(by: Int): Boolean {
        val n = at + by
        if (n < -1 || n >= typed.size) return false
        at = n
        set(if (n < 0) "" else typed[typed.size - 1 - n])
        return true
    }
    fun put(s: String) {
        val from = input.selection.min
        val text = input.text.replaceRange(from, input.selection.max, s)
        input = TextFieldValue(text, TextRange(from + s.length))
    }

    Box(Modifier.fillMaxWidth().weight(1f)) { SelectionContainer {
        Column(Modifier.fillMaxWidth().verticalScroll(scroll).semantics { contentDescription = "Terminal" }, verticalArrangement = Arrangement.spacedBy(16.dp)) {
            if (jobs == null && problem == null) Arc()
            if (jobs?.isEmpty() == true && sending == null) Column(Modifier.padding(top = 20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(if (place == Machines.PHONE) "A Linux computer inside this phone" else "A Linux computer for this note", style = Type.xl, color = t.fg)
                Muted(
                    (if (place == Machines.PHONE) "The Assistant works in this terminal, and so can you. The folders you connected are here, and what changes in them is saved on the phone."
                    else "The Assistant works in this terminal, and so can you. Files in this folder are kept.") + if (asleep) " It’s asleep now and wakes with your first command." else "",
                )
                Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) { (if (place == Machines.PHONE) TRY_PHONE else TRY).forEach { (label, c) -> TextBtn(label, { run(c) }) } }
            }
            jobs?.forEach { j -> key(j.job) { TerminalBlock(j.command, plainOutput(j.text), ended(j.done), live = j.done == null, cut = j.cut, onStop = if (j.done == null) ({ stop(j.job) }) else null) } }
            sending?.let { TerminalBlock(it, if (asleep) "Waking the computer…" else "", live = true) }
        }
    } }
    problem?.let { Notice(it, onDismiss = { problem = null }) }
    github?.let { GitHubPart(machine, place == Machines.PHONE, cwd, it, { scope.launch { look() } }, { github = null }) }
        ?: TextBtn("GitHub", { scope.launch { github = runCatching { title() }.getOrDefault("") } })
    if (input.text.isNotEmpty() || typed.isNotEmpty()) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
        if (typed.isNotEmpty()) TermKey("↑", "The command before") { recall(1) }
        if (at >= 0) TermKey("↓", "The command after") { recall(-1) }
        KEYS.forEach { k -> TermKey(k, k) { put(k) } }
    }
    Row(
        Modifier.fillMaxWidth().background(t.raise, Cut2xl).border(1.dp, t.line, Cut2xl).padding(start = 14.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
            Text(shortFolder(cwd).ifEmpty { "~" }, style = Type.xs.copy(fontFamily = Type.mono), color = t.faint, maxLines = 1, overflow = TextOverflow.Ellipsis)
            BasicTextField(
                input, { input = it },
                Modifier.fillMaxWidth().padding(top = 4.dp).semantics { contentDescription = "Command" }.onPreviewKeyEvent { e ->
                    if (e.type != KeyEventType.KeyDown || '\n' in input.text) false
                    else when (e.key) { Key.DirectionUp -> recall(1); Key.DirectionDown -> recall(-1); else -> false }
                },
                textStyle = Type.body.copy(fontFamily = Type.mono, color = t.fg), cursorBrush = SolidColor(t.fg), maxLines = 6,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = androidx.compose.ui.text.input.KeyboardType.Ascii, imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { run(input.text) }),
                decorationBox = { inner -> if (input.text.isEmpty()) Text("Type a command", style = Type.body.copy(fontFamily = Type.mono), color = t.faint); inner() },
            )
        }
        if (last != null && input.text.isEmpty()) IconTap(Icons.Copy, "Copy the last output") { clipboard.setText(AnnotatedString("$ ${last.command}\n${plainOutput(last.text)}")) }
        val ready = input.text.isNotBlank() && sending == null
        Box(
            Modifier.size(40.dp).clip(CutLg).background(if (ready) t.fg else t.tint).chargeClick(enabled = ready) { run(input.text) }.semantics { contentDescription = "Run" },
            contentAlignment = Alignment.Center,
        ) { BjIcon(Icons.Send, tint = if (ready) t.bg else t.faint, size = 16.dp) }
    }
}

@Composable
private fun TermKey(text: String, label: String, onClick: () -> Unit) {
    Box(Modifier.heightIn(min = 40.dp).width(40.dp).clip(CutMd).chargeClick(onClick = onClick).semantics { contentDescription = label }, contentAlignment = Alignment.Center) {
        Text(text, style = Type.code, color = t.muted)
    }
}

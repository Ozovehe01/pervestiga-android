package app.pervestiga.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.layout.isImeVisible
import app.pervestiga.core.AgentState
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.foundation.clickable
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.pervestiga.core.ASSIST_SUGGESTIONS
import app.pervestiga.core.AssistantHistoryLimits
import app.pervestiga.core.AssistantLimits
import app.pervestiga.core.shown
import app.pervestiga.core.VoiceLimits
import app.pervestiga.core.AssistantReply
import app.pervestiga.core.HistoryTurn
import app.pervestiga.core.SavedHistory
import app.pervestiga.core.SavedTurn
import app.pervestiga.core.assistantHistory
import app.pervestiga.core.isLanguageId
import app.pervestiga.data.Accounts
import app.pervestiga.data.Backend
import app.pervestiga.data.AssistantCache
import kotlinx.coroutines.launch

// The note's assistant: one bottom sheet, opened from the note's toolbar. It writes code for the note or
// answers from the note, on Claude (through the web's /api/agent).
// The note is read only when you ask, and code goes into the note only when you tap Insert or ask for it.
// Each answered turn is saved with the note (Supabase, synced with the web) and shown again when the
// Assistant reopens; the phone keeps a copy of the last read (AssistantCache). Older turns are condensed by
// the database into the note's summary, shown first. Clear deletes them.
//
// Online, one Send button (the microphone, the phone's own speech recognition in voice/Speech.kt, writes in
// the box) for everything: the model answers, or, when the request is work to do in the note, hands it to
// the agent, which adds, changes and runs code cells until it is done (Agent.kt). Stop ends it;
// Undo puts the code back.

/** A saved turn as shown ([saved]: its row in assistant_turns). */
private data class ShownTurn(val key: Long, val task: String, val request: String, val reply: AssistantReply, val saved: SavedTurn)

/**
 * The note's assistant history while the sheet is open: the copy on the phone first, then Supabase's.
 * Saving and clearing go to Supabase, then to the copy. Failures are said in [notice], never thrown.
 */
private class HistoryState(private val context: android.content.Context, private val noteId: String, private val scope: kotlinx.coroutines.CoroutineScope) {
    private var nextKey = 1L
    var summary by mutableStateOf("")
    val turns = mutableStateListOf<ShownTurn>()
    var notice by mutableStateOf<String?>(null)

    private fun show(h: SavedHistory) {
        summary = h.summary
        turns.clear()
        turns.addAll(h.turns.map { ShownTurn(nextKey++, it.task, it.request, it.answer, saved = it) })
    }

    private fun cache() = AssistantCache.write(context, noteId, SavedHistory(summary, turns.map { it.saved }))

    fun load() {
        AssistantCache.read(context, noteId)?.let(::show)
        scope.launch {
            runCatching { Backend.assistantHistory(noteId) }
                .onSuccess { show(it); cache() }
                .onFailure { notice = Accounts.message(it, "history_load") }
        }
    }

    /** The answered turns, oldest first, as the online request sends them back; [except] are this session's own, which it adds itself. */
    fun answered(except: Set<String>): List<HistoryTurn> = turns.filter { it.saved.id !in except }.map { app.pervestiga.core.pastTurn(it.task, it.request, it.reply) }

    /** The cells the assistant wrote in kept requests and hasn't undone (it's told which cells are its own). */
    val ownCells get() = turns.filter { it.reply.undone != true }.flatMap { it.reply.changes?.added.orEmpty() }.toSet()

    /** Undo states of kept requests, by turn key: "working" or "failed" (undone ones say so in their reply). */
    val undoing = androidx.compose.runtime.mutableStateMapOf<Long, String>()

    /** Undo for a request kept from before (after the app was closed): from what was kept with its turn; then it's kept as undone. */
    fun undoKept(turn: ShownTurn, note: app.pervestiga.core.AgentNote) {
        val row = turn.saved
        val changes = turn.reply.changes ?: return
        undoing[turn.key] = "working"
        scope.launch {
            val ok = runCatching { app.pervestiga.core.undoAgent(note, app.pervestiga.core.undoFromKept(changes)) }.isSuccess
            if (!ok) { undoing[turn.key] = "failed"; return@launch }
            undoing.remove(turn.key)
            val reply = turn.reply.copy(undone = true)
            val i = turns.indexOfFirst { it.key == turn.key }
            if (i >= 0) turns[i] = turn.copy(reply = reply)
            runCatching { Backend.resaveAssistantTurn(noteId, row, reply) }
                .onSuccess { saved -> turns.indexOfFirst { it.key == turn.key }.takeIf { it >= 0 }?.let { turns[it] = turns[it].copy(saved = saved) }; cache() }
                .onFailure { notice = Accounts.message(it, "history_save") }
        }
    }

    fun clear(turn: ShownTurn) {
        notice = null
        val row = turn.saved
        scope.launch {
            runCatching { Backend.deleteAssistantTurn(row.id) }
                .onSuccess { turns.removeAll { it.key == turn.key }; cache() }
                .onFailure { notice = Accounts.message(it, "history_clear") }
        }
    }

    fun clearSummary() {
        notice = null
        scope.launch {
            runCatching { Backend.deleteAssistantSummary(noteId) }
                .onSuccess { summary = ""; cache() }
                .onFailure { notice = Accounts.message(it, "history_clear") }
        }
    }

    fun clearAll(onCleared: () -> Unit = {}) {
        notice = null
        val rows = turns.toList()
        val hasSummary = summary.isNotEmpty()
        scope.launch {
            try {
                for (t in rows) Backend.deleteAssistantTurn(t.saved.id)
                if (hasSummary) Backend.deleteAssistantSummary(noteId)
                turns.clear()
                summary = ""
                cache()
                onCleared()
            } catch (e: Exception) {
                notice = Accounts.message(e, "history_clear")
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AssistantSheet(
    noteId: String,
    language: String,
    onInsertCode: (code: String, language: String) -> Unit,
    onDismiss: () -> Unit,
    /** Opens this experiment's Assistant memory note (null until the Assistant first keeps something). */
    onOpenMemory: (() -> Unit)? = null,
    /** The note's agent, which carries out every request. */
    agent: AgentSession,
    /** Where it sits: the bottom of the note screen. */
    modifier: Modifier = Modifier,
    /** Its height as it changes, so the note can leave room for it at the end. */
    onHeight: (androidx.compose.ui.unit.Dp) -> Unit = {},
) {
    val context = LocalContext.current
    // Saves run in the app's scope, so closing the sheet right after an answer still saves it.
    val history = remember(noteId) { HistoryState(context, noteId, Backend.scope) }
    LaunchedEffect(history) { history.load() } // each open reads it again (it may have changed on the web)
    // Its height, as a share of the screen: dragged by the handle, it settles at half or full, and
    // closes when dragged low (the web's useSheetSize). Opens at FULL by default (matching web).
    val screenDp = androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp
    val screenPx = with(androidx.compose.ui.platform.LocalDensity.current) { screenDp.dp.toPx() }
    var size by androidx.compose.runtime.saveable.rememberSaveable(noteId) { androidx.compose.runtime.mutableFloatStateOf(SheetSize.FULL) }
    val keyboard = keyboardOpen()
    LaunchedEffect(keyboard) { if (keyboard) size = SheetSize.FULL }
    LaunchedEffect(size) { onHeight((screenDp * size).dp) }
    var menuOpen by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    /** The conversation, or the terminal in the user's folder: only where the phone itself runs commands. */
    var terminal by androidx.compose.runtime.saveable.rememberSaveable(noteId) { mutableStateOf(false) }
    val place by app.pervestiga.data.WorkPlace.current.collectAsState()
    val linux = remember { app.pervestiga.run.PhoneMachines.available(context) }
    val phone = remember(place) { if (linux) agent.note.machines.phone else null }
    /** The GitHub part is open, above the composer. */
    var github by remember { mutableStateOf(false) }
    androidx.activity.compose.BackHandler(onBack = onDismiss)
    val top = CutSheet
    Column(
        modifier.fillMaxWidth().height((screenDp * size).dp)
            .shadow(24.dp, top).clip(top).background(t.bg).topLine(t.line)
            // Touches on the panel stay on it (they never reach the note underneath).
            .pointerInput(Unit) { detectTapGestures {} },
    ) {
        ResizeHandle(
            onDrag = { dy -> size = (size - dy / screenPx).coerceIn(SheetSize.MIN, SheetSize.FULL) },
            onDragEnd = {
                if (size < SheetSize.CLOSE_BELOW) onDismiss()
                else size = if (kotlin.math.abs(size - SheetSize.HALF) < kotlin.math.abs(size - SheetSize.FULL)) SheetSize.HALF else SheetSize.FULL
            },
            onTap = { size = if (size > (SheetSize.HALF + SheetSize.FULL) / 2) SheetSize.HALF else SheetSize.FULL },
        )
        Column(
            Modifier.fillMaxWidth().weight(1f).padding(horizontal = 20.dp).navigationBarsPadding().imePadding(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Header: Close at top left, title, and ⋮ overflow menu (Assistant memory, Clear conversation).
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.size(44.dp).clip(CutLg).chargeClick(onClick = onDismiss).semantics { contentDescription = "Close" }, contentAlignment = Alignment.Center) {
                    BjIcon(Icons.X, tint = t.muted)
                }
                Box(Modifier.weight(1f)) {
                    if (phone != null) Segmented(listOf(false to "Assistant", true to "Terminal"), terminal, { terminal = it }, name = { "Show: $it" })
                    else Text("Assistant", style = Type.body, color = t.fg)
                }
                val hasHistory = history.turns.isNotEmpty() || history.summary.isNotEmpty()
                run {
                    Box {
                        Box(
                            Modifier.size(44.dp).clip(CutLg).chargeClick { menuOpen = true }
                                .semantics { contentDescription = "Assistant options" },
                            contentAlignment = Alignment.Center,
                        ) { BjIcon(Icons.More, tint = t.muted) }
                        androidx.compose.material3.DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }, containerColor = t.bg) {
                            if (linux) for (c in app.pervestiga.data.WorkPlace.Choice.entries) {
                                androidx.compose.material3.DropdownMenuItem(
                                    text = {
                                        Column {
                                            Text(c.label, style = Type.sm, color = t.fg)
                                            Text(c.what, style = Type.xs, color = t.muted)
                                        }
                                    },
                                    trailingIcon = { BjIcon(Icons.Check, tint = if (c == place) t.fg else androidx.compose.ui.graphics.Color.Transparent, size = 14.dp) },
                                    onClick = { menuOpen = false; app.pervestiga.data.WorkPlace.set(context, c) },
                                )
                            }
                            androidx.compose.material3.DropdownMenuItem(
                                text = { Text("GitHub", style = Type.sm, color = t.fg) },
                                onClick = { menuOpen = false; terminal = false; github = true },
                            )
                            if (onOpenMemory != null) {
                                androidx.compose.material3.DropdownMenuItem(
                                    text = { Text("Assistant memory", style = Type.sm, color = t.fg) },
                                    onClick = { menuOpen = false; onOpenMemory() },
                                )
                            }
                            if (hasHistory) {
                                androidx.compose.material3.DropdownMenuItem(
                                    text = { Text("Clear conversation", style = Type.sm, color = t.fail) },
                                    onClick = { menuOpen = false; confirmClear = true },
                                )
                            }
                        }
                    }
                }
            }
            if (terminal && phone != null) Terminal(phone, agent.working) { agent.note.read().first }
            else Ask(history, language, onInsertCode, agent, github) { github = false }
            Gap(8.dp)
        }
    }
    if (confirmClear) {
        ConfirmDialog(
            "Its turns and summary are deleted for good. This can’t be undone.",
            title = "Clear this conversation?",
            confirmLabel = "Clear",
        ) { ok ->
            confirmClear = false
            if (ok) history.clearAll()
        }
    }
}

/** Under the composer: the phone's folders the Assistant can work in; a tap connects one more. */
@Composable
private fun PhoneFilesButton(modifier: Modifier) {
    val folders by app.pervestiga.data.PhoneStore.connected.collectAsState()
    var problem by remember { mutableStateOf<String?>(null) }
    val connect = rememberFolderConnector({ problem = it }) { problem = null }
    val label = when (folders.size) { 0 -> "Phone files"; 1 -> folders[0].name; else -> "${folders[0].name} +${folders.size - 1}" }
    Row(
        modifier.heightIn(min = 44.dp).plainClick(onClick = connect)
            .semantics(mergeDescendants = true) { contentDescription = if (folders.isEmpty()) "Connect a folder on this phone" else "Folders connected: ${folders.joinToString(", ") { it.name }}. Connect another" },
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        BjIcon(Icons.Folder, tint = if (folders.isEmpty()) t.faint else t.muted, size = 16.dp)
        Text(problem ?: label, style = Type.xs, color = if (problem != null) t.fail else t.muted, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
    }
}

/** Whether the on-screen keyboard is showing. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun keyboardOpen(): Boolean = androidx.compose.foundation.layout.WindowInsets.isImeVisible

/** The sheet's heights as a share of the screen (the web's HALF, FULL and CLOSE_BELOW). */
private object SheetSize {
    const val HALF = 0.55f
    const val FULL = 0.94f
    const val CLOSE_BELOW = 0.35f
    const val MIN = 0.15f
}

/** The bar at the top of the sheet: drag to resize, tap to switch between half and full height. */
@Composable
private fun ResizeHandle(onDrag: (Float) -> Unit, onDragEnd: () -> Unit, onTap: () -> Unit) {
    Box(
        Modifier.fillMaxWidth().height(32.dp)
            .draggable(androidx.compose.foundation.gestures.rememberDraggableState(onDrag), androidx.compose.foundation.gestures.Orientation.Vertical, onDragStopped = { onDragEnd() })
            .plainClick(onClick = onTap)
            .semantics { contentDescription = "Resize the Assistant: drag, or tap for half or full height" },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.width(36.dp).height(3.dp).background(t.faint))
    }
}

@Composable
private fun androidx.compose.foundation.layout.ColumnScope.Ask(history: HistoryState, language: String, onInsertCode: (String, String) -> Unit, agent: AgentSession, github: Boolean, closeGitHub: () -> Unit) {
    val clipboard = LocalClipboardManager.current
    var input by remember { mutableStateOf("") }
    // What was heard goes in the box, to be read and sent by the user.
    var spoken by remember { mutableStateOf(false) }
    val mic = rememberMic { heard -> input = joinSpoken(input, heard); spoken = true }
    // What it ended without reading goes back in the box.
    LaunchedEffect(agent.unread) { if (agent.unread.isNotEmpty()) { input = listOf(agent.unread, input).filter { it.isNotBlank() }.joinToString("\n\n").take(AssistantLimits.MAX_REQUEST_CHARS); agent.unread = "" } }
    var usage by remember { mutableStateOf<app.pervestiga.data.Usage?>(null) }
    LaunchedEffect(agent.working) {
        usage = runCatching { app.pervestiga.data.WebApi.usage() }.getOrNull() ?: usage
        while (agent.working) {
            kotlinx.coroutines.delay(30_000)
            usage = runCatching { app.pervestiga.data.WebApi.usage() }.getOrNull() ?: usage
        }
    }

    // Everything goes to the agent: it answers, or does the work in the note, with the conversation so far.
    // While it works, the message waits for it to read.
    fun send(text: String, voice: Boolean = false) {
        if (text.isBlank()) return
        input = ""
        spoken = false
        agent.start(text, voice, language, assistantHistory(history.summary, history.answered(agent.items.mapNotNull { it.savedId }.toSet())), history.ownCells)
    }

    val agentTurns = agent.items.mapNotNull { it.savedId }.toSet()
    val emptyThread = history.turns.isEmpty() && history.summary.isEmpty() && agent.items.isEmpty()
    // The conversation scrolls in whatever height the sheet has; the newest stays in view.
    val thread = rememberScrollState()
    val latest = agent.items.lastOrNull()?.state
    LaunchedEffect(history.turns.size, agent.items.size, agent.waiting.size) { thread.animateScrollTo(thread.maxValue) }
    // What it writes is followed until the reader scrolls up, and again once they are back at the end.
    var atEnd by remember { mutableStateOf(true) }
    LaunchedEffect(thread) {
        var was = 0
        androidx.compose.runtime.snapshotFlow { thread.value }.collect { at -> if (at >= thread.maxValue - 80) atEnd = true else if (at < was) atEnd = false; was = at }
    }
    LaunchedEffect(latest?.steps?.size, latest is AgentState.Working) { if (atEnd) thread.animateScrollTo(thread.maxValue) }
    androidx.compose.runtime.CompositionLocalProvider(LocalAssistantSend provides { q: String -> send(q) }, LocalMachines provides remember(agent) { { agent.note.machines } }) {
    Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(thread), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (emptyThread) {
            Column(Modifier.fillMaxWidth().padding(top = 28.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("What should we do with this note?", style = Type.xl.copy(fontSize = 28.sp, lineHeight = 31.sp), color = t.fg)
                Muted("Ask a question, or say what to do. Undo puts everything back.")
            }
            Column(Modifier.fillMaxWidth()) { ASSIST_SUGGESTIONS.forEach { label -> Hairline(); Starter(label) { input = label; send(label) } }; Hairline() }
        } else {
            HistoryList(history, language, onInsertCode, onCopy = { clipboard.setText(AnnotatedString(it)) }, hide = agentTurns, agent = agent)
            agent.items.forEach { androidx.compose.runtime.key(it.key) { AgentItemView(it, agent) } }
            WaitingMessages(agent)
        }
    }
    }
    // The Assistant's own question, when its last answer ends with one: options to tap (the web's AskPrompt).
    val lastAnswer = agent.items.lastOrNull()?.state?.let { st -> if (st is AgentState.Done) st.steps.lastOrNull()?.message else null }
        ?: if (agent.items.isEmpty()) history.turns.lastOrNull()?.reply?.let { it.answer ?: it.text } else null
    val ask = remember(lastAnswer) { lastAnswer?.let { app.pervestiga.core.askIn(it) } }
    var hiddenAsk by remember { mutableStateOf<String?>(null) }
    if (ask != null && !agent.working && hiddenAsk != lastAnswer) AskCard(ask, onPick = { send(app.pervestiga.core.pickText(it)) }, onHide = { hiddenAsk = lastAnswer })
    if (github) {
        val machines = remember { agent.note.machines }
        val machine = machines.phone ?: machines.cloud
        val at by androidx.compose.runtime.produceState<Pair<String, String>?>(null) {
            value = runCatching { machine?.jobs()?.cwd }.getOrNull().orEmpty() to runCatching { agent.note.read().first }.getOrDefault("")
        }
        if (machine == null) closeGitHub()
        else at?.let { (cwd, title) ->
            GitHubPart(machine, machines.phone != null, cwd, title, {}, { repo -> closeGitHub(); if (input.isBlank()) input = "In $repo, " }, closeGitHub)
        } ?: Arc()
    }
    mic.problem?.let { p -> Notice(p, onDismiss = { mic.problem = null }) }
    Composer(
        value = mic.heard?.let { joinSpoken(input, it) } ?: input,
        onChange = { mic.problem = null; if (it.isBlank()) spoken = false; input = it.take(AssistantLimits.MAX_REQUEST_CHARS) },
        onSend = { send(input, spoken) }, onStop = { agent.stop() }, working = agent.working, mic = mic,
    ) { PhoneFilesButton(Modifier.weight(1f)) }
    // Model picker + daily AI request usage counter under the composer (matching web's ChatModel / aiUsedText).
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
    ) {
        ModelMenu()
        usage?.let { u ->
            val limit = u.effectiveAiPerDay
            val text = if (u.aiOwn24h > limit) "· ${u.aiOwn24h} AI requests used today"
            else "· ${limit - u.aiOwn24h} of $limit AI requests left today"
            Text(
                text,
                style = Type.xs,
                color = if (u.aiOwn24h >= limit) t.fail else t.faint,
                maxLines = 1,
            )
        }
    }
    history.notice?.let { Notice(it, onDismiss = { history.notice = null }) }
}

/** Heard words after what is already in the box. */
private fun joinSpoken(before: String, heard: String) = listOf(before.trimEnd(), heard).filter { it.isNotEmpty() }.joinToString(" ").take(AssistantLimits.MAX_REQUEST_CHARS)

/**
 * The box: what to ask, and under it the microphone and one button that sends. While the Assistant
 * works it can still be written to, and Stop is beside Send. The microphone turns the row into the
 * sound being heard, with Cancel and Done (the web's Composer).
 */
@Composable
internal fun Composer(value: String, onChange: (String) -> Unit, onSend: () -> Unit, onStop: () -> Unit, working: Boolean, mic: MicState, start: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().background(t.raise, Cut2xl).border(1.dp, t.line, Cut2xl).padding(horizontal = 14.dp).padding(bottom = 10.dp)) {
        val seconds = mic.seconds
        PromptField(value, onChange, if (seconds != null) (if (mic.on) "Listening…" else "Starting the microphone…") else if (working) "Add something, or change its course" else "Ask about this note, or say what to do", readOnly = seconds != null, onSend = onSend)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (seconds != null) {
                RoundBtn(Icons.X, "Cancel", ButtonVariant.Neutral, onClick = mic.cancel)
                VoiceBars(mic, Modifier.weight(1f))
                Text("${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}", style = Type.code, color = t.muted)
                RoundBtn(Icons.Check, "Done: put the words in the box", onClick = mic.finish)
            } else {
                start()
                IconTap(Icons.Mic, "Speak", onClick = mic.start)
                if (working) RoundBtn(Icons.Stop, "Stop", ButtonVariant.Neutral, onClick = onStop)
                if (!working || value.isNotBlank()) RoundBtn(Icons.ArrowUp, "Send", enabled = value.isNotBlank(), onClick = onSend)
            }
        }
    }
}

/** A button that is only its icon. */
@Composable
private fun RoundBtn(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, variant: ButtonVariant = ButtonVariant.Primary, enabled: Boolean = true, onClick: () -> Unit) {
    val primary = variant == ButtonVariant.Primary
    Box(
        Modifier.size(44.dp).alpha(if (enabled) 1f else 0.45f).clip(CutLg).background(if (primary) t.fg else t.tint).chargeClick(enabled = enabled, onClick = onClick).semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) { BjIcon(icon, tint = if (primary) t.bg else t.fg, size = 18.dp) }
}

/** The sound being heard, as bars moving left, the newest at the right: the microphone's own level, as the phone gives it. */
@Composable
private fun VoiceBars(mic: MicState, modifier: Modifier) {
    val heights = remember { mutableStateListOf<Float>() }
    LaunchedEffect(Unit) {
        while (true) {
            heights += mic.level
            if (heights.size > 160) heights.removeAt(0)
            mic.level *= 0.8f
            kotlinx.coroutines.delay(70)
        }
    }
    val ink = t.fg
    androidx.compose.foundation.Canvas(modifier.height(24.dp)) {
        val step = 4.dp.toPx()
        val wide = 2.dp.toPx()
        var x = size.width - wide
        var i = heights.size - 1
        while (x >= 0) {
            val h = size.height * (heights.getOrNull(i) ?: 0f).coerceIn(0.1f, 1f)
            drawRect(ink, androidx.compose.ui.geometry.Offset(x, (size.height - h) / 2), androidx.compose.ui.geometry.Size(wide, h))
            x -= step
            i--
        }
    }
}

/** The microphone as the composer shows it. */
internal class MicState {
    /** How long it has listened; null when it isn't. */
    var seconds by mutableStateOf<Int?>(null)
    /** The phone is really listening: until it says so, it is only starting. */
    var on by mutableStateOf(false)
    /** The words so far, while it listens. */
    var heard by mutableStateOf<String?>(null)
    var problem by mutableStateOf<String?>(null)
    /** The sound now, 0 to 1. */
    @Volatile var level = 0f
    var start: () -> Unit = {}
    var finish: () -> Unit = {}
    var cancel: () -> Unit = {}
}

/**
 * The microphone: the words appear in the box as the phone hears them; Done (or it stops by itself at
 * two minutes, or when you stop talking) leaves them there, to be read and sent. The phone's own speech
 * recognition does it: nothing to connect. The first tap asks for the microphone.
 */
@Composable
private fun rememberMic(onHeard: (String) -> Unit): MicState {
    val context = LocalContext.current
    val deliver by androidx.compose.runtime.rememberUpdatedState(onHeard)
    val mic = remember { MicState() }
    val speech = remember {
        app.pervestiga.voice.Speech(context, onHeard = { mic.heard = it }, onLevel = { mic.level = maxOf(mic.level, it) }, onReady = { mic.on = true }) { text, why ->
            mic.seconds = null
            mic.heard = null
            if (why != null) mic.problem = why else deliver(text)
        }
    }
    DisposableEffect(Unit) { onDispose { speech.cancel() } }
    LaunchedEffect(mic.seconds != null) {
        while (mic.seconds != null) {
            kotlinx.coroutines.delay(1000)
            val s = mic.seconds ?: break
            if (s + 1 >= VoiceLimits.MAX_SECONDS) { speech.finish(); break }
            if (mic.on) mic.seconds = s + 1
        }
    }
    fun begin() {
        mic.level = 0f
        mic.on = false
        mic.problem = speech.start()
        if (mic.problem == null) { mic.seconds = 0; mic.heard = "" }
    }
    val ask = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) begin() else mic.problem = app.pervestiga.voice.Speech.MIC_DENIED
    }
    mic.start = {
        val has = androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED
        if (has) begin() else ask.launch(android.Manifest.permission.RECORD_AUDIO)
    }
    mic.finish = { speech.finish() }
    mic.cancel = { speech.cancel(); mic.seconds = null; mic.heard = null }
    return mic
}

/** The summary and the answered turns, oldest first, newest in view; each with its own Insert, Copy and Clear. */
@Composable
private fun HistoryList(history: HistoryState, language: String, onInsertCode: (String, String) -> Unit, onCopy: (String) -> Unit, hide: Set<String>, agent: AgentSession) {
    if (history.summary.isEmpty() && history.turns.isEmpty()) return
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (history.summary.isNotEmpty()) {
            var showSummary by remember { mutableStateOf(false) }
            Row(
                Modifier.fillMaxWidth().plainClick { showSummary = !showSummary }.padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                BjIcon(Icons.Chevron, tint = t.faint, size = 12.dp, modifier = Modifier.rotate(if (showSummary) 90f else 0f))
                Text("Earlier, condensed after ${AssistantHistoryLimits.DAYS} days", style = Type.xs, color = t.faint)
            }
            if (showSummary) {
                Muted(history.summary)
                TextBtn("Clear", { history.clearSummary() })
            }
        }
        history.turns.filter { it.saved.id !in hide }.forEach { turn ->
            Row(Modifier.align(Alignment.End), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Box(
                    Modifier.size(32.dp).plainClick { onCopy(turn.request) }.semantics { contentDescription = "Copy prompt" },
                    contentAlignment = Alignment.Center,
                ) { BjIcon(Icons.Copy, tint = t.faint, size = 14.dp) }
                Text(
                    turn.request,
                    Modifier.background(t.tint, CutXl).padding(horizontal = 12.dp, vertical = 8.dp),
                    style = Type.sm, color = t.fg,
                )
            }
            val r = turn.reply
            val log = r.log
            if (log != null) {
                // A request the agent carried out, kept with the note: shown as it was when it finished, Undo included.
                Finished(
                    secs = log.secs.toLong(), narration = log.narration, actions = log.actions.map { it.shown() },
                    plan = log.plan?.let { app.pervestiga.core.AgentPlan(it.steps, it.done) }, answer = r.answer.orEmpty(),
                    canUndo = r.changes?.isEmpty == false && r.undone != true,
                    undone = if (r.undone == true) "done" else history.undoing[turn.key],
                    onUndo = { history.undoKept(turn, agent.note) }, onCopy = onCopy, onDelete = { history.clear(turn) },
                )
                return@forEach
            }
            if (r.kind == "code") {
                val lang = r.language.takeIf { isLanguageId(it) } ?: language
                CodeCard(r.code, lang)
                if (r.summary.isNotEmpty()) Muted(r.summary)
                Row(horizontalArrangement = Arrangement.spacedBy(20.dp), verticalAlignment = Alignment.CenterVertically) {
                    FilledBtn("Insert into note", { onInsertCode(r.code, lang) })
                    TextBtn("Copy", { onCopy(r.code) })
                    TextBtn("Clear", { history.clear(turn) })
                }
            } else {
                AnswerText(r.text, mono = false)
                Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                    TextBtn("Copy", { onCopy(r.text) })
                    TextBtn("Clear", { history.clear(turn) })
                }
            }
            // What it wrote into the note, and where; Undo takes it out again.
            r.write?.let { w ->
                Row(Modifier.fillMaxWidth().heightIn(max = 260.dp).verticalScroll(rememberScrollState())) {
                    Box(Modifier.width(2.dp).heightIn(min = 24.dp).background(t.line))
                    Column(Modifier.padding(start = 12.dp)) { AnswerText(w.text, mono = false) }
                }
            }
            if (r.write != null) Text("Written into the note.", style = Type.sm, color = t.muted)
        }
    }
}

@Composable
private fun PromptField(value: String, onChange: (String) -> Unit, placeholder: String, readOnly: Boolean = false, onSend: () -> Unit) {
    // Text put here by anything but the keyboard (heard, or given back) leaves the cursor after it.
    var field by remember { mutableStateOf(androidx.compose.ui.text.input.TextFieldValue(value, androidx.compose.ui.text.TextRange(value.length))) }
    if (field.text != value) field = androidx.compose.ui.text.input.TextFieldValue(value, androidx.compose.ui.text.TextRange(value.length))
    BasicTextField(
        value = field,
        onValueChange = { v -> val typed = v.text != field.text; field = v; if (typed) onChange(v.text) },
        readOnly = readOnly,
        textStyle = Type.body.copy(color = t.fg),
        cursorBrush = SolidColor(t.fg),
        maxLines = 6,
        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(vertical = 14.dp).semantics { contentDescription = placeholder },
        decorationBox = { inner -> if (value.isEmpty()) Text(placeholder, style = Type.body, color = t.faint); inner() },
    )
}

@Composable
private fun AskCard(ask: app.pervestiga.core.UserAsk, onPick: (app.pervestiga.core.AskOption) -> Unit, onHide: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
        Row(verticalAlignment = Alignment.Top) {
            Text(ask.question, Modifier.weight(1f), style = Type.body.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Medium), color = t.fg)
            Box(Modifier.size(32.dp).plainClick(onClick = onHide).semantics { contentDescription = "Hide the question" }, contentAlignment = Alignment.Center) { BjIcon(Icons.X, tint = t.faint, size = 14.dp) }
        }
        ask.options.forEachIndexed { i, o ->
            if (i == 0) Gap(8.dp)
            Hairline()
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).chargeClick { onPick(o) }.padding(vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text("${i + 1}", style = Type.xs.copy(fontFamily = Type.mono), color = t.faint)
                Column(Modifier.weight(1f)) {
                    Text(o.label, style = Type.sm, color = t.fg)
                    if (o.description.isNotBlank()) Text(o.description, style = Type.xs, color = t.muted)
                }
            }
        }
        Hairline()
        Text("Or type your own answer below.", Modifier.padding(top = 8.dp), style = Type.xs, color = t.faint)
    }
}

/** Something to begin with: a row, sent when it is tapped. */
@Composable
private fun Starter(label: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).chargeClick(onClick = onClick), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(label, Modifier.weight(1f), style = Type.sm, color = t.fg)
        BjIcon(Icons.Chevron, tint = t.faint, size = 14.dp)
    }
}

@Composable
private fun AnswerText(text: String, mono: Boolean) {
    Text(
        text,
        Modifier.fillMaxWidth().heightIn(max = 360.dp).verticalScroll(rememberScrollState(), reverseScrolling = true).semantics { liveRegion = LiveRegionMode.Polite },
        style = if (mono) Type.code else Type.body, color = t.fg,
    )
}

@Composable
private fun CodeCard(code: String, language: String) {
    Column(Modifier.fillMaxWidth().heightIn(max = 360.dp).border(1.dp, t.line, CutLg).padding(horizontal = 12.dp).verticalScroll(rememberScrollState())) {
        StaticCode(code, language, "Code the Assistant wrote")
    }
}


/** Which AI model answers (Sonnet or Haiku), chosen right here; the same choice as Settings → AI. */
@Composable
private fun ModelMenu() {
    val context = androidx.compose.ui.platform.LocalContext.current
    val model by app.pervestiga.data.AiModel.current.collectAsState()
    var open by remember { mutableStateOf(false) }
    Box {
        Row(
            Modifier.clip(CutLg).clickable { open = true }.padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(model.label, style = Type.sm, color = t.muted)
            androidx.compose.foundation.layout.Spacer(Modifier.width(4.dp))
            BjIcon(Icons.Chevron, tint = t.faint, size = 12.dp, modifier = Modifier.rotate(if (open) -90f else 90f))
        }
        androidx.compose.material3.DropdownMenu(
            expanded = open,
            onDismissRequest = { open = false },
            containerColor = t.bg,
            modifier = Modifier.border(1.dp, t.line, CutXl),
        ) {
            for (c in app.pervestiga.data.AiModel.Choice.entries) {
                androidx.compose.material3.DropdownMenuItem(
                    text = {
                        Column {
                            Text(c.label, style = Type.sm, color = t.fg)
                            Text(c.what, style = Type.xs, color = t.muted)
                        }
                    },
                    leadingIcon = { BjIcon(Icons.Check, tint = if (c == model) t.fg else androidx.compose.ui.graphics.Color.Transparent, size = 14.dp) },
                    onClick = { app.pervestiga.data.AiModel.set(context, c); open = false },
                )
            }
        }
    }
}

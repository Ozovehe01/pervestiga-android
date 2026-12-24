package app.pervestiga.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.pervestiga.core.AgentFailure
import app.pervestiga.core.AgentState
import app.pervestiga.core.AgentUndo
import app.pervestiga.core.AssistantLimits
import app.pervestiga.core.runAgent
import app.pervestiga.core.undoAgent
import app.pervestiga.core.kept
import app.pervestiga.core.shown
import app.pervestiga.data.Accounts
import app.pervestiga.data.Backend
import app.pervestiga.data.OfferException
import app.pervestiga.data.WebApi
import app.pervestiga.run.LiveNote
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

// The agent on the phone (the Assistant's Send or microphone, when the request is work to do): the request is carried out
// in the note itself, step by step, through the same cell controls a tap uses (core Agent.kt, run/LiveNote.kt).
// It belongs to the app, not to the note screen: it goes on with the note closed, another app open or the
// phone locked, with a notification saying what it's doing (run/AgentService.kt). A bar says it in the note.
// Stop ends it and any run it started; Undo puts the code back. It can be written to while it works: each
// message is read after the call it is making (or at once, with Read now), and one it didn't get to is
// sent as the next request (core Steer.kt).

/** One request to the agent, as the Assistant shows it. */
class AgentItem(val key: Long, val request: String, val voice: Boolean) {
    var state by mutableStateOf<AgentState>(AgentState.Working(emptyList(), "Reading the note…"))
    /** What the user wrote while it worked, as far as it has read. */
    val said = mutableStateListOf<String>()
    /** Everything asked in it. */
    val asked get() = app.pervestiga.core.wholeRequest(request, said.toList())
    /** Its answer as kept with the note, once it has ended. */
    var reply: app.pervestiga.core.AssistantReply? = null
    val startedAt = System.currentTimeMillis()
    var endedAt by mutableStateOf<Long?>(null)
    /** Connect AI is offered with a failure for want of a connection. */
    var offer by mutableStateOf<String?>(null)
    val undo = AgentUndo()
    /** null, "working", "done" or "failed". */
    var undone by mutableStateOf<String?>(null)
    /** The Assistant turn it was saved as, so the history doesn't show it twice (and Undo can mark it undone). */
    var saved by mutableStateOf<app.pervestiga.core.SavedTurn?>(null)
    val savedId get() = saved?.id
}

/** The note's agent requests; one at a time. [onChange] is told each time what it's doing changes. */
class AgentSession(private val scope: CoroutineScope, val noteId: String, val note: LiveNote, private val context: android.content.Context, private val ask: suspend (app.pervestiga.core.AgentRequest) -> app.pervestiga.core.AgentReply = WebApi::agentStep, private val onChange: (AgentSession) -> Unit = {}) {
    /** The language new code is in, as of the last request (for Try again). */
    var language = "python"
        private set
    val items = mutableStateListOf<AgentItem>()
    private var job: Job? = null
    /** Stop was tapped: the request ends here. Otherwise a cancelled request (signed out) is kept to go on. */
    private var stopping = false
    private var nextKey = 1L
    val working get() = items.any { it.state is AgentState.Working }
    val doing get() = (items.lastOrNull { it.state is AgentState.Working }?.state as? AgentState.Working)?.doing

    /** The cells it wrote in this session and hasn't undone. */
    val ownCells get() = items.filter { it.undone != "done" }.flatMap { it.undo.added }.toSet()

    /** Written while it works, not read yet, oldest first. */
    val waiting = mutableStateListOf<String>()
    /** The call it is making can be cut short, so what is waiting is read at once. */
    var cuttable by mutableStateOf(false)
        private set
    private var cut: (() -> Unit)? = null
    /** What it ended without reading (stopped, failed), for the box; the Assistant takes it when it is open. */
    var unread by mutableStateOf("")
    /** The conversation before this session's requests, and the cells written in it. */
    private var before = app.pervestiga.core.AssistantHistory()
    private var beforeCells = emptySet<String>()
    private var kept: app.pervestiga.core.KeptRun? = null

    private val steer = object : app.pervestiga.core.Steer {
        override fun waiting() = waiting.isNotEmpty()
        override fun take(): List<String> = synchronized(waiting) {
            waiting.toList().also { waiting.clear(); items.lastOrNull()?.said?.addAll(it) }
        }
        override fun call(cut: (() -> Unit)?) { this@AgentSession.cut = cut; cuttable = cut != null }
    }

    /**
     * Sends a message: a new request, or, while one is under way, words for it to read. [history] is
     * the conversation before this session's own requests, which are added here.
     */
    fun start(text: String, voice: Boolean, language: String, history: app.pervestiga.core.AssistantHistory? = null, mine: Set<String>? = null) {
        val request = text.trim().take(AssistantLimits.MAX_REQUEST_CHARS)
        if (request.isEmpty()) return
        synchronized(waiting) {
            if (working) { waiting += request; keepAgain(); return }
            begin(request, voice, language, history, mine)
        }
    }

    private fun begin(request: String, voice: Boolean, language: String, history: app.pervestiga.core.AssistantHistory? = null, mine: Set<String>? = null) {
        this.language = language
        history?.let { before = it }
        mine?.let { beforeCells = it }
        val past = app.pervestiga.core.withTurns(before, items.mapNotNull { i -> i.reply?.let { app.pervestiga.core.pastTurn("ask", i.asked, it, i.undone == "done") } })
        val item = AgentItem(nextKey++, request, voice)
        items += item
        drive(item, past, beforeCells + ownCells)
    }

    /** Takes back a message it hasn't read. */
    fun takeBack(at: Int) = synchronized(waiting) { if (at in waiting.indices) { waiting.removeAt(at); keepAgain() } }

    /** Read now: the call being made is cut short (a cell's run included). */
    fun readNow() {
        val running = note.runningCell
        cut?.invoke()
        note.stopCells(running)
    }

    /** Kept again with what is waiting now: the app may be closed before its next step. */
    private fun keepAgain() { kept?.let { k -> k.copy(waiting = waiting.toList()).let { kept = it; app.pervestiga.data.KeptRuns.keep(context, noteId, it) } } }

    /** It ended: what it didn't read is the next request when it finished, else it goes back to the box. True when a request follows. */
    private fun ended(item: AgentItem, end: AgentState): Boolean = synchronized(waiting) {
        kept = null
        app.pervestiga.data.KeptRuns.drop(context, noteId)
        item.state = end
        item.endedAt = System.currentTimeMillis()
        keep(item, end)
        cut = null
        cuttable = false
        val left = waiting.joinToString("\n\n").take(AssistantLimits.MAX_REQUEST_CHARS)
        waiting.clear()
        if (left.isEmpty()) return@synchronized false
        if (end is AgentState.Done) { begin(left, false, language); true }
        else { unread = listOf(left, unread).filter { it.isNotEmpty() }.joinToString("\n\n"); false }
    }

    /**
     * A request left mid-way (the note was closed, the app killed): picked up again from its last step,
     * once the note's cells are on the screen.
     */
    fun resumeIfKept() {
        if (working) return
        val kept = app.pervestiga.data.KeptRuns.kept(context, noteId) ?: return
        language = kept.language
        val checkpoint = kept.checkpoint.shown()
        val item = AgentItem(nextKey++, kept.request, kept.voice)
        item.said += checkpoint.said
        before = kept.history
        beforeCells = kept.mine.toSet()
        synchronized(waiting) { waiting.clear(); waiting += kept.waiting }
        app.pervestiga.core.undoFromKept(kept.undo).let { u -> item.undo.added += u.added; item.undo.changed += u.changed; item.undo.note += u.note; item.undo.files += u.files }
        item.state = AgentState.Working(checkpoint.shown, "Resuming…", checkpoint.sent.size + 1, checkpoint.plan)
        items += item
        drive(item, kept.history, kept.mine.toSet(), checkpoint)
    }

    private fun drive(item: AgentItem, history: app.pervestiga.core.AssistantHistory, mine: Set<String>, resume: app.pervestiga.core.AgentCheckpoint? = null) {
        val request = item.request
        val language = language
        stopping = false
        onChange(this)
        job = scope.launch {
            // Its last word; how it ended is shown with what follows from it (ended).
            var last: AgentState = item.state
            val end = try {
                runAgent(request, note, ask, { last = it; if (it is AgentState.Working) { item.state = it; onChange(this@AgentSession) } }, item.undo, history, mine, resume = resume, onCheckpoint = { c ->
                    synchronized(waiting) {
                        kept = app.pervestiga.core.KeptRun(request, item.voice, language, app.pervestiga.core.keptChanges(item.undo), history, mine.toList(), c.kept(), System.currentTimeMillis())
                        keepAgain()
                    }
                }, steer = steer)
            } catch (e: CancellationException) {
                // Not Stop (signed out): kept on the phone to go on when the note is opened again.
                if (!stopping) throw e
                // Stopped: what it did is kept all the same, so its Undo isn't lost.
                val stopped = last as? AgentState.Stopped ?: AgentState.Stopped(last.steps)
                ended(item, stopped)
                onChange(this@AgentSession)
                throw e
            } catch (e: AgentFailure) {
                item.offer = (e.cause as? OfferException)?.offer
                AgentState.Failed(e.steps, Accounts.message(e.cause, "agent"), e.plan)
            }
            if (!ended(item, end)) onChange(this@AgentSession)
        }
    }

    /**
     * Kept with the note: what was asked, what it did (so the thread reads the same after the app
     * is closed), its answer, and what Undo needs (so Undo still works then). Stopped or failed
     * requests that changed something are kept too, so their Undo isn't lost. Saved on the app's
     * scope, so leaving the note doesn't cancel the save.
     */
    private fun keep(item: AgentItem, end: AgentState) {
        val request = item.asked
        if (end !is AgentState.Done && item.undo.isEmpty) return
        val reply = app.pervestiga.core.keptReply(end, item.undo, (item.endedAt!! - item.startedAt) / 1000, language)
        item.reply = reply
        Backend.scope.launch {
            runCatching { Backend.saveAssistantTurn(noteId, "ask", request, reply) }.onSuccess { row ->
                item.saved = row
                // Undone before it finished saving: the kept turn says so too, or reopening the note
                // would offer Undo again and put back code over what the user has written since.
                if (item.undone == "done") runCatching { Backend.resaveAssistantTurn(noteId, row, row.answer.copy(undone = true)) }.onSuccess { item.saved = it }
            }
        }
    }

    fun stop() {
        val running = note.runningCell
        stopping = true
        job?.cancel()
        job = null
        note.stopCells(running)
    }

    /** Signed out: it stops here, and is kept on the phone as it is. */
    fun leave() {
        val running = note.runningCell
        job?.cancel()
        job = null
        note.stopCells(running)
    }

    fun undo(item: AgentItem) {
        item.undone = "working"
        scope.launch {
            item.undone = if (runCatching { undoAgent(note, item.undo) }.isSuccess) "done" else "failed"
            // The kept turn says it was undone, so it reads so after the app is closed too.
            val row = item.saved
            if (item.undone == "done" && row != null) Backend.scope.launch {
                runCatching { Backend.resaveAssistantTurn(noteId, row, row.answer.copy(undone = true)) }.onSuccess { item.saved = it }
            }
        }
    }

    fun clear(item: AgentItem) { items.remove(item) }
}

/** The bar at the bottom of the note while the assistant works with the sheet closed. */
@Composable
fun AgentBar(session: AgentSession, onOpen: () -> Unit) {
    val doing = session.doing ?: return
    Row(
        Modifier.fillMaxWidth().background(t.bg).topLine(t.line).navigationBarsPadding().heightIn(min = 56.dp).padding(horizontal = 20.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Busy(t.run)
        ShimmerText(doing, Modifier.weight(1f))
        TextBtn("Open", onOpen)
        FilledBtn("Stop", { session.stop() }, variant = ButtonVariant.Neutral, small = true)
    }
}

/**
 * One request to the assistant (the web's assistant-panel.tsx): your message on the right; while it
 * works, what it says as it says it, what it did between folded into one line each time, and a live
 * line with the time; when it's done, the steps fold into one line ("Worked 41 s · ran 2 cells") above the
 * answer, with Copy, Undo and Delete.
 */
@Composable
fun AgentItemView(item: AgentItem, session: AgentSession) {
    val s = item.state
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    val actions = s.steps.flatMap { it.actions }
    val said = s.steps.map { it.message.trim() }.filter { it.isNotEmpty() }
    // What it said and did, in the order it happened; its last words are the answer once it is done.
    val (told, did) = app.pervestiga.core.toldInOrder(s)
    val answer = if (s is AgentState.Working) "" else said.lastOrNull().orEmpty()
    val narration = if (s is AgentState.Working || s is AgentState.Done) told else told.dropLast(1)
    var now by androidx.compose.runtime.remember { mutableStateOf(System.currentTimeMillis()) }
    androidx.compose.runtime.LaunchedEffect(s is AgentState.Working) {
        while (item.state is AgentState.Working) { now = System.currentTimeMillis(); kotlinx.coroutines.delay(1000) }
        now = System.currentTimeMillis()
    }
    val secs = ((if (s is AgentState.Working) now else item.endedAt ?: now) - item.startedAt).coerceAtLeast(0) / 1000
    Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Assistant request" }) {
        Asked(item.request, item.voice)
        item.said.forEach { Asked(it, false) }
        if (s is AgentState.Working) {
            var open by androidx.compose.runtime.remember { mutableStateOf(false) }
            val cards = actions.filter { it.detail?.kind in CARDS }
            // What it says, as it says it, and what it did between, folded into one line each time. No
            // command, code or output shows unless it is opened; cards that ask something always do.
            app.pervestiga.core.toldParts(narration, did.filter { it.detail?.kind !in CARDS }).forEachIndexed { i, p ->
                androidx.compose.runtime.key(i) {
                    when (p) {
                        is app.pervestiga.core.ToldPart.Words -> AnswerWithReferee(p.text)
                        is app.pervestiga.core.ToldPart.Did -> DidLine(p.actions)
                    }
                }
            }
            if (cards.isNotEmpty()) Activity(cards)
            // What it is doing now; a tap opens the plan and the command that is running.
            val more = s.plan != null || s.live != null
            Row(
                Modifier.fillMaxWidth().heightIn(min = 40.dp).plainClick(enabled = more) { open = !open }
                    .semantics { if (more) contentDescription = "${s.doing} ${if (open) "Hide" else "Show"} the plan and the running command" },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Busy(t.run)
                ShimmerText(s.doing, Modifier.weight(1f))
                Text(duration(secs), style = Type.code, color = t.faint)
                if (more) BjIcon(Icons.Chevron, tint = t.faint, size = 14.dp, modifier = Modifier.rotate(if (open) 90f else 0f))
            }
            if (open) {
                s.plan?.let { PlanList(it, working = true) }
                s.live?.let { TerminalBlock(it.command, it.output.trimEnd().split("\n").takeLast(12).joinToString("\n"), live = true) }
            }
            Text("You can leave the app. It keeps going.", style = Type.xs, color = t.faint)
        } else {
            Finished(
                secs = secs, narration = narration, actions = did, plan = s.plan, answer = answer,
                canUndo = !item.undo.isEmpty || item.undone != null, undone = item.undone,
                onUndo = { session.undo(item) }, onCopy = { clipboard.setText(androidx.compose.ui.text.AnnotatedString(it)) }, onDelete = { session.clear(item) },
            ) {
                when (s) {
                    is AgentState.Failed -> Notice(
                        s.message,
                        actions = if (!session.working) listOf(NoticeAction("Try again") { session.start(item.asked, item.voice, session.language) }) else emptyList(),
                    )
                    is AgentState.Stopped -> Muted("Stopped.")
                    else -> {}
                }
            }
        }
    }
}

/** What the user sent, on the right. */
@Composable
private fun androidx.compose.foundation.layout.ColumnScope.Asked(text: String, voice: Boolean) {
    Row(
        Modifier.align(Alignment.End).fillMaxWidth(0.85f).wrapContentWidth(Alignment.End).background(t.tint, CutXl).padding(horizontal = 14.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (voice) BjIcon(Icons.Mic, tint = t.muted, size = 14.dp)
        Text(text, style = Type.body, color = t.fg)
    }
}

/** What was written while it works and it hasn't read: outlined until it does. Each can be taken back; Read now cuts the call it is making short. */
@Composable
fun WaitingMessages(session: AgentSession) {
    if (session.waiting.isEmpty()) return
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp), horizontalAlignment = Alignment.End) {
        session.waiting.toList().forEachIndexed { i, text ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End)) {
                IconTap(Icons.X, "Take this message back") { session.takeBack(i) }
                Text(text, Modifier.weight(1f, fill = false).border(androidx.compose.foundation.BorderStroke(1.dp, t.line), CutXl).padding(horizontal = 14.dp, vertical = 9.dp), style = Type.body, color = t.muted)
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(if (session.cuttable) "It reads this after the step it’s on." else "It reads this next.", style = Type.xs, color = t.faint)
            if (session.cuttable) TextBtn("Read now", { session.readNow() })
        }
    }
}

/**
 * A finished request (live, or kept with the note and read back after the app was closed): the steps
 * folded into one line ("Worked 41 s · ran 2 cells"), opened to the plan, what it said and each thing
 * done; the answer; then Copy, Undo and Delete.
 */
@Composable
fun Finished(
    secs: Long,
    narration: List<String>,
    actions: List<app.pervestiga.core.AgentAction>,
    plan: app.pervestiga.core.AgentPlan?,
    answer: String,
    canUndo: Boolean,
    undone: String?,
    onUndo: () -> Unit,
    onCopy: (String) -> Unit,
    onDelete: () -> Unit,
    extra: @Composable () -> Unit = {},
) {
    var open by androidx.compose.runtime.remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (actions.isNotEmpty() || narration.isNotEmpty()) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 36.dp).plainClick { open = !open }.semantics { contentDescription = if (open) "Hide the steps" else "Show the steps" },
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                BjIcon(Icons.Chevron, tint = t.muted, size = 14.dp, modifier = Modifier.rotate(if (open) 90f else 0f))
                Text(workedLine(secs, actions), style = Type.sm, color = t.muted)
            }
            if (open) Told(320.dp) {
                plan?.let { PlanList(it, working = false) }
                ToldInOrder(narration, actions)
            }
        }
        if (answer.isNotEmpty()) AnswerWithReferee(answer)
        // A folder it needs: the button is with the answer that asks for it, not folded away with the steps.
        if (!open) actions.lastOrNull { it.detail?.kind == "connect_folder" }?.let { ConnectFolderCard(it.detail!!.text) }
        if (!open) actions.lastOrNull { it.detail?.kind == "github" }?.let { SaveCard(it.detail!!) }
        extra()
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
            if (answer.isNotEmpty()) IconTap(Icons.Copy, "Copy") { onCopy(answer) }
            when {
                undone == "done" -> Text("Undone", style = Type.xs, color = t.faint, modifier = Modifier.padding(horizontal = 8.dp))
                canUndo -> IconTap(Icons.Undo, if (undone == "failed") "Undo didn’t finish. Try again" else "Undo everything it changed", enabled = undone != "working") { onUndo() }
            }
            IconTap(Icons.Trash, "Delete") { onDelete() }
        }
    }
}

/** Its words and what it did after them, each where it happened (the web's toldParts). */
@Composable
private fun ToldInOrder(narration: List<String>, actions: List<app.pervestiga.core.AgentAction>) {
    app.pervestiga.core.toldParts(narration, actions).forEach { p ->
        when (p) {
            is app.pervestiga.core.ToldPart.Words -> NarrationWithReferee(p.text)
            is app.pervestiga.core.ToldPart.Did -> Activity(p.actions)
        }
    }
}

/** What it said and did, in a box of its own that scrolls (the web's Told). */
@Composable
private fun Told(most: androidx.compose.ui.unit.Dp, content: @Composable () -> Unit) {
    Box(Modifier.fillMaxWidth().heightIn(max = most).verticalScroll(androidx.compose.foundation.rememberScrollState())) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) { content() }
    }
}

/** What it did between two things it said: one thing as its own line, more as one line that opens to them (the web's DidLine). */
@Composable
private fun DidLine(actions: List<app.pervestiga.core.AgentAction>) {
    if (actions.size == 1) return ActivityRow(actions[0])
    var open by androidx.compose.runtime.remember { mutableStateOf(false) }
    Column {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 32.dp).plainClick { open = !open }.semantics { stateDescription = if (open) "Open" else "Folded" },
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(app.pervestiga.core.didLine(actions), style = Type.code, color = t.muted, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            BjIcon(Icons.Chevron, tint = t.faint, size = 12.dp, modifier = Modifier.rotate(if (open) 90f else 0f))
        }
        if (open) Box(Modifier.leftLine(t.line).padding(start = 12.dp)) { Activity(actions) }
    }
}

/** Each thing done in the note; each opens to show the code, the change, what the run gave, or the text. */
@Composable
private fun Activity(actions: List<app.pervestiga.core.AgentAction>) {
    if (actions.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(2.dp), modifier = Modifier.semantics { contentDescription = "Done in the note" }) {
        actions.forEach { a -> ActivityRow(a) }
    }
}

@Composable
private fun ActivityRow(a: app.pervestiga.core.AgentAction) {
    var open by androidx.compose.runtime.remember { mutableStateOf(false) }
    val failed = a.tone == "fail"
    Column {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 32.dp).plainClick(enabled = a.detail != null && a.detail?.kind !in CARDS) { open = !open }
                .semantics { if (failed) stateDescription = "Failed" },
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(a.text, style = Type.code, color = t.muted, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                if (failed) Ended(false)
            }
            if (a.detail != null && a.detail?.kind !in CARDS) BjIcon(Icons.Chevron, tint = t.faint, size = 12.dp, modifier = Modifier.rotate(if (open) 90f else 0f))
        }
        val d = a.detail
        if (d?.kind == "proposal") ProposalCard(app.pervestiga.core.NoteProposal(d.noteId, d.title, d.after, d.text))
        else if (d?.kind == "delete_data") DeleteDataCard(d.text, d.size)
        else if (d?.kind == "connect_folder") ConnectFolderCard(d.text)
        else if (d?.kind == "github") SaveCard(d)
        else if (open && d?.kind == "terminal") Box(Modifier.padding(top = 4.dp, bottom = 8.dp)) {
            TerminalBlock(d.command.orEmpty(), d.text, d.exit?.takeIf { it != 0 }?.let { "failed ($it)" }.orEmpty())
        }
        else if (open && d != null) Box(
            Modifier.padding(top = 4.dp, bottom = 8.dp).fillMaxWidth().heightIn(max = 280.dp).leftLine(t.line)
                .verticalScroll(androidx.compose.foundation.rememberScrollState()).padding(start = 14.dp, top = 4.dp, bottom = 4.dp),
        ) {
            when (d.kind) {
                "diff" -> Column {
                    app.pervestiga.core.diffHunks(app.pervestiga.core.lineDiff(d.before, d.text)).forEach { h ->
                        if (h == null) Text("⋯", style = Type.code, color = t.faint)
                        else {
                            val add = h.kind == app.pervestiga.core.DiffKind.Add
                            val del = h.kind == app.pervestiga.core.DiffKind.Del
                            Text(
                                (if (add) "+ " else if (del) "− " else "  ") + h.text,
                                style = Type.code.copy(textDecoration = if (del) androidx.compose.ui.text.style.TextDecoration.LineThrough else null),
                                color = if (add) t.fg else if (del) t.muted else t.faint,
                                modifier = if (add) Modifier.fillMaxWidth().background(t.tint) else Modifier,
                            )
                        }
                    }
                }
                "text" -> NoteMarkdown(d.text, emptyList()) {}
                "code" -> StaticCode(d.text, "python", "Code", showLineNumbers = false)
                else -> Text(d.text, style = Type.code, color = t.fg)
            }
        }
    }
}

/** Details shown as a card with a button, not opened from the row. */
private val CARDS = setOf("proposal", "delete_data", "connect_folder", "github")

/** What the Assistant's asks share (the web's AskCard): a line down the side, what it asks, and the buttons. */
@Composable
private fun AskCard(label: String, icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, aside: String? = null, body: @Composable () -> Unit, actions: @Composable () -> Unit) {
    Column(
        Modifier.padding(top = 6.dp, bottom = 10.dp).fillMaxWidth().leftLine(t.fg).padding(start = 14.dp, top = 2.dp, bottom = 2.dp)
            .semantics { contentDescription = label },
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            BjIcon(icon, tint = t.muted, size = 14.dp)
            Text(title, style = Type.xs, color = t.muted, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
            aside?.let { Text(it, style = Type.xs, color = t.faint, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
        body()
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) { actions() }
    }
}

/** A button in an ask card: filled for the main step, outlined otherwise. */
@Composable
private fun AskButton(text: String, filled: Boolean = false, enabled: Boolean = true, icon: androidx.compose.ui.graphics.vector.ImageVector? = null, onClick: () -> Unit) {
    Row(
        Modifier.heightIn(min = 36.dp).clip(CutMd)
            .then(if (filled) Modifier.background(t.fg) else Modifier.border(1.dp, t.line, CutMd))
            .pressable(enabled = enabled, color = if (filled) t.bg else t.fg, onClick = onClick).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        icon?.let { BjIcon(it, tint = if (filled) t.bg else t.fg, size = 14.dp) }
        Text(text, style = Type.sm, color = if (filled) t.bg else t.fg, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun TapFailed(text: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Ended(false)
        Text(text, style = Type.xs, color = t.fg)
    }
}

/**
 * A Data file the agent asked to delete (the web's DeleteDataCard): nothing is deleted until the user
 * taps Delete; Keep it says no. Neutral, not red: red means something failed.
 */
@Composable
private fun DeleteDataCard(name: String, size: Long) {
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var state by androidx.compose.runtime.remember { mutableStateOf("idle") }
    val mb = if (size >= 1_048_576) "%.1f MB".format(java.util.Locale.US, size / 1_048_576.0) else "${maxOf(1L, Math.round(size / 1024.0))} KB"
    if (state == "deleted" || state == "kept") {
        Row(Modifier.padding(top = 4.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (state == "deleted") Ended(true) else BjIcon(Icons.X, tint = t.faint, size = 14.dp)
            Text(if (state == "deleted") "Deleted $name from your Data library." else "Kept $name. Nothing was deleted.", style = Type.xs, color = t.muted)
        }
        return
    }
    AskCard(
        label = "Delete $name from your Data library?", icon = Icons.Trash, title = "The Assistant asks to delete a file",
        body = {
            Row(
                Modifier.fillMaxWidth().clip(CutMd).background(t.bg).border(1.dp, t.line, CutMd).padding(horizontal = 12.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                BjIcon(Icons.Database, tint = t.muted, size = 16.dp)
                Text(name, style = Type.sm.copy(fontFamily = Type.mono), color = t.fg, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                Text(mb, style = Type.xs, color = t.faint)
            }
            Text("Cells that open it by name won’t find it any more. This can’t be undone.", style = Type.xs, color = t.muted)
        },
        actions = {
            AskButton(if (state == "working") "Deleting…" else "Delete $name", icon = Icons.Trash, enabled = state != "working") {
                state = "working"
                scope.launch {
                    state = try { app.pervestiga.data.DataLibrary.remove(name); "deleted" }
                    catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { "failed" }
                }
            }
            AskButton("Keep it", enabled = state != "working") { state = "kept" }
            if (state == "failed") TapFailed("It couldn’t be deleted. Try again.")
        },
    )
}

/** Sends a message to the Assistant from one of its cards. Provided by its panel. */
val LocalAssistantSend = androidx.compose.runtime.staticCompositionLocalOf<((String) -> Unit)?> { null }

/** The Assistant needs files on the phone: the user chooses a folder (or files for the Data library), and it goes on by itself. */
@Composable
private fun ConnectFolderCard(why: String) {
    val send = LocalAssistantSend.current
    var done by androidx.compose.runtime.remember { mutableStateOf<String?>(null) }
    var problem by androidx.compose.runtime.remember { mutableStateOf<String?>(null) }
    val folder = rememberFolderConnector({ problem = it }) { name -> done = name; send?.invoke("I connected the folder “$name”. Go on.") }
    done?.let { name ->
        Row(Modifier.padding(top = 4.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Ended(true)
            Text("Connected $name.", style = Type.xs, color = t.muted)
        }
        return
    }
    AskCard(
        label = "Choose a folder on this phone", icon = Icons.Folder, title = "The Assistant asks for a folder on this phone",
        body = {
            if (why.isNotEmpty()) Text(why, style = Type.sm, color = t.fg)
            Text("It can read, create and change files in the folder you choose, and nowhere else. Undo puts back what it changed.", style = Type.xs, color = t.muted)
        },
        actions = {
            AskButton("Choose a folder", filled = true, icon = Icons.Folder) { problem = null; folder() }
            problem?.let { TapFailed(it) }
        },
    )
}

/** A folder the Assistant asks to save to GitHub: only the user's tap saves it. */
@Composable
private fun SaveCard(d: app.pervestiga.core.ActionDetail) = AskCard(
    label = "Save to GitHub", icon = Icons.Send, title = "The Assistant asks to save to GitHub",
    body = { AskedToSave(d.text, d.repo, d.title, d.where) }, actions = {},
)

/** How a change proposed to another note is applied on the user's tap: "applied", or "already" when that note holds it. Provided by the note screen. */
val LocalApplyProposal = androidx.compose.runtime.staticCompositionLocalOf<(suspend (app.pervestiga.core.NoteProposal) -> String)?> { null }

/**
 * A change proposed to another note (the web's ProposalCard): what would be added and where, shown as
 * an insertion, with Apply. Nothing changes there until the user taps it; a second tap never adds it twice.
 */
@Composable
private fun ProposalCard(p: app.pervestiga.core.NoteProposal) {
    val apply = LocalApplyProposal.current
    val nav = LocalNav.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var state by androidx.compose.runtime.remember { mutableStateOf("idle") }
    val done = state == "applied" || state == "already"
    AskCard(
        label = "Proposed change to ${p.title}", icon = Icons.Pen, title = "Proposed for ${p.title}",
        aside = if (p.after.isNotEmpty()) "under “${p.after}”" else "at the end",
        body = {
            // An insertion, as in a diff: the bar marks what's new.
            Box(
                Modifier.fillMaxWidth().heightIn(max = 220.dp).leftLine(t.ok).padding(start = 12.dp)
                    .verticalScroll(androidx.compose.foundation.rememberScrollState())
                    .semantics { contentDescription = "What would be added" },
            ) { NoteMarkdown(p.text, emptyList()) {} }
        },
        actions = {
            if (apply != null) {
                if (done) Row(Modifier.heightIn(min = 36.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Ended(true)
                    Text(if (state == "already") "Already in that note" else "Applied", style = Type.sm, color = t.fg)
                    if (nav != null && p.noteId.isNotBlank()) {
                        TextBtn("Open the note", { nav.navigate("note/${p.noteId}") }, style = Type.xs, underline = true)
                    }
                } else AskButton(if (state == "working") "Applying…" else "Apply to ${p.title}", filled = true, enabled = state != "working") {
                    state = "working"
                    scope.launch { state = try { apply(p) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { "failed" } }
                }
                if (state == "failed") TapFailed("It couldn’t be applied. Try again.")
            }
        },
    )
}

/** The plan as a checklist: finished steps checked, the one it is on turning (while it works), the rest waiting. */
@Composable
private fun PlanList(plan: app.pervestiga.core.AgentPlan, working: Boolean) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.semantics { contentDescription = "Plan" }) {
        plan.steps.forEachIndexed { i, step ->
            val done = i < plan.done
            val now = working && i == plan.done
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (now) Busy(t.run, size = 14.dp) else Ended(if (done) true else null)
                if (now) ShimmerText(step) else Text(step, style = Type.sm, color = t.muted)
            }
        }
    }
}

@Composable
internal fun IconTap(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, enabled: Boolean = true, onClick: () -> Unit) {
    Box(
        Modifier.size(40.dp).clip(CutLg).pressable(enabled = enabled, onClick = onClick).semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) { BjIcon(icon, tint = if (enabled) t.muted else t.faint, size = 18.dp) }
}

private fun duration(s: Long) = if (s < 60) "$s s" else "${s / 60} min ${s % 60} s"

private val WROTE = Regex("^(Updated note|Edited note text|Removed note text|Wrote in the note)|note’s text|^Removed text")

/** "Worked 41 s · ran 2 cells · updated the note" (the web's workedLine). */
private fun workedLine(secs: Long, actions: List<app.pervestiga.core.AgentAction>): String {
    val ran = actions.count { it.text.startsWith("Ran cell") }
    val failed = actions.count { it.tone == "fail" }
    val wrote = actions.any { WROTE.containsMatchIn(it.text) }
    return buildList {
        add("Worked ${duration(secs)}")
        if (ran > 0) add("ran $ran cell${if (ran == 1) "" else "s"}")
        if (wrote) add("updated the note")
        if (failed > 0) add("$failed failed")
    }.joinToString(" · ")
}

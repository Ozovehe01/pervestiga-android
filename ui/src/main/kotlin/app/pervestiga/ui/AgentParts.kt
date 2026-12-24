package app.pervestiga.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import app.pervestiga.core.AgentState
import app.pervestiga.core.commandShown
import kotlinx.coroutines.launch

/*
 * The Assistant's conversation as it is drawn, on the phone and on a computer: what was asked, what it is doing,
 * what it did, and its questions. What it is and does is each app's own.
 */

/** Details shown as a card with a button, not opened from the row. */
private val CARDS = setOf("proposal", "delete_data", "connect_folder", "github")
/** The cards only one app has. */
val LocalAgentCard = androidx.compose.runtime.staticCompositionLocalOf<@Composable (app.pervestiga.core.ActionDetail) -> Unit> { {} }
/** Opens another note. */
val LocalOpenNote = androidx.compose.runtime.staticCompositionLocalOf<((String) -> Unit)?> { null }

/** What the user sent, on the right. */
@Composable
fun androidx.compose.foundation.layout.ColumnScope.Asked(text: String, voice: Boolean) {
    Row(
        Modifier.align(Alignment.End).fillMaxWidth(0.85f).wrapContentWidth(Alignment.End).background(t.tint, CutXl).padding(horizontal = 14.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (voice) BjIcon(Icons.Mic, tint = t.muted, size = 14.dp)
        Text(text, style = Type.body, color = t.fg)
    }
}

/** A request while it is worked on: what it says, as it says it, what it did between, and what it is doing now. */
@Composable
fun AtWork(s: AgentState.Working, secs: Long) {
    val (narration, did) = app.pervestiga.core.toldInOrder(s)
    val actions = s.steps.flatMap { it.actions }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        var open by remember { mutableStateOf(false) }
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
    }
}

/** What was written while it works and it hasn't read: outlined until it does. Each can be taken back; Read now cuts the call it is making short. */
@Composable
fun WaitingMessages(waiting: List<String>, cuttable: Boolean, onTakeBack: (Int) -> Unit, onReadNow: () -> Unit) {
    if (waiting.isEmpty()) return
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp), horizontalAlignment = Alignment.End) {
        waiting.forEachIndexed { i, text ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End)) {
                IconTap(Icons.X, "Take this message back") { onTakeBack(i) }
                Text(text, Modifier.weight(1f, fill = false).border(androidx.compose.foundation.BorderStroke(1.dp, t.line), CutXl).padding(horizontal = 14.dp, vertical = 9.dp), style = Type.body, color = t.muted)
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(if (cuttable) "It reads this after the step it’s on." else "It reads this next.", style = Type.xs, color = t.faint)
            if (cuttable) TextBtn("Read now", onReadNow)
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
    var open by remember { mutableStateOf(false) }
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
        if (!open) actions.lastOrNull { it.detail?.kind == "connect_folder" }?.let { LocalAgentCard.current(it.detail!!) }
        if (!open) actions.lastOrNull { it.detail?.kind == "github" }?.let { LocalAgentCard.current(it.detail!!) }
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
    var open by remember { mutableStateOf(false) }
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
    var open by remember { mutableStateOf(false) }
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
        else if (d != null && d.kind in CARDS) LocalAgentCard.current(d)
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

/** What the Assistant's asks share (the web's AskCard): a line down the side, what it asks, and the buttons. */
@Composable
fun AskCard(label: String, icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, aside: String? = null, body: @Composable () -> Unit, actions: @Composable () -> Unit) {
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
fun AskButton(text: String, filled: Boolean = false, enabled: Boolean = true, icon: androidx.compose.ui.graphics.vector.ImageVector? = null, onClick: () -> Unit) {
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
fun TapFailed(text: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Ended(false)
        Text(text, style = Type.xs, color = t.fg)
    }
}

/** How a change proposed to another note is applied on the user's tap: "applied", or "already" when that note holds it. Provided by the note screen. */
val LocalApplyProposal = androidx.compose.runtime.staticCompositionLocalOf<(suspend (app.pervestiga.core.NoteProposal) -> String)?> { null }

/**
 * A change proposed to another note (the web's ProposalCard): what would be added and where, shown as
 * an insertion, with Apply. Nothing changes there until the user taps it; a second tap never adds it twice.
 */
@Composable
private fun ProposalCard(p: app.pervestiga.core.NoteProposal) {
    val apply = LocalApplyProposal.current
    val open = LocalOpenNote.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var state by remember { mutableStateOf("idle") }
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
                    if (open != null && p.noteId.isNotBlank()) {
                        TextBtn("Open the note", { open(p.noteId) }, style = Type.xs, underline = true)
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
fun PlanList(plan: app.pervestiga.core.AgentPlan, working: Boolean) {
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
fun IconTap(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, enabled: Boolean = true, onClick: () -> Unit) {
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

/** One command and what it printed. [live]: still going. */
@Composable
fun TerminalBlock(command: String, output: String, status: String = "", live: Boolean = false, cut: Boolean = false, onStop: (() -> Unit)? = null) {
    val faint = t.faint
    Column(Modifier.fillMaxWidth().leftLine(t.line).padding(start = 12.dp)) {
        Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                buildAnnotatedString { withStyle(SpanStyle(color = faint)) { append("❯ ") }; append(commandShown(command)) },
                Modifier.weight(1f), style = Type.code, color = t.fg,
            )
            if (live) Busy(t.run, 14.dp, Modifier.padding(top = 2.dp))
            if (status.isNotEmpty()) Text(status, style = Type.code, color = if (status.startsWith("failed")) t.fail else t.faint)
            if (onStop != null) Row(
                Modifier.offset(y = (-6).dp).height(32.dp).clip(CutMd).pressable(onClick = onStop).padding(horizontal = 8.dp),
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

/** A button that is only its icon. */
@Composable
fun RoundBtn(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, variant: ButtonVariant = ButtonVariant.Primary, enabled: Boolean = true, onClick: () -> Unit) {
    val primary = variant == ButtonVariant.Primary
    Box(
        Modifier.size(44.dp).alpha(if (enabled) 1f else 0.45f).clip(CutLg).background(if (primary) t.fg else t.tint).pressable(enabled = enabled, onClick = onClick).semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) { BjIcon(icon, tint = if (primary) t.bg else t.fg, size = 18.dp) }
}

@Composable
fun PromptField(value: String, onChange: (String) -> Unit, placeholder: String, readOnly: Boolean = false, onSend: () -> Unit) {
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
fun AskCard(ask: app.pervestiga.core.UserAsk, onPick: (app.pervestiga.core.AskOption) -> Unit, onHide: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
        Row(verticalAlignment = Alignment.Top) {
            Text(ask.question, Modifier.weight(1f), style = Type.body.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Medium), color = t.fg)
            Box(Modifier.size(32.dp).plainClick(onClick = onHide).semantics { contentDescription = "Hide the question" }, contentAlignment = Alignment.Center) { BjIcon(Icons.X, tint = t.faint, size = 14.dp) }
        }
        ask.options.forEachIndexed { i, o ->
            if (i == 0) Gap(8.dp)
            Hairline()
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).pressable { onPick(o) }.padding(vertical = 9.dp),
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
fun Starter(label: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).pressable(onClick = onClick), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(label, Modifier.weight(1f), style = Type.sm, color = t.fg)
        BjIcon(Icons.Chevron, tint = t.faint, size = 14.dp)
    }
}


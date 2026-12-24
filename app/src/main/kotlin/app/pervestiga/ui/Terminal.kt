package app.pervestiga.ui

import android.content.Context
import android.view.KeyEvent as AndroidKey
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import app.pervestiga.core.drawn
import app.pervestiga.core.edited
import app.pervestiga.core.legible
import app.pervestiga.core.HELD
import app.pervestiga.core.KeyPress
import app.pervestiga.core.Machine
import app.pervestiga.core.Machines
import app.pervestiga.core.Ran
import app.pervestiga.core.Terminal
import app.pervestiga.core.Terminals
import app.pervestiga.core.TextLook
import app.pervestiga.core.TextRun
import app.pervestiga.core.Unreached
import app.pervestiga.core.asksSecret
import app.pervestiga.core.catchReturn
import app.pervestiga.core.commandShown
import app.pervestiga.core.folderName
import app.pervestiga.core.goTo
import app.pervestiga.core.isHandBack
import app.pervestiga.core.keyBytes
import app.pervestiga.core.retyped
import app.pervestiga.core.reachable
import app.pervestiga.core.servedAt
import app.pervestiga.core.signInOf
import app.pervestiga.core.signs
import app.pervestiga.core.tabName
import app.pervestiga.core.unfinished
import app.pervestiga.data.Accounts
import app.pervestiga.data.PhoneStore
import app.pervestiga.data.WorkPlace
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// The note's terminal, under its cells (the web's components/notes/terminal-dock.tsx), on this phone or on the
// cloud's computer. Each tab is a shell of its own; the first is the Assistant's too. What it knows: core/Terminal.kt.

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

/** The keys a phone's keyboard doesn't have, all in view, the arrows as they lie on a real one; and the rarer ones, with the marks it hides. */
private val KEYS = listOf(listOf("esc", "ctrl", "alt", "shift", "home", "↑", "end", "pgup"), listOf("tab", "^C", "/", "more", "←", "↓", "→", "pgdn"))
private val MORE = listOf("|", "-", "~", "_", "$", "&", ">", "<", "*", "'", "\"", "`", "\\", "=", ":", ";", "{", "}", "[", "]", "del", "ins") + (1..12).map { "F$it" }
private val HOLDS = setOf("ctrl", "alt", "shift")
/** Held down, these go on. */
private val REPEATS = setOf("↑", "↓", "←", "→", "pgup", "pgdn", "del")
/** The height of the two rows of keys. */
private const val KEYS_TALL = 81
private val EMPTY = TextFieldValue(HELD, TextRange(1))
private val NAMED = mapOf("esc" to KeyPress("Escape"), "tab" to KeyPress("Tab"), "^C" to KeyPress("c", ctrl = true), "↑" to KeyPress("ArrowUp"), "↓" to KeyPress("ArrowDown"), "←" to KeyPress("ArrowLeft"), "→" to KeyPress("ArrowRight"),
    "home" to KeyPress("Home"), "end" to KeyPress("End"), "pgup" to KeyPress("PageUp"), "pgdn" to KeyPress("PageDown"), "del" to KeyPress("Delete"), "ins" to KeyPress("Insert")) + (1..12).associate { "F$it" to KeyPress("F$it") }
private val SPOKEN = mapOf("↑" to "Up", "↓" to "Down", "←" to "Left", "→" to "Right", "^C" to "Control C", "esc" to "Escape", "pgup" to "Page up", "pgdn" to "Page down", "del" to "Delete", "ins" to "Insert", "more" to "More keys")

private val MONO = TextStyle(fontFamily = Type.mono, fontSize = 13.sp, lineHeight = 1.5.em, fontFeatureSettings = "calt 0, liga 0")
/** Lines of output drawn as one piece: only the last piece is drawn again as more comes. */
private const val PIECE = 30

/** What the user chose last: which computer. */
private object TerminalKept {
    private fun prefs(c: Context) = c.getSharedPreferences("pervestiga", Context.MODE_PRIVATE)
    fun place(c: Context) = prefs(c).getString("terminal_place", Machines.PHONE) ?: Machines.PHONE
    fun place(c: Context, v: String) = prefs(c).edit().putString("terminal_place", v).apply()
}

/** [machines]: where commands can run now. [working]: the Assistant is at it, so its commands show as they come. [room]: the height there is. [given]: a command from a cell, run in the cloud, where the note's server cells find what it installs. */
@Composable
fun TerminalDock(machines: () -> Machines?, working: Boolean, room: Dp, given: String?, onTaken: () -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current
    val chosen by WorkPlace.current.collectAsState()
    val all = remember(chosen) { machines() }
    var place by remember { mutableStateOf(TerminalKept.place(context)) }
    val at = if (all?.phone != null && (place == Machines.PHONE || all.cloud == null)) Machines.PHONE else Machines.CLOUD
    LaunchedEffect(given) { if (given != null && all?.cloud != null) place = Machines.CLOUD }
    val machine = all?.at(at)
    if (machine == null) return Row(Modifier.fillMaxWidth().background(t.shell).topLine(t.line).padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("The terminal isn’t available right now.", Modifier.weight(1f), style = Type.sm, color = t.muted)
        IconTap(Icons.X, "Close the terminal", onClick = onClose)
    }
    val both = all?.phone != null && all?.cloud != null

    val screen = androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp.dp
    val drawer = rememberDrawer("terminal_height", first = 0.48f, least = 0.22f, room, onClose)
    /** A program that takes the whole screen has all of it, once, and it stays so until the user makes it shorter. */
    var grown by remember { mutableStateOf(false) }
    val dark = isDark()
    val otherwise = LocalUriHandler.current
    CompositionLocalProvider(LocalUriHandler provides remember(context, dark, otherwise) { PagesOver(context, dark, otherwise) }) { Column(Modifier.fillMaxWidth().height(screen * drawer.shown).background(t.shell).topLine(t.line).semantics { contentDescription = "Terminal" }) {
        SheetBar(Modifier.height(24.dp).then(drawer.drag), "Resize the terminal: drag, or tap for full height", drawer::toggle)
        androidx.compose.runtime.key(machine) {
            Shell(
                machine, at == Machines.PHONE, working, drawer.drag,
                tall = drawer.tall,
                onWhole = { if (it && !grown) { grown = true; if (screen < 900.dp) drawer.fill() } },
                full = screen * Drawer.MOST - (24 + 44 + KEYS_TALL + (if (both) 48 else 0)).dp,
                onTall = drawer::toggle,
                places = if (both) ({
                    Segmented(listOf(Machines.PHONE to "Phone", Machines.CLOUD to "Cloud"), at, { place = it; TerminalKept.place(context, it) }, name = { if (it == "Phone") "Run on this phone" else "Run in the cloud" })
                }) else null,
                given = given.takeIf { at == Machines.CLOUD || all?.cloud == null }, onTaken = onTaken,
                onClose = onClose,
            )
        }
    } }
}

@Composable
private fun androidx.compose.foundation.layout.ColumnScope.Shell(machine: Machine, phone: Boolean, working: Boolean, drag: Modifier, tall: Boolean, /** The height its text has when the drawer is at its tallest. */ full: Dp, onWhole: (Boolean) -> Unit, onTall: () -> Unit, places: (@Composable () -> Unit)?, given: String?, onTaken: () -> Unit, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    val tabs = remember { Terminals(machine, scope, words = { Accounts.message(it, "run_server") }) }
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    var problem by remember { mutableStateOf<String?>(null) }
    var ready by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    /** The tab asked to close while something runs in it. */
    var leaving by remember { mutableStateOf<Terminal?>(null) }
    val folders by PhoneStore.connected.collectAsState()

    // Drawn at most thirty times a second, however fast a program prints.
    var seen by remember { mutableIntStateOf(0) }
    LaunchedEffect(tabs) { tabs.version.collect { seen = it; delay(33) } }
    val term = seen.let { tabs.on }

    suspend fun look() {
        try { tabs.look(); problem = null } catch (e: CancellationException) { throw e } catch (e: Exception) {
            // A program that goes on says so itself, and is found again.
            problem = if (e is Unreached && tabs.all.any { o -> o.blocks.any { it.going } }) null else Accounts.message(e, "run_server")
        }
        ready = true
    }
    LaunchedEffect(tabs, working) { look(); while (working) { delay(3_000); look() } }
    androidx.lifecycle.compose.LifecycleResumeEffect(tabs) { val again = scope.launch { look() }; onPauseOrDispose { again.cancel() } }

    val live = seen.let { term.live }
    val whole = live?.screen?.whole == true
    LaunchedEffect(whole) { onWhole(whole) }
    val list = rememberLazyListState()
    // It stays at its end, unless the user went up to read.
    var up by remember { mutableStateOf(false) }
    LaunchedEffect(list) { snapshotFlow { list.isScrollInProgress }.collect { if (!it) up = list.canScrollBackward } }
    fun end() { up = false; scope.launch { list.scrollToItem(0) } }
    LaunchedEffect(seen) { if (!up && !list.isScrollInProgress) list.requestScrollToItem(0) }

    LaunchedEffect(given, ready) {
        if (given == null || !ready) return@LaunchedEffect
        onTaken()
        if (tabs.on.live != null) tabs.open()
        tabs.on.run(given); end()
    }
    fun show(then: () -> Unit) { then(); leaving = null; end() }
    fun close(o: Terminal) = show { scope.launch { try { tabs.close(o) } catch (e: CancellationException) { throw e } catch (e: Exception) { problem = Accounts.message(e, "run_server") } } }
    fun go(name: String) { term.run(goTo(name)); end() }
    val add = rememberFolderConnector({ problem = it }) { go(it) }

    // With both computers to choose from, that has its place first and the tabs a line of their own.
    if (places != null) Row(Modifier.fillMaxWidth().then(drag).heightIn(min = 48.dp).padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) { places() }
        Size(tall, onTall)
        IconTap(Icons.X, "Close the terminal", onClick = onClose)
    }
    Row(Modifier.fillMaxWidth().then(drag).heightIn(min = 44.dp).padding(start = 8.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f, fill = false).horizontalScroll(rememberScrollState())) {
                seen.let { tabs.all }.forEach { o ->
                    androidx.compose.runtime.key(o.tab) { Tab(o, o === term, tabs.all.size > 1, seen, { show { tabs.show(o) } }) { if (o.blocks.any { it.going }) leaving = o else close(o) } }
                }
            }
            IconTap(Icons.Plus, "New terminal") { show { tabs.open() } }
        }
        if (live != null) BarText("Stop", "Stop ${firstWord(live.command)}") { term.stop(live) }
        else if (phone || term.blocks.any { !it.going }) Box {
            IconTap(Icons.More, "More") { menu = true }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }, containerColor = t.bg) {
                if (phone) {
                    folders.forEach { f -> Choice("Go to ${f.name}") { menu = false; go(f.name) } }
                    Choice(if (folders.isEmpty()) "Work in a folder on this phone" else "Add a folder") { menu = false; add() }
                }
                if (term.blocks.any { !it.going }) Choice("Clear") { menu = false; term.clear() }
            }
        }
        if (places == null) {
            Size(tall, onTall)
            IconTap(Icons.X, "Close the terminal", onClick = onClose)
        }
    }
    leaving?.takeIf { it in tabs.all }?.let { o ->
        Row(Modifier.fillMaxWidth().bottomLine(t.line).padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Muted("Still running.", Modifier.weight(1f), Type.sm)
            BarText("Keep", "Keep it open") { leaving = null }
            Box(Modifier.heightIn(min = 44.dp).clip(CutMd).chargeClick { close(o) }.padding(horizontal = 8.dp), contentAlignment = Alignment.Center) { Text("Stop and close", style = Type.sm.copy(fontSize = 13.sp), color = t.fail) }
        }
    }

    // Programs draw again from nothing whenever they are told of another size, which shows. So the terminal keeps
    // the size it has at full height: the keyboard, or a drawer at half height, only covers a part of it.
    val measurer = rememberTextMeasurer()
    val pad = with(LocalDensity.current) { 32.dp.toPx() }
    val density = LocalDensity.current
    val letter = remember(density) { measurer.measure("M".repeat(20), MONO).size }
    val line = letter.height.toFloat()
    val lines = with(density) { (full.toPx() / line).toInt() }.coerceIn(5, 200)
    val light = t.shell.luminance() > 0.5f
    val scroll = rememberScrollState()
    /** The cell of a whole-screen program that is at a point of the view. */
    fun cellAt(at: Offset) = ((at.y + scroll.value) / line).toInt().coerceIn(0, lines - 1) to ((at.x - pad / 2) / (letter.width / 20f)).toInt().coerceAtLeast(0)
    val pan = remember(term, line, letter) { Pan(line) { n, at -> cellAt(at).let { (row, column) -> term.wheel(n, row, column) } } }
    // Text a program copied goes on the clipboard.
    val clipboard = LocalClipboardManager.current
    LaunchedEffect(seen, term) { term.blocks.firstOrNull { it.screen.copied != null }?.let { b -> clipboard.setText(AnnotatedString(b.screen.copied.orEmpty())); term.copied(b) } }
    LaunchedEffect(whole) { up = false }
    /** Puts words of the program's in the line being typed. */
    val filled = remember { mutableStateOf<(String) -> Unit>({}) }
    Box(
        Modifier.fillMaxWidth().weight(1f)
            .onSizeChanged { tabs.resize(((it.width - pad) / (letter.width / 20f)).toInt().coerceIn(20, 400), lines, light) }
            .pointerInput(term, line) { detectTapGestures {
                // The program hears of a tap on its screen, and typing goes there.
                if (term.live?.screen?.whole == true) cellAt(it).let { (row, column) -> term.click(row, column) }
                runCatching { focus.requestFocus() }; keyboard?.show()
            } },
    ) {
        val blocks = seen.let { term.blocks }
        if (whole && live != null) BoxWithConstraints {
            val view = constraints.maxHeight
            /** Where the view was put; away from there, the user went to read. */
            val put = remember(live) { mutableIntStateOf(-1) }
            LaunchedEffect(live, seen, view, up) {
                if (up) return@LaunchedEffect
                // Moved only when what is typed in, or the little under it, is out of view: programs hide the cursor
                // and show it again as they draw, and lines under it come and go.
                val (caret, last) = live.screen.places
                val first = put.intValue < 0
                if (caret < 0 && !first) return@LaunchedEffect
                val under = ((if (caret < 0) last else minOf(last, caret + 4)) + 1) * line - view + 4
                if (first || under > scroll.value) scroll.scrollTo(under.toInt().coerceAtLeast(0))
                if (caret >= 0 && caret * line < scroll.value) scroll.scrollTo((caret * line).toInt())
                put.intValue = scroll.value
            }
            LaunchedEffect(live) { snapshotFlow { scroll.isScrollInProgress to scroll.value }.collect { (moving, at) -> if (moving && put.intValue >= 0) up = kotlin.math.abs(at - put.intValue) > 2 } }
            Column(
                Modifier.fillMaxSize()
                    .pointerInput(pan) { pan.follow(this) { live.screen.mouse && !scroll.canScrollBackward && !scroll.canScrollForward } }
                    .nestedScroll(pan).verticalScroll(scroll).padding(horizontal = 16.dp),
            ) { live.screen.show(true).forEach { l -> Text(dressed(l, t), style = MONO, color = t.fg, softWrap = false, maxLines = 1) } }
        }
        else if (blocks.isEmpty() && problem == null) Box(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
            if (!ready) Arc()
            else if (!phone) Muted("A Linux computer for this note. What you install stays, and the Assistant uses the same one. For more room, drag or tap the bar at the top.")
            else Muted(
                (if (term.cwd == "/sdcard") "A Linux terminal in your phone’s own files. " else "A Linux terminal on this phone${if (folders.isEmpty()) "" else ", with ${folders.joinToString(", ") { it.name }}"}. Your phone’s files are in /sdcard, once you allow it when Android asks. ") +
                    "ls lists what is here, cd Documents goes into a folder. To have Claude Code work on them: npm install -g @anthropic-ai/claude-code, then claude. What you install stays.",
            )
        }
        else LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp), list, reverseLayout = true, verticalArrangement = Arrangement.Top) {
            problem?.let { item("problem") { Notice(it, Modifier.padding(vertical = 8.dp), onDismiss = { problem = null }) } }
            blocks.asReversed().forEach { b -> ran("${term.tab}", term, b, b === live, seen, { filled.value(it) }) { end() } }
        }
    }

    fun page(up: Boolean) { scope.launch { list.animateScrollBy(list.layoutInfo.viewportSize.height * if (up) 0.9f else -0.9f) } }
    Typing(term, live, whole, phone, focus, filled, seen, ::end, ::page) { if (tabs.all.size > 1) close(term) else onClose() }
}

/**
 * A finger, or the wheel, over a program that has the whole screen. What the drawer covers of that screen is moved
 * into view first; the rest of the way goes to [turn], for the program to scroll what it shows, in whole lines,
 * and so does what the finger threw.
 */
private class Pan(private val line: Float, private val turn: (Int, Offset) -> Unit) : NestedScrollConnection {
    private var at = Offset.Zero
    private var left = 0f

    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
        left -= available.y // down the text is more than 0
        val lines = (left / line).toInt()
        if (lines != 0) { left -= lines * line; turn(lines, at) }
        return Offset(0f, available.y)
    }

    /** Where it is. [notches]: a notch of a mouse's wheel is one turn, for the program to decide how far that goes. */
    suspend fun follow(scope: PointerInputScope, notches: () -> Boolean) = scope.awaitPointerEventScope {
        while (true) {
            val e = awaitPointerEvent(PointerEventPass.Initial)
            val c = e.changes.firstOrNull() ?: continue
            at = c.position
            if (e.type == PointerEventType.Press) left = 0f
            if (e.type == PointerEventType.Scroll && c.scrollDelta.y != 0f && notches()) { c.consume(); turn(if (c.scrollDelta.y > 0) 1 else -1, at) }
        }
    }
}

/** One terminal's name in the bar: what runs in it, or the folder it is in. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun Tab(o: Terminal, on: Boolean, many: Boolean, seen: Int, onShow: () -> Unit, onClose: () -> Unit) {
    val at = remember { androidx.compose.foundation.relocation.BringIntoViewRequester() }
    LaunchedEffect(on, o.live) { if (on && many) { delay(50); at.bringIntoView() } }
    val name = seen.let { tabName(o) }
    val line = t.fg
    val said = many || o.live != null || name != "~"
    Row(Modifier.bringIntoViewRequester(at).then(if (on && many) Modifier.drawBehind { drawLine(line, Offset(8.dp.toPx(), size.height - 6.dp.toPx()), Offset(size.width - 8.dp.toPx(), size.height - 6.dp.toPx()), 1.dp.toPx()) } else Modifier), verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier.heightIn(min = 44.dp).widthIn(min = 44.dp, max = 160.dp).clip(CutMd).selectable(on, role = Role.Tab, onClick = onShow).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        ) {
            if (o.live != null) Arc(t.run, 14.dp)
            Text(if (said) name else "Terminal", style = if (said) MONO else Type.sm, color = if (on) t.fg else t.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (on && many) Box(Modifier.heightIn(min = 44.dp).widthIn(min = 36.dp).clip(CutMd).chargeClick(onClick = onClose).semantics { contentDescription = "Close $name" }, contentAlignment = Alignment.Center) { BjIcon(Icons.X, tint = t.muted, size = 14.dp) }
    }
}

@Composable
private fun Size(tall: Boolean, onTall: () -> Unit) = Box(Modifier.size(44.dp).clip(CutLg).chargeClick(onClick = onTall).semantics { contentDescription = if (tall) "Make the terminal shorter" else "Make the terminal taller" }, contentAlignment = Alignment.Center) {
    BjIcon(Icons.Chevron, Modifier.rotate(if (tall) 90f else -90f), tint = t.muted, size = 16.dp)
}

@Composable
private fun BarText(text: String, label: String, onClick: () -> Unit) {
    Box(Modifier.heightIn(min = 44.dp).clip(CutMd).chargeClick(onClick = onClick).semantics { contentDescription = label }.padding(horizontal = 8.dp), contentAlignment = Alignment.Center) {
        Text(text, style = Type.sm.copy(fontSize = 13.sp), color = t.muted, maxLines = 1)
    }
}

@Composable
private fun Choice(text: String, onClick: () -> Unit) = DropdownMenuItem(text = { Text(text, style = Type.sm, color = t.fg) }, onClick = onClick)

private fun firstWord(command: String) = commandShown(command).trim().substringBefore('\n').take(60)

/** One command, from its end up (the list is laid out from the bottom): what it printed, then what was typed and how it went. */
private fun LazyListScope.ran(tab: String, term: Terminal, b: Ran, live: Boolean, seen: Int, onPick: (String) -> Unit, onAgain: () -> Unit) {
    val lines = b.screen.show(live)
    if (!b.problem.isNullOrEmpty() || longWhy(b) != null) item("$tab ${b.key} why") { Text(longWhy(b) ?: b.problem.orEmpty(), style = Type.sm, color = t.fail) }
    if (b.done?.why == RESTARTED) item("$tab ${b.key} restarted") { Muted("The cloud computer restarted, so this ended. Your files are kept.", style = Type.sm) }
    for (from in (0 until lines.size step PIECE).reversed()) item("$tab ${b.key} $from") {
        SelectionContainer { Text(dressed(lines.subList(from, minOf(from + PIECE, lines.size)), t, onPick.takeIf { live }), Modifier.fillMaxWidth(), style = MONO, color = t.fg.copy(alpha = 0.86f)) }
    }
    item("$tab ${b.key}") { Asked(term, b, live, lines.isNotEmpty(), seen, onAgain) }
}

@Composable
private fun Asked(term: Terminal, b: Ran, live: Boolean, printed: Boolean, @Suppress("UNUSED_PARAMETER") seen: Int, onAgain: () -> Unit) {
    val clipboard = LocalClipboardManager.current
    var open by remember { mutableStateOf(false) }
    val failed = !b.going && (b.done?.let { it.exit != 0 && it.why != RESTARTED } ?: !b.problem.isNullOrEmpty())
    Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Row(Modifier.fillMaxWidth().plainClick(enabled = !b.going) { open = !open }, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("❯", style = MONO, color = if (b.going) t.run else if (failed) t.fail else if (b.done?.why == RESTARTED) t.faint else t.ok)
            Text(commandShown(b.command), Modifier.weight(1f), style = MONO, color = t.fg)
            if (b.going) Arc(t.run, 14.dp, Modifier.padding(top = 3.dp))
            else ending(b).takeIf { it.isNotEmpty() }?.let { Text(it, Modifier.padding(top = 2.dp), style = Type.xs, color = if (failed) t.fail else t.faint) }
        }
        if (b.going && !live && b.job != null) Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            if (b.open) TextBtn("Open", { term.returnTo(b) }, style = Type.xs)
            TextBtn("Stop", { term.stop(b) }, style = Type.xs)
        }
        if (open && !b.going) Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            if (printed) TextBtn("Copy output", { clipboard.setText(AnnotatedString(b.screen.text())); open = false }, style = Type.xs)
            TextBtn("Copy command", { clipboard.setText(AnnotatedString(b.command)); open = false }, style = Type.xs)
            TextBtn("Run again", { open = false; term.run(b.command); onAgain() }, style = Type.xs)
        }
        if (b.cut) Text("The start of this isn’t kept.", style = Type.xs, color = t.faint)
    }
}

/** Why something ended that was on a machine that is no more. */
private const val RESTARTED = "restarted"

/** Words of the machine's own about why it ended, too long for the end of a line. */
private fun longWhy(b: Ran) = b.done?.why?.takeIf { ' ' in it }

/** How it ended, in a word: nothing for a quick one that worked. */
private fun ending(b: Ran): String {
    val d = b.done ?: return if (b.problem.isNullOrEmpty()) "Not run" else ""
    val time = if (d.seconds < 1) "" else if (d.seconds < 60) "%.1f s".format(java.util.Locale.ROOT, d.seconds) else "${(d.seconds / 60).toInt()} min ${(d.seconds % 60).toInt()} s"
    val how = if (d.why == "stopped" || d.exit == 130) "stopped" else when (d.why) { "" -> d.exit?.takeIf { it != 0 }?.let { "exit $it" }.orEmpty(); "limit" -> "out of time"; "output" -> "too much output"; RESTARTED -> "ended"; else -> if (longWhy(b) != null) "failed" else d.why }
    return listOf(how, time).filter { it.isNotEmpty() }.joinToString(" · ")
}

/** Output in its colours, its links to be opened. */
private fun dressed(lines: List<List<TextRun>>, t: Tokens, onPick: ((String) -> Unit)?): AnnotatedString = buildAnnotatedString {
    lines.forEachIndexed { i, l -> if (i > 0) append('\n'); append(dressed(l, t, onPick)) }
}
@JvmName("dressedLine")
private fun dressed(line: List<TextRun>, t: Tokens, onPick: ((String) -> Unit)? = null): AnnotatedString = buildAnnotatedString {
    for (r in line) withStyle(r.style.span(t, r.text)) {
        val url = r.style.link
        if (url != null) withLink(LinkAnnotation.Url(reachable(url), TextLinkStyles(SpanStyle(textDecoration = TextDecoration.Underline)))) { append(signs(r.text)) }
        // Words the program underlined are there to be used (a command to give it): a tap puts them in the line being typed.
        else if (onPick != null && r.style.underline && r.text.isNotBlank()) withLink(LinkAnnotation.Clickable("pick", linkInteractionListener = { onPick(r.text.trim()) })) { append(signs(r.text)) }
        else append(signs(r.text))
    }
}

/** The sixteen colours are the app's own, the rest as every terminal has them. */
private fun colour(c: Int, t: Tokens): Color = when {
    c >= 0x1000000 -> Color(0xFF000000 or (c - 0x1000000).toLong())
    c < 16 -> t.terminal[c]
    c >= 232 -> (8 + (c - 232) * 10).let { Color(it, it, it) }
    else -> Color(step((c - 16) / 36), step((c - 16) / 6 % 6), step((c - 16) % 6))
}
private fun step(v: Int) = if (v == 0) 0 else 55 + v * 40
private fun TextLook.span(t: Tokens, text: String): SpanStyle {
    // Bold in the eight plain colours is the bright one, as terminals have always shown it.
    val front = fg?.let { colour(if (bold && it < 8) it + 8 else it, t) }
    // A program that paints its ground black means the terminal's own.
    val back = bg?.takeIf { it != 0 }?.let { colour(it, t) }
    val ground = if (inverse) front ?: t.fg else back
    val ink = (if (inverse) back ?: t.shell else front ?: if (back != null) t.fg else null)?.let { c ->
        if (drawn(text)) c else legible(c.toArgb() and 0xffffff, (ground ?: t.shell).toArgb() and 0xffffff).let { if (it == c.toArgb() and 0xffffff) c else Color(0xFF000000 or it.toLong()) }
    } ?: Color.Unspecified
    return SpanStyle(
        color = if (dim && ink != Color.Unspecified) ink.copy(alpha = 0.65f) else if (dim) t.faint else ink,
        background = ground ?: Color.Unspecified,
        fontWeight = if (bold) FontWeight.Medium else null, fontStyle = if (italic) FontStyle.Italic else null,
        textDecoration = listOfNotNull(TextDecoration.Underline.takeIf { underline }, TextDecoration.LineThrough.takeIf { strike }).takeIf { it.isNotEmpty() }?.let(TextDecoration::combine),
    )
}

/** TerminalKept in the field while each key goes to the program, so the keyboard's backspace has something to take away. */

/** Where it is typed: a new command, a line to the program that is on, or each key as pressed when it has the whole screen. */
@Composable
private fun Typing(term: Terminal, live: Ran?, whole: Boolean, phone: Boolean, focus: FocusRequester, /** How words from the screen get into the line. */ filled: MutableState<(String) -> Unit>, seen: Int, onSend: () -> Unit, onPage: (Boolean) -> Unit, onExit: () -> Unit) {
    // What is typed and not sent stays with its tab.
    val drafts = remember { HashMap<Terminal, MutableState<TextFieldValue>>() }
    val draft = drafts.getOrPut(term) { mutableStateOf(TextFieldValue()) }
    var field by draft
    /** Keys of the row that are held: for the next key (tapped), or, true, until tapped again (tapped twice). */
    var mods by remember { mutableStateOf<Map<String, Boolean>>(emptyMap()) }
    var more by remember { mutableStateOf(false) }
    val lastMod = remember { arrayOf<Pair<String, Long>?>(null) }
    /** What Ctrl W, U and K took out, for Ctrl Y. */
    val cutOut = remember { arrayOf("") }
    fun withHeld(k: KeyPress) = k.copy(ctrl = k.ctrl || "ctrl" in mods, alt = k.alt || "alt" in mods, shift = k.shift || "shift" in mods)
    fun letGo() { lastMod[0] = null; if (mods.containsValue(false)) mods = mods.filterValues { it } }
    val context = LocalContext.current
    var options by remember(term) { mutableStateOf<List<String>>(emptyList()) }
    /** Going back through what was given before: the place in it, and what had been typed. */
    var past by remember(term) { mutableStateOf<Pair<Int, String>?>(null) }
    val scope = rememberCoroutineScope()
    // As it is now, also between two keys that come before this is drawn again.
    val line by remember(draft) { derivedStateOf { draft.value.text } }
    val secret = remember(seen, live) { asksSecret(live) }
    val signIn = remember(seen, live) { signInOf(live) }
    val app = live?.screen?.appKeys == true

    fun change(v: String, caret: Int = v.length) { field = TextFieldValue(v, TextRange(caret)); options = emptyList(); past = null }
    SideEffect { filled.value = { words -> change(if (line.isEmpty() || line.last().isWhitespace()) line + words else "$line $words"); runCatching { focus.requestFocus() } } }
    val ghost = if (live == null && line.isNotEmpty() && '\n' !in line && past == null) seen.let { term.history() }.firstOrNull { it.startsWith(line) && it != line && '\n' !in it }?.drop(line.length).orEmpty() else ""

    /** The address the browser ended on, to the program that waits for it. */
    var passing by remember(term) { mutableStateOf(false) }
    var refused by remember(term, live) { mutableStateOf<String?>(null) }
    suspend fun pass(address: String): String? {
        passing = true; refused = null
        return try { term.handBack(address) } finally { passing = false }.also { refused = it }
    }
    fun passOn(address: String) { scope.launch { pass(address) } }
    // The browser is on this phone, so its return is heard here and passed on to the cloud.
    if (!phone && signIn != null) LaunchedEffect(term, live, signIn.page) {
        catchReturn(signIn.port) { withContext(Dispatchers.Main) {
            // Signed in: its last page has a moment to say so, then the terminal is back.
            pass(it).also { no -> if (no == null) scope.launch { delay(1_500); PageOver.close(context) } }
        } }
    }

    fun submit() {
        if (isHandBack(line)) { passOn(line); return change("") }
        if (live != null) {
            // Several lines go as one, to a program that can tell.
            if ('\n' in line) { term.paste(line); term.type("\r") } else term.type(line + "\r")
            change("")
            return onSend()
        }
        val command = line.trim()
        if (command.isEmpty()) return
        if (unfinished(line)) return change(line + "\n")
        change("")
        onSend()
        when (command) { "clear" -> term.clear(); "exit" -> onExit(); else -> term.run(command) }
    }
    /** An earlier command that goes on from what is typed (or, [within], has it anywhere). */
    fun earlier(step: Int, within: Boolean = false) {
        val typed = past?.second ?: line
        val all = term.history().filter { if (within) typed in it else it.startsWith(typed) }
        val at = (past?.first ?: -1) + step
        if (at >= all.size || at < -1) return
        val v = if (at < 0) typed else all[at]
        field = TextFieldValue(v, TextRange(v.length))
        past = if (at < 0) null else at to typed
    }
    fun complete() {
        if (line.isBlank()) return
        val was = line
        scope.launch {
            val (now, more) = try { term.complete(was) } catch (e: CancellationException) { throw e } catch (_: Exception) { return@launch }
            if (field.text != was) return@launch
            change(now)
            options = more
        }
    }
    /** Moves in the line, or changes it, as bash does. */
    fun edit(k: KeyPress): Boolean {
        val e = edited(line, field.selection.min, field.selection.max, k, cutOut[0]) ?: return false
        e.cut?.takeIf { it.isNotEmpty() }?.let { cutOut[0] = it }
        if (e.line != line) change(e.line, e.at) else field = field.copy(selection = TextRange(e.at))
        return true
    }
    /** A page up or down in what is written here. */
    fun page(name: String): Boolean { if (name != "PageUp" && name != "PageDown") return false; onPage(name == "PageUp"); return true }
    /** A key that means something; false: it is only text. */
    fun key(k: KeyPress): Boolean {
        val name = if (k.ctrl) k.key.lowercase() else ""
        if (live != null) {
            val own = !whole && line.isNotEmpty() && !k.ctrl && !k.alt && k.key in listOf("ArrowLeft", "ArrowRight", "Home", "End", "Backspace", "Delete")
            if (own || (!whole && name == "v")) return false
            // Shift and Enter: another line in what is being written here.
            if (!whole && k.key == "Enter") { if (k.shift) return false; submit(); return true }
            if (!whole && k.shift && page(k.key)) return true
            val bytes = keyBytes(k, app) ?: return false
            // What was typed so far goes first, so the program can complete it, or go back in it.
            term.type((if (whole) "" else line) + bytes)
            if (whole) field = EMPTY
            if (!whole && line.isNotEmpty()) change("")
            onSend()
            return true
        }
        val from = field.selection.min
        val to = field.selection.max
        when {
            k.key == "Enter" && !k.shift -> submit()
            k.key == "Tab" && !k.shift -> complete()
            name == "c" -> change("")
            name == "l" -> term.clear()
            name == "r" -> earlier(1, true)
            name == "p" -> earlier(1)
            name == "n" -> earlier(-1)
            name == "d" && line.isEmpty() -> onExit()
            name == "j" || name == "m" -> submit()
            page(k.key) -> Unit
            k.key == "ArrowUp" && '\n' !in line.substring(0, from) -> earlier(1)
            k.key == "ArrowDown" && '\n' !in line.substring(to) -> earlier(-1)
            (k.key == "ArrowRight" || k.key == "End" || name == "e") && ghost.isNotEmpty() && to == line.length -> change(line + ghost)
            k.key == "Escape" -> options = emptyList()
            // The plain ones are the field's own to do.
            else -> return (k.ctrl || k.alt) && edit(k)
        }
        return true
    }
    /** From the row of keys: the same as pressed, or put in where the cursor is. */
    fun press(k: String) {
        if (k == "more") { more = !more; return }
        if (k in HOLDS) {
            val now = System.nanoTime() / 1_000_000
            val twice = lastMod[0]?.let { it.first == k && now - it.second < 400 } == true
            lastMod[0] = k to now
            mods = if (twice) mods + (k to true) else if (k in mods) mods - k else mods + (k to false)
            return
        }
        val held = withHeld(NAMED[k] ?: KeyPress(k))
        letGo()
        if (k in NAMED) { if (!key(held)) edit(held); return }
        if ((held.ctrl || held.alt) && key(held)) return
        if (whole) { field = EMPTY; return term.type(k) }
        val from = field.selection.min
        change(line.replaceRange(from, field.selection.max, k), from + k.length)
    }

    // What a key does goes with what is on the screen now; the keys themselves stay as they are.
    val pressing = remember { arrayOf<(String) -> Unit>({}) }
    SideEffect { pressing[0] = ::press }
    val onKey = remember { { k: String -> pressing[0](k) } }
    LaunchedEffect(whole, term) { field = if (whole) EMPTY else if (HELD in field.text) TextFieldValue() else field }

    val browser = LocalUriHandler.current
    val served = remember(seen, term, phone, live) { if (phone) servedAt(term.blocks) else null }
    val asker = live ?: term.blocks.lastOrNull()
    // Asked for by what the user has just typed or run: it opens by itself. Later, its row waits to be tapped.
    LaunchedEffect(asker?.toOpen) { asker?.toOpen?.let { if (runCatching { browser.openUri(reachable(it)) }.isSuccess) term.opened(asker) } }
    if (remember(seen, live) { live?.away == true }) Row(Modifier.fillMaxWidth().topLine(t.line).padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Arc(size = 14.dp)
        Muted("No connection. The program is still running. Reconnecting…", Modifier.weight(1f), Type.sm)
    }
    val asked = signIn?.page ?: asker?.screen?.asked
    if (asked != null) asked.let { url ->
        Row(Modifier.fillMaxWidth().topLine(t.line).padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Muted("${if (signIn != null) "Sign in at" else "It asks you to open"} ${url.split('/')[2]}", Modifier.weight(1f), Type.sm)
            Box(Modifier.heightIn(min = 48.dp).plainClick { runCatching { browser.openUri(reachable(url)) }; asker?.let(term::opened) }.padding(horizontal = 8.dp), contentAlignment = Alignment.Center) {
                Text("Open page", style = Type.sm.copy(textDecoration = TextDecoration.Underline), color = t.fg)
            }
        }
    }
    else if (served != null && !whole) Row(Modifier.fillMaxWidth().topLine(t.line).padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("Running at ${served.split('/')[2]}", Modifier.weight(1f), style = Type.sm, color = t.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Box(Modifier.heightIn(min = 48.dp).plainClick { runCatching { browser.openUri(served) } }.padding(horizontal = 8.dp), contentAlignment = Alignment.Center) {
            Text("Open page", style = Type.sm.copy(textDecoration = TextDecoration.Underline), color = t.fg)
        }
    }
    if (signIn != null && !phone) {
        val clipboard = LocalClipboardManager.current
        Row(Modifier.fillMaxWidth().topLine(t.line).padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Muted("The sign-in finishes here by itself. If it doesn’t, copy the last page’s address.", Modifier.weight(1f).padding(vertical = 8.dp), Type.sm)
            Box(Modifier.heightIn(min = 48.dp).widthIn(min = 56.dp).plainClick {
                val copied = clipboard.getText()?.text.orEmpty()
                if (passing) Unit else if (isHandBack(copied)) passOn(copied) else refused = "Copy the whole address. It starts with http://127.0.0.1:${signIn.port} or http://localhost:${signIn.port}."
            }.padding(horizontal = 8.dp), contentAlignment = Alignment.Center) {
                if (passing) Arc() else Text("Paste", style = Type.sm.copy(textDecoration = TextDecoration.Underline), color = t.fg)
            }
            Box(Modifier.size(44.dp).plainClick { term.leaveSignIn() }.semantics { contentDescription = "Put this away" }, contentAlignment = Alignment.Center) { BjIcon(Icons.X, tint = t.muted, size = 14.dp) }
        }
    }
    refused?.let { Text(it, Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = Type.sm, color = t.fail) }
    if (options.isNotEmpty()) Row(Modifier.fillMaxWidth().topLine(t.line).horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp)) {
        options.forEach { o ->
            val shown = o.removeSuffix("/").substringAfterLast('/') + if (o.endsWith("/")) "/" else ""
            Box(Modifier.heightIn(min = 40.dp).plainClick { change(line.replace(Regex("(?:\\\\.|[^\\s;|&()<>])*$"), "") + o + if (o.endsWith("/")) "" else " ") }.padding(horizontal = 8.dp), contentAlignment = Alignment.Center) { Text(shown, style = MONO, color = t.muted) }
        }
    }
    // The field is the same one throughout, so the keyboard stays up as programs open and end.
    Row(
        if (whole) Modifier.size(1.dp).alpha(0f) else Modifier.fillMaxWidth().topLine(if (live != null) t.run.copy(alpha = 0.5f) else t.line).padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val type = MONO.copy(fontSize = 15.sp)
        if (!whole) {
            val folder = folderName(term.cwd)
            if (live == null && folder.isNotEmpty() && folder != "~") Text(folder, Modifier.widthIn(max = 130.dp), style = type, color = t.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(if (live != null) "›" else "❯", style = type, color = if (live != null) t.run else t.fg)
        }
        BasicTextField(
            field,
            { typed ->
                // One pressed as a program with the whole screen ended still has what was held for it.
                val v = if (whole || HELD !in typed.text) typed else typed.text.replace(HELD, "").let { TextFieldValue(it, TextRange(it.length)) }
                if (whole) {
                    // Each letter goes to the program as it comes; the field keeps them, for what the keyboard corrects.
                    val (back, text) = retyped(field.text, v.text)
                    val one = if (back.isEmpty() && text.length == 1) withHeld(KeyPress(if (text == "\r") "Enter" else text)) else null
                    val code = one?.let { keyBytes(it, app) ?: if (it.shift) text.uppercase() else null }
                    if (text.isNotEmpty()) letGo()
                    if (isHandBack(text)) passOn(text)
                    else if (code != null) term.type(code)
                    else if (back.isEmpty() && text.length > 1) term.paste(text)
                    else if (back.isNotEmpty() || text.isNotEmpty()) term.type(back + text)
                    field = if (code != null || '\r' in text || isHandBack(text)) EMPTY else if (v.text.startsWith(HELD)) v else TextFieldValue(HELD + v.text.replace(HELD, "")).let { it.copy(selection = TextRange(it.text.length)) }
                } else if (mods.isNotEmpty() && v.text.length == line.length + 1) {
                    val at = (v.selection.min - 1).coerceAtLeast(0)
                    val k = withHeld(KeyPress(v.text[at].toString()))
                    letGo()
                    if (k.ctrl || k.alt) key(k) else change(v.text.replaceRange(at, at + 1, k.key.uppercase()), v.selection.min)
                } else if (v.text != line) {
                    field = v; options = emptyList(); past = null
                    if (isHandBack(v.text)) { passOn(v.text); change("") }
                } else field = v
            },
            Modifier.weight(1f).focusRequester(focus).semantics { contentDescription = if (live != null) "Type to ${firstWord(live.command)}" else "Command" }
                .onPreviewKeyEvent { e -> if (e.type != KeyEventType.KeyDown || e.isMetaPressed) false else pressed(e)?.let { k -> key(withHeld(k)).also { letGo() } } ?: false },
            textStyle = type.copy(color = t.fg), cursorBrush = SolidColor(t.run), maxLines = 6,
            visualTransformation = if (secret && !whole) PasswordVisualTransformation() else VisualTransformation.None,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = KeyboardType.Ascii, imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(onSend = {
                val k = withHeld(KeyPress("Enter"))
                letGo()
                if (!key(k)) field.selection.let { change(line.replaceRange(it.min, it.max, "\n"), it.min + 1) }
            }),
            decorationBox = { inner ->
                if (ghost.isNotEmpty()) Text(buildAnnotatedString { withStyle(SpanStyle(color = Color.Transparent)) { append(line) }; append(ghost) }, style = type, color = t.faint, maxLines = 1)
                inner()
            },
        )
    }
    if (more) Row(Modifier.fillMaxWidth().topLine(t.line).horizontalScroll(rememberScrollState())) {
        MORE.forEach { k -> KeyCap(k, Modifier.widthIn(min = 44.dp).padding(horizontal = 10.dp), large = true, onPress = onKey) }
    }
    Column(Modifier.fillMaxWidth().topLine(t.line)) {
        KEYS.forEach { row -> Row(Modifier.fillMaxWidth()) { row.forEach { k -> KeyCap(k, Modifier.weight(1f), on = if (k == "more") more else if (k in HOLDS) k in mods else null, stays = mods[k] == true, onPress = onKey) } } }
    }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
}

/** One key of the row. Held down, an arrow goes on; [stays]: held for more than the next key. */
@Composable
private fun KeyCap(k: String, modifier: Modifier, on: Boolean? = null, stays: Boolean = false, large: Boolean = false, onPress: (String) -> Unit) {
    val touch = remember { MutableInteractionSource() }
    val down by touch.collectIsPressedAsState()
    val went = remember { booleanArrayOf(false) }
    LaunchedEffect(down) {
        went[0] = false
        if (down && k in REPEATS) { delay(420); while (true) { went[0] = true; onPress(k); delay(70) } }
    }
    val ink = if (on == true) t.bg else if (down) t.fg else t.muted
    Box(
        Modifier.background(if (on == true) t.fg else if (down) t.tint else Color.Transparent)
            .clickable(touch, null, role = Role.Button) { if (!went[0]) onPress(k) }
            .semantics { contentDescription = SPOKEN[k] ?: k; if (on != null) toggleableState = ToggleableState(on) }
            .then(modifier).height(40.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            if (k == "more") "•••" else k, softWrap = false, maxLines = 1, color = ink,
            style = MONO.copy(fontSize = if (k in "↑↓←→") 17.sp else if (large) 15.sp else 13.sp, textDecoration = if (stays) TextDecoration.Underline else null),
        )
    }
}

/** A key of a real keyboard (or one the phone's sends as such) by the name the terminal knows; null when it is only text. */
private fun pressed(e: KeyEvent): KeyPress? {
    val n = e.nativeKeyEvent
    val name = when (n.keyCode) {
        AndroidKey.KEYCODE_ENTER, AndroidKey.KEYCODE_NUMPAD_ENTER -> "Enter"
        AndroidKey.KEYCODE_TAB -> "Tab"
        AndroidKey.KEYCODE_ESCAPE -> "Escape"
        AndroidKey.KEYCODE_DEL -> "Backspace"
        AndroidKey.KEYCODE_FORWARD_DEL -> "Delete"
        AndroidKey.KEYCODE_INSERT -> "Insert"
        AndroidKey.KEYCODE_DPAD_UP -> "ArrowUp"
        AndroidKey.KEYCODE_DPAD_DOWN -> "ArrowDown"
        AndroidKey.KEYCODE_DPAD_LEFT -> "ArrowLeft"
        AndroidKey.KEYCODE_DPAD_RIGHT -> "ArrowRight"
        AndroidKey.KEYCODE_MOVE_HOME -> "Home"
        AndroidKey.KEYCODE_MOVE_END -> "End"
        AndroidKey.KEYCODE_PAGE_UP -> "PageUp"
        AndroidKey.KEYCODE_PAGE_DOWN -> "PageDown"
        in AndroidKey.KEYCODE_F1..AndroidKey.KEYCODE_F12 -> "F${n.keyCode - AndroidKey.KEYCODE_F1 + 1}"
        else -> n.getUnicodeChar(n.metaState and (AndroidKey.META_CTRL_MASK or AndroidKey.META_ALT_MASK).inv()).takeIf { it > 0 && (e.isCtrlPressed || e.isAltPressed) }?.toChar()?.toString() ?: return null
    }
    return KeyPress(name, e.isCtrlPressed, e.isAltPressed, e.isShiftPressed)
}

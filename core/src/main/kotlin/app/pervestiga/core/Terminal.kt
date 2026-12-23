package app.pervestiga.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

// The note's terminals: the commands of each one's lasting shell, each with its screen, and what is typed to
// the ones still going. The first is the Assistant's too. The web's lib/run/terminal.ts is the same; what it
// shows: ui/Terminal.kt.

class Ran internal constructor(
    val key: Int,
    /** Its number on the machine; null until it has started. */
    job: String?,
    val command: String,
    val screen: Screen,
    /** Read up to here, in bytes. */
    at: Long = 0,
    /** Earlier output is not here any more. */
    val cut: Boolean = false,
    /** It runs in a terminal, so it can be typed to. */
    val open: Boolean = true,
    done: JobEnd? = null,
) {
    var job = job; internal set
    var at = at; internal set
    var done = done; internal set
    /** It never started, or can't be followed: why. */
    var problem: String? = null; internal set
    /** The sign-in page whose return was passed on to it, or that was put away, so it isn't asked for again. */
    internal var signedIn: String? = null
    /** The page it asked to have opened, once its screen showed a link to the same place too: the sign-in is over when that goes. */
    internal var beside: String? = null
    /** There is no connection to it for now; it goes on, and is found again. */
    var away = false; internal set
    /** Only the end of what it drew is here: it is asked to draw its screen again. */
    internal var stale = false
    /** A page it asks for right after the user typed or ran something: opened for them, once. */
    var toOpen: String? = null; internal set
    /** Still going, or about to. */
    val going get() = done == null && problem == null
}

/** Everything here is called on one thread, [scope]'s; what runs goes on when the scope ends. [words]: an error as it is said. */
class Terminal(private val machine: Machine, private val scope: CoroutineScope, size: Tty = Tty(80, 24), val tab: Int = 1, private val onChange: () -> Unit = {}, private val words: (Throwable) -> String = { it.message ?: "The machine didn’t answer." }) {
    var blocks: List<Ran> = emptyList(); private set
    var cwd = ""; private set
    /** The program being typed to; null: the next line is a new command. */
    var live: Ran? = null; private set
    private val changes = MutableStateFlow(0)
    /** Goes up with every change, for whoever draws it. */
    val version: StateFlow<Int> = changes
    private var size = size
    private var next = 1
    /** Commands start one after another, as in any shell. */
    private var line: Job? = null
    /** Commands put away: going back through them still finds them. */
    private val past = mutableListOf<String>()
    private val keys = HashMap<String, StringBuilder>()
    private val sending = HashSet<String>()
    private val following = HashMap<Ran, Job>()
    private var starting = 0
    private var settling: Job? = null
    /** When the user last typed or ran something here. */
    private var given = 0L

    private fun changed() { changes.value++; onChange() }

    /** The shell as it stands on the machine: what ran before, or was run by the Assistant, shows too. */
    suspend fun look() = took(machine.jobs())

    fun took(now: TerminalNow) {
        // A machine that slept starts again in the note's folder.
        if (now.cwd.isNotEmpty() || now.asleep) cwd = now.cwd
        val all = blocks.toMutableList()
        var after = 0
        for (j in now.jobs) {
            if (PASS_ON in j.command) continue
            val known = all.indexOfFirst { it.job == j.job && it.command == j.command }
            if (known >= 0) {
                after = known + 1
                val b = all[known]
                // Lost sight of, not ended: it is there to be read on from.
                if (b.problem != null && b.done == null) {
                    b.problem = null
                    if (b.open && j.done == null && live == null) live = b
                }
                if (b.going) follow(b)
                continue
            }
            if (starting > 0) continue // one of these is the command just given
            val b = Ran(next++, j.job, j.command, screenOf(j.text, j.columns, j.lines), j.size, j.cut, j.columns != null, j.done)
            b.screen.replies = ""
            b.screen.copied = null // copied when it was printed
            if (b.done != null) b.screen.asked = null // a page from another time
            all.add(after++, b)
            if (b.going) {
                b.stale = j.cut && b.screen.whole
                scope.launch { fit(b) }
                if (b.open && live == null) live = b
                follow(b)
            }
        }
        blocks = all
        changed()
    }

    /** A command of the user's: after the one before it, unless that one was left running. */
    fun run(command: String): Ran {
        given = System.nanoTime()
        val b = Ran(next++, null, command, Screen(size.columns, size.lines))
        blocks = blocks + b
        val before = line
        line = scope.launch { before?.join(); start(b) }
        changed()
        return b
    }

    private suspend fun start(b: Ran) {
        if (b.problem != null) return // taken back while it waited
        starting++
        try {
            b.screen.resize(size.columns, size.lines)
            val r = machine.run(b.command, wait = 1.0, limit = MachineLimits.TERMINAL_S, tty = size, tab = tab)
            b.job = r.job
            blocks = blocks.filter { it === b || it.job != b.job || it.command != b.command }
            take(b, r)
        } catch (e: CancellationException) { throw e } catch (e: Exception) {
            b.problem = words(e)
        } finally { starting-- }
        changed()
        if (!b.going) return
        scope.launch { fit(b) } // it may have changed while this started
        live = b
        changed()
        follow(b).join()
    }

    private fun take(b: Ran, r: ShellOutput) {
        val asked = b.screen.asked
        b.screen.feed(r.text, r.done != null)
        if (b.screen.asked != null && b.screen.asked != asked && System.nanoTime() - given < 30_000_000_000L) b.toOpen = b.screen.asked
        b.at = r.at
        b.done = r.done
        val page = b.screen.page
        if (page != null && b.beside != page && returnsTo(page) != null && linksOf(b).any { sameHost(it, page) }) b.beside = page
        val back = b.screen.replies
        b.screen.replies = ""
        if (r.done == null) send(b, back)
        else {
            if (r.cwd.isNotEmpty()) cwd = r.cwd
            if (live === b) live = null
        }
    }

    private fun follow(b: Ran): Job = following[b]?.takeIf { it.isActive } ?: scope.launch {
        var missed = 0
        while (b.going) {
            try {
                take(b, machine.poll(b.job!!, b.at, 25.0))
                missed = 0
                b.away = false
            } catch (e: CancellationException) { throw e } catch (e: Unreached) {
                // Without a connection (the phone slept, a train went under) it is waited for, however long that takes.
                b.away = ++missed > 1
                changed()
                delay(minOf(missed * 800L, 4_000L))
            } catch (e: Exception) {
                if (++missed > 4 || e is FriendlyException) {
                    b.problem = words(e)
                    if (live === b) live = null
                } else delay(missed * 800L)
            }
            changed()
        }
        following.remove(b)
    }.also { if (it.isActive) following[b] = it }

    /**
     * A sign-in in the browser that ended on this computer's own address (http://localhost:…), which only a
     * program there can hear: the address is opened there, as the browser would, to its last page (some programs
     * wait for that one). What went wrong, in words; null when it was taken.
     */
    suspend fun handBack(address: String, b: Ran? = live): String? {
        val page = signInOf(b)?.page
        val at = b?.job?.substringAfter('@', "").orEmpty()
        val there = if (at.isEmpty()) "" else if (at == "gpu") "gpu " else "on $at "
        try {
            val r = machine.run("$there$PASS_ON '%{http_code}' -- '${address.trim().replace("'", "%27")}'", wait = 20.0, limit = 30, gpuOk = if (there.isEmpty()) null else true)
            val exit = r.done?.exit ?: 0
            if (exit == 7) return "The program is no longer waiting for this sign-in. Run it again."
            if (exit != 0 || REFUSED.containsMatchIn(r.text)) return "The program didn’t accept this address. Start the sign-in again."
        } catch (e: CancellationException) { throw e } catch (e: Exception) { return words(e) }
        if (page != null) b?.signedIn = page
        changed()
        return null
    }

    /** The user signed in another way, or won't: it isn't asked for any more. */
    fun leaveSignIn(b: Ran? = live) { signInOf(b)?.let { b?.signedIn = it.page }; changed() }

    /** Typed to the program that is being typed to, exactly as given. */
    fun type(text: String) { given = System.nanoTime(); live?.let { send(it, text) } }

    /** A finger went over the program's screen: [lines] turns of the wheel (up: less than 0) over a cell. */
    fun wheel(lines: Int, row: Int, column: Int) { live?.screen?.wheel(lines, row, column)?.let(::type) }
    fun click(row: Int, column: Int) { live?.screen?.click(row, column)?.let(::type) }

    /** Text put in at once: marked as pasted when the program asks for that. */
    fun paste(text: String) {
        val t = text.replace("\r\n", "\r").replace('\n', '\r')
        type(if (live?.screen?.marksPaste == true) "\u001b[200~$t\u001b[201~" else t)
    }

    /** In order, whatever is typed while the last of it is still on its way going together. */
    private fun send(b: Ran, text: String) {
        val job = b.job ?: return
        if (text.isEmpty()) return
        keys.getOrPut(job) { StringBuilder() }.append(text)
        if (!sending.add(job)) return
        scope.launch {
            try {
                while (true) {
                    val t = keys.remove(job)?.toString() ?: break
                    try { machine.type(job, t) } catch (e: CancellationException) { throw e } catch (_: Exception) {}
                }
            } finally { sending.remove(job) }
        }
    }

    /** The window is another size now: what runs in it is told, once it settles. */
    fun resize(columns: Int, lines: Int, light: Boolean = false) {
        if (sized && size == Tty(columns, lines, light)) return
        sized = true
        size = Tty(columns, lines, light)
        settling?.cancel()
        settling = scope.launch {
            delay(250)
            for (b in blocks) scope.launch { fit(b) }
            changed()
        }
    }
    /** Whether the window's size is known yet. */
    private var sized = false
    /** Tells a program the window's size when it has another; one that must draw again is told two, as only a change makes it. */
    private suspend fun fit(b: Ran) {
        val job = b.job ?: return
        if (!sized || !b.open || !b.going) return
        suspend fun tell(lines: Int) { try { machine.type(job, "\u001b[8;$lines;${size.columns}t") } catch (e: CancellationException) { throw e } catch (_: Exception) {} }
        if (b.stale) {
            b.stale = false
            tell(size.lines - 1)
            delay(300)
        } else if (b.screen.columns == size.columns && b.screen.lines == size.lines) return
        b.screen.resize(size.columns, size.lines)
        changed()
        tell(size.lines)
    }

    /** To another of the programs that are going. */
    fun returnTo(b: Ran) {
        if (b.going && b.open && b.job != null) live = b
        changed()
    }

    fun stop(b: Ran) {
        val job = b.job
        if (job == null) {
            // Not started yet: it never is.
            b.problem = ""
            return changed()
        }
        scope.launch {
            try { machine.stop(job) } catch (e: CancellationException) { throw e } catch (e: Exception) { b.problem = words(e) }
            changed()
        }
    }

    /** The text it gave is on the clipboard. */
    fun copied(b: Ran) { b.screen.copied = null; changed() }
    /** The page it asked for is open. */
    fun opened(b: Ran) { b.screen.asked = null; b.toOpen = null; changed() }

    /** What ended is put away, as `clear` does. */
    fun clear() {
        past += blocks.filter { !it.going && it.open }.map { it.command }
        blocks = blocks.filter { it.going }
        changed()
        scope.launch { try { machine.clear(tab) } catch (e: CancellationException) { throw e } catch (_: Exception) {} }
    }

    /** The commands given here, the latest first, each once. */
    fun history(): List<String> = (past + blocks.filter { it.open }.map { it.command }).reversed().distinct()

    /** Tab: the line with what could only follow filled in, and the choices when there are several. */
    suspend fun complete(line: String): Pair<String, List<String>> = machine.complete(line, tab).let { completed(line, it.word, it.options) }

    /** Stops looking; what runs goes on. */
    fun close() { following.values.toList().forEach { it.cancel() }; following.clear() }
}

/** The note's terminals: one tab each. */
class Terminals(private val machine: Machine, private val scope: CoroutineScope, private val words: (Throwable) -> String = { it.message ?: "The machine didn’t answer." }) {
    private val changes = MutableStateFlow(0)
    val version: StateFlow<Int> = changes
    private var size = Tty(80, 24)
    private val closing = HashSet<Int>()
    private var seen = false
    var all: List<Terminal> = emptyList(); private set
    /** The one shown. */
    var on: Terminal = add(1); private set

    private fun changed() { changes.value++ }
    private var sized = false
    private fun add(tab: Int) = Terminal(machine, scope, size, tab, ::changed, words).also { t -> all = (all + t).sortedBy { it.tab }; if (sized) t.resize(size.columns, size.lines, size.light) }

    suspend fun look() {
        val now = machine.jobs()
        fun of(tab: Int) = now.jobs.filter { it.tab == tab }
        for (o in now.tabs) if (o.tab !in closing && all.none { it.tab == o.tab }) add(o.tab)
        // The Assistant went to work in the one that was closed.
        if (1 !in closing && of(1).isNotEmpty() && all.none { it.tab == 1 }) add(1)
        for (t in all) t.took(now.copy(jobs = of(t.tab), cwd = if (t.tab == 1) now.cwd else now.tabs.firstOrNull { it.tab == t.tab }?.cwd.orEmpty()))
        if (!seen) {
            seen = true
            // It opens where the last command was given; a first one with nothing in it isn't shown next to others.
            val last = now.jobs.lastOrNull()?.tab ?: now.tabs.lastOrNull()?.tab ?: 1
            val first = all.first()
            if (now.tabs.isNotEmpty() && first.blocks.isEmpty() && last != 1 && folderName(first.cwd).let { it.isEmpty() || it == "~" }) all = all.drop(1)
            if (on.tab == 1) on = all.firstOrNull { it.tab == last } ?: all.first()
        }
        changed()
    }

    /** A new one, in the note's own folder. */
    fun open() {
        on = add((closing + all.map { it.tab }).max() + 1)
        changed()
    }
    fun show(t: Terminal) { on = t; changed() }

    /** What runs in it ends. There is always one left. */
    suspend fun close(t: Terminal) {
        if (all.size < 2 || t !in all) return
        val at = all.indexOf(t)
        all = all - t
        if (on === t) on = all[maxOf(0, at - 1)]
        t.close()
        closing += t.tab
        changed()
        try { machine.clear(t.tab, close = true) } finally { closing -= t.tab }
    }

    /** [light]: it is drawn on a light ground, which a program can ask. */
    fun resize(columns: Int, lines: Int, light: Boolean = false) {
        size = Tty(columns, lines, light)
        sized = true
        all.forEach { it.resize(columns, lines, light) }
    }
}

/** A terminal's name: what runs in it, or the folder it is in. */
fun tabName(t: Terminal): String = t.live?.let { commandShown(it.command).trim().substringBefore('\n').take(40) }
    ?: folderName(t.cwd).ifEmpty { "~" }.split("/").lastOrNull { it.isNotEmpty() } ?: "/"

internal fun completed(line: String, word: String, options: List<String>): Pair<String, List<String>> {
    if (options.isEmpty() || !line.endsWith(word)) return line to emptyList()
    val same = options.reduce { a, b -> a.commonPrefixWith(b) }
    val one = options.size == 1
    return line.dropLast(word.length) + (if (same.length >= word.length) same else word) + (if (one && !same.endsWith("/")) " " else "") to if (one) emptyList() else options
}

private val ARROWS = mapOf("ArrowUp" to "A", "ArrowDown" to "B", "ArrowRight" to "C", "ArrowLeft" to "D", "Home" to "H", "End" to "F")
private val NAMED = mapOf(
    "Enter" to "\r", "Tab" to "\t", "Escape" to "\u001b", "Backspace" to "\u007f",
)
private val NUMBERED = mapOf("Insert" to 2, "Delete" to 3, "PageUp" to 5, "PageDown" to 6, "F5" to 15, "F6" to 17, "F7" to 18, "F8" to 19, "F9" to 20, "F10" to 21, "F11" to 23, "F12" to 24)
private val FIRST_FOUR = mapOf("F1" to "P", "F2" to "Q", "F3" to "R", "F4" to "S")

/** A key pressed: the character it writes, or its name (the web's KeyboardEvent.key). */
data class KeyPress(val key: String, val ctrl: Boolean = false, val alt: Boolean = false, val shift: Boolean = false)

/** What a key press sends to a program in a terminal; null when it is only text. */
fun keyBytes(k: KeyPress, app: Boolean = false): String? {
    val held = 1 + (if (k.shift) 1 else 0) + (if (k.alt) 2 else 0) + (if (k.ctrl) 4 else 0)
    FIRST_FOUR[k.key]?.let { return if (held > 1) "\u001b[1;$held$it" else "\u001bO$it" }
    NUMBERED[k.key]?.let { return "\u001b[$it${if (held > 1) ";$held" else ""}~" }
    // A line of its own in what is being written, where Enter alone sends it: what programs take for that is Alt and Enter.
    if (k.key == "Enter" && k.shift) return "\u001b\r"
    if (k.key == "Enter" && k.ctrl) return if (k.alt) "\u001b\n" else "\n"
    if (k.key == "Backspace" && k.ctrl) return "\u0017"
    ARROWS[k.key]?.let { a ->
        return if (held > 1) "\u001b[1;$held$a" else "\u001b" + (if (app) "O" else "[") + a
    }
    NAMED[k.key]?.let { n -> return (if (k.alt) "\u001b" else "") + if (k.key == "Tab" && k.shift) "\u001b[Z" else n }
    if (k.key.length != 1) return null
    if (k.ctrl) {
        val c = k.key.uppercase()[0]
        return if (k.key == " " || k.key == "@") "\u0000" else if (c in '@'..'_') (c.code and 31).toChar().toString() else null
    }
    return if (k.alt) "\u001b${k.key}" else null
}

/** A line after a key: the line, where the cursor is, and what was cut (Ctrl Y puts it back). */
data class Edited(val line: String, val at: Int, val cut: String? = null)
private val WORD_BEFORE = Regex("[\\p{L}\\p{N}_]*[^\\p{L}\\p{N}_]*$")
private val WORD_AFTER = Regex("^[^\\p{L}\\p{N}_]*[\\p{L}\\p{N}_]*")
private val LAST_WORD = Regex("\\S+\\s*$")
/** What moves and changes a line as bash has it, besides letters; null: the key does nothing to it. */
fun edited(line: String, from: Int, to: Int, k: KeyPress, kept: String = ""): Edited? {
    val before = line.substring(0, from)
    val after = line.substring(to)
    val left by lazy { from - WORD_BEFORE.find(before)!!.value.length }
    val right by lazy { to + WORD_AFTER.find(after)!!.value.length }
    fun go(at: Int) = Edited(line, at.coerceIn(0, line.length))
    fun cut(a: Int, b: Int) = Edited(line.removeRange(a, b), a, line.substring(a, b))
    return when ((if (k.ctrl) "ctrl " else if (k.alt) "alt " else "") + if (k.key.length == 1) k.key.lowercase() else k.key) {
        "ctrl a", "Home" -> go(before.lastIndexOf('\n') + 1)
        "ctrl e", "End" -> go(to + after.indexOf('\n').let { if (it < 0) after.length else it })
        "ctrl b", "ArrowLeft" -> go(from - 1)
        "ctrl f", "ArrowRight" -> go(to + 1)
        "alt b", "alt ArrowLeft", "ctrl ArrowLeft" -> go(left)
        "alt f", "alt ArrowRight", "ctrl ArrowRight" -> go(right)
        "ctrl h", "Backspace" -> if (from < to) Edited(before + after, from) else Edited(before.dropLast(1) + after, (from - 1).coerceAtLeast(0))
        "ctrl d", "Delete" -> Edited(before + if (from < to) after else after.drop(1), from)
        "alt d", "ctrl Delete" -> cut(from, right)
        "alt Backspace", "ctrl Backspace" -> cut(left, to)
        "ctrl w" -> cut(before.replace(LAST_WORD, "").length, to)
        "ctrl u" -> cut(0, to)
        "ctrl k" -> cut(from, line.length)
        "ctrl y" -> Edited(before + kept + after, from + kept.length)
        else -> null
    }
}

private val SECRET = Regex("(?:pass(?:word|phrase|code)|token|secret|api key|pin)[^\\n:?]*[:?]\\s*$", RegexOption.IGNORE_CASE)
/** The program asks for something that shouldn't show while it is typed. */
fun asksSecret(b: Ran?) = b != null && SECRET.containsMatchIn(b.screen.text().takeLast(300))

private val BACK = Regex("https?://(?:localhost|127\\.0\\.0\\.1|\\[::1]):\\d+/\\S*[?&]\\S*")
/** The address a sign-in in the browser ended on, meant for a program on the machine. */
fun isHandBack(text: String) = BACK.matches(text.trim())
/** Opens an address on the machine, to where it leads. */
private const val PASS_ON = "curl -sSL --max-redirs 5 -m 25 -o /dev/null -w"
private val REFUSED = Regex("[45]\\d\\d\\s*$")
private val RETURNS = Regex("^https://.*(?:localhost|127\\.0\\.0\\.1)(?::|%3A)(\\d+)", RegexOption.IGNORE_CASE)
/** A sign-in's page, and the port on the machine that it ends at. */
data class SignIn(val page: String, val port: Int)
/**
 * The sign-in a program waits for that will end on such an address. The page is taken from the link, which
 * is whole even where the screen has no room for all of it, or else is the one the program asked to have opened:
 * what it then shows may be another way in, that ends with a code to paste.
 */
fun signInOf(b: Ran?): SignIn? {
    if (b == null || !b.going) return null
    val links = linksOf(b)
    val page = links.lastOrNull { returnsTo(it) != null }
        ?: b.screen.page?.takeIf { asked -> returnsTo(asked) != null && (b.beside != asked || links.any { sameHost(it, asked) }) } ?: return null
    return if (page == b.signedIn) null else SignIn(page, returnsTo(page)!!)
}
private fun returnsTo(page: String) = RETURNS.find(page)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it in 1..65535 }
private fun linksOf(b: Ran) = b.screen.show().takeLast(60).flatMap { l -> l.mapNotNull { it.style.link } }
private fun sameHost(a: String, b: String) = a.split('/').getOrNull(2) == b.split('/').getOrNull(2)

private val LOCAL = Regex("^https?://(?:localhost|127\\.0\\.0\\.1|0\\.0\\.0\\.0|\\[::1?])(?::\\d+)?(?:[/?#]|$)")
/** The page a program that goes on has on the computer it runs on: the last address of its own that it shows. */
fun servedAt(blocks: List<Ran>): String? = blocks.asReversed().firstNotNullOfOrNull { b -> if (b.going && !b.screen.whole) linksOf(b).lastOrNull(LOCAL::containsMatchIn)?.let(::reachable) else null }

private val EVERYWHERE = Regex("^(https?://)(?:0\\.0\\.0\\.0|\\[::])(?=[:/]|$)")
/** An address as a browser on the same computer opens it: a server that listens everywhere says so, and that is no place to go to. */
fun reachable(url: String) = EVERYWHERE.replace(url, "$1localhost")

/** A folder as said in few words: the note's own is nothing, then a folder in it, or its path. */
fun folderName(cwd: String): String = shortFolder(cwd).replace(Regex("^/lab/env/[^/]+/home"), "home").replace(Regex("^/root(?=/|$)"), "home")

private val HERE = Regex("<<-?\\s*(['\"]?)([A-Za-z_]\\w*)\\1")
/** The command goes on in another line: an open quote, a line that ends in \ or |, a here-document without its end. */
fun unfinished(command: String): Boolean {
    var quote = ' '
    val plain = StringBuilder()
    var i = 0
    while (i < command.length) {
        val c = command[i]
        if (c == '\\' && quote != '\'') {
            if (i + 1 == command.length) return true
            i++
            plain.append('x')
        } else if (quote != ' ') { if (c == quote) quote = ' ' }
        else if (c == '\'' || c == '"') quote = c
        else if (c == '#' && (plain.isEmpty() || plain.last().isWhitespace())) { while (i + 1 < command.length && command[i + 1] != '\n') i++ }
        else plain.append(c)
        i++
    }
    HERE.find(command)?.let { return !Regex("\\n\\s*${it.groupValues[2]}\\s*(\\n|$)").containsMatchIn(command) }
    return quote != ' ' || Regex("(\\||&&)\\s*$").containsMatchIn(plain)
}

/** One mark kept in the field a whole-screen program is typed in, so the keyboard's backspace always has something to take away. */
const val HELD = "\u200b"
/**
 * What a change of that field means to the program: what is taken back, then what is new. The keyboard changes
 * words it has already given (a correction, a suggestion, a swipe), so what went away is taken back first.
 */
fun retyped(was: String, now: String): Pair<String, String> {
    val (a, b) = listOf(was, now).map { it.replace(HELD, "").codePoints().toArray() }
    if (a.isEmpty() && b.isEmpty()) return (if (HELD in now) "" else "\u007f") to ""
    var same = 0
    while (same < a.size && same < b.size && a[same] == b[same]) same++
    return "\u007f".repeat(a.size - same) to String(b, same, b.size - same).replace(Regex("\r?\n"), "\r")
}

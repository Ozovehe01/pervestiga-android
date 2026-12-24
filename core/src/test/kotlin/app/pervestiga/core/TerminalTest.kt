package app.pervestiga.core

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** The same cases as the web's tests/terminal.test.ts. */
@OptIn(ExperimentalCoroutinesApi::class)
class TerminalTest {
    private class Fake : Machine {
        val asked = mutableListOf<String>()
        val polls = HashMap<String, CompletableDeferred<ShellOutput>>()
        private var n = 0
        var passed = ShellOutput("0")
        override suspend fun run(command: String, wait: Double, limit: Int?, mark: String?, tty: Tty?, tab: Int, gpuOk: Boolean?): ShellOutput {
            asked += if (tab == 1) "run $command" else "run $tab $command"
            val job = "${++n}"
            return if ("curl" in command) passed else if (command.startsWith("quick")) ShellOutput(job, "ok\r\n", 4, JobEnd(0, "", 0.1), "/work")
                else if (command.startsWith("cd ")) ShellOutput(job, "", 0, JobEnd(0, "", 0.1), "/work/${command.drop(3)}") else ShellOutput(job, "name? ", 6)
        }
        override suspend fun type(job: String, text: String) { asked += "type $job $text" }
        override suspend fun poll(job: String, at: Long, wait: Double, mark: String?) = CompletableDeferred<ShellOutput>().also { polls[job] = it }.await()
        override suspend fun stop(job: String) = ShellOutput(job).also { asked += "stop $job" }
        override suspend fun clear(tab: Int, close: Boolean) { asked += "clear $tab $close" }
        var now = TerminalNow(listOf(TerminalJob("90", "ls", "a  b\n", false, JobEnd(0, "", 1.0)), TerminalJob("91", "top", "", false, null, 4, 80, 24)), "/work/repo")
        override suspend fun jobs() = now
        override suspend fun read(path: String, line: Int?) = error("")
        override suspend fun write(path: String, text: String) = error("")
        override suspend fun edit(path: String, find: String, replace: String, all: Boolean) = error("")
        override suspend fun mark(label: String) = error("")
        override suspend fun undo(mark: String, only: List<String>) {}
        fun say(job: String, r: ShellOutput) = polls.getValue(job).complete(r)
    }
    private val f = Fake()
    private fun test(body: TestScope.(Terminal) -> Unit) = runTest { body(Terminal(f, backgroundScope, Tty(60, 20))) }

    @Test fun oneAfterAnother() = test { t ->
        val a = t.run("ask")
        val b = t.run("quick")
        runCurrent()
        assertSame(a, t.live); assertNull(b.job); assertEquals("name?", a.screen.text().trim())
        t.type("Ad"); t.type("a\r")
        runCurrent()
        assertEquals("type 1 Ada\r", f.asked.last())
        f.say("1", ShellOutput("1", "Ada\r\nhi\r\n", 20, JobEnd(0, "", 1.0), "/tmp"))
        runCurrent()
        assertNull(t.live); assertEquals("name? Ada\nhi", a.screen.text()); assertEquals(0, b.done?.exit); assertEquals("/work", t.cwd)
    }

    @Test fun aWholeScreenProgramIsScrolledAndTapped() = test { t ->
        val b = t.run("ask"); runCurrent()
        t.wheel(-3, 1, 1); runCurrent()
        assertTrue(f.asked.none { it.startsWith("type") }) // its own lines are scrolled by the app
        f.say("1", ShellOutput("1", "\u001b[?1049h\u001b[?1000h\u001b[?1006h\u001b]52;c;aGk=\u0007", 60)); runCurrent()
        t.wheel(-2, 1, 2); runCurrent()
        assertEquals("type 1 \u001b[<64;3;2M\u001b[<64;3;2M", f.asked.last())
        t.click(0, 4); runCurrent()
        assertEquals("type 1 \u001b[<0;5;1M\u001b[<0;5;1m", f.asked.last())
        assertEquals("hi", b.screen.copied)
        t.copied(b)
        assertNull(b.screen.copied)
    }

    @Test fun aWholeScreenProgramComesBackAsItWas() = test { t ->
        f.now = TerminalNow(listOf(TerminalJob("5", "codex", "\u001b[?1049hhalf", true, null, 90_000, 57, 20)), "/work")
        backgroundScope.launch { t.look() }; runCurrent()
        assertTrue(t.live!!.screen.whole); assertEquals(emptyList<String>(), f.asked)
        // Once the window's size is known, it is made to draw again.
        t.resize(48, 30); advanceTimeBy(700); runCurrent()
        assertEquals(listOf("type 5 \u001b[8;29;48t", "type 5 \u001b[8;30;48t"), f.asked)
        t.resize(48, 30); advanceTimeBy(700); runCurrent()
        assertEquals(2, f.asked.size)
    }

    @Test fun aPageAskedForAfterTheUserTypedOpens() = test { t ->
        val b = t.run("gh auth login"); runCurrent()
        t.type("\r"); runCurrent()
        f.say("1", ShellOutput("1", "\u001b]777;open;https://github.com/login/device\u0007", 60)); runCurrent()
        assertEquals("https://github.com/login/device", b.toOpen)
        t.opened(b)
        assertNull(b.toOpen); assertNull(b.screen.asked)
        // What an earlier one asked for doesn't open when the terminal is looked at again.
        f.now = TerminalNow(listOf(TerminalJob("5", "gh", "\u001b]777;open;https://a.co/\u0007", false, null, 60, 60, 20), TerminalJob("6", "open", "\u001b]777;open;https://a.co/\u0007", false, JobEnd(0), 60, 60, 20)), "/work")
        backgroundScope.launch { t.look() }; runCurrent()
        assertEquals(listOf(null to "https://a.co/", null to null), t.blocks.filter { it.job in setOf("5", "6") }.map { it.toOpen to it.screen.asked })
    }

    @Test fun whatTheKeyboardCorrectsIsCorrectedInTheProgram() {
        val del = "\u007f"
        assertEquals("" to "i", retyped(HELD, HELD + "i"))
        assertEquals(del + del to "I'm ", retyped(HELD + "ik", HELD + "I'm "))
        assertEquals(del.repeat(4) to "minal ", retyped(HELD + "the terinal", HELD + "the terminal "))
        assertEquals(del to "", retyped(HELD, ""))
        assertEquals(del to "\r", retyped(HELD + "a😀", HELD + "a\n"))
    }

    @Test fun eachTabIsAShellOfItsOwn() = runTest {
        f.now = TerminalNow(cwd = "/work")
        val all = Terminals(f, backgroundScope)
        backgroundScope.launch { all.look() }; runCurrent()
        val first = all.on
        first.run("serve"); runCurrent()
        all.open()
        all.on.run("cd repo"); runCurrent()
        assertEquals(listOf("serve", "repo"), all.all.map(::tabName)); assertEquals(2, all.on.tab)
        assertEquals(listOf("run serve", "run 2 cd repo"), f.asked)
        all.on.clear(); runCurrent()
        assertEquals(emptyList<Ran>(), all.on.blocks); assertEquals(listOf("cd repo"), all.on.history()); assertEquals("repo", tabName(all.on))
        all.show(first)
        backgroundScope.launch { all.close(first); all.close(all.on) }; runCurrent()
        assertEquals(listOf(2), all.all.map { it.tab }); assertEquals(2, all.on.tab) // one is always left
        assertEquals("clear 1 true", f.asked.last())
        // Opened again: where the last command was, without a first one that has nothing in it.
        f.now = TerminalNow(listOf(TerminalJob("7", "cd repo", "", false, JobEnd(0), 0, 80, 24, 2)), "/work", tabs = listOf(TerminalTab(2, "/work/repo"), TerminalTab(3, "/work")))
        val again = Terminals(f, backgroundScope)
        backgroundScope.launch { again.look() }; runCurrent()
        assertEquals(listOf(Triple(2, "repo", 1), Triple(3, "~", 0)), again.all.map { Triple(it.tab, tabName(it), it.blocks.size) }); assertEquals(2, again.on.tab)
    }

    @Test fun whatRanBefore() = test { t ->
        backgroundScope.launch { t.look(); t.look() }
        runCurrent()
        assertEquals(listOf("ls" to false, "top" to true), t.blocks.map { it.command to it.open })
        assertEquals("top", t.live?.command); assertEquals("~/repo", folderName(t.cwd)); assertEquals(listOf("top"), t.history())
        f.say("91", ShellOutput("91", "bye", 7, JobEnd(1, "", 1.0))); runCurrent()
        assertEquals(1, t.blocks[1].done?.exit)
    }

    @Test fun answersAndIsToldItsSize() = test { t ->
        val a = t.run("vim"); runCurrent()
        f.say("1", ShellOutput("1", "\u001b[6n", 10)); runCurrent()
        assertTrue(f.asked.toString(), "type 1 \u001b[1;7R" in f.asked)
        t.resize(50, 10); t.resize(40, 12)
        advanceTimeBy(400)
        assertEquals(listOf("type 1 \u001b[8;12;40t"), f.asked.filter { "[8;" in it })
        assertEquals(40, a.screen.columns)
    }

    @Test fun takenBackBeforeItStarts() = test { t ->
        t.run("ask")
        val b = t.run("rm -rf x"); runCurrent()
        t.stop(b)
        f.say("1", ShellOutput("1", "", 6, JobEnd(0))); runCurrent()
        assertTrue(!b.going && f.asked.none { "rm" in it })
    }

    @Test fun aSignInIsPassedOn() = test { t ->
        assertEquals(listOf(true, true, false, false, false), listOf("http://localhost:8976/oauth/callback?code=a&state=b", " http://127.0.0.1:5000/?code=x\n", "http://localhost:3000/", "https://example.com/?code=1", "curl http://localhost:1/?a").map(::isHandBack))
        t.run("wrangler login"); runCurrent()
        assertNull(signInOf(t.live))
        f.say("1", ShellOutput("1", "Open https://x.com/oauth?redirect_uri=http%3A%2F%2Flocalhost%3A8976%2Fcb\r\n", 90)); runCurrent()
        assertEquals(SignIn("https://x.com/oauth?redirect_uri=http%3A%2F%2Flocalhost%3A8976%2Fcb", 8976), signInOf(t.live))
        fun ended(exit: Int, text: String): String? {
            f.passed = ShellOutput("9", text, 3, JobEnd(exit))
            var said: String? = "not yet"
            backgroundScope.launch { said = t.handBack("http://localhost:8976/cb?code=it's") }; runCurrent()
            return said
        }
        assertEquals("The program is no longer waiting for this sign-in. Run it again.", ended(7, "000"))
        assertEquals("The program didn’t accept this address. Start the sign-in again.", ended(0, "400"))
        assertEquals(8976, signInOf(t.live)?.port)
        assertNull(ended(0, "200"))
        // To its last page: some programs wait for that one.
        assertEquals("run curl -sSL --max-redirs 5 -m 25 -o /dev/null -w '%{http_code}' -- 'http://localhost:8976/cb?code=it%27s'", f.asked.last())
        assertNull(signInOf(t.live))
    }

    @Test fun aSignInTheProgramOpenedItselfIsFinishedHereToo() = test { t ->
        t.run("agent"); runCurrent()
        val page = "https://x.com/oauth?code=true&redirect_uri=http%3A%2F%2Flocalhost%3A41234%2Fcallback"
        f.say("1", ShellOutput("1", "\u001b]777;open;$page\u0007Opening your browser…\r\n", 90)); runCurrent()
        t.opened(t.live!!)
        assertEquals(SignIn(page, 41234), signInOf(t.live))
        // Its screen shows another way in.
        f.say("1", ShellOutput("1", "It didn't open? https://x.com/oauth?code=true&redirect_uri=https%3A%2F%2Fx.com%2Fcode\r\nPaste code here: ", 190)); runCurrent()
        assertEquals(41234, signInOf(t.live)?.port)
        // Signed in: the program puts another screen in its place.
        f.say("1", ShellOutput("1", "\u001b[2J\u001b[3J\u001b[HWelcome\r\n", 290)); runCurrent()
        assertNull(signInOf(t.live))
        f.say("1", ShellOutput("1", "\u001b]777;open;${page}2\u0007", 390)); runCurrent()
        t.leaveSignIn()
        assertNull(signInOf(t.live))
    }

    /** On the phone the page is open already when the terminal hears of it: it is not opened again, and the sign-in is followed. */
    @Test fun aSignInWhosePageIsOpenIsFollowed() = test { t ->
        t.run("agent"); runCurrent()
        val page = "https://x.com/oauth?code=true&redirect_uri=http%3A%2F%2Flocalhost%3A41234%2Fcallback"
        f.say("1", ShellOutput("1", "\u001b]777;opened;$page\u0007Opening your browser…\r\nPaste code here: ", 90)); runCurrent()
        assertNull(t.live!!.screen.asked); assertNull(t.live!!.toOpen)
        assertEquals(SignIn(page, 41234), signInOf(t.live))
        t.leaveSignIn()
        assertNull(signInOf(t.live))
    }

    @Test fun withoutAConnectionItWaitsForTheProgram() = runTest {
        var down: Exception? = null
        val m = object : Machine by f { override suspend fun poll(job: String, at: Long, wait: Double, mark: String?) = down?.let { throw it } ?: f.poll(job, at, wait, mark) }
        val t = Terminal(m, backgroundScope)
        val b = t.run("top"); runCurrent()
        down = Unreached("No connection.")
        f.say("1", ShellOutput("1", "a", 90)); runCurrent(); advanceTimeBy(60_000)
        assertTrue(b.going && b.away && t.live === b)
        down = null
        advanceTimeBy(5_000)
        f.say("1", ShellOutput("1", "b", 91)); runCurrent()
        assertTrue(!b.away && b.screen.text().trim().endsWith("ab"))
        down = FriendlyException("The machine said no.")
        f.say("1", ShellOutput("1", "", 91)); runCurrent()
        assertEquals("The machine said no." to null, b.problem to t.live)
        down = null
        t.took(TerminalNow(listOf(TerminalJob("1", "top", "", false, null, 80, 24, 91)), "/x")); runCurrent()
        assertTrue(b.going && t.live === b && t.blocks.size == 1)
    }

    @Test fun aServerThatListensEverywhereIsOpenedHere() = assertEquals(listOf("http://localhost:8000/", "http://localhost:8000/a", "https://0.0.0.0.example.com/", "http://localhost:3000"), listOf("http://0.0.0.0:8000/", "http://[::]:8000/a", "https://0.0.0.0.example.com/", "http://localhost:3000").map(::reachable))

    @Test fun aSignInLinkTheScreenHasNoRoomForIsStillWhole() = runTest {
        val t = Terminal(f, backgroundScope, Tty(30, 5))
        t.run("codex"); runCurrent()
        val page = "https://auth.example.com/authorize?client_id=app_0123456789012345678901234567890123456789&redirect_uri=http%3A%2F%2F127.0.0.1%3A1455%2Fauth"
        val rows = (0..2).joinToString("") { "\u001b[${it + 3};1H\u001b]8;;$page\u0007${page.substring(it * 30, it * 30 + 30)}\u001b]8;;\u0007" }
        f.say("1", ShellOutput("1", "\u001b[?1049h\u001b[HSign in:\r\n\r\n$rows", 90)); runCurrent()
        assertTrue("1455" !in t.live!!.screen.text())
        assertEquals(SignIn(page, 1455), signInOf(t.live))
    }

    @Test fun tab() {
        assertEquals("cat data." to listOf("data.csv", "data.json"), completed("cat da", "da", listOf("data.csv", "data.json")))
        assertEquals("cat x\\ y.txt " to emptyList<String>(), completed("cat x", "x", listOf("x\\ y.txt")))
        assertEquals("cd src/" to emptyList<String>(), completed("cd s", "s", listOf("src/")))
        assertEquals("cd s" to emptyList<String>(), completed("cd s", "s", emptyList()))
    }

    @Test fun keys() {
        fun k(key: String, ctrl: Boolean = false, alt: Boolean = false, shift: Boolean = false, app: Boolean = false) = keyBytes(KeyPress(key, ctrl, alt, shift), app)
        assertEquals(listOf("\u001b[A", "\u001bOA", "\u0003", "\u001b[1;5D", "\u001b[Z", null, "\u001bb"), listOf(k("ArrowUp"), k("ArrowUp", app = true), k("c", ctrl = true), k("ArrowLeft", ctrl = true), k("Tab", shift = true), k("a"), k("b", alt = true)))
    }

    @Test fun keysHeldWithOthers() {
        fun k(key: String, vararg held: String) = keyBytes(KeyPress(key, "ctrl" in held, "alt" in held, "shift" in held))
        assertEquals(
            listOf("\u001b[H", "\u001b[F", "\u001b[1;2F", "\u001b[5~", "\u001b[6;5~", "\u001b[3;5~", "\u001bOP", "\u001b[1;2P", "\u001b[15~", "\u001b[15;5~", "\u001b\r", "\u001b\r", "\u001b\u007f", "\u001b[Z"),
            listOf(k("Home"), k("End"), k("End", "shift"), k("PageUp"), k("PageDown", "ctrl"), k("Delete", "ctrl"), k("F1"), k("F1", "shift"), k("F5"), k("F5", "ctrl"), k("Enter", "shift"), k("Enter", "alt"), k("Backspace", "alt"), k("Tab", "shift")),
        )
    }

    @Test fun aLineIsEditedAsInBash() {
        fun e(key: String, held: String = "", line: String = "git commit -m fix", at: Int = 10, kept: String = "") = edited(line, at, at, KeyPress(key, held == "ctrl", held == "alt"), kept)
            ?.let { r -> r.line.substring(0, r.at) + "|" + r.line.substring(r.at) + (r.cut?.let { " cut $it" } ?: "") }
        assertEquals(
            listOf("|git commit -m fix", "git commit -m fix|", "|git commit -m fix", "git commit -m fix|", "git commi|t -m fix", "git commit |-m fix", "git |commit -m fix", "git commit -m| fix"),
            listOf(e("Home"), e("End"), e("a", "ctrl"), e("e", "ctrl"), e("ArrowLeft"), e("ArrowRight"), e("b", "alt"), e("ArrowRight", "ctrl")),
        )
        assertEquals(
            listOf("git | -m fix cut commit", "| -m fix cut git commit", "git commit| cut  -m fix", "git commit| fix cut  -m", "git commit|-m fix", "git commit|-m fix", "git commi| -m fix", "aX|b", "ab|\ncd", null),
            listOf(e("w", "ctrl"), e("u", "ctrl"), e("k", "ctrl"), e("d", "alt"), e("Delete"), e("d", "ctrl"), e("h", "ctrl"), e("y", "ctrl", "ab", 1, "X"), e("End", "", "ab\ncd", 0), e("q", "ctrl")),
        )
    }

    @Test fun whereAServerIs() {
        fun ran(said: String, done: JobEnd? = null) = Ran(1, "1", "serve", Screen(80, 24), done = done).apply { screen.feed(said) }
        assertEquals("http://localhost:8000/", servedAt(listOf(ran("Serving HTTP on 0.0.0.0 port 8000 (http://0.0.0.0:8000/) ..."))))
        assertEquals("http://127.0.0.1:8888/lab?token=a1", servedAt(listOf(ran("see https://example.com\r\n  http://localhost:8888/lab?token=a1\r\n  http://127.0.0.1:8888/lab?token=a1"), ran("ls"))))
        assertEquals(null, servedAt(listOf(ran("http://localhost:3000", JobEnd(0)), ran("http://localhost.example.com/"))))
        assertEquals(null, servedAt(listOf(ran("\u001b[?1049hhttp://localhost:3000"))))
    }

    @Test fun goesOnInAnotherLine() {
        for (c in listOf("echo 'a", "ls |", "make &&", "a \\", "cat <<E\nx", "echo \"it's")) assertTrue(c, unfinished(c))
        for (c in listOf("echo 'a'", "ls | wc", "cat <<E\nx\nE", "echo it # don't", "echo \\'", "cat <<'E'\nx\nE\nls")) assertTrue(c, !unfinished(c))
    }
}

package app.pervestiga

import android.content.ClipboardManager
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasTextExactly
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.pervestiga.core.JobEnd
import app.pervestiga.core.Machines
import app.pervestiga.core.PhoneShell
import app.pervestiga.core.ShellOutput
import app.pervestiga.core.TerminalJob
import app.pervestiga.core.TerminalNow
import app.pervestiga.core.Tty
import app.pervestiga.ui.PageOver
import app.pervestiga.ui.TerminalDock
import app.pervestiga.ui.PervestigaTheme
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CopyOnWriteArrayList

/** The terminal under a finger, with a program that has the whole screen. */
@RunWith(AndroidJUnit4::class)
class TerminalScreenTest {
    @get:Rule val compose = createAndroidComposeRule<androidx.activity.ComponentActivity>()

    private class Fake(screen: String) : PhoneShell {
        override suspend fun onPhone(path: String): String? = null
        override fun changedOnPhone() = emptyList<app.pervestiga.core.PhoneChange>()
        val typed = CopyOnWriteArrayList<String>()
        val more = CompletableDeferred<ShellOutput>()
        private var told = false
        private val now = TerminalNow(listOf(TerminalJob("1", "agent", screen, false, null, 100, 40, 30)), "/work")
        override suspend fun run(command: String, wait: Double, limit: Int?, mark: String?, tty: Tty?, tab: Int, gpuOk: Boolean?) = ShellOutput("2", done = JobEnd(0))
        override suspend fun type(job: String, text: String) { typed += text }
        override suspend fun poll(job: String, at: Long, wait: Double, mark: String?) = if (told) CompletableDeferred<ShellOutput>().await() else more.await().also { told = true }
        override suspend fun stop(job: String) = ShellOutput(job)
        override suspend fun clear(tab: Int, close: Boolean) {}
        override suspend fun jobs() = now
        override suspend fun read(path: String, line: Int?) = error("")
        override suspend fun write(path: String, text: String) = error("")
        override suspend fun edit(path: String, find: String, replace: String, all: Boolean) = error("")
        override suspend fun mark(label: String) = error("")
        override suspend fun undo(mark: String, only: List<String>) {}
        /** What it was sent of the mouse and the arrows, without the terminal's new sizes. */
        fun heard() = typed.joinToString("").replace(Regex("\u001b\\[8;\\d+;\\d+t"), "")
        /** The same, since last asked. */
        fun said() = heard().let { all -> all.drop(before).also { before = all.length } }
        private var before = 0
    }

    private fun shown(screen: String, phone: Boolean = false): Fake {
        val m = Fake(screen)
        compose.setContent { PervestigaTheme { Box(Modifier.fillMaxSize(), Alignment.BottomCenter) { TerminalDock({ if (phone) Machines(null, m) else Machines(m, null) }, false, 600.dp, null, {}, {}) } } }
        compose.waitUntil(10_000) { runCatching { compose.onNodeWithText("Second line", substring = true).fetchSemanticsNode() }.isSuccess }
        return m
    }
    private fun swipe(down: Boolean) = compose.onNodeWithContentDescription("Terminal").performTouchInput {
        val (a, b) = Offset(centerX, height * 0.4f) to Offset(centerX, height * 0.7f)
        swipe(if (down) a else b, if (down) b else a, 200)
    }

    @Test fun aSwipeScrollsAProgramThatHearsTheMouse() {
        val m = shown("\u001b[?1049h\u001b[?1000h\u001b[?1006h\u001b[HFirst line\r\nSecond line")
        swipe(down = true) // what is above
        compose.waitUntil(5_000) { "\u001b[<64;" in m.heard() }
        val turns = Regex("\u001b\\[<64;").findAll(m.heard()).count()
        assertTrue("$turns turns", turns >= 4)
        assertTrue(m.heard(), "\u001b[<65;" !in m.heard())
        swipe(down = false)
        compose.waitUntil(5_000) { "\u001b[<65;" in m.heard() }
    }

    @Test fun aSwipeIsArrowsToOneThatDoesNot() {
        val m = shown("\u001b[?1049h\u001b[HFirst line\r\nSecond line")
        swipe(down = false)
        compose.waitUntil(5_000) { "\u001b[B" in m.heard() }
        assertTrue(m.heard(), "\u001b[A" !in m.heard())
    }

    @Test fun aTapIsAClickWhereItIs() {
        val m = shown("\u001b[?1049h\u001b[?1000h\u001b[?1006h\u001b[HFirst line\r\nSecond line")
        compose.onNodeWithText("Second line", substring = true).performTouchInput { click(Offset(2f, height / 2f)) }
        compose.waitUntil(5_000) { m.heard().isNotEmpty() }
        assertEquals("\u001b[<0;1;2M\u001b[<0;1;2m", m.heard())
    }

    @Test fun aTapOnUnderlinedWordsPutsThemInTheLine() {
        val m = shown("First line\r\nSecond line\r\n\u001b[4m/letter\u001b[0m to open")
        compose.onNodeWithText("Second line", substring = true).performTouchInput { click(Offset(20f, height * 5 / 6f)) }
        compose.waitUntil(5_000) { runCatching { compose.onNodeWithContentDescription("Type to agent").assertTextContains("/letter") }.isSuccess }
        assertEquals("", m.heard()) // the user sends it
    }

    private fun tap(vararg keys: String) = keys.forEach { compose.onNodeWithContentDescription(it).performClick(); compose.waitForIdle() }
    private fun write(words: String, to: String = "Type to agent") { compose.onNodeWithContentDescription(to).performTextInput(words); compose.waitForIdle() }

    @Test fun theRowOfKeysIsAKeyboards() {
        val m = shown("\u001b[?1049h\u001b[HFirst line\r\nSecond line")
        tap("Escape", "home", "end", "Page up", "Page down", "Up", "tab")
        assertEquals("\u001b\u001b[H\u001b[F\u001b[5~\u001b[6~\u001b[A\t", m.said())
        tap("shift", "tab", "alt", "Left", "ctrl", "alt", "Right")
        assertEquals("\u001b[Z\u001b[1;3D\u001b[1;7C", m.said())
        tap("ctrl"); write("r"); write("e"); tap("alt"); write("b"); tap("shift"); write("a")
        assertEquals("\u0012e\u001bbA", m.said())
        tap("shift"); compose.onNodeWithContentDescription("Type to agent").performImeAction(); compose.waitForIdle()
        assertEquals("\u001b\r", m.said())
        tap("More keys"); compose.onNodeWithContentDescription("F5").performScrollTo(); tap("F5")
        assertEquals("\u001b[15~", m.said())
    }

    @Test fun aHeldArrowGoesOn() {
        val m = shown("\u001b[?1049h\u001b[HFirst line\r\nSecond line")
        compose.onNodeWithContentDescription("Down").performTouchInput { down(center); advanceEventTime(900); up() }
        compose.waitUntil(5_000) { "\u001b[B" in m.heard() }
        compose.waitForIdle()
        val once = m.said().length
        compose.mainClock.autoAdvance = false
        compose.onNodeWithContentDescription("Down").performTouchInput { down(center) }
        compose.mainClock.advanceTimeBy(1_000)
        compose.onNodeWithContentDescription("Down").performTouchInput { up() }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertTrue("$once", m.said().length >= 5 * 3)
    }

    @Test fun aLineIsWrittenWithTheKeys() {
        val m = shown("First line\r\nSecond line")
        write("one two")
        tap("home"); write("a "); tap("end"); write("!"); tap("ctrl"); write("a"); write("b")
        // A program that is being typed to has the line then, as with a real keyboard.
        assertEquals("a one two!\u0001", m.said())
        compose.onNodeWithContentDescription("Type to agent").assertTextContains("b")
        tap("shift"); compose.onNodeWithContentDescription("Type to agent").performImeAction(); write("c")
        compose.onNodeWithContentDescription("Type to agent").assertTextContains("b\nc")
    }

    /** A keyboard marks a word of the line as it was, between a key of ours and the next frame: the key stands. */
    @Test fun aKeyIsNotUndoneByTheKeyboard() {
        val m = shown("First line\r\nSecond line")
        write("one two")
        fun meanwhile(does: () -> Unit) {
            compose.mainClock.autoAdvance = false
            does()
            compose.runOnUiThread {
                val page = compose.activity.findViewById<android.view.ViewGroup>(android.R.id.content).getChildAt(0) as android.view.ViewGroup
                page.getChildAt(0).onCreateInputConnection(android.view.inputmethod.EditorInfo())!!.setComposingRegion(0, 1)
            }
            compose.mainClock.autoAdvance = true
            compose.waitForIdle()
        }
        meanwhile { compose.onNodeWithContentDescription("home").performClick() }
        write("a ")
        meanwhile { compose.onNodeWithContentDescription("end").performClick() }
        write("!"); tap("ctrl"); write("a")
        assertEquals("a one two!\u0001", m.said())
        write("sent")
        meanwhile { compose.onNodeWithContentDescription("Type to agent").performImeAction() }
        write("b")
        compose.onNodeWithContentDescription("Type to agent").assert(hasTextExactly("b"))
    }

    @Test fun aServerOnThePhoneHasItsPageToOpen() {
        shown("First line\r\nSecond line\r\nServing on http://0.0.0.0:8123/", phone = true)
        compose.onNodeWithText("Running at localhost:8123").assertIsDisplayed()
        // Over the app: what a browser takes as asked for a Custom Tab.
        val page = PageOver.intent(android.net.Uri.parse("http://localhost:8123/"), true)
        assertTrue(page.extras!!.containsKey("android.support.customtabs.extra.SESSION"))
        assertEquals("http://localhost:8123/", page.dataString)
    }

    /** The cloud's is on another computer: no browser here gets there. */
    @Test fun aServerInTheCloudHasNone() {
        shown("Second line\r\nServing on http://0.0.0.0:8123/")
        compose.onNodeWithText("Running at", substring = true).assertDoesNotExist()
    }

    @Test fun whatAProgramCopiesIsOnTheClipboard() {
        val m = shown("\u001b[?1049h\u001b[HFirst line\r\nSecond line")
        m.more.complete(ShellOutput("1", "\u001b]52;c;aGVsbG8=\u0007", 200))
        val board = compose.activity.getSystemService(ClipboardManager::class.java)
        compose.waitUntil(5_000) { board.primaryClip?.getItemAt(0)?.text?.toString() == "hello" }
    }
}

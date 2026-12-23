package app.pervestiga

import android.content.ClipboardManager
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.pervestiga.core.JobEnd
import app.pervestiga.core.Machine
import app.pervestiga.core.Machines
import app.pervestiga.core.ShellOutput
import app.pervestiga.core.TerminalJob
import app.pervestiga.core.TerminalNow
import app.pervestiga.core.Tty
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

    private class Fake(screen: String) : Machine {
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
    }

    private fun shown(screen: String): Fake {
        val m = Fake(screen)
        compose.setContent { PervestigaTheme { Box(Modifier.fillMaxSize(), Alignment.BottomCenter) { TerminalDock({ Machines(m, null) }, false, 600.dp, null, {}, {}) } } }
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

    @Test fun whatAProgramCopiesIsOnTheClipboard() {
        val m = shown("\u001b[?1049h\u001b[HFirst line\r\nSecond line")
        m.more.complete(ShellOutput("1", "\u001b]52;c;aGVsbG8=\u0007", 200))
        val board = compose.activity.getSystemService(ClipboardManager::class.java)
        compose.waitUntil(5_000) { board.primaryClip?.getItemAt(0)?.text?.toString() == "hello" }
    }
}

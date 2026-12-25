package app.pervestiga

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performSemanticsAction
import androidx.navigation.compose.rememberNavController
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.pervestiga.data.Backend
import app.pervestiga.data.Offline
import app.pervestiga.ui.NoteScreen
import app.pervestiga.ui.PervestigaTheme
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** What a note says of a failed cell, on its real screen with the phone's own Python: gone once the cell works, or is removed. */
@RunWith(AndroidJUnit4::class)
class FailedCellTest {
    @get:Rule val compose = createAndroidComposeRule<androidx.activity.ComponentActivity>()

    private fun seen(text: String) = compose.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()
    private fun until(what: String, ms: Long = 60_000, ok: () -> Boolean) = try { compose.waitUntil(ms, ok) } catch (e: Throwable) { throw AssertionError("not seen: $what", e) }
    private fun press(text: String) = compose.onAllNodes(hasText(text)).onLast().performSemanticsAction(SemanticsActions.OnClick)
    /** Types it over the code there, as a user would. */
    private fun code(old: String, new: String) = compose.onAllNodes(hasSetTextAction() and hasText(old)).onLast().performSemanticsAction(SemanticsActions.SetText) { it(androidx.compose.ui.text.AnnotatedString(new)) }

    @Test fun whatIsSaidOfAFailedCellFollowsIt() {
        val note = runBlocking {
            val n = Backend.createNote("Failed cell")
            repeat(2) { Backend.createEmptyCell(n.id, it) }
            val (one, two) = Backend.cells(n.id)
            Backend.updateCellCode(one.id, "python", "print('first ' + 'ran')")
            Backend.updateCellCode(two.id, "python", "print(1/0)")
            n.id
        }
        try {
            compose.setContent { PervestigaTheme { NoteScreen(note, rememberNavController()) } }
            until("the cells") { seen("print(1/0)") }
            press("Run")
            until("the second cell failed", 120_000) { seen("Cell 2 failed. Go to it") }

            code("print(1/0)", "print('now ' + 'works')")
            until("it ran again by itself") { seen("now works") }
            until("nothing is said to have failed") { !seen("failed. Go to it") }

            code("print('now ' + 'works')", "print(2/0)")
            until("it failed again") { seen("Cell 2 failed. Go to it") }
            compose.onAllNodes(hasContentDescription("Cell options")).onLast().performSemanticsAction(SemanticsActions.OnClick)
            until("its menu") { seen("Remove cell") }
            press("Remove cell")
            until("the question") { seen("Remove this code?") }
            press("OK")
            until("it was removed") { !seen("print(2/0)") }
            until("nothing is said of the removed cell") { !seen("failed. Go to it") }

            press("Add code")
            until("a new cell") { runBlocking { Backend.cells(note).size } == 2 && compose.onAllNodes(hasContentDescription("Cell options")).fetchSemanticsNodes().size == 2 }
            code("", "print(3/0)")
            press("Run")
            until("the new code failed") { seen("Cell 2 failed. Go to it") }
            code("print(3/0)", "print('new ' + 'code')")
            until("the new code ran") { seen("new code") }
            until("nothing is said to have failed at the end") { !seen("failed. Go to it") }
        } finally {
            runBlocking { Offline.update { d -> d.copy(notes = d.notes - note, cells = d.cells.filterValues { it.noteId != note }, phone = d.phone - note) } }
        }
    }
}

package app.pervestiga.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import app.pervestiga.core.Autosaver
import app.pervestiga.core.Cell
import app.pervestiga.core.CellNoteSide
import app.pervestiga.core.NoteIndexItem
import app.pervestiga.core.Outcome
import app.pervestiga.core.SaveRegistry
import app.pervestiga.data.Accounts
import app.pervestiga.data.Backend
import kotlinx.coroutines.launch

// A code cell's "Note before run" (above the cell) and "Note after run" (below its output), as the
// web's cell notes (core CellNotes.kt). Each is a MarkdownBlockState like the body, so the shared
// format bar, undo and [[link]] autocomplete reach it; one autosaver writes both columns. Code
// cells stay orthogonal: CellBlock only shows the two slots it is given.

private data class CellNoteText(val before: String, val after: String)

/** One code cell with its "Note before run" above and "Note after run" below its output (the web's CodeCell). */
@Composable
fun CodeCell(
    cell: Cell,
    index: Int,
    outcome: Outcome?,
    registry: SaveRegistry,
    preview: Boolean,
    notes: List<NoteIndexItem>,
    onOpenNote: (String) -> Unit,
    onOpenOutput: (cellId: String, index: Int) -> Unit,
    onControls: (String, app.pervestiga.run.CellControls?) -> Unit = { _, _ -> },
    /** Told how to write this cell's notes (the Assistant's write_cell_note), and null when the cell goes. */
    onNotes: (String, (suspend (CellNoteSide, String) -> Unit)?) -> Unit = { _, _ -> },
) {
    val before = remember(cell.id) { MarkdownBlockState(cell.noteBefore) }
    val after = remember(cell.id) { MarkdownBlockState(cell.noteAfter) }
    // What this editor last sent to be saved: that coming back is no change made elsewhere.
    val sent = remember(cell.id) { arrayOfNulls<String>(2) }
    val saver = remember(cell.id) {
        Autosaver(Backend.scope, CellNoteText(cell.noteBefore, cell.noteAfter), registry, describe = { Accounts.message(it, "save_note") }) { v ->
            sent[0] = v.before
            sent[1] = v.after
            Backend.updateCellNotes(cell.id, v.before, v.after)
        }
    }
    LaunchedEffect(before.text, after.text) { saver.update(CellNoteText(before.text, after.text)) }
    // Written from elsewhere (the Assistant on the server, another device): taken in when the text here is
    // still the one it replaced; words typed since are never overwritten.
    val seen = remember(cell.id) { arrayOf(cell.noteBefore, cell.noteAfter) }
    LaunchedEffect(cell.noteBefore, cell.noteAfter) {
        val (wasBefore, wasAfter) = seen
        seen[0] = cell.noteBefore
        seen[1] = cell.noteAfter
        if (cell.noteBefore != wasBefore && cell.noteBefore != sent[0] && before.text == wasBefore) before.replace(cell.noteBefore, cell.noteBefore.length)
        if (cell.noteAfter != wasAfter && cell.noteAfter != sent[1] && after.text == wasAfter) after.replace(cell.noteAfter, cell.noteAfter.length)
    }
    DisposableEffect(cell.id) {
        onNotes(cell.id) { side, text ->
            (if (side == CellNoteSide.Before) before else after).replace(text, text.length)
            // Saved here too: with the app in the background nothing is drawn, so typing's own save doesn't start.
            saver.update(CellNoteText(before.text, after.text))
            saver.flush()
        }
        onDispose { onNotes(cell.id, null) }
    }
    DisposableEffect(saver) { onDispose { Backend.scope.launch { saver.flush(); registry.remove(saver) } } }

    CellBlock(
        cell, index, outcome, registry,
        before = { CellNote(before, CellNoteSide.Before, cell.filename, index, preview, notes, onOpenNote) },
        after = { CellNote(after, CellNoteSide.After, cell.filename, index, preview, notes, onOpenNote) },
        onBeforeRemove = saver::flush,
        onOpenOutput = onOpenOutput,
        onControls = onControls,
    )
}

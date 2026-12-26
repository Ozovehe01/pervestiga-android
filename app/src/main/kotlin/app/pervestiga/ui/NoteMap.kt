package app.pervestiga.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.pervestiga.core.displayTitle
import app.pervestiga.core.isMemoryNote
import app.pervestiga.data.Backend

/** The Research map (ui/ResearchMap.kt) as a screen of the phone. */
@Composable
fun NoteMapScreen(focus: String?, initialDepth: Int, onHome: () -> Unit, onOpenNote: (String) -> Unit, onMapAround: (String) -> Unit) {
    // An experiment's Assistant memory isn't a step of the research: it stays off the map.
    val notes = rememberLive(action = "load_map") { Backend.noteIndex().filterNot { isMemoryNote(it.title, it.parentId) } }
    val links = rememberLive(action = "load_map") { Backend.noteLinks() }
    val projects = rememberLive { Backend.projects() }
    val m = rememberMap(focus, initialDepth, notes.value, links.value)
    val loadError = notes.error ?: links.error

    Column(Modifier.fillMaxSize()) {
        PageColumn {
            TopBar(onHome = onHome, back = m.focusNode?.let { f -> displayTitle(f.title) to { onOpenNote(f.id) } }) {
                TextBtn(if (m.asList) "Map as picture" else "Map as list", m::turn, icon = if (m.asList) Icons.Map else Icons.Note)
            }
            Text(m.title, Modifier.padding(top = 10.dp), style = Type.h1.copy(fontSize = 30.sp), color = t.fg, maxLines = 2, overflow = TextOverflow.Ellipsis)
            m.count?.let { n ->
                Muted("%,d ${if (n == 1) "note" else "notes"}. Lines are links, sub-notes and attempts. Tap a note for its details.".format(n) + m.hidden, Modifier.padding(top = 4.dp, bottom = 8.dp))
                MapFind(m, projects.value.orEmpty(), onMapAround)
            }
            MapLenses(m)
        }
        if (loadError != null) PageColumn { Notice(loadError, Modifier.padding(vertical = 16.dp), actions = listOf(NoticeAction("Try again") { Backend.changed() })) }
        else MapBody(m, notes.value?.size, projects.value.orEmpty(), onOpenNote, onMapAround, Modifier.weight(1f))
    }
}

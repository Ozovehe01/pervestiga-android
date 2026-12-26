package app.pervestiga.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.pervestiga.core.Figure
import app.pervestiga.core.displayTitle
import app.pervestiga.data.Accounts
import app.pervestiga.data.Backend
import app.pervestiga.data.Offline

/** Figures (ui/FigureGrid.kt) as a screen of the phone. */
@Composable
fun FiguresScreen(onHome: () -> Unit, onSettings: () -> Unit, onOpen: (noteId: String, cellId: String) -> Unit) {
    var figures by remember { mutableStateOf<List<Figure>?>(null) }
    var titles by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var projectOfNote by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var error by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableStateOf(0) }
    LaunchedEffect(attempt) {
        error = null
        runCatching {
            val index = Backend.noteIndex()
            val projs = runCatching { Backend.projects() }.getOrDefault(emptyList()).associate { it.id to it.name }
            titles = index.associate { it.id to displayTitle(it.title) }
            projectOfNote = index.mapNotNull { n -> n.projectId?.let { projs[it] }?.let { n.id to it } }.toMap()
            if (Offline.read().syncedAt == null && Backend.signedIn()) Offline.syncAccount() // the account's notes aren't here yet
            figures = figuresIn(Offline.read()).filter { it.noteId in titles }
        }.onFailure { error = Accounts.message(it, "load_figures") }
    }
    FigureGrid(
        figures, titles, projectOfNote, GridCells.Fixed(2), { SavedFiles(it.outputs) }, onOpen,
        problem = error?.let { e -> { Notice(e, Modifier.padding(top = 12.dp), actions = listOf(NoticeAction("Try again") { attempt++ }), onDismiss = { error = null }) } },
    ) { n ->
        Column {
            TopBar(onHome = onHome) { AccountButton(onSettings) }
            Text("Figures", Modifier.padding(top = 8.dp), style = Type.h1, color = t.fg)
            Muted(visuals(figures?.let { n }), Modifier.padding(top = 6.dp))
        }
    }
}

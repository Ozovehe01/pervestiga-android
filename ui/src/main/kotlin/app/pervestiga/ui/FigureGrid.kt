package app.pervestiga.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.pervestiga.core.Figure
import app.pervestiga.core.LastRun
import app.pervestiga.core.LocalData
import app.pervestiga.core.displayTitle
import app.pervestiga.core.figuresOf
import app.pervestiga.core.listDate

/** The most recent cells looked in for figures. */
private const val FIGURE_CELLS = 300
private val KINDS = listOf(null to "All", "figure" to "Plots", "chart" to "Charts", "animation" to "Animations", "image" to "Images")

/** The figures of every note's latest runs, newest first. */
internal fun figuresIn(d: LocalData): List<Figure> = figuresOf(
    d.cells.values.filter { it.lastRun != null && it.noteId in d.notes }.sortedByDescending { it.updatedAt }.take(FIGURE_CELLS).map { Triple(it.id, it.noteId, it.lastRun as LastRun?) },
)

/**
 * Every visual the notes' latest runs made, in both apps. Filter by kind or by words (a title, a note, what the
 * Assistant saw in it); a tap goes to its cell. [head] is what is above them, with how many are shown.
 */
@Composable
internal fun FigureGrid(
    figures: List<Figure>?, titles: Map<String, String>, projectOf: Map<String, String>, columns: GridCells, files: (Figure) -> OutputFiles,
    onOpen: (noteId: String, cellId: String) -> Unit, modifier: Modifier = Modifier, side: PaddingValues = PaddingValues(start = 20.dp, end = 20.dp, bottom = 64.dp), problem: (@Composable () -> Unit)? = null, head: @Composable (Int) -> Unit,
) {
    var kind by remember { mutableStateOf<String?>(null) }
    var query by remember { mutableStateOf("") }
    val q = query.trim().lowercase()
    val shown = figures.orEmpty().filter { f ->
        (kind == null || f.kind == kind) && (q.isEmpty() || listOf(f.title, f.seen.orEmpty(), titles[f.noteId].orEmpty()).joinToString(" ").lowercase().contains(q))
    }
    LazyVerticalGrid(columns, modifier.fillMaxSize(), contentPadding = side, horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column {
                head(shown.size)
                UnderlineField(query, { query = it }, "Search titles, notes, what’s in them", Modifier.padding(top = 16.dp))
                Segmented(KINDS, kind, { kind = it }, Modifier.padding(top = 8.dp).horizontalScroll(rememberScrollState()))
                problem?.invoke()
                when {
                    figures == null && problem == null -> Working("Loading…", Modifier.padding(top = 16.dp))
                    figures != null && shown.isEmpty() -> Muted(if (figures.isEmpty()) "No figures yet. Run a cell that plots something, and it appears here." else "Nothing matches.", Modifier.padding(top = 16.dp))
                }
            }
        }
        items(shown, key = { it.key }) { f ->
            Column(Modifier.plainClick { onOpen(f.noteId, f.cellId) }) {
                val image = rememberOutputImage(f.item.copy(files = mapOf("png" to f.file)), remember(f.outputs) { files(f) }, 720)
                val paper = if (t.dark) Color(0xFFF3F2EE) else Color.White
                val shape = CutXl
                Box(Modifier.fillMaxWidth().aspectRatio(4f / 3f).clip(shape).background(paper).border(1.dp, t.line, shape)) {
                    image?.let { Image(it, f.title.ifEmpty { "Figure" }, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
                }
                Text(f.title.ifEmpty { if (f.kind == "animation") "Animation" else "Figure" }, Modifier.padding(top = 8.dp), style = Type.sm, color = t.fg, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(titles[f.noteId].orEmpty(), style = Type.xs, color = t.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val sub = listOfNotNull(projectOf[f.noteId], f.ranAt.takeIf { it.isNotEmpty() }?.let { runCatching { listDate(it) }.getOrNull() }).joinToString(" · ")
                if (sub.isNotEmpty()) Text(sub, style = Type.xs, color = t.faint, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** "3 visuals", or what will be there. */
internal fun visuals(n: Int?): String = n?.let { "$it ${if (it == 1) "visual" else "visuals"} from your notes’ latest runs" } ?: "Every plot, chart and animation your runs made"

package app.pervestiga.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.pervestiga.core.ContentsItem

/** The note's Contents: its headings (as Jupyter's) and every code cell under the heading above it; folded until tapped. */
@Composable
fun NoteContents(items: List<ContentsItem>, onGo: (ContentsItem) -> Unit) {
    if (items.size < 2) return
    var open by remember { mutableStateOf(false) }
    val top = items.minOf { it.level }
    Column(Modifier.fillMaxWidth().padding(bottom = 12.dp).card()) {
        Row(
            Modifier.fillMaxWidth().plainClick { open = !open }.padding(vertical = tap(14.dp)),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Contents", style = Type.sm, color = t.muted, modifier = Modifier.weight(1f))
            BjIcon(Icons.Chevron, tint = t.faint, size = 14.dp, modifier = Modifier.rotate(if (open) -90f else 90f))
        }
        if (open) Column(Modifier.padding(bottom = 8.dp)) {
            for (it in items) {
                Row(
                    Modifier.fillMaxWidth().plainClick { onGo(it) }.padding(start = ((it.level - top) * 14).dp, top = tap(10.dp), bottom = tap(10.dp)),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (it.cellId != null) {
                        Text("Cell ${it.n}", style = Type.output.copy(fontSize = Type.xs.fontSize), color = t.faint)
                        if (it.text.isNotEmpty()) Text("  ${it.text}", style = Type.sm, color = t.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    } else {
                        Text(it.text, style = Type.sm, color = if (it.level == top) t.fg else t.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

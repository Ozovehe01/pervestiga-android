package app.pervestiga.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

// How the app says something went wrong, in place: a line down the left edge, as a cell's says how it went,
// the message in plain words (core UserMessage), and the next step as text buttons (Try again, Dismiss).
// Errors are announced at once, information politely.

/** A next step under a notice. */
data class NoticeAction(val label: String, val onClick: () -> Unit)

@Composable
fun Notice(text: String, modifier: Modifier = Modifier, actions: List<NoticeAction> = emptyList(), onDismiss: (() -> Unit)? = null, error: Boolean = true) {
    val edge = if (error) t.fail else t.faint
    Row(
        modifier.fillMaxWidth()
            .drawBehind { val w = 3.dp.toPx(); drawLine(edge, Offset(w / 2, 0f), Offset(w / 2, size.height), w) }
            .padding(start = 16.dp, top = 4.dp, bottom = if (actions.isEmpty() && onDismiss == null) 4.dp else 0.dp)
            .semantics(mergeDescendants = false) { liveRegion = if (error) LiveRegionMode.Assertive else LiveRegionMode.Polite },
    ) {
        Column(Modifier.weight(1f)) {
            Text(text, style = Type.sm, color = t.fg)
            if (actions.isNotEmpty() || onDismiss != null) Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                actions.forEach { TextBtn(it.label, it.onClick, strong = true) }
                if (onDismiss != null) TextBtn("Dismiss", onDismiss)
            }
        }
    }
}

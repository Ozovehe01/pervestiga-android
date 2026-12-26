package app.pervestiga.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.pervestiga.core.diffHunks
import app.pervestiga.core.lineDiff

/** What the AI proposes for a cell that failed. */
data class Fix(val before: String, val code: String, val summary: String)

/** The proposed fix as a minimal line diff. Accept replaces the code; Reject drops it. */
@Composable
fun FixDiff(fix: Fix, onAccept: () -> Unit, onReject: () -> Unit) {
    val hunks = remember(fix) { diffHunks(lineDiff(fix.before, fix.code)) }
    Column(Modifier.fillMaxWidth().topLine(t.line).padding(top = 8.dp)) {
        if (fix.summary.isNotEmpty()) Text(fix.summary, style = Type.sm, color = t.muted)
        if (hunks.isEmpty()) {
            Text("No change suggested.", Modifier.padding(vertical = 8.dp), style = Type.sm, color = t.muted)
        } else {
            DiffLines(fix.before, fix.code)
        }
        Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            if (hunks.isNotEmpty()) FilledBtn("Accept fix", onAccept)
            TextBtn(if (hunks.isNotEmpty()) "Reject" else "Close", onReject)
        }
    }
}

package app.pervestiga.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.pervestiga.core.TABS

// The main places at the bottom (the web's components/app/tab-bar.tsx): Notes, Figures, Data, Models
// and Map, on the main screens only; inside a note the editor keeps the whole screen. Settings is the
// avatar at the top right (AccountButton).

private val TAB_LABEL = mapOf("notes" to "Notes", "figures" to "Figures", "data" to "Data", "models" to "Models", "map" to "Map")
private val TAB_ICON = mapOf("notes" to Icons.Note, "figures" to Icons.Image, "data" to Icons.Database, "models" to Icons.Cube, "map" to Icons.Map)

@Composable
fun TabBar(current: String, onTab: (String) -> Unit) {
    Column(Modifier.fillMaxWidth().background(t.bg).topLine(t.line).navigationBarsPadding()) {
        Row(Modifier.fillMaxWidth().height(56.dp)) {
            for ((id, _) in TABS) {
                val on = id == current
                Column(
                    Modifier.weight(1f).fillMaxHeight().semantics { selected = on }.plainClick(role = Role.Tab) { onTab(id) },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    BjIcon(TAB_ICON.getValue(id), tint = if (on) t.fg else t.faint, size = 22.dp)
                    Text(TAB_LABEL.getValue(id), Modifier.padding(top = 4.dp), style = Type.xs.copy(fontSize = 11.sp, fontWeight = if (on) FontWeight.Medium else FontWeight.Normal), color = if (on) t.fg else t.faint)
                }
            }
        }
    }
}

/** The signed-in user's name, for the avatar; empty with no account. */
val LocalUsername = compositionLocalOf { "" }

/** Whether there is an account on this phone now. */
val LocalSignedIn = compositionLocalOf { false }

/** In place of what needs an account: what it is for, and the way in. */
@Composable
internal fun NeedsAccount(why: String, detail: String, modifier: Modifier = Modifier) = Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
    Text(why, style = Type.xl, color = t.fg)
    Muted(detail)
    FilledBtn("Sign in", { app.pervestiga.data.SignIn.with(why) }, Modifier.padding(top = 4.dp), small = true)
}

/**
 * The account at the top right of the main screens: "Settings" beside the user's initial, so it reads
 * as a menu and not a mystery letter (as the web). Below 360dp the word makes way.
 */
@Composable
fun AccountButton(onClick: () -> Unit) {
    val name = LocalUsername.current
    Row(
        Modifier.heightIn(min = 44.dp).plainClick(onClick = onClick).padding(start = 4.dp).semantics(mergeDescendants = true) { contentDescription = "Settings and usage" },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (screenWidthDp() >= 360) Text("Settings", style = Type.sm, color = t.muted, maxLines = 1)
        androidx.compose.foundation.layout.Box(Modifier.padding(vertical = 6.dp).size(32.dp).background(t.raise, Stud).border(1.dp, t.line, Stud), contentAlignment = Alignment.Center) {
            if (name.isEmpty()) BjIcon(Icons.Settings, tint = t.muted, size = 16.dp)
            else Text(name.take(1).uppercase(), style = Type.xl.copy(fontSize = 14.sp), color = t.fg)
        }
    }
}


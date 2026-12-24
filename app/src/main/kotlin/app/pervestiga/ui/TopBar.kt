package app.pervestiga.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** The app's navigation, so a back link can go to the screen the user came from (provided once by the signed-in tree). */
val LocalNav = androidx.compose.runtime.compositionLocalOf<androidx.navigation.NavHostController?> { null }

/**
 * A screen's top bar. `back` is the parent (a name and how to get there): the back link goes to the
 * screen the user came from instead when there is one, named for a main place ("‹ Figures"), as
 * the web's BackLink; with a back link the logo makes way for it, as phone apps do.
 */
@Composable
fun TopBar(onHome: (() -> Unit)?, back: Pair<String, () -> Unit>? = null, compactBack: Boolean = false, right: @Composable RowScope.() -> Unit = {}) {
    val nav = LocalNav.current
    val from = back?.let { nav?.previousBackStackEntry?.destination?.route }
    val label = back?.let { b -> if (from != null) app.pervestiga.core.placeName(from) ?: (if (from.startsWith("project/")) b.first else "Back") else b.first }
    val go: (() -> Unit)? = back?.let { b -> if (from != null) ({ nav?.popBackStack(); Unit }) else b.second }
    val width = screenWidthDp()
    // Narrow phones: tighter gaps so every action stays on screen (as the web's TopBar).
    val tight = width < 360
    Row(Modifier.fillMaxWidth().height(64.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(if (tight) 8.dp else 12.dp)) {
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (back == null) Logo(compact = false, onClick = onHome)
            // A crowded bar on a phone: chevron over the word "Back", as the web's compact BackLink.
            else if (compactBack && width < 600) Column(
                Modifier.widthIn(min = 44.dp).heightIn(min = 48.dp).plainClick(onClick = go!!).semantics { contentDescription = "Back to ${label!!}" },
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
            ) {
                BjIcon(Icons.Chevron, Modifier.graphicsLayer { rotationZ = 180f }, tint = t.muted, size = 18.dp)
                Text("Back", style = TextStyle(fontFamily = Type.sans, fontSize = 11.sp), color = t.muted, maxLines = 1)
            }
            else Row(Modifier.heightIn(min = 48.dp).plainClick(onClick = go!!).padding(end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                BjIcon(Icons.Chevron, Modifier.graphicsLayer { rotationZ = 180f }, tint = t.muted, size = 18.dp)
                Text(label!!, Modifier.padding(start = 4.dp), style = Type.sm, color = t.muted, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(if (compactBack && width < 600) (if (tight) 2.dp else 4.dp) else if (tight) 8.dp else 16.dp), content = right)
    }
}

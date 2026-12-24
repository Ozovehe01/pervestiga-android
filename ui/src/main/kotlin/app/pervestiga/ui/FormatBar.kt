package app.pervestiga.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledIconToggleButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.pervestiga.core.FormatState
import app.pervestiga.core.ListKind
import app.pervestiga.core.MarkdownFormat
import app.pervestiga.core.SHEET_FORMATS

// The note body's format bar (the web's format-bar.tsx; order and states from the shared spec):
// Undo, Redo, Heading, Bold, List, Checklist fixed, then a scrolling row of Italic, Strike, Quote,
// Indent, Outdent, Code, Math, Link and "+" (a sheet with Divider and Table). Material 3 toggle
// buttons: 40dp chips in 48dp targets, the active format a filled chip, disabled dimmed but >= 3:1
// (colours from core's EditorPalette, checked by EditorPaletteTest).

// The app's own icons (Icons.kt): the same grid, the same line.
private object Glyphs {
    val undo = Icons.icon("undo", "M7 4.5 4 7.5l3 3M4 7.5h7.5a4 4 0 0 1 0 8H8.5")
    val redo = Icons.icon("redo", "M13 4.5l3 3-3 3M16 7.5H8.5a4 4 0 0 0 0 8h3")
    val heading = Icons.icon("heading", "M5.25 4.5v11M14.75 4.5v11M5.25 10h9.5")
    val bold = Icons.icon("bold", "M6 4.5h5a2.75 2.75 0 0 1 0 5.5H6ZM6 10h5.75a2.75 2.75 0 0 1 0 5.5H6Z")
    val italic = Icons.icon("italic", "M9 4.5h4.5M6.5 15.5H11M11.5 4.5 8.5 15.5")
    val strike = Icons.icon("strike", "M13.75 4.5H8.5a2.7 2.7 0 0 0-2.4 3.9M12 10a2.75 2.75 0 0 1-.25 5.5H6M3.5 10h13")
    val bullets = Icons.icon("bullets", "M9 5h7.5M9 10h7.5M9 15h7.5M4 5h.6M4 10h.6M4 15h.6")
    val numbered = Icons.icon("numbered", "M10 5h6.5M10 10h6.5M10 15h6.5M3.5 4.2 5 3.4v4.4M3.4 12.2H6l-2.6 4.2h2.9")
    val checklist = Icons.icon("checklist", "m3.25 5.5 1.6 1.6 2.9-3.2M3.25 14l1.6 1.6 2.9-3.2M11 5.5h5.5M11 14h5.5")
    val quote = Icons.icon("quote", "M8.25 6H4.5v4h3.75ZM8.25 10c0 2.4-1 3.6-3 4.25M15.5 6h-3.75v4h3.75ZM15.5 10c0 2.4-1 3.6-3 4.25")
    val indent = Icons.icon("indent", "M3.5 4.5h13M10 10h6.5M3.5 15.5h13M3.75 7.75 6 10l-2.25 2.25")
    val outdent = Icons.icon("outdent", "M3.5 4.5h13M10 10h6.5M3.5 15.5h13M6 7.75 3.75 10 6 12.25")
    val math = Icons.icon("math", "M14.5 6.25V4.5H5.75L10.5 10l-4.75 5.5h8.75v-1.75")
    val divider = Icons.icon("divider", "M3.5 10h13")
    val table = Icons.icon("table", "M3.5 4.5h13v11h-13ZM3.5 8.5h13M10 8.5v7")
}

/** Accessible name of each command (the web's labels). */
fun formatLabel(f: MarkdownFormat): String = when (f) {
    MarkdownFormat.Heading -> "Heading"; MarkdownFormat.Bold -> "Bold"; MarkdownFormat.List -> "List"; MarkdownFormat.Checklist -> "Checklist"
    MarkdownFormat.Italic -> "Italic"; MarkdownFormat.Strike -> "Strikethrough"; MarkdownFormat.Quote -> "Quote"
    MarkdownFormat.Indent -> "Indent"; MarkdownFormat.Outdent -> "Outdent"; MarkdownFormat.Code -> "Code"; MarkdownFormat.Math -> "Math"
    MarkdownFormat.Link -> "Link"; MarkdownFormat.Divider -> "Divider"; MarkdownFormat.Table -> "Table"
}

private fun glyph(f: MarkdownFormat, s: FormatState): ImageVector? = when (f) {
    MarkdownFormat.Heading -> if (s.heading > 0) null else Glyphs.heading // at a heading, which: H1, H2, H3
    MarkdownFormat.Bold -> Glyphs.bold; MarkdownFormat.Italic -> Glyphs.italic; MarkdownFormat.Strike -> Glyphs.strike
    MarkdownFormat.List -> if (s.list == ListKind.Ordered) Glyphs.numbered else Glyphs.bullets
    MarkdownFormat.Checklist -> Glyphs.checklist; MarkdownFormat.Quote -> Glyphs.quote
    MarkdownFormat.Indent -> Glyphs.indent; MarkdownFormat.Outdent -> Glyphs.outdent
    MarkdownFormat.Code -> Icons.Code; MarkdownFormat.Math -> Glyphs.math; MarkdownFormat.Link -> Icons.Link
    MarkdownFormat.Divider -> Glyphs.divider; MarkdownFormat.Table -> Glyphs.table
}

/** Whether a command's button is lit for the format at the cursor (null: an action, never lit). */
private fun active(f: MarkdownFormat, s: FormatState): Boolean? = when (f) {
    MarkdownFormat.Heading -> s.heading > 0
    MarkdownFormat.Bold -> s.bold; MarkdownFormat.Italic -> s.italic; MarkdownFormat.Strike -> s.strike
    MarkdownFormat.List -> s.list == ListKind.Bullet || s.list == ListKind.Ordered
    MarkdownFormat.Checklist -> s.list == ListKind.Check
    MarkdownFormat.Quote -> s.quote; MarkdownFormat.Code -> s.code; MarkdownFormat.Math -> s.math; MarkdownFormat.Link -> s.link
    MarkdownFormat.Indent, MarkdownFormat.Outdent, MarkdownFormat.Divider, MarkdownFormat.Table -> null
}

/** Row order: the fixed part, then the scrolling part (the "+" sheet's formats are not in the row). */
private val FIXED = listOf(MarkdownFormat.Heading, MarkdownFormat.Bold, MarkdownFormat.List, MarkdownFormat.Checklist)
private val SCROLLING = MarkdownFormat.entries.filter { it !in FIXED && it !in SHEET_FORMATS }

/** One 48dp bar button. `checked` null: a plain action (Material icon button); else a toggle with the active chip. */
@Composable
private fun BarButton(label: String, checked: Boolean?, enabled: Boolean, onClick: () -> Unit, state: String? = null, content: @Composable () -> Unit) {
    val c = editorColors()
    val shape = CutXl
    // 40dp chip, 48dp touch target (Material's minimum interactive size).
    val m = Modifier.padding(horizontal = 4.dp).size(tap(40.dp)).semantics {
        contentDescription = label
        if (state != null) stateDescription = state
    }
    if (checked == null) {
        FilledIconButton(
            onClick = onClick, enabled = enabled, shape = shape, modifier = m,
            colors = IconButtonDefaults.filledIconButtonColors(
                containerColor = Color.Transparent, contentColor = c.glyph,
                disabledContainerColor = Color.Transparent, disabledContentColor = c.disabled,
            ),
        ) { content() }
    } else {
        FilledIconToggleButton(
            checked = checked, onCheckedChange = { onClick() }, enabled = enabled, shape = shape, modifier = m,
            colors = IconButtonDefaults.filledIconToggleButtonColors(
                containerColor = Color.Transparent, contentColor = c.glyph,
                disabledContainerColor = Color.Transparent, disabledContentColor = c.disabled,
                checkedContainerColor = c.chip, checkedContentColor = c.chipGlyph,
            ),
        ) { content() }
    }
}

@Composable
private fun FormatButton(f: MarkdownFormat, s: FormatState, onFormat: (MarkdownFormat) -> Unit) {
    val lit = active(f, s)
    val state = when (f) {
        MarkdownFormat.Heading -> if (s.heading > 0) "Heading ${s.heading}" else "Off"
        MarkdownFormat.List -> when (s.list) { ListKind.Bullet -> "Bulleted"; ListKind.Ordered -> "Numbered"; else -> "Off" }
        else -> lit?.let { if (it) "On" else "Off" }
    }
    val enabled = (f != MarkdownFormat.Indent && f != MarkdownFormat.Outdent) || s.list != null
    BarButton(formatLabel(f), checked = lit, enabled = enabled, onClick = { onFormat(f) }, state = state) {
        val g = glyph(f, s)
        if (g != null) Icon(g, contentDescription = null, modifier = Modifier.size(tap(22.dp).coerceAtLeast(16.dp)))
        else Text("H${s.heading}", style = TextStyle(fontFamily = Type.sans, fontSize = 16.sp, fontWeight = FontWeight.SemiBold))
    }
}

/** The bar for one Markdown block. `onMore` opens the Divider / Table sheet (held by the screen, which outlives focus). */
@Composable
fun FormatBar(block: MarkdownBlockState, modifier: Modifier = Modifier.topLine(t.line), onMore: () -> Unit) {
    val c = editorColors()
    val s = block.formats
    Row(
        Modifier.fillMaxWidth().background(c.bar).then(modifier).heightIn(min = tap(56.dp)).semantics { contentDescription = "Format" }.testTag("format-bar"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(Modifier.padding(start = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            BarButton("Undo", checked = null, enabled = block.canUndo, onClick = block::undo) { Icon(Glyphs.undo, null, Modifier.size(tap(22.dp).coerceAtLeast(16.dp))) }
            BarButton("Redo", checked = null, enabled = block.canRedo, onClick = block::redo) { Icon(Glyphs.redo, null, Modifier.size(tap(22.dp).coerceAtLeast(16.dp))) }
            FIXED.forEach { FormatButton(it, s, block::apply) }
        }
        Box(Modifier.width(1.dp).height(tap(28.dp)).background(c.disabled))
        Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()).padding(end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            SCROLLING.forEach { FormatButton(it, s, block::apply) }
            BarButton("More formats", checked = null, enabled = true, onClick = onMore) { Icon(Icons.Plus, null, Modifier.size(tap(22.dp).coerceAtLeast(16.dp))) }
        }
    }
}

/** The "+" sheet: block inserts (Divider, Table) as 56dp Material list rows. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FormatSheet(onPick: (MarkdownFormat) -> Unit, onDismiss: () -> Unit) {
    val c = editorColors()
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = c.bar, contentColor = c.text, scrimColor = c.bar.copy(alpha = 0.6f)) {
        androidx.compose.foundation.layout.Column(Modifier.padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(0.dp)) {
            SHEET_FORMATS.forEach { f ->
                ListItem(
                    headlineContent = { Text(formatLabel(f), style = Type.body) },
                    leadingContent = { glyph(f, FormatState())?.let { Icon(it, null, Modifier.size(24.dp)) } },
                    colors = ListItemDefaults.colors(containerColor = c.bar, headlineColor = c.text, leadingIconColor = c.glyph),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).plainClick { onPick(f) }.semantics { contentDescription = "Insert ${formatLabel(f)}" },
                )
            }
        }
    }
}

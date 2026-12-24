package app.pervestiga.ui

import androidx.compose.foundation.background
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import app.pervestiga.core.TextLook
import app.pervestiga.core.TextRun
import app.pervestiga.core.drawn
import app.pervestiga.core.legible
import app.pervestiga.core.reachable
import app.pervestiga.core.signs

/** Output in its colours, its links to be opened. */
internal fun dressed(lines: List<List<TextRun>>, t: Tokens, onPick: ((String) -> Unit)?): AnnotatedString = buildAnnotatedString {
    lines.forEachIndexed { i, l -> if (i > 0) append('\n'); append(dressed(l, t, onPick)) }
}
@JvmName("dressedLine")
internal fun dressed(line: List<TextRun>, t: Tokens, onPick: ((String) -> Unit)? = null): AnnotatedString = buildAnnotatedString {
    for (r in line) withStyle(r.style.span(t, r.text)) {
        val url = r.style.link
        if (url != null) withLink(LinkAnnotation.Url(reachable(url), TextLinkStyles(SpanStyle(textDecoration = TextDecoration.Underline)))) { append(signs(r.text)) }
        // Words the program underlined are there to be used (a command to give it): a tap puts them in the line being typed.
        else if (onPick != null && r.style.underline && r.text.isNotBlank()) withLink(LinkAnnotation.Clickable("pick", linkInteractionListener = { onPick(r.text.trim()) })) { append(signs(r.text)) }
        else append(signs(r.text))
    }
}

/** The sixteen colours are the app's own, the rest as every terminal has them. */
private fun colour(c: Int, t: Tokens): Color = when {
    c >= 0x1000000 -> Color(0xFF000000 or (c - 0x1000000).toLong())
    c < 16 -> t.terminal[c]
    c >= 232 -> (8 + (c - 232) * 10).let { Color(it, it, it) }
    else -> Color(step((c - 16) / 36), step((c - 16) / 6 % 6), step((c - 16) % 6))
}
private fun step(v: Int) = if (v == 0) 0 else 55 + v * 40
internal fun TextLook.span(t: Tokens, text: String): SpanStyle {
    // Bold in the eight plain colours is the bright one, as terminals have always shown it.
    val front = fg?.let { colour(if (bold && it < 8) it + 8 else it, t) }
    // A program that paints its ground black means the terminal's own.
    val back = bg?.takeIf { it != 0 }?.let { colour(it, t) }
    val ground = if (inverse) front ?: t.fg else back
    val ink = (if (inverse) back ?: t.shell else front ?: if (back != null) t.fg else null)?.let { c ->
        if (drawn(text)) c else legible(c.toArgb() and 0xffffff, (ground ?: t.shell).toArgb() and 0xffffff).let { if (it == c.toArgb() and 0xffffff) c else Color(0xFF000000 or it.toLong()) }
    } ?: Color.Unspecified
    return SpanStyle(
        color = if (dim && ink != Color.Unspecified) ink.copy(alpha = 0.65f) else if (dim) t.faint else ink,
        background = ground ?: Color.Unspecified,
        fontWeight = if (bold) FontWeight.Medium else null, fontStyle = if (italic) FontStyle.Italic else null,
        textDecoration = listOfNotNull(TextDecoration.Underline.takeIf { underline }, TextDecoration.LineThrough.takeIf { strike }).takeIf { it.isNotEmpty() }?.let(TextDecoration::combine),
    )
}

package app.pervestiga.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.pervestiga.core.AnswerPiece
import app.pervestiga.core.Referee
import app.pervestiga.core.RefereeView
import app.pervestiga.core.isOpenableLink

/*
 * The Referee in the Assistant's answer (the web's components/notes/referee-card.tsx): the standard it
 * researched, with its sources, and each review of the work. Set as part of the page, like a reviewer's
 * letter: what it decided and why, in words, between two hairlines; the marks behind them open on a tap.
 * The server sends them as plain lines (core's Referee reads them back); here they're drawn. Presentational only.
 */

/** The answer: markdown, with the Referee's lines drawn as reviews. */
@Composable
fun AnswerWithReferee(text: String) {
    val pieces = remember(text) { Referee.pieces(text) }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        pieces.forEachIndexed { i, p ->
            when (p) {
                is AnswerPiece.Markdown -> NoteMarkdown(p.text, emptyList()) {}
                is AnswerPiece.Referee -> RefereeReview(p.view, follows = pieces.getOrNull(i - 1).isSection())
            }
        }
    }
}

/** What it said while working: quiet text, with the Referee's lines drawn as reviews. */
@Composable
fun NarrationWithReferee(text: String) {
    val pieces = remember(text) { Referee.pieces(text) }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        pieces.forEachIndexed { i, p ->
            when (p) {
                is AnswerPiece.Markdown -> Text(p.text.replace("**", ""), style = Type.sm, color = t.muted)
                is AnswerPiece.Referee -> RefereeReview(p.view, follows = pieces.getOrNull(i - 1).isSection())
            }
        }
    }
}

private fun AnswerPiece?.isSection() = this is AnswerPiece.Referee && view !is RefereeView.Note

/** [follows]: right after another section, whose lower hairline is this one's upper one. */
@Composable
private fun RefereeReview(view: RefereeView, follows: Boolean) {
    when (view) {
        is RefereeView.Research -> Standard(view, follows)
        is RefereeView.Grade -> Review(view, follows)
        is RefereeView.Note -> Text(view.text, style = Type.sm, color = t.muted)
    }
}

private val TITLE = Type.body.copy(fontFamily = Type.display, fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.Medium)

/** A part of the page of its own: a hairline above and below, no box. */
@Composable
private fun Section(label: String, follows: Boolean, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth().semantics { contentDescription = label }) {
        if (!follows) Hairline()
        Column(Modifier.fillMaxWidth().padding(top = if (follows) 2.dp else 14.dp, bottom = 14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { content() }
        Hairline()
    }
}

@Composable
private fun Standard(view: RefereeView.Research, follows: Boolean) {
    Section("The standard the Referee researched", follows) {
        Text("The standard for this work", style = TITLE, color = t.fg)
        if (view.target.isNotEmpty()) Text(view.target, style = Type.sm, color = t.fg)
        Sources(view.sources)
        Text(
            "Set by the Referee from ${view.lookups} web lookup${if (view.lookups == 1) "" else "s"}${if (view.kept) ", and kept in memory" else ""}.",
            style = Type.xs, color = t.faint,
        )
    }
}

@Composable
private fun Review(view: RefereeView.Grade, follows: Boolean) {
    val (said, urls) = remember(view.text) { Referee.splitSources(view.text) }
    Section("Referee review: ${view.state.label.lowercase()}, ${view.score} out of 100", follows) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Referee’s review", style = TITLE, color = t.fg, modifier = Modifier.weight(1f))
            // Colour on the mark only, as everywhere: the words stay readable text.
            when (view.state) {
                RefereeView.State.Accepted -> BjIcon(Icons.Check, tint = t.ok, size = 14.dp)
                RefereeView.State.Guiding -> Unit
                else -> BjIcon(Icons.X, tint = t.fail, size = 14.dp)
            }
            Text(view.state.label, style = Type.sm, color = t.fg)
        }
        if (said.isNotEmpty()) NoteMarkdown(said, emptyList()) {}
        Sources(urls)
        Marks(view)
    }
}

/** The marks behind the decision: one quiet line, opened to the parts. */
@Composable
private fun Marks(view: RefereeView.Grade) {
    var open by rememberSaveable(view.score, view.text) { mutableStateOf(false) }
    val line = "Marked ${view.score} of 100. It passes at ${Referee.PASS}."
    if (view.parts.isEmpty()) return Text(line, style = Type.xs, color = t.faint)
    Column {
        Row(
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.heightIn(min = 40.dp).plainClick { open = !open }.semantics { stateDescription = if (open) "Open" else "Closed" },
        ) {
            Text(line, style = Type.xs, color = t.faint)
            BjIcon(Icons.Chevron, tint = t.faint, size = 12.dp, modifier = Modifier.rotate(if (open) 90f else 0f))
        }
        if (open) view.parts.forEachIndexed { i, p ->
            if (i > 0) Hairline()
            Part(p)
        }
    }
}

@Composable
private fun Part(p: RefereeView.Part) {
    val needs = p.name == "result" && p.got < Referee.RESULT_PASS
    val low = needs || p.got < p.most * 0.6
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp).semantics(mergeDescendants = true) {}) {
        Text(p.name.replaceFirstChar { it.uppercase() }, style = Type.xs, color = t.muted, modifier = Modifier.weight(1f))
        Text(
            "${p.got} of ${p.most}${if (needs) ", needs ${Referee.RESULT_PASS}" else ""}",
            style = if (low) Type.xs.copy(fontWeight = FontWeight.Medium) else Type.xs, color = if (low) t.fg else t.muted,
        )
    }
}

/** The pages it rests on, as links that read as the site and the page. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Sources(urls: List<String>) {
    if (urls.isEmpty()) return
    val open = LocalUriHandler.current
    FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp), modifier = Modifier.semantics { contentDescription = "Sources" }) {
        urls.forEach { u ->
            Text(
                Referee.sourceLabel(u), style = Type.xs.copy(textDecoration = TextDecoration.Underline), color = t.muted, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 260.dp).heightIn(min = 36.dp)
                    .plainClick(enabled = isOpenableLink(u)) { runCatching { open.openUri(u) } }
                    .padding(vertical = 9.dp),
            )
        }
    }
}

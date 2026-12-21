package app.pervestiga.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.pervestiga.core.RunLive
import app.pervestiga.core.firstSeries
import app.pervestiga.core.formatLogged
import app.pervestiga.core.progressOf
import kotlinx.serialization.json.JsonPrimitive

// The live training view under a running server cell (the web's components/code/live-training.tsx):
// the numbers the code logs as it goes (log(), or the losses a Hugging Face Trainer prints) drawn as
// they arrive, the progress bar's count and time left, and the GPU's use. Shown only while it runs.

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LiveTraining(live: RunLive) {
    val series = live.series.orEmpty().mapValues { (_, pts) -> pts.filter { it.size == 2 } }.filterValues { it.isNotEmpty() }
    val names = series.keys.toList()
    var picked by remember { mutableStateOf<String?>(null) }
    val name = picked?.takeIf { it in names } ?: firstSeries(names)
    val progress = progressOf(live.line)
    val gpu = live.gpu
    if (name == null && progress == null && gpu == null && live.warning == null) return
    val small = Type.output.copy(fontSize = Type.xs.fontSize)

    Column(Modifier.padding(top = 10.dp).fillMaxWidth().card().padding(horizontal = 16.dp, vertical = 14.dp)) {
        live.warning?.let { Text(it, Modifier.padding(bottom = if (name != null || progress != null || gpu != null) 12.dp else 0.dp), style = Type.sm, color = t.fg) }
        if (progress != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f).height(6.dp).background(t.tint, RoundedCornerShape(50))) {
                    Box(Modifier.fillMaxWidth(progress.done.toFloat() / progress.total).fillMaxHeight().background(t.fg, RoundedCornerShape(50)))
                }
                Text("${progress.done}/${progress.total}${progress.left?.let { " · $it left" } ?: ""}", Modifier.padding(start = 12.dp), style = small, color = t.muted)
            }
        }
        if (gpu != null) {
            Text(
                "GPU ${Math.round(gpu.util)}% · ${String.format(java.util.Locale.US, "%.1f", gpu.memUsedMiB / 1024)}/${Math.round(gpu.memTotalMiB / 1024)} GB",
                Modifier.padding(top = if (progress != null) 8.dp else 0.dp), style = small, color = t.muted,
            )
        }
        if (name != null) {
            val points = series[name]!!
            val last = points.last()
            Row(Modifier.padding(top = if (progress != null || gpu != null) 12.dp else 0.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(name, style = Type.output, color = t.fg)
                Text(" ${formatLogged(JsonPrimitive(last[1]))}", style = Type.output, color = t.fg)
                Text(" · ${last[0].toLong() + 1} logged", style = Type.sm, color = t.faint)
            }
            if (names.size > 1) {
                FlowRow(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (n in names) {
                        val on = n == name
                        Text(n, style = small, color = if (on) t.bg else t.muted, modifier = Modifier.background(if (on) t.fg else t.tint, RoundedCornerShape(50)).clickable { picked = n }.padding(horizontal = 10.dp, vertical = 5.dp))
                    }
                }
            }
            if (points.size > 1) SeriesCurve(name, points)
        }
    }
}

/** One logged number over the run: the 2px line of the note's Runs chart, its range in a gutter on the right. */
@Composable
private fun SeriesCurve(name: String, points: List<List<Double>>) {
    val values = points.map { it[1] }
    var lo = values.min(); var hi = values.max()
    if (lo == hi) { val pad = kotlin.math.abs(lo) * 0.05 + if (lo == 0.0) 1.0 else 0.0; lo -= pad; hi += pad }
    val first = points.first()[0]
    val span = maxOf(1.0, points.last()[0] - first)
    val ink = t.fg
    val small = Type.output.copy(fontSize = Type.xs.fontSize)
    Row(Modifier.padding(top = 10.dp).fillMaxWidth().height(120.dp)) {
        Canvas(Modifier.weight(1f).fillMaxHeight().semantics { contentDescription = "$name over ${points.last()[0].toLong() + 1} values, now ${formatLogged(JsonPrimitive(points.last()[1]))}" }) {
            val pad = 6f
            fun x(s: Double) = (pad + (s - first) * (size.width - 2 * pad) / span).toFloat()
            fun y(v: Double) = (pad + (hi - v) * (size.height - 2 * pad) / (hi - lo)).toFloat()
            val path = Path().apply { points.forEachIndexed { i, p -> if (i == 0) moveTo(x(p[0]), y(p[1])) else lineTo(x(p[0]), y(p[1])) } }
            drawPath(path, ink.copy(alpha = 0.85f), style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        Column(Modifier.width(56.dp).fillMaxHeight().padding(start = 8.dp), verticalArrangement = Arrangement.SpaceBetween, horizontalAlignment = Alignment.End) {
            Text(formatLogged(JsonPrimitive(hi)), style = small, color = t.faint, maxLines = 1)
            Text(formatLogged(JsonPrimitive(lo)), style = small, color = t.faint, maxLines = 1)
        }
    }
}

package app.pervestiga.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.pervestiga.core.DARK
import app.pervestiga.core.Depth
import app.pervestiga.core.ERROR_TEXT
import app.pervestiga.core.EdgeKind
import app.pervestiga.core.ErrorKind
import app.pervestiga.core.FOCUS_RING_GAP
import app.pervestiga.core.GraphNode
import app.pervestiga.core.HIT_RADIUS
import app.pervestiga.core.HOLLOW_STROKE
import app.pervestiga.core.LIGHT
import app.pervestiga.core.LabelBox
import app.pervestiga.core.ListGroup
import app.pervestiga.core.MapFilter
import app.pervestiga.core.MapGraph
import app.pervestiga.core.MapLens
import app.pervestiga.core.MapView
import app.pervestiga.core.MarkBox
import app.pervestiga.core.NodeMark
import app.pervestiga.core.NoteIndexItem
import app.pervestiga.core.PlacedNode
import app.pervestiga.core.Project
import app.pervestiga.core.Pt
import app.pervestiga.core.SourcedLink
import app.pervestiga.core.aroundGraph
import app.pervestiga.core.aroundList
import app.pervestiga.core.arrowHead
import app.pervestiga.core.buildGraph
import app.pervestiga.core.displayTitle
import app.pervestiga.core.edgeDash
import app.pervestiga.core.edgeEnds
import app.pervestiga.core.edgeWidth
import app.pervestiga.core.fitView
import app.pervestiga.core.hitNode
import app.pervestiga.core.labelsToShow
import app.pervestiga.core.layoutGraph
import app.pervestiga.core.listDate
import app.pervestiga.core.mapInk
import app.pervestiga.core.mapLabel
import app.pervestiga.core.mapSlice
import app.pervestiga.core.showArrow
import app.pervestiga.core.zoomAt
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// The Research map, in both apps: the notes and how they connect. Two lenses: Around a note
// (its neighbourhood, depth 1–3, the focus at the centre; the default when opened from a note)
// and Everything. Marks: hollow dot = unmarked, filled dot = successful, red dot = failed;
// size grows with connections. Edges are directed: links (solid), sub-notes (dashed), attempts
// (bold, always arrowed). Drag to pan, pinch or turn the wheel to zoom, tap a note for its preview
// (Open, Map around this). A screen reader reaches every note on the map, and "Map as list" shows
// the same map as rows. Layout runs on Dispatchers.Default, never the main thread. Each app has its
// own frame around it (the phone's: NoteMap.kt).

private const val TAP_SLOP_DP = 8f
private const val ARROW_DP = 7f

/** What the screen shows: the whole map, the lens's part of it and where each note sits. */
internal class Shown(val whole: MapGraph, val graph: MapGraph, val hops: Map<String, Int>?, val placed: List<PlacedNode>, val loose: List<GraphNode> = emptyList(), val hidden: Int = 0, val all: List<GraphNode> = graph.nodes) {
    val at = placed.associateBy { it.id }
    val byId = graph.nodes.associateBy { it.id }
}

/** Pure and off the main thread: graph, lens and the d3 layout (300 ticks). */
private fun compute(notes: List<NoteIndexItem>, links: List<SourcedLink>, lens: MapLens, focus: String?, depth: Int): Shown {
    val whole = buildGraph(notes, links)
    // A big map draws the most recent connected groups (the focus's first), up to MAP_MAX_NOTES (as on the web).
    if (lens == MapLens.Around && focus != null) {
        val a = aroundGraph(whole, focus, depth)
        val first = a.graph.nodes.filter { it.id == focus } + a.graph.nodes.filter { it.id != focus }
        val slice = mapSlice(MapGraph(first, a.graph.edges))
        return Shown(whole, slice.graph, a.hops, layoutGraph(slice.graph.nodes, slice.graph.edges, focus), hidden = slice.hidden, all = a.graph.nodes)
    }
    // Notes with no connection aren't scattered over the picture (where they'd look placed on purpose
    // and crowd the ones that connect): they're listed under it as "Not connected yet", as on the web.
    val loose = whole.nodes.filter { it.degree == 0 }
    val connected = whole.nodes.filter { it.degree > 0 }
    val slice = mapSlice(MapGraph(connected, whole.edges))
    return Shown(whole, slice.graph, null, layoutGraph(slice.graph.nodes, slice.graph.edges), loose, slice.hidden, connected)
}

/** The map's inks as Compose colours (core's mapInk, checked for WCAG AA in both themes). */
private class Inks(val note: Color, val success: Color, val failed: Color, val link: Color, val parent: Color, val derived: Color, val label: Color, val untitled: Color, val ring: Color, val bg: Color) {
    fun edge(k: EdgeKind) = when (k) { EdgeKind.Link -> link; EdgeKind.Parent -> parent; EdgeKind.Derived -> derived }
}

@Composable
private fun rememberInks(): Inks {
    val dark = t.dark
    val bg = t.bg
    val muted = t.muted
    return remember(dark, bg, muted) {
        val i = mapInk(if (dark) DARK else LIGHT)
        Inks(hex(i.note), hex(i.success), hex(i.failed), hex(i.link), hex(i.parent), hex(i.derived), hex(i.label), hex(i.untitled), muted, bg)
    }
}

/** How the map is looked at: the lens, what is picked, what is looked for. */
@Stable
internal class MapState(val focus: String?, depth: Int) {
    var lens by mutableStateOf(if (focus != null) MapLens.Around else MapLens.Everything)
    var depth by mutableIntStateOf(depth.coerceIn(Depth.MIN, Depth.MAX))
    var asList by mutableStateOf(false)
    var selected by mutableStateOf<String?>(null)
    // Find and filters (overview first, then filter, then details on demand; as on the web): what
    // doesn't match fades, so the picture keeps its shape.
    var filter by mutableStateOf(MapFilter())
    var centerOn by mutableStateOf<Pair<String, Int>?>(null)
    // Kept while a new lens or depth lays out, so the screen never blanks.
    var shown by mutableStateOf<Shown?>(null)

    val focusNode get() = shown?.whole?.nodes?.firstOrNull { it.id == focus }
    val title get() = focusNode?.takeIf { lens == MapLens.Around }?.let { "Around ${displayTitle(it.title)}" } ?: "Map"
    /** How many notes there are here, and what isn't in the picture. */
    val count get() = shown?.let { it.graph.nodes.size + it.hidden + it.loose.size }
    val hidden get() = shown?.takeIf { it.hidden > 0 && !asList }?.let { " The picture shows the ${it.graph.nodes.size} most recently edited connected notes; Map as list has all of them." }.orEmpty()

    fun turn() { asList = !asList; selected = null }
    fun look(l: MapLens) { lens = l; selected = null }
    fun reach(d: Int) { depth = d; selected = null }
    /** Goes to a note that was found: in the picture, or to its own map. */
    fun pick(id: String, onMapAround: (String) -> Unit) {
        if (shown?.byId?.containsKey(id) == true && !asList) { selected = id; centerOn = id to ((centerOn?.second ?: 0) + 1) } else onMapAround(id)
    }

    companion object {
        fun saver(focus: String?) = androidx.compose.runtime.saveable.listSaver<MapState, Any>(
            { listOf(it.lens.name, it.depth, it.asList) },
            { MapState(focus, it[1] as Int).apply { lens = MapLens.valueOf(it[0] as String); asList = it[2] as Boolean } },
        )
    }
}

@Composable
internal fun rememberMap(focus: String?, depth: Int, notes: List<NoteIndexItem>?, links: List<SourcedLink>?): MapState {
    val m = rememberSaveable(focus, saver = MapState.saver(focus)) { MapState(focus, depth) }
    LaunchedEffect(m, notes, links, m.lens, m.depth) {
        if (notes == null || links == null) return@LaunchedEffect
        m.shown = withContext(Dispatchers.Default) { compute(notes, links, m.lens, focus, m.depth) }
    }
    return m
}

@Composable
internal fun MapFind(m: MapState, projects: List<Project>, onMapAround: (String) -> Unit, modifier: Modifier = Modifier) {
    val s = m.shown ?: return
    val matches = m.matches()
    if (s.whole.nodes.isNotEmpty()) MapToolbar(m.filter, { m.filter = it }, s.whole.nodes, projects, matches?.size, { m.pick(it, onMapAround) }, modifier) { id -> s.byId.containsKey(id) }
}

@Composable
private fun MapState.matches(): Set<String>? {
    val (s, f) = shown to filter
    return remember(s, f) { if (s != null && f.filtering) s.graph.nodes.filter { f.matches(it) }.mapTo(HashSet()) { it.id } else null }
}

/** Around the note or everything, and how far. */
@Composable
internal fun MapLenses(m: MapState) {
    if (m.focus == null) return
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(24.dp)) {
        Segmented(MapLens.entries.map { it to it.label }, m.lens, m::look)
        if (m.lens == MapLens.Around) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Depth", Modifier.clearAndSetSemantics {}, style = Type.xs, color = t.muted)
            Segmented((Depth.MIN..Depth.MAX).map { it to "$it" }, m.depth, m::reach, name = { "Depth $it" })
        }
    }
}

/** The map itself, or its rows, with the notes that aren't connected under it and the one picked over its edge. */
@Composable
internal fun MapBody(m: MapState, count: Int?, projects: List<Project>, onOpenNote: (String) -> Unit, onMapAround: (String) -> Unit, modifier: Modifier = Modifier, attempts: Boolean = true) {
    val s = m.shown
    val (lens, focus) = m.lens to m.focus
    val matches = m.matches()
    Box(modifier) {
        Column(Modifier.fillMaxSize()) {
            when {
                count == 0 -> PageColumn { Muted("No notes yet.", Modifier.padding(vertical = 20.dp)) }
                s != null && lens == MapLens.Around && focus != null && m.focusNode == null ->
                    PageColumn { Text(ERROR_TEXT.getValue(ErrorKind.NotFound), Modifier.padding(vertical = 20.dp), style = Type.sm, color = t.fg) }
                s == null -> PageColumn { Working(if ((count ?: 0) > 0) "Laying out $count notes…" else "Loading…", Modifier.padding(vertical = 20.dp)) }
                m.asList -> if (s.graph.nodes.isNotEmpty() || s.loose.isNotEmpty()) MapList(s, lens, focus, m.depth, onOpenNote, m.filter)
                s.graph.nodes.isEmpty() -> if (s.loose.isNotEmpty()) PageColumn {
                    Notice(
                        "Nothing is connected yet. Write [[ and a note’s title in another note to link them, " + (if (attempts) "make a sub-note, or start a new attempt from a note’s menu" else "or make a sub-note") + "; the connections appear here.",
                        modifier = Modifier.padding(vertical = 12.dp), error = false,
                    )
                }
                else -> MapCanvas(
                    s, lens, focus, m.selected,
                    onSelect = { id -> if (id != null && id == m.selected) onOpenNote(id) else m.selected = id },
                    modifier = Modifier.weight(1f), found = matches, centerOn = m.centerOn,
                )
            }
            if (s != null && !m.asList && s.loose.isNotEmpty()) LooseNotes(s.loose, onOpenNote)
        }
        val pick = m.selected?.let { id -> s?.byId?.get(id) }
        if (pick != null && !m.asList) {
            PreviewSheet(
                pick,
                projectName = projects.firstOrNull { it.id == pick.projectId }?.name,
                isFocus = lens == MapLens.Around && pick.id == focus,
                onOpen = { onOpenNote(pick.id) },
                onMapAround = { onMapAround(pick.id) },
                onClose = { m.selected = null },
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }
    }
}

@Composable
private fun MapCanvas(s: Shown, lens: MapLens, focus: String?, selected: String?, onSelect: (String?) -> Unit, modifier: Modifier, found: Set<String>? = null, centerOn: Pair<String, Int>? = null) {
    val density = LocalDensity.current
    val dp = density.density
    var size by remember { mutableStateOf(IntSize.Zero) }
    var view by remember { mutableStateOf(MapView(1.0, 0.0, 0.0)) }
    var fitted by remember { mutableStateOf("") }
    var refit by remember { mutableIntStateOf(0) }
    val inks = rememberInks()
    val hit = HIT_RADIUS * dp
    val slop = TAP_SLOP_DP * dp
    val measurer = rememberTextMeasurer(0)
    // Each label is laid out once, plain and strong.
    val laid = remember(s, density) { HashMap<Pair<String, Boolean>, TextLayoutResult>() }
    fun label(text: String, strong: Boolean = false) = laid.getOrPut(text to strong) {
        measurer.measure(text, TextStyle(fontFamily = Type.sans, fontSize = (12 / density.fontScale).sp, fontWeight = if (strong) FontWeight.SemiBold else FontWeight.Normal), softWrap = false, maxLines = 1, density = density)
    }
    // The note a mouse is over: it and the notes it connects to stand out.
    var over by remember(s) { mutableStateOf<String?>(null) }
    val near = remember(s, over) { over?.let { o -> s.graph.edges.filter { it.source == o || it.target == o }.flatMapTo(hashSetOf(o)) { listOf(it.source, it.target) } } }
    val matches = found ?: near

    Column(modifier) {
        Hairline()
        Box(Modifier.fillMaxWidth().weight(1f).clipToBounds().onSizeChanged { size = it }) {
            if (size == IntSize.Zero) return@Box
            // Fit the map when it (or the screen) first becomes known, or a note comes or goes, and on Show all.
            val key = "${s.placed.hashCode()}:${size.width}x${size.height}:$refit"
            LaunchedEffect(key) {
                // Graph units are CSS px on the web; here they are dp, so fit in dp and scale to px.
                // Room on the right for the labels and at the bottom for the key and zoom buttons.
                val w = size.width / dp.toDouble()
                val fit = fitView(s.placed, w, size.height / dp.toDouble(), 32.0, extraRight = kotlin.math.min(150.0, w * 0.4), extraBottom = 72.0)
                view = MapView(fit.k * dp, fit.x * dp, fit.y * dp)
                fitted = key
            }
            if (fitted != key) return@Box
            // Centre on a note found with Find.
            LaunchedEffect(centerOn) {
                val id = centerOn?.first ?: return@LaunchedEffect
                val p = s.at[id] ?: return@LaunchedEffect
                val k = maxOf(view.k, dp.toDouble())
                view = MapView(k, size.width / 2.0 - p.x * k, size.height / 2.0 - p.y * k)
            }
            Canvas(
                Modifier.fillMaxSize()
                    .semantics { contentDescription = "Map of ${s.graph.nodes.size} ${if (s.graph.nodes.size == 1) "note" else "notes"}. Tap a note for its preview, or use Map as list." }
                    .pointerHoverIcon(if (over != null) PointerIcon.Hand else PointerIcon.Default)
                    // A mouse: its wheel zooms where it is, and what it is over is lit.
                    .pointerInput(s) {
                        awaitPointerEventScope {
                            while (true) {
                                val event = awaitPointerEvent()
                                val c = event.changes.first()
                                when (event.type) {
                                    PointerEventType.Scroll -> { view = zoomAt(view, WHEEL_STEP.pow(-c.scrollDelta.y.toDouble().coerceIn(-3.0, 3.0)), c.position.x.toDouble(), c.position.y.toDouble()); c.consume() }
                                    PointerEventType.Move, PointerEventType.Enter -> if (!c.pressed) over = hitNode(s.placed, view, c.position.x.toDouble(), c.position.y.toDouble(), OVER_DP * dp.toDouble())?.id
                                    PointerEventType.Exit -> over = null
                                }
                            }
                        }
                    }
                    .pointerInput(s) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            var moved = false
                            var multi = false
                            do {
                                val event = awaitPointerEvent()
                                val pressed = event.changes.filter { it.pressed }
                                if (pressed.size > 1) multi = true
                                if (pressed.isEmpty()) break
                                val zoom = event.calculateZoom()
                                val pan = event.calculatePan()
                                val c = event.calculateCentroid()
                                if (hypot((pressed[0].position.x - down.position.x).toDouble(), (pressed[0].position.y - down.position.y).toDouble()) > slop) moved = true
                                var v = view
                                if (zoom != 1f && c != Offset.Unspecified) v = zoomAt(v, zoom.toDouble(), c.x.toDouble(), c.y.toDouble())
                                v = v.pan(pan.x.toDouble(), pan.y.toDouble())
                                view = v
                                event.changes.forEach { if (it.positionChanged()) it.consume() }
                            } while (true)
                            if (!moved && !multi) onSelect(hitNode(s.placed, view, down.position.x.toDouble(), down.position.y.toDouble(), hit)?.id)
                        }
                    },
            ) {
                val v = view
                fun at(id: String) = s.at.getValue(id).let { Pt(v.sx(it.x), v.sy(it.y)) }
                fun rim(n: GraphNode) = n.radius * dp
                val zoom = v.k / dp // the web's view.k: CSS px per graph unit
                // Labels that fit without overlapping each other or another note's mark, the most
                // important first: selected, the focus, what Find picked out, then the most connected.
                fun text(n: GraphNode) = if (n.id == selected) displayTitle(n.title) else mapLabel(n.title)
                val labelled = run {
                    val rank = { n: GraphNode -> if (n.id == selected) 0 else if (lens == MapLens.Around && n.id == focus) 1 else if (matches?.contains(n.id) == true) 2 else 3 }
                    val items = s.graph.nodes.asSequence()
                        .filter { matches == null || it.id in matches || it.id == selected }
                        .sortedWith(compareBy<GraphNode>(rank).thenByDescending { it.degree })
                        .map { n -> val p = at(n.id); LabelBox(n.id, p.x + rim(n) + 6 * dp, p.y - 9 * dp, label(text(n)).size.width + 6.0 * dp) }
                        .filter { it.x < size.width && it.x + it.w > 0 && it.y < size.height && it.y + 18 * dp > 0 }
                        .toList()
                    val marks = s.graph.nodes.map { n -> val p = at(n.id); MarkBox(n.id, p.x, p.y, rim(n) + 2 * dp) }
                    labelsToShow(items, 18.0 * dp, marks)
                }
                val dim = { id: String -> matches != null && id !in matches && id != selected }
                for (e in s.graph.edges) {
                    val a = s.byId.getValue(e.source)
                    val b = s.byId.getValue(e.target)
                    val (from, to) = edgeEnds(at(e.source), at(e.target), rim(a), rim(b)) ?: continue
                    val color = inks.edge(e.kind).let { if (matches != null && (e.source !in matches || e.target !in matches)) it.copy(alpha = 0.14f) else it }
                    drawLine(color, from.offset(), to.offset(), (edgeWidth(e.kind) * dp).toFloat(), pathEffect = edgeDash(e.kind)?.let { d -> PathEffect.dashPathEffect(d.map { (it * dp).toFloat() }.toFloatArray()) })
                    if (showArrow(e.kind, lens, zoom)) {
                        drawArrow(arrowHead(from, to, ARROW_DP * dp.toDouble()), color)
                        if (e.mutual) drawArrow(arrowHead(to, from, ARROW_DP * dp.toDouble()), color)
                    }
                }
                for (n in s.graph.nodes) {
                    val p = at(n.id).offset()
                    val r = (n.radius * dp).toFloat()
                    val isFocus = lens == MapLens.Around && n.id == focus
                    val ringR = (rim(n) + FOCUS_RING_GAP * dp).toFloat()
                    if (isFocus || n.id == selected) drawPath(studAt(p, ringR), if (n.id == selected) inks.note else inks.ring, style = Stroke(HOLLOW_STROKE.toFloat() * dp))
                    val faded = dim(n.id)
                    if (faded) drawContext.canvas.saveLayer(androidx.compose.ui.geometry.Rect(p.x - ringR, p.y - ringR, p.x + ringR, p.y + ringR), androidx.compose.ui.graphics.Paint().apply { alpha = 0.2f })
                    drawNodeMark(n.mark, p, r, inks)
                    if (faded) drawContext.canvas.restore()
                    if (n.id in labelled) {
                        drawLabel(label(text(n), isFocus || n.id == selected), p + Offset(ringR + if (isFocus || n.id == selected) 5 * dp else 0f, 4 * dp), if (n.title.isBlank()) inks.untitled else inks.label, inks.bg)
                    }
                }
            }
            // One invisible 48dp target per note, for TalkBack: each note is reachable and named
            // ("Tokenizer test, failed, 4 connections"); a double tap opens its preview. Touch passes through.
            for (n in s.graph.nodes) {
                val isFocus = lens == MapLens.Around && n.id == focus
                Box(
                    Modifier
                        .offset { s.at.getValue(n.id).let { p -> IntOffset((view.sx(p.x) - hit).roundToInt(), (view.sy(p.y) - hit).roundToInt()) } }
                        .size((2 * HIT_RADIUS).dp)
                        .semantics {
                            contentDescription = if (isFocus) "${n.label}, this note" else n.label
                            role = Role.Button
                            onClick(label = "Preview") { onSelect(n.id); true }
                        },
                )
            }
            // The key (bottom left, plain text) and the zoom buttons (bottom right).
            Row(Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.SpaceBetween) {
                Box(Modifier.weight(1f, fill = false).padding(end = 10.dp).background(t.bg.copy(alpha = 0.8f)).padding(horizontal = 4.dp)) { Legend(inks) }
                Column(Modifier.width(tap(44.dp)).background(t.bg, CutMd).border(1.dp, t.line, CutMd)) {
                    val mid = { Pair(size.width / 2.0, size.height / 2.0) }
                    MapControl(Icons.Plus, "Zoom in") { val (cx, cy) = mid(); view = zoomAt(view, ZOOM_STEP, cx, cy) }
                    Hairline()
                    MapControl(Icons.Minus, "Zoom out") { val (cx, cy) = mid(); view = zoomAt(view, 1 / ZOOM_STEP, cx, cy) }
                    Hairline()
                    MapControl(Icons.Fit, "Show all") { refit++ }
                }
            }
        }
    }
}

private const val ZOOM_STEP = 1.25
private const val WHEEL_STEP = 1.18
/** How near a mouse has to come. */
private const val OVER_DP = 12.0

/** Notes with no connection yet: listed under the picture, each opening its note. */
@Composable
internal fun LooseNotes(nodes: List<GraphNode>, onOpenNote: (String) -> Unit) {
    val inks = rememberInks()
    Column(Modifier.fillMaxWidth().topLine(t.line).padding(vertical = 10.dp)) {
        PageColumn(maxWidth = Dp.Infinity) { Eyebrow("Not connected yet · ${nodes.size}") }
        Column(Modifier.fillMaxWidth().heightIn(max = tap(200.dp)).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
            nodes.forEach { n ->
                Row(
                    Modifier.fillMaxWidth().heightIn(min = tap(44.dp)).plainClick { onOpenNote(n.id) }.semantics { contentDescription = n.label },
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    MarkIcon(n.mark, inks)
                    Text(displayTitle(n.title), Modifier.clearAndSetSemantics {}, style = Type.body, color = if (n.title.isBlank()) t.muted else t.fg, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
private fun MapControl(icon: androidx.compose.ui.graphics.vector.ImageVector, name: String, onClick: () -> Unit) {
    Box(Modifier.size(tap(44.dp)).plainClick(onClick = onClick).semantics { contentDescription = name }, contentAlignment = Alignment.Center) {
        BjIcon(icon, tint = t.muted)
    }
}

private fun Pt.offset() = Offset(x.toFloat(), y.toFloat())

private fun DrawScope.drawArrow(points: List<Pt>, color: Color) {
    val path = Path().apply {
        moveTo(points[0].x.toFloat(), points[0].y.toFloat())
        lineTo(points[1].x.toFloat(), points[1].y.toFloat())
        lineTo(points[2].x.toFloat(), points[2].y.toFloat())
        close()
    }
    drawPath(path, color)
}

private fun DrawScope.drawNodeMark(mark: NodeMark, c: Offset, r: Float, inks: Inks) = when (mark) {
    NodeMark.Success -> outcomeStud(true, c, r, inks.success, inks.bg)
    NodeMark.Failed -> outcomeStud(false, c, r, inks.failed, inks.bg)
    NodeMark.Unmarked -> outcomeStud(null, c, r, inks.note, inks.bg)
}

/** Label text with a background-coloured halo (the web's stroke + paint-order), so lines never cut through it. [at]: where its first letter stands. */
private fun DrawScope.drawLabel(text: TextLayoutResult, at: Offset, color: Color, halo: Color) {
    val top = at - Offset(0f, text.firstBaseline)
    drawText(text, halo, top, drawStyle = Stroke(3.dp.toPx(), join = StrokeJoin.Round))
    drawText(text, color, top, drawStyle = Fill)
}

/** A note's mark at list and legend size (14dp box, radius 4.5 as on the web). */
@Composable
private fun MarkIcon(mark: NodeMark, inks: Inks) {
    Canvas(Modifier.size(14.dp).clearAndSetSemantics {}) { drawNodeMark(mark, center, 4.5.dp.toPx(), inks) }
}

@Composable
private fun Legend(inks: Inks, modifier: Modifier = Modifier) {
    @Composable fun item(name: String, icon: @Composable () -> Unit) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) { icon(); Text(name, style = Type.xs, color = t.muted) }
    }
    @Composable fun line(k: EdgeKind) {
        val color = inks.edge(k)
        Canvas(Modifier.size(18.dp, 8.dp).clearAndSetSemantics {}) {
            val y = size.height / 2
            drawLine(color, Offset(0f, y), Offset(size.width - 4.dp.toPx(), y), (edgeWidth(k) * density).toFloat(),
                pathEffect = edgeDash(k)?.let { d -> PathEffect.dashPathEffect(d.map { (it * density).toFloat() }.toFloatArray()) })
            if (k == EdgeKind.Derived) drawArrow(arrowHead(Pt(0.0, y.toDouble()), Pt(size.width.toDouble(), y.toDouble()), 5.dp.toPx().toDouble()), color)
        }
    }
    Row(
        modifier.horizontalScroll(rememberScrollState()).heightIn(min = 48.dp).semantics { contentDescription = "Key" },
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item("Successful") { MarkIcon(NodeMark.Success, inks) }
        item("Failed") { MarkIcon(NodeMark.Failed, inks) }
        item("Unmarked") { MarkIcon(NodeMark.Unmarked, inks) }
        item("Link") { line(EdgeKind.Link) }
        item("Sub-note") { line(EdgeKind.Parent) }
        item("Attempt") { line(EdgeKind.Derived) }
    }
}

/** Tap on a note: what it is and where to go next, over the map's lower edge. */
@Composable
private fun PreviewSheet(n: GraphNode, projectName: String?, isFocus: Boolean, onOpen: () -> Unit, onMapAround: () -> Unit, onClose: () -> Unit, modifier: Modifier) {
    val inks = rememberInks()
    Column(modifier.fillMaxWidth().background(t.bg).topLine(t.line).semantics { contentDescription = "Preview: ${n.label}" }) {
        PageColumn(Modifier.padding(top = 12.dp), maxWidth = Dp.Infinity) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MarkIcon(n.mark, inks)
                Text(displayTitle(n.title), Modifier.semantics { heading() }, style = Type.body.copy(fontWeight = FontWeight.SemiBold),
                    color = if (n.title.isBlank()) t.muted else t.fg, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            val outcome = n.outcome?.label ?: "Unmarked"
            val connections = if (n.degree == 1) "1 connection" else "${n.degree} connections"
            val facts = listOfNotNull(outcome, projectName, n.createdAt?.let { runCatching { "Created ${listDate(it)}" }.getOrNull() }, connections)
            Text(facts.joinToString(" · "), Modifier.padding(top = 4.dp), style = Type.xs, color = t.muted)
            Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                TextBtn("Open", onOpen, strong = true)
                if (!isFocus) TextBtn("Map around this", onMapAround)
                TextBtn("Close", onClose)
            }
        }
    }
}

/** The map as rows: every note (Everything), or the focus's neighbours by how they connect (Around). Each row a 48dp link. */
@Composable
private fun MapList(s: Shown, lens: MapLens, focus: String?, depth: Int, onOpenNote: (String) -> Unit, filter: MapFilter = MapFilter()) {
    val inks = rememberInks()
    val keep = { n: GraphNode -> !filter.filtering || filter.matches(n) }
    @Composable fun row(n: GraphNode) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = tap()).plainClick(role = Role.Button) { onOpenNote(n.id) }.clearAndSetSemantics {
                contentDescription = n.label; role = Role.Button; onClick { onOpenNote(n.id); true }
            },
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            MarkIcon(n.mark, inks)
            Text(displayTitle(n.title), Modifier.weight(1f), style = Type.body, color = if (n.title.isBlank()) t.muted else t.fg, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("${n.degree}", style = Type.xs, color = t.muted)
        }
    }
    // A lazy list: only the rows in view are made, however many notes there are.
    val groups: List<ListGroup>? = if (lens == MapLens.Around && focus != null) aroundList(s.whole, focus, depth) else null
    androidx.compose.foundation.lazy.LazyColumn(Modifier.fillMaxSize().topLine(t.line), contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 96.dp)) {
        if (groups != null) {
            if (groups.isEmpty()) item { PageColumn { Muted("Nothing connects to this note yet.", Modifier.padding(vertical = 20.dp)) } }
            groups.forEach { g ->
                val nodes = g.nodes.filter(keep)
                if (nodes.isEmpty()) return@forEach
                item(key = "g:" + g.group) { PageColumn { Text(g.group, Modifier.padding(top = 24.dp).semantics { heading() }, style = Type.xs, color = t.muted) } }
                items(nodes.size, key = { "${g.group}:${nodes[it].id}" }) { i -> PageColumn { if (i > 0) Hairline(); row(nodes[i]) } }
            }
        } else {
            val nodes = (s.all + s.loose).filter(keep)
            items(nodes.size, key = { nodes[it].id }) { i -> PageColumn { if (i > 0) Hairline(); row(nodes[i]) } }
        }
    }
}

/** Find a note, and show only some outcomes or one project: the rest fades (web: MapToolbar). */
@Composable
internal fun MapToolbar(filter: MapFilter, onFilter: (MapFilter) -> Unit, notes: List<GraphNode>, projects: List<app.pervestiga.core.Project>, matched: Int?, onPick: (String) -> Unit, modifier: Modifier = Modifier, inPicture: (String) -> Boolean) {
    val inks = rememberInks()
    val q = filter.find.trim().lowercase()
    val found = remember(q, notes) { if (q.isEmpty()) emptyList() else notes.filter { it.title.lowercase().contains(q) }.take(6) }
    var picking by remember { mutableStateOf(false) }
    val find: @Composable (Modifier) -> Unit = { room ->
        Row(
            room.heightIn(min = tap(44.dp)).background(t.raise, CutXl).border(1.dp, t.line, CutXl).padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            BjIcon(Icons.Search, tint = t.faint, size = 16.dp)
            androidx.compose.foundation.text.BasicTextField(
                filter.find, { onFilter(filter.copy(find = it)); picking = true },
                Modifier.weight(1f).semantics { contentDescription = "Find a note on the map" },
                textStyle = Type.sm.copy(color = t.fg), singleLine = true, cursorBrush = androidx.compose.ui.graphics.SolidColor(t.fg),
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Search),
                keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSearch = { found.firstOrNull()?.let { onPick(it.id); picking = false } }),
                decorationBox = { inner -> Box { if (filter.find.isEmpty()) Text("Find a note", style = Type.sm, color = t.faint); inner() } },
            )
            if (filter.find.isNotEmpty()) Box(Modifier.size(32.dp).plainClick { onFilter(filter.copy(find = "")) }.semantics { contentDescription = "Clear" }, contentAlignment = Alignment.Center) {
                BjIcon(Icons.X, tint = t.muted, size = 14.dp)
            }
        }
    }
    val hits: @Composable () -> Unit = {
            found.forEach { n ->
                Row(
                    Modifier.fillMaxWidth().heightIn(min = tap(44.dp)).plainClick { onPick(n.id); picking = false }.padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    MarkIcon(n.mark, inks)
                    Text(displayTitle(n.title), Modifier.weight(1f), style = Type.sm, color = t.fg, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (!inPicture(n.id)) Text("Map around it", style = Type.xs, color = t.faint)
                }
            }
    }
    val filters: @Composable () -> Unit = {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier.border(1.dp, t.line, CutLg).padding(2.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                for ((m, word) in listOf(NodeMark.Success to "Successful", NodeMark.Failed to "Failed", NodeMark.Unmarked to "Unmarked")) {
                    val on = m in filter.marks
                    Row(
                        Modifier.heightIn(min = tap(34.dp))
                            .background(if (on) t.line else androidx.compose.ui.graphics.Color.Transparent, CutMd)
                            .plainClick {
                                val next = if (on && filter.marks.size > 1) filter.marks - m else filter.marks + m
                                onFilter(filter.copy(marks = next))
                            }
                            .semantics { contentDescription = "$word notes"; selected = on }
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        MarkIcon(m, inks)
                        Text(word, style = Type.xs.copy(fontWeight = if (on) androidx.compose.ui.text.font.FontWeight.Medium else androidx.compose.ui.text.font.FontWeight.Normal), color = if (on) t.fg else t.muted)
                    }
                }
            }
            if (projects.isNotEmpty()) {
                var open by remember { mutableStateOf(false) }
                Box {
                    Row(
                        Modifier.heightIn(min = tap(40.dp)).background(t.raise, CutXl).border(1.dp, t.line, CutXl).plainClick { open = true }.padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        BjIcon(Icons.Folder, tint = t.muted, size = 14.dp)
                        Text(projects.firstOrNull { it.id == filter.project }?.name ?: "All projects", style = Type.xs, color = t.fg, maxLines = 1)
                    }
                    androidx.compose.material3.DropdownMenu(expanded = open, onDismissRequest = { open = false }, containerColor = t.raise) {
                        androidx.compose.material3.DropdownMenuItem(text = { Text("All projects", style = Type.sm, color = t.fg) }, onClick = { onFilter(filter.copy(project = null)); open = false })
                        projects.forEach { p -> androidx.compose.material3.DropdownMenuItem(text = { Text(p.name, style = Type.sm, color = t.fg) }, onClick = { onFilter(filter.copy(project = p.id)); open = false }) }
                    }
                }
            }
        }
    }
    val count: @Composable () -> Unit = {
        if (matched != null) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("$matched ${if (matched == 1) "match" else "matches"} in the picture", Modifier.semantics { liveRegion = androidx.compose.ui.semantics.LiveRegionMode.Polite }, style = Type.xs, color = t.muted)
            TextBtn("Clear", { onFilter(MapFilter()) }, style = Type.xs)
        }
    }
    BoxWithConstraints(modifier.fillMaxWidth().padding(bottom = 8.dp)) {
        // Where there is room it is one line, and what is found opens over the map.
        if (maxWidth >= 720.dp) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.width(280.dp)) {
                find(Modifier.fillMaxWidth())
                androidx.compose.material3.DropdownMenu(
                    expanded = picking && found.isNotEmpty(), onDismissRequest = { picking = false }, modifier = Modifier.width(280.dp), containerColor = t.raise, shape = CutMd,
                    properties = androidx.compose.ui.window.PopupProperties(focusable = false),
                ) { hits() }
            }
            filters()
            count()
        } else Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            find(Modifier.fillMaxWidth())
            if (picking && found.isNotEmpty()) Column(Modifier.fillMaxWidth().card()) { hits() }
            filters()
            count()
        }
    }
}

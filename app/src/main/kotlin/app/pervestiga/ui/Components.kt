package app.pervestiga.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.alpha
import androidx.compose.animation.core.animateFloat
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.pervestiga.core.APP_NAME
import app.pervestiga.core.Mark
import app.pervestiga.core.Wordmark

// The few shared pieces of UI, as the web's src/components/ui.tsx: a centred
// column, the logo, a top bar, and buttons. Every tap target is at least 48dp tall.

val t: Tokens @Composable get() = LocalTokens.current

/** max-w-[720px] px-5, centred. */
@Composable
fun PageColumn(modifier: Modifier = Modifier, maxWidth: Dp = 720.dp, content: @Composable ColumnScope.() -> Unit) {
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
        Column(modifier.widthIn(max = maxWidth).fillMaxWidth().padding(horizontal = 20.dp), content = content)
    }
}

private val MARK = PathParser().parsePathString(Mark.PATH).toPath()
private val NAME = PathParser().parsePathString(Wordmark.PATH).toPath()

/** The mark from brand.ts, a P that is a hammer, the same drawing the icons are made from, in the text colour. */
@Composable
fun LogoMark(size: Dp = 28.dp, color: Color = t.fg) {
    Canvas(Modifier.size(size)) {
        val s = this.size.width / Mark.VIEW_BOX
        scale(s, s, pivot = Offset.Zero) { drawPath(MARK, color) }
    }
}

/** The name, going home: its P is the hammer. `compact` is the mark alone. `height` is how tall its capitals stand. */
@Composable
fun Logo(compact: Boolean = false, height: Dp = 19.dp, onClick: (() -> Unit)? = null) {
    val color = t.fg
    Row(
        Modifier.heightIn(min = 48.dp).widthIn(min = 48.dp)
            .then(if (onClick != null) Modifier.plainClick(onClick = onClick).semantics { contentDescription = "$APP_NAME home" } else Modifier.semantics { contentDescription = APP_NAME }),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (compact) LogoMark()
        // Centred on its capitals; the g hangs below the line.
        else Canvas(Modifier.size(height * (Wordmark.WIDTH / 100).toFloat(), height)) {
            val s = this.size.height / 100
            scale(s, s, pivot = Offset.Zero) { drawPath(NAME, color) }
        }
    }
}

/** Header: logo (and an optional back link, e.g. "All notes") on the left, actions on the right. 64dp tall. */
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

/** The screen's width in dp, for phone layouts (the web's sm breakpoint is 600). */
@Composable
fun screenWidthDp(): Int = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp

/**
 * A toolbar action with its name always shown: on a phone the icon over a small label (the web's
 * stacked buttons), wider, the icon beside it.
 */
@Composable
fun LabeledAction(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit, description: String = label, tint: Color = t.muted) {
    if (screenWidthDp() < 600) Column(
        Modifier.widthIn(min = 44.dp).heightIn(min = 48.dp).plainClick(onClick = onClick).semantics(mergeDescendants = true) { contentDescription = description },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
    ) {
        BjIcon(icon, tint = tint, size = 18.dp)
        Text(label, style = TextStyle(fontFamily = Type.sans, fontSize = 11.sp), color = tint, maxLines = 1)
    }
    else Row(
        Modifier.heightIn(min = 44.dp).plainClick(onClick = onClick).padding(horizontal = 4.dp).semantics(mergeDescendants = true) { contentDescription = description },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        BjIcon(icon, tint = tint)
        Text(label, style = Type.xs, color = tint, maxLines = 1)
    }
}

/** Tap without a ripple (the web sets the tap highlight to transparent). */
fun Modifier.plainClick(enabled: Boolean = true, role: Role = Role.Button, onClick: () -> Unit): Modifier =
    this.clickable(interactionSource = null, indication = null, enabled = enabled, role = role, onClick = onClick)

/**
 * Secondary actions: text only. `strong` for a selected or emphasised one. text-sm, 48dp tall.
 * Pressed, it lights at once and dies away (drawn past its edges, so the layout doesn't move).
 */
@Composable
fun TextBtn(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    strong: Boolean = false,
    enabled: Boolean = true,
    style: TextStyle = Type.sm,
    center: Boolean = false,
    color: Color? = null,
    underline: Boolean = false,
    icon: androidx.compose.ui.graphics.vector.ImageVector? = null,
) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val lit = fading(pressed)
    val pill = t.tint
    Box(
        modifier.heightIn(min = 48.dp)
            .drawBehind {
                if (lit > 0f) {
                    val pad = 8.dp.toPx()
                    val h = minOf(size.height, 36.dp.toPx())
                    val outline = CutMd.createOutline(Size(size.width + 2 * pad, h), layoutDirection, this)
                    drawContext.canvas.save()
                    drawContext.canvas.translate(-pad, (size.height - h) / 2)
                    drawOutline(outline, pill, alpha = lit)
                    drawContext.canvas.restore()
                }
            }
            .clickable(interactionSource = source, indication = null, enabled = enabled, role = Role.Button, onClick = onClick)
            .alpha(if (enabled) 1f else 0.45f),
        contentAlignment = if (center) Alignment.Center else Alignment.CenterStart,
    ) {
        val ink = color ?: if (strong || pressed) t.fg else t.muted
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        if (icon != null) BjIcon(icon, tint = ink, size = 17.dp)
        Text(
            text, style = style.copy(textDecoration = if (underline) androidx.compose.ui.text.style.TextDecoration.Underline else null, fontWeight = if (strong) FontWeight.Medium else style.fontWeight),
            color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis,
            textAlign = if (center) TextAlign.Center else TextAlign.Start,
        )
        }
    }
}

/** Primary: the one main action (filled frost on iron). Soft: the action beside it. Neutral: outlined, for Stop. */
enum class ButtonVariant { Primary, Soft, Neutral }

/**
 * A filled button (the web's Button): a flat fill with cut corners; a press lights it.
 * [loading] shows it is working and holds it.
 */
@Composable
fun FilledBtn(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, variant: ButtonVariant = ButtonVariant.Primary, small: Boolean = false, loading: Boolean = false, icon: androidx.compose.ui.graphics.vector.ImageVector? = null, padding: Dp? = null) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val lit = fading(pressed)
    val shape = CutLg
    val active = enabled && !loading
    // small: an action at the end of a settings row (still a 44dp touch target).
    val base = modifier
        .height(if (small) 44.dp else 48.dp)
        .alpha(if (!enabled) 0.45f else if (loading) 0.85f else 1f)
    val styled = when (variant) {
        ButtonVariant.Primary -> base.background(lerp(t.fg, t.muted, 0.35f * lit), shape)
        ButtonVariant.Soft -> base.background(lerp(t.tint, t.line, lit), shape).border(BorderStroke(1.dp, t.line), shape)
        ButtonVariant.Neutral -> base.background(lerp(t.bg, t.tint, lit), shape).border(BorderStroke(1.dp, lerp(t.faint, t.muted, lit)), shape)
    }
    val ink = if (variant == ButtonVariant.Primary) t.bg else t.fg
    Box(
        styled.clickable(interactionSource = source, indication = null, enabled = active, role = Role.Button, onClick = onClick)
            .semantics { if (loading) stateDescription = "Working" }
            .padding(horizontal = padding ?: if (small) 16.dp else 20.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (loading) Busy(ink) else if (icon != null) BjIcon(icon, tint = ink, size = 17.dp)
            Text(text, style = TextStyle(fontFamily = Type.sans, fontSize = if (small) 14.sp else 15.sp, fontWeight = FontWeight.Medium), color = ink, maxLines = 1)
        }
    }
}

/**
 * Work in progress, said in words (the web's <Working>): the mark and the label, announced
 * politely. [detail] in mono beside it ("step 2 of 8").
 */
@Composable
fun Working(label: String, modifier: Modifier = Modifier, detail: String? = null) {
    Row(
        modifier.heightIn(min = 32.dp).semantics(mergeDescendants = true) { liveRegion = androidx.compose.ui.semantics.LiveRegionMode.Polite },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Busy()
        Text(
            label, Modifier.weight(1f, fill = false),
            style = Type.sm, color = t.muted,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        if (detail != null) Text(detail, style = Type.code.copy(fontSize = 12.sp), color = t.faint, maxLines = 1)
    }
}

/** Segmented control matching web's ui/index.tsx: a hairline track, the choice lit. */
@Composable
fun <T> Segmented(options: List<Pair<T, String>>, value: T, onChange: (T) -> Unit, modifier: Modifier = Modifier, name: (String) -> String = { it }) {
    val trackShape = CutLg
    val pillShape = CutMd
    Row(
        modifier.border(1.dp, t.line, trackShape).padding(2.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        options.forEach { (v, label) ->
            val on = v == value
            Box(
                Modifier
                    .heightIn(min = 34.dp)
                    .background(if (on) t.line else Color.Transparent, pillShape)
                    .plainClick { if (!on) onChange(v) }
                    .padding(horizontal = 10.dp, vertical = 6.dp)
                    .semantics { contentDescription = name(label); selected = on },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    label,
                    style = Type.xs.copy(fontWeight = if (on) FontWeight.Medium else FontWeight.Normal),
                    color = if (on) t.fg else t.muted,
                    maxLines = 1,
                )
            }
        }
    }
}

/** A part of the page of its own (the web's `card`): a hairline above and below. Never a box. */
fun Modifier.card(): Modifier = composed { topLine(t.line).bottomLine(t.line) }

/** A section's label above its card: plain words a step quieter than the text (the web's `eyebrow`). */
@Composable
fun Eyebrow(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier, style = Type.eyebrow, color = t.muted)

/** 1dp hairline in the line colour. */
@Composable
fun Hairline(modifier: Modifier = Modifier) = Box(modifier.fillMaxWidth().height(1.dp).background(t.line))

/** Draws a hairline under the content (border-b border-line). */
fun Modifier.bottomLine(color: Color): Modifier = drawBehind {
    drawLine(color, Offset(0f, size.height - 0.5.dp.toPx()), Offset(size.width, size.height - 0.5.dp.toPx()), 1.dp.toPx())
}

/** A hairline down the left edge (the folded steps under an answer). */
fun Modifier.leftLine(color: Color): Modifier = drawBehind {
    drawLine(color, Offset(0.5.dp.toPx(), 0f), Offset(0.5.dp.toPx(), size.height), 1.dp.toPx())
}

fun Modifier.topLine(color: Color): Modifier = drawBehind {
    drawLine(color, Offset(0f, 0.5.dp.toPx()), Offset(size.width, 0.5.dp.toPx()), 1.dp.toPx())
}

/** Inputs: 48dp, a bottom hairline that darkens on focus, 16sp (as the web's inputs), faint placeholder. */
@Composable
fun UnderlineField(
    value: String,
    onChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    keyboard: KeyboardOptions = KeyboardOptions.Default,
    actions: KeyboardActions = KeyboardActions.Default,
    password: Boolean = false,
    style: TextStyle = TextStyle(fontFamily = Type.sans, fontSize = 16.sp),
    icon: ImageVector? = null,
) {
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    BasicTextField(
        value = value,
        onValueChange = onChange,
        singleLine = true,
        textStyle = style.copy(color = t.fg),
        cursorBrush = SolidColor(t.fg),
        keyboardOptions = keyboard,
        keyboardActions = actions,
        visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None,
        interactionSource = source,
        modifier = modifier.fillMaxWidth().height(48.dp).bottomLine(if (focused) t.faint else t.line).semantics { contentDescription = placeholder },
        decorationBox = { inner ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (icon != null) BjIcon(icon, tint = t.faint)
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    if (value.isEmpty()) Text(placeholder, style = style, color = t.faint, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    inner()
                }
            }
        },
    )
}

@Composable
fun Gap(h: Dp) = Spacer(Modifier.height(h))

@Composable
fun Muted(text: String, modifier: Modifier = Modifier, style: TextStyle = Type.sm, color: Color = t.muted) =
    Text(text, modifier, style = style, color = color)

/** A screen's background, edge to edge, content inside the safe area. */
@Composable
fun Screen(content: @Composable BoxScope.() -> Unit) {
    Box(
        Modifier.fillMaxWidth().then(Modifier.background(t.bg))
            .then(Modifier.padding(0.dp)),
        content = content,
    )
}

// ------------------------------------------------------------------ the Assistant at work
// (the web's .shimmer-text and .skeleton): a light sweeping across the status words, and the shape of
// the reply before its first words. Still when the phone's animations are off.

/** Whether the phone allows animation (Settings → Accessibility → Remove animations sets the scale to 0). */
@Composable
fun motionAllowed(): Boolean {
    val context = androidx.compose.ui.platform.LocalContext.current
    return remember { android.provider.Settings.Global.getFloat(context.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) != 0f }
}

@Composable
fun ShimmerText(text: String, modifier: Modifier = Modifier, style: TextStyle = Type.sm) {
    if (!motionAllowed()) { Text(text, modifier, style = style, color = t.muted, maxLines = 1, overflow = TextOverflow.Ellipsis); return }
    val shift by androidx.compose.animation.core.rememberInfiniteTransition(label = "shimmer").animateFloat(
        initialValue = -1f, targetValue = 2f,
        animationSpec = androidx.compose.animation.core.infiniteRepeatable(androidx.compose.animation.core.tween(2000, easing = androidx.compose.animation.core.LinearEasing)),
        label = "shimmer",
    )
    val muted = t.muted; val fg = t.fg
    Text(
        text, modifier, maxLines = 1, overflow = TextOverflow.Ellipsis,
        style = style.copy(brush = object : androidx.compose.ui.graphics.ShaderBrush() {
            override fun createShader(size: androidx.compose.ui.geometry.Size): androidx.compose.ui.graphics.Shader {
                val w = size.width.coerceAtLeast(1f)
                val x = shift * w
                return androidx.compose.ui.graphics.LinearGradientShader(
                    Offset(x - w * 0.35f, 0f), Offset(x + w * 0.35f, 0f),
                    listOf(muted, fg, muted), listOf(0f, 0.5f, 1f),
                )
            }
        }),
    )
}

/** Three lines in the shape of the reply that's coming (before the Assistant's first words). */
@Composable
fun SkeletonLines() {
    val a = if (motionAllowed()) {
        val v by androidx.compose.animation.core.rememberInfiniteTransition(label = "skeleton").animateFloat(
            initialValue = 0.45f, targetValue = 1f,
            animationSpec = androidx.compose.animation.core.infiniteRepeatable(androidx.compose.animation.core.tween(900), androidx.compose.animation.core.RepeatMode.Reverse),
            label = "skeleton",
        )
        v
    } else 1f
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (f in listOf(0.92f, 0.78f, 0.54f)) Box(Modifier.fillMaxWidth(f).height(12.dp).graphicsLayer { alpha = a }.background(t.tint, CutSm))
    }
}

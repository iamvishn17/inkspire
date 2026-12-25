package com.inkspire.studio.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.inkspire.studio.*
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

class Shortcut(val id: String, val label: String, val icon: String, val on: (Studio) -> Boolean = { false }, val run: (Studio, Actions) -> Unit)

private val COMMANDS = listOf(
    Shortcut("undo", "Undo", "undo") { s, _ -> s.undo() },
    Shortcut("redo", "Redo", "redo") { s, _ -> s.redo() },
    Shortcut("lastTool", "Last tool", "history") { s, _ -> s.pickLastTool() },
    Shortcut("swap", "Swap colours", "swap") { s, _ -> s.swapColors() },
    Shortcut("newLayer", "New layer", "plus") { s, _ -> s.addLayer(0) },
    Shortcut("merge", "Merge down", "mergeDown") { s, _ -> s.layer(Op.MERGE_DOWN) },
    Shortcut("clear", "Clear layer", "trash") { s, _ -> s.layer(Op.CLEAR) },
    Shortcut("copy", "Copy", "copy") { s, _ -> s.layer(Op.COPY) },
    Shortcut("paste", "Paste", "paste") { s, _ -> s.layer(Op.PASTE) },
    Shortcut("deselect", "Deselect", "deselect") { s, _ -> s.deselect() },
    Shortcut("fit", "Fit to screen", "fit") { s, _ -> s.view.fit(); s.canvas?.requestRender() },
    Shortcut("mirror", "Mirror view", "flipH", { it.view.flipped }) { s, _ -> s.view.flipped = !s.view.flipped; s.canvas?.requestRender() },
    Shortcut("symmetry", "Symmetry", "symmetry", { it.symmetry != 0 }) { s, _ -> s.setSymmetry(if (s.symmetry == 0) 1 else 0) },
    Shortcut("panels", "Hide panels", "panelL") { s, _ -> s.togglePanels() },
    Shortcut("brush", "Edit brush", "sliders") { _, a -> a.dialog = "brush" },
    Shortcut("colour", "Colour", "color") { _, a -> a.dialog = "color" },
    Shortcut("save", "Save", "save") { _, a -> a.save() },
    Shortcut("home", "Home", "home") { _, a -> a.home() }
)

fun shortcut(id: String, s: Studio): Shortcut? = when {
    id.startsWith("tool:") -> Tool.entries.firstOrNull { it.name == id.substring(5) }?.let { t -> Shortcut(id, t.label, t.icon, { it.tool == t }) { st, _ -> st.pickTool(t) } }
    id.startsWith("brush:") -> s.brushes[id.substring(6)]?.let { b -> Shortcut(id, b.name, Tool.entries.firstOrNull { it.group == b.group }?.icon ?: "brush", { it.tool.group == b.group && it.activeBrush.id == b.id }) { st, _ -> st.pickBrush(b) } }
    else -> COMMANDS.firstOrNull { it.id == id }
}

/**
 * A fan of shortcuts opening from the top-left corner. Hold and flick: crossing the rim, or letting
 * go over a slice, picks it. A plain tap keeps the fan open for tapping.
 */
class WheelState {
    var open by mutableStateOf(false)
    var pinned by mutableStateOf(false)
    var hot by mutableIntStateOf(-1)
    var origin by mutableStateOf(Offset.Zero)
    var button = Rect.Zero
}

private const val FROM = -4f
private const val SPAN = 98f
private const val INNER = 62f
private const val OUTER = 236f

private fun slice(d: Offset, n: Int, px: Float): Int {
    if (hypot(d.x, d.y) < INNER * px * 0.8f) return -1
    val a = Math.toDegrees(atan2(d.y, d.x).toDouble()).toFloat()
    if (a < FROM - 25 || a > FROM + SPAN + 25) return -1          // forgiving at both ends of the fan
    return ((a - FROM) / SPAN * n).toInt().coerceIn(0, n - 1)
}

@Composable
fun WheelButton(s: Studio, a: Actions, w: WheelState) {
    val c = Ink.c
    val haptic = LocalHapticFeedback.current
    val px = LocalDensity.current.density
    Box(
        Modifier.systemGestureExclusion().size(40.dp, 36.dp).clip(RoundedCornerShape(7.dp)).background(if (w.open) c.accent else c.raised)
            .onGloballyPositioned { w.button = it.boundsInRoot(); w.origin = w.button.center }
            .semantics { contentDescription = "Quick wheel"; onClick { w.pinned = !w.open; w.open = !w.open; true } }
            .pointerInput(px) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    down.consume()
                    if (w.open) { w.open = false; w.pinned = false; do { val e = awaitPointerEvent(); e.changes.forEach { it.consume() } } while (e.changes.any { it.pressed }); return@awaitEachGesture }
                    val t0 = System.currentTimeMillis()
                    val center = Offset(size.width / 2f, size.height / 2f)
                    var moved = false
                    w.hot = -1; w.pinned = false; w.open = true
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    fun pick(i: Int) { w.open = false; shortcut(s.wheel[i], s)?.run?.invoke(s, a); haptic.performHapticFeedback(HapticFeedbackType.LongPress) }
                    while (true) {
                        val e = awaitPointerEvent()
                        val ch = e.changes.firstOrNull { it.id == down.id } ?: break
                        if (!ch.pressed && ch.isConsumed) { w.open = false; break }      // the system took the gesture over
                        ch.consume()
                        val d = ch.position - center
                        if (d.getDistance() > 18 * px) moved = true
                        val i = slice(d, s.wheel.size, px)
                        if (i != w.hot) { w.hot = i; if (i >= 0) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove) }
                        if (i >= 0 && d.getDistance() > OUTER * px * 0.86f) {
                            pick(i)
                            while (e.changes.any { it.pressed }) { val r = awaitPointerEvent(); r.changes.forEach { it.consume() }; if (r.changes.none { it.pressed }) break }
                            break
                        }
                        if (!ch.pressed) {
                            if (i >= 0) pick(i) else if (!moved && System.currentTimeMillis() - t0 < 350) w.pinned = true else w.open = false
                            break
                        }
                    }
                }
            }, contentAlignment = Alignment.Center
    ) { Ico("wheel", if (w.open) c.onAccent else c.text, 22.dp) }
}

/** Drawn over the whole workspace, so the fan can cover panels and canvas alike. */
@Composable
fun WheelOverlay(s: Studio, a: Actions, w: WheelState, rootOrigin: Offset) {
    if (!w.open) return
    val c = Ink.c
    val px = LocalDensity.current.density
    val o = w.origin - rootOrigin
    val items = s.wheel.map { shortcut(it, s) }
    val n = items.size
    val step = SPAN / n
    Box(Modifier.fillMaxSize().then(if (w.pinned) Modifier.background(c.shell.copy(alpha = 0.35f)).pointerInput(n) {
        awaitEachGesture {
            val d = awaitFirstDown(); d.consume()
            val i = slice(d.position - o, n, px)
            w.open = false; w.pinned = false
            if (i >= 0 && (d.position - o).getDistance() < OUTER * px) items[i]?.run?.invoke(s, a)
        }
    } else Modifier)) {
        Canvas(Modifier.fillMaxSize()) {
            for (i in 0 until n) {
                val hot = i == w.hot; val on = items[i]?.on?.invoke(s) == true
                val r0 = INNER * px; val r1 = (if (hot) OUTER + 12 else OUTER) * px
                val a0 = FROM + step * i + 0.45f; val sw = step - 0.9f
                val p = Path().apply { arcTo(Rect(o.x - r1, o.y - r1, o.x + r1, o.y + r1), a0, sw, true); arcTo(Rect(o.x - r0, o.y - r0, o.x + r0, o.y + r0), a0 + sw, -sw, false); close() }
                drawPath(p, if (hot) c.accent else if (on) c.accentSoft else c.panel.copy(alpha = 0.95f))
                drawPath(p, if (hot || on) c.accent else c.line, style = Stroke(1.2f * px))
            }
        }
        items.forEachIndexed { i, it ->
            val ang = (FROM + step * (i + 0.5f)) * PI.toFloat() / 180
            val r = OUTER * px * 0.76f
            val hot = i == w.hot
            Box(Modifier.offset { IntOffset((o.x + cos(ang) * r - 14 * px).roundToInt(), (o.y + sin(ang) * r - 14 * px).roundToInt()) }.size(28.dp).then(if (w.pinned) Modifier.semantics { contentDescription = "Wheel ${it?.label}"; onClick { w.open = false; w.pinned = false; it?.run?.invoke(s, a); true } } else Modifier), contentAlignment = Alignment.Center) { Ico(it?.icon ?: "close", if (hot) c.onAccent else c.text, if (hot) 28.dp else 24.dp) }
        }
        val name = items.getOrNull(w.hot)?.label
        if (name != null) {
            val ang = (FROM + step * (w.hot + 0.5f)) * PI.toFloat() / 180
            Box(Modifier.offset { IntOffset((o.x + cos(ang) * (OUTER + 26) * px).roundToInt().coerceAtLeast((8 * px).toInt()), (o.y + sin(ang) * (OUTER + 26) * px - 12 * px).roundToInt().coerceAtLeast(0)) }
                .shadow(8.dp, RoundedCornerShape(8.dp)).clip(RoundedCornerShape(8.dp)).background(c.accent).padding(horizontal = 12.dp, vertical = 7.dp)) { Label(name, color = c.onAccent, style = Ink.strong) }
        }
        if (w.pinned) Row(Modifier.offset { IntOffset((14 * px).toInt(), (o.y + (OUTER + 22) * px).roundToInt()) }, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextBtn("Home", icon = "home") { w.open = false; w.pinned = false; a.home() }
            TextBtn("Customise", icon = "settings") { w.open = false; w.pinned = false; a.dialog = "wheel" }
        }
    }
}

/** Choose what each slice does: any tool, any single brush, or a command. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun WheelEditor(s: Studio, onClose: () -> Unit) {
    val c = Ink.c
    var slot by remember { mutableIntStateOf(0) }
    var tab by remember { mutableIntStateOf(0) }
    val ids = s.wheel
    slot = slot.coerceIn(0, ids.size - 1)
    InkDialog("Quick wheel", onClose, width = 620.dp, confirm = "Done", cancel = null, onConfirm = onClose, extra = { TextBtn("Reset") { s.resetWheel() } }) {
        Label("Pick a slice, then what it should do. The first slice points right, the last points down.", color = c.dim, style = Ink.small, lines = 3)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            ids.forEachIndexed { i, id ->
                val k = shortcut(id, s)
                Column(Modifier.width(76.dp).clip(RoundedCornerShape(8.dp)).background(if (i == slot) c.accentSoft else c.field).border(1.dp, if (i == slot) c.accent else c.line, RoundedCornerShape(8.dp)).clickable { slot = i }.padding(6.dp), horizontalAlignment = Alignment.CenterHorizontally) { Ico(k?.icon ?: "close"); Label(k?.label ?: "Empty", style = Ink.small) }
            }
        }
        InkSlider("Number of slices", ids.size.toFloat(), 3f, 9f) { s.setWheelSize(it.roundToInt()) }
        Segments(listOf(0, 1, 2), tab, label = { listOf("Tools", "Brushes", "Commands")[it] }) { tab = it }
        val list = when (tab) {
            0 -> Tool.entries.map { "tool:${it.name}" }
            1 -> s.brushes.groups.flatMap { g -> s.brushes.list(g.name) }.map { "brush:${it.id}" }
            else -> COMMANDS.map { it.id }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            list.forEach { id ->
                val k = shortcut(id, s) ?: return@forEach
                val on = ids[slot] == id
                Row(Modifier.clip(RoundedCornerShape(7.dp)).background(if (on) c.accent else c.raised).clickable { s.setWheelSlot(slot, id) }.heightIn(min = 38.dp).padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) { Ico(k.icon, if (on) c.onAccent else c.dim, 17.dp); Spacer(Modifier.width(7.dp)); Label(k.label, color = if (on) c.onAccent else c.text) }
            }
        }
    }
}

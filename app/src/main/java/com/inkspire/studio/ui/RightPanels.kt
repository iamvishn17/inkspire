package com.inkspire.studio.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.inkspire.studio.*
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin

// ---------------------------------------------------------------------- colour
@Composable
fun ColorPanel(s: Studio, modifier: Modifier = Modifier) {
    val c = Ink.c
    var tab by remember { mutableIntStateOf(0) }
    Column(modifier.fillMaxWidth().padding(horizontal = 8.dp).padding(bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Segments(listOf(0, 1, 2), tab, label = { listOf("Wheel", "Sliders", "Swatches")[it] }) { tab = it }
        when (tab) {
            0 -> ColorWheel(s, Modifier.fillMaxWidth().heightIn(max = 250.dp).aspectRatio(1f, true).align(Alignment.CenterHorizontally))
            1 -> ColorSliders(s)
            else -> SwatchGrid(s, s.swatches, true)
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            ColorChips(s)
            HexField(s, Modifier.weight(1f))
            IconBtn("swap", "Swap colours", size = 32.dp, glyph = 17.dp) { s.swapColors() }
            IconBtn("plus", "Keep this colour in swatches", size = 32.dp, glyph = 17.dp) { s.addSwatch(s.color) }
        }
        if (s.recent.isNotEmpty()) SwatchGrid(s, s.recent.take(12), false)
    }
}

@Composable
private fun HexField(s: Studio, modifier: Modifier) {
    val now = "%06X".format(s.color and 0xFFFFFF)
    var t by remember(now) { mutableStateOf(now) }
    fun apply() { t.removePrefix("#").toLongOrNull(16)?.let { if (t.removePrefix("#").length == 6) s.pickColor(it.toInt()) } }
    Field(t, { v -> t = v.uppercase().filter { it in "0123456789ABCDEF#" }.take(7); if (t.removePrefix("#").length == 6) apply() }, modifier, onDone = { apply() })
}

/** Hue ring around a saturation and brightness square. */
@Composable
fun ColorWheel(s: Studio, modifier: Modifier = Modifier) {
    val hsv = s.hsv(s.color)
    val hue = s.hue
    val sweep = remember { Brush.sweepGradient(List(13) { Color.hsv(it * 30f % 360, 1f, 1f) }) }
    Canvas(modifier.semantics { contentDescription = "Colour wheel" }.pointerInput(Unit) {
        awaitEachGesture {
            val d = awaitFirstDown()
            d.consume()
            val w = min(size.width, size.height).toFloat(); val r = w / 2; val ox = size.width / 2f; val oy = size.height / 2f
            val ring = w * 0.095f; val half = (r - ring - w * 0.025f) * 0.7071f
            val onRing = hypot(d.position.x - ox, d.position.y - oy) > r - ring * 1.3f
            fun set(p: Offset) {
                val now = s.hsv(s.color)
                if (onRing) { val a = Math.toDegrees(atan2(p.y - oy, p.x - ox).toDouble()).toFloat(); s.pickHsv((a + 360) % 360, now[1], now[2]) }
                else s.pickHsv(s.hue, ((p.x - ox + half) / (2 * half)).coerceIn(0f, 1f), (1 - (p.y - oy + half) / (2 * half)).coerceIn(0f, 1f))
            }
            set(d.position)
            drag(d.id) { it.consume(); set(it.position) }
        }
    }) {
        val w = min(size.width, size.height); val r = w / 2; val ring = w * 0.095f; val half = (r - ring - w * 0.025f) * 0.7071f; val o = center
        drawCircle(sweep, r - ring / 2, o, style = Stroke(ring))
        val tl = Offset(o.x - half, o.y - half); val sq = Size(half * 2, half * 2)
        drawRect(Color.hsv(hue, 1f, 1f), tl, sq)
        drawRect(Brush.horizontalGradient(listOf(Color.White, Color.White.copy(alpha = 0f)), tl.x, tl.x + sq.width), tl, sq)
        drawRect(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0f), Color.Black), tl.y, tl.y + sq.height), tl, sq)
        val a = (hue * PI / 180).toFloat()
        fun dot(p: Offset, k: Float, f: Color) { drawCircle(Color.Black.copy(alpha = 0.45f), k + 1.5.dp.toPx(), p); drawCircle(Color.White, k, p); drawCircle(f, k - 2.dp.toPx(), p) }
        dot(Offset(o.x + cos(a) * (r - ring / 2), o.y + sin(a) * (r - ring / 2)), ring * 0.55f, Color.hsv(hue, 1f, 1f))
        dot(Offset(tl.x + hsv[1] * sq.width, tl.y + (1 - hsv[2]) * sq.height), 7.dp.toPx(), rgb(s.color))
    }
}

@Composable
private fun ColorSliders(s: Studio) {
    val h = s.hsv(s.color)
    val r = s.color shr 16 and 255; val g = s.color shr 8 and 255; val b = s.color and 255
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Bar("H", s.hue / 360, "${s.hue.toInt()}°", List(7) { Color.hsv(it * 60f % 360, 1f, 1f) }) { s.pickHsv(it * 359.9f, h[1], h[2]) }
        Bar("S", h[1], "${(h[1] * 100).toInt()}", listOf(Color.hsv(s.hue, 0f, h[2]), Color.hsv(s.hue, 1f, h[2]))) { s.pickHsv(s.hue, it, h[2]) }
        Bar("V", h[2], "${(h[2] * 100).toInt()}", listOf(Color.Black, Color.hsv(s.hue, h[1], 1f))) { s.pickHsv(s.hue, h[1], it) }
        Spacer(Modifier.height(3.dp))
        Bar("R", r / 255f, "$r", listOf(Color(0, g, b), Color(255, g, b))) { s.pickColor((it * 255 + .5f).toInt() shl 16 or (g shl 8) or b) }
        Bar("G", g / 255f, "$g", listOf(Color(r, 0, b), Color(r, 255, b))) { s.pickColor(r shl 16 or ((it * 255 + .5f).toInt() shl 8) or b) }
        Bar("B", b / 255f, "$b", listOf(Color(r, g, 0), Color(r, g, 255))) { s.pickColor(r shl 16 or (g shl 8) or (it * 255 + .5f).toInt()) }
    }
}
@Composable
private fun Bar(n: String, v: Float, t: String, colors: List<Color>, onChange: (Float) -> Unit) {
    val change by rememberUpdatedState(onChange)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Label(n, Modifier.width(16.dp), Ink.c.dim, Ink.small)
        Canvas(Modifier.weight(1f).height(24.dp).semantics { contentDescription = "$n $t" }.pointerInput(Unit) { awaitEachGesture { val d = awaitFirstDown(); d.consume(); change((d.position.x / size.width).coerceIn(0f, 1f)); drag(d.id) { it.consume(); change((it.position.x / size.width).coerceIn(0f, 1f)) } } }) {
            drawRoundRect(Brush.horizontalGradient(colors), cornerRadius = CornerRadius(5.dp.toPx()))
            val x = (v * size.width).coerceIn(3.dp.toPx(), size.width - 3.dp.toPx())
            drawLine(Color.Black, Offset(x, 0f), Offset(x, size.height), 5.dp.toPx()); drawLine(Color.White, Offset(x, 1.dp.toPx()), Offset(x, size.height - 1.dp.toPx()), 2.5.dp.toPx())
        }
        Label(t, Modifier.width(36.dp), style = Ink.number, align = androidx.compose.ui.text.style.TextAlign.End)
    }
}
@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
private fun SwatchGrid(s: Studio, colors: List<Int>, removable: Boolean) = FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(3.dp), verticalArrangement = Arrangement.spacedBy(3.dp), maxItemsInEachRow = if (removable) 10 else 12) {
    colors.forEach { k -> Box(Modifier.weight(1f).aspectRatio(1f).clip(RoundedCornerShape(4.dp)).background(rgb(k)).border(1.dp, Ink.c.line, RoundedCornerShape(4.dp)).combinedClickable(onLongClick = { if (removable) s.removeSwatch(k) }) { s.pickColor(k) }.semantics { contentDescription = "Colour %06X".format(k and 0xFFFFFF) }) }
    val per = if (removable) 10 else 12
    repeat((per - colors.size % per) % per) { Spacer(Modifier.weight(1f)) }
}

// ---------------------------------------------------------------------- navigator & history
@Composable
fun NavigatorPanel(s: Studio, modifier: Modifier = Modifier) {
    val c = Ink.c
    val n = s.navigator
    Column(modifier.fillMaxWidth().padding(horizontal = 8.dp).padding(bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Canvas(Modifier.fillMaxWidth().height(132.dp).clip(RoundedCornerShape(6.dp)).background(c.shell).semantics { contentDescription = "Navigator" }.pointerInput(Unit) {
            awaitEachGesture {
                val d = awaitFirstDown(); d.consume()
                fun go(p: Offset) { val k = min(size.width.toFloat() / s.doc.w, size.height.toFloat() / s.doc.h); s.view.cx = ((p.x - (size.width - s.doc.w * k) / 2) / k).coerceIn(0f, s.doc.w.toFloat()); s.view.cy = ((p.y - (size.height - s.doc.h * k) / 2) / k).coerceIn(0f, s.doc.h.toFloat()); s.canvas?.requestRender() }
                go(d.position); drag(d.id) { it.consume(); go(it.position) }
            }
        }) {
            if (n == null || s.doc.w == 0) return@Canvas
            val k = min(size.width / s.doc.w, size.height / s.doc.h); val w = s.doc.w * k; val h = s.doc.h * k; val x = (size.width - w) / 2; val y = (size.height - h) / 2
            drawRect(Color(0xFFDDDDDD), Offset(x, y), Size(w, h))
            drawImage(n.bitmap.asImageBitmap(), IntOffset.Zero, IntSize(n.w, n.h), IntOffset(x.toInt(), y.toInt()), IntSize(w.toInt(), h.toInt()), filterQuality = FilterQuality.Medium)
            val v = s.view
            val q = listOf(0f to 0f, v.width.toFloat() to 0f, v.width.toFloat() to v.height.toFloat(), 0f to v.height.toFloat()).map { v.toCanvas(it.first, it.second) }.map { Offset(x + it.first * k, y + it.second * k) }
            for (i in 0..3) drawLine(c.accent, q[i], q[(i + 1) % 4], 1.5.dp.toPx())
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            InkSlider("Zoom", s.view.scale, 0.02f, 64f, Modifier.weight(1f), percent = true, log = true) { s.view.setZoom(it); s.canvas?.requestRender() }
            IconBtn("rotateLeft", "Turn view left", size = 30.dp, glyph = 17.dp) { s.view.rotateBy(-0.2618f); s.canvas?.requestRender() }
            IconBtn("rotate", "Turn view right", size = 30.dp, glyph = 17.dp) { s.view.rotateBy(0.2618f); s.canvas?.requestRender() }
            IconBtn("fit", "Fit to screen", size = 30.dp, glyph = 17.dp) { s.view.fit(); s.canvas?.requestRender() }
        }
    }
}

@Composable
fun HistoryPanel(s: Studio, modifier: Modifier = Modifier) {
    val c = Ink.c
    val d = s.doc
    val all = d.undo + d.redo
    val at = d.undo.size
    val st = rememberLazyListState()
    LaunchedEffect(at) { if (at > 0) st.animateScrollToItem((at - 1).coerceAtLeast(0)) }
    if (all.isEmpty()) { Label("Nothing to undo yet", modifier.padding(14.dp), c.dim, Ink.small); return }
    LazyColumn(modifier.fillMaxWidth(), st) {
        itemsIndexed(all) { i, n ->
            val on = i == at - 1
            Label(n, Modifier.fillMaxWidth().background(if (on) c.accentSoft else Color.Transparent).clickable { val k = i + 1 - at; if (k < 0) s.undoSteps(-k) else if (k > 0) s.redoSteps(k) }.padding(horizontal = 12.dp, vertical = 6.dp), if (i >= at) c.faint else c.text, Ink.small)
        }
    }
}

// ---------------------------------------------------------------------- layers
private val LABELS = listOf(Color.Transparent, Color(0xFFD9534F), Color(0xFFE39B3B), Color(0xFFD8C840), Color(0xFF62B25A), Color(0xFF4C95D9), Color(0xFF9A6BD0))

@Composable
fun LayerPanel(s: Studio, modifier: Modifier = Modifier) {
    val c = Ink.c
    val d = s.doc
    val a = d.activeLayer
    var more by remember { mutableStateOf(false) }
    var adj by remember { mutableStateOf(false) }
    Column(modifier.fillMaxWidth()) {
        if (a != null) Column(Modifier.padding(horizontal = 8.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            BlendPicker(a.blend, a.isGroup) { s.prop(Prop.BLEND, it.toFloat()) }
            var live by remember(a.id, a.opacity) { mutableStateOf(a.opacity) }
            InkSlider("Opacity", live, 0f, 1f, percent = true, onDone = { s.endGesture() }) { live = it; s.prop(Prop.OPACITY, it) }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                @Composable fun B(i: String, l: String, on: Boolean, f: () -> Unit) = IconBtn(i, l, on = on, size = 34.dp, glyph = 18.dp, onClick = f)
                B("clip", "Clip to layer below", a.clip) { s.prop(Prop.CLIP, !a.clip) }
                B("alpha", "Lock transparent pixels", a.alphaLock) { s.prop(Prop.ALPHA_LOCK, !a.alphaLock) }
                B("lock", "Lock layer", a.locked) { s.prop(Prop.LOCK, !a.locked) }
                B("reference", "Reference layer", a.reference) { s.prop(Prop.REFERENCE, !a.reference) }
                B("draft", "Draft layer, left out of exports", a.draft) { s.prop(Prop.DRAFT, !a.draft) }
                B("color", "Show in one colour", a.tintOn) { s.layer(Op.TINT, a.id, if (a.tintOn) a.tint else 0xFF3B7DDD.toInt(), if (a.tintOn) 0 else 1) }
            }
            if (a.isAdjust) AdjustEditor(s, a)
        }
        LayerList(s, Modifier.weight(1f).padding(top = 6.dp))
        Row(Modifier.fillMaxWidth().background(c.panel).padding(4.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            IconBtn("plus", "New layer") { s.addLayer(0) }
            IconBtn("folder", "New folder") { s.addLayer(1, "Folder") }
            Box { IconBtn("adjust", "New correction layer") { adj = true }
                InkMenu(adj, { adj = false }, align = Alignment.BottomEnd) { (1..9).forEach { i -> Item(ADJUST_NAMES[i]) { s.addLayer(2, ADJUST_NAMES[i], i) } } } }
            IconBtn("mask", if (a?.hasMask == true) "Edit mask" else "Add mask", on = d.editMask) { if (a != null) s.layer(Op.MASK, a.id, if (!a.hasMask) (if (d.hasSelection) MaskOp.FROM_SELECTION else MaskOp.ADD) else if (d.editMask) MaskOp.EDIT_PIXELS else MaskOp.EDIT) }
            IconBtn("mergeDown", "Merge down") { s.layer(Op.MERGE_DOWN) }
            IconBtn("trash", "Delete layer", enabled = d.layers.size > 1) { s.layer(Op.DELETE) }
            Box { IconBtn("more", "More layer actions") { more = true }; InkMenu(more, { more = false }, align = Alignment.BottomEnd) { LayerMenu(s) } }
        }
    }
}

@Composable
fun MenuScope.LayerMenu(s: Studio) {
    val a = s.doc.activeLayer ?: return
    Item("Duplicate layer", icon = "duplicate") { s.layer(Op.DUPLICATE) }
    if (a.isGroup) Item("Ungroup", icon = "folder") { s.layer(Op.UNGROUP) }
    Item("Put in a new folder", icon = "folder") { s.layer(Op.GROUP) }
    Item("Clear layer", "Del", icon = "eraser") { s.layer(Op.CLEAR) }
    Item("Fill with drawing colour", icon = "bucket") { s.layer(Op.FILL, a.id, s.color) }
    Item("Select this layer's pixels", icon = "select") { s.select(Sel.FROM_LAYER, 0f, a.id) }
    if (a.hasMask) { MenuLine(); Item(if (a.maskOn) "Turn mask off" else "Turn mask on") { s.layer(Op.MASK, a.id, MaskOp.TOGGLE) }; Item("Invert mask") { s.layer(Op.MASK, a.id, MaskOp.INVERT) }; Item("Apply mask") { s.layer(Op.MASK, a.id, MaskOp.APPLY) }; Item("Delete mask") { s.layer(Op.MASK, a.id, MaskOp.REMOVE) } }
    MenuLine()
    Item("Copy visible to a new layer") { s.layer(Op.MERGE_VISIBLE, a.id, 1) }
    Item("Merge visible layers") { s.layer(Op.MERGE_VISIBLE, a.id, 0) }
    Item("Flatten image") { s.layer(Op.FLATTEN) }
    MenuLine()
    Row(Modifier.padding(horizontal = 14.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        LABELS.forEachIndexed { i, k -> Box(Modifier.size(22.dp).clip(RoundedCornerShape(5.dp)).background(if (i == 0) Ink.c.field else k).border(if (a.label == i) 2.dp else 1.dp, if (a.label == i) Ink.c.text else Ink.c.line, RoundedCornerShape(5.dp)).clickable { s.prop(Prop.LABEL, i.toFloat()); close() }) }
    }
}

@Composable
private fun AdjustEditor(s: Studio, l: LayerInfo) = Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
    var v by remember(l.id, l.adjustParams) { mutableStateOf(l.adjustParams) }
    adjustKnobs(l.adjust).forEachIndexed { i, k -> KnobSlider(k, v[i], { s.endGesture() }) { x -> v = v.toMutableList().also { it[i] = x }; s.setAdjust(l.copy(adjustParams = v), i, x) } }
    if (l.adjust == 9) Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf("Shadows" to 0, "Highlights" to 3).forEach { (n, o) ->
            Row(Modifier.weight(1f).height(34.dp).clip(RoundedCornerShape(6.dp)).background(Ink.c.field).clickable {
                val p = l.adjustParams.toMutableList(); p[o] = (s.color shr 16 and 255) / 255f; p[o + 1] = (s.color shr 8 and 255) / 255f; p[o + 2] = (s.color and 255) / 255f; s.setAdjust(l.copy(adjustParams = p), o, p[o])
            }.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) { Box(Modifier.size(18.dp).clip(RoundedCornerShape(4.dp)).background(Color(l.adjustParams[o].coerceIn(0f, 1f), l.adjustParams[o + 1].coerceIn(0f, 1f), l.adjustParams[o + 2].coerceIn(0f, 1f)))); Spacer(Modifier.width(8.dp)); Label(n, style = Ink.small) }
        }
    }
}

/** Top layer first. Hold a row and drag to move it; dropping on the middle of a folder puts it inside. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LayerList(s: Studio, modifier: Modifier) {
    val c = Ink.c
    val d = s.doc
    val byId = d.layers.associateBy { it.id }
    val shown = d.layers.asReversed().filter { l -> var p = byId[l.parent]; var ok = true; while (p != null) { if (!p.expanded) ok = false; p = byId[p.parent] }; ok }
    val state = rememberLazyListState()
    var dragId by remember { mutableIntStateOf(0) }
    var dragY by remember { mutableFloatStateOf(0f) }
    var renaming by remember { mutableStateOf<LayerInfo?>(null) }
    val rows by rememberUpdatedState(shown)
    LaunchedEffect(d.active) { val i = shown.indexOfFirst { it.id == d.active }; if (i >= 0 && state.layoutInfo.visibleItemsInfo.none { it.index == i }) state.animateScrollToItem(i) }
    fun target(): Pair<LayerInfo, Int>? {
        val it = state.layoutInfo.visibleItemsInfo.firstOrNull { dragY >= it.offset && dragY < it.offset + it.size } ?: return state.layoutInfo.visibleItemsInfo.lastOrNull()?.let { l -> rows.getOrNull(l.index)?.let { r -> r to 1 } }
        val row = rows.getOrNull(it.index) ?: return null
        val f = (dragY - it.offset) / it.size
        return row to if (row.isGroup && f > 0.3f && (f < 0.7f || row.expanded)) 2 else if (f < 0.5f) 0 else 1
    }
    LazyColumn(modifier.fillMaxWidth().pointerInput(Unit) {
        detectDragGesturesAfterLongPress(
            onDragStart = { p -> state.layoutInfo.visibleItemsInfo.firstOrNull { p.y >= it.offset && p.y < it.offset + it.size }?.let { dragId = rows.getOrNull(it.index)?.id ?: 0; dragY = p.y } },
            onDrag = { ch, a -> ch.consume(); dragY += a.y },
            onDragEnd = { val t = target(); if (t != null && dragId != 0 && t.first.id != dragId) s.layer(Op.MOVE, dragId, t.first.id, t.second); dragId = 0 },
            onDragCancel = { dragId = 0 })
    }, state) {
        items(shown, key = { it.id }) { l ->
            val on = l.id == d.active
            val tgt = if (dragId != 0) target()?.takeIf { it.first.id == l.id && l.id != dragId }?.second else null
            Box(Modifier.alpha(if (l.id == dragId) 0.45f else 1f)) {
                Row(Modifier.fillMaxWidth().height(50.dp).background(if (tgt == 2) c.accentSoft else if (on) c.raised else Color.Transparent).clickable { if (on && !l.isAdjust) renaming = l else s.layer(Op.SELECT, l.id) }, verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.width(4.dp).fillMaxHeight().background(if (on) c.accent else LABELS[l.label.coerceIn(0, 6)]))
                    Box(Modifier.size(34.dp, 50.dp).clickable { s.prop(Prop.VISIBLE, !l.visible, l.id) }.semantics { contentDescription = if (l.visible) "Hide ${l.name}" else "Show ${l.name}" }, contentAlignment = Alignment.Center) { Ico(if (l.visible) "eye" else "eyeOff", if (l.visible) c.text else c.faint, 18.dp) }
                    Spacer(Modifier.width((l.depth * 12).dp))
                    if (l.clip) Box(Modifier.padding(end = 4.dp).size(3.dp, 38.dp).background(c.accent))
                    if (l.isGroup) Box(Modifier.size(38.dp).clickable { s.prop(Prop.EXPANDED, !l.expanded, l.id) }, contentAlignment = Alignment.Center) { Ico(if (l.expanded) "folderOpen" else "folder", c.dim, 24.dp) }
                    else if (l.isAdjust) Box(Modifier.size(38.dp), contentAlignment = Alignment.Center) { Ico("adjust", c.dim, 22.dp) }
                    else ThumbBox(s.thumbs[l.id], on && !d.editMask) { s.layer(Op.MASK, l.id, MaskOp.EDIT_PIXELS) }
                    if (l.hasMask) { Spacer(Modifier.width(3.dp)); Box(Modifier.alpha(if (l.maskOn) 1f else 0.35f)) { ThumbBox(s.maskThumbs[l.id], on && d.editMask) { s.layer(Op.MASK, l.id, MaskOp.EDIT) } } }
                    Column(Modifier.weight(1f).padding(horizontal = 8.dp)) {
                        Label(l.name, color = if (l.visible) c.text else c.faint)
                        val info = buildList { if (l.blend != 0 && l.blend != PASS_THROUGH) add(BLEND_NAMES[l.blend]); if (l.opacity < 0.995f) add("${(l.opacity * 100 + .5f).toInt()}%") }
                        if (info.isNotEmpty()) Label(info.joinToString(", "), color = c.dim, style = Ink.small)
                    }
                    if (l.reference) Ico("reference", c.dim, 14.dp)
                    if (l.draft) Ico("draft", c.dim, 14.dp)
                    if (l.alphaLock) Ico("alpha", c.dim, 14.dp)
                    if (l.locked) Ico("lock", c.dim, 14.dp)
                    Spacer(Modifier.width(8.dp))
                }
                if (tgt == 0) Box(Modifier.fillMaxWidth().height(3.dp).background(c.accent))
                if (tgt == 1) Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(3.dp).background(c.accent))
            }
        }
        item {
            var pick by remember { mutableStateOf(false) }
            Row(Modifier.fillMaxWidth().height(40.dp).clickable { pick = true }, verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.padding(start = 4.dp).size(34.dp, 40.dp).clickable { s.layer(Op.PAPER, 0, d.paper, if (d.paperOn) 0 else 1) }, contentAlignment = Alignment.Center) { Ico(if (d.paperOn) "eye" else "eyeOff", if (d.paperOn) c.text else c.faint, 18.dp) }
                Box(Modifier.size(38.dp, 26.dp).clip(RoundedCornerShape(4.dp)).background(rgb(d.paper)).border(1.dp, c.line, RoundedCornerShape(4.dp)))
                Label("Paper", Modifier.padding(start = 8.dp), c.dim)
                InkMenu(pick, { pick = false }) {
                    Item("Use drawing colour") { s.layer(Op.PAPER, 0, s.color, 1) }
                    listOf("White" to 0xFFFFFFFF, "Warm paper" to 0xFFF6EFE2, "Mid grey" to 0xFF9A9A9E, "Black" to 0xFF101012).forEach { (n, v) -> Item(n) { s.layer(Op.PAPER, 0, v.toInt(), 1) } }
                }
            }
        }
    }
    renaming?.let { l ->
        var n by remember(l.id) { mutableStateOf(l.name) }
        InkDialog("Rename layer", { renaming = null }, width = 340.dp, confirm = "Rename", enabled = n.isNotBlank(), onConfirm = { s.rename(l.id, n.trim()); renaming = null }) { Field(n, { n = it }, focus = true) }
    }
}

@Composable
private fun ThumbBox(t: Studio.Thumb?, on: Boolean, onClick: () -> Unit) {
    val c = Ink.c
    Canvas(Modifier.size(38.dp).clip(RoundedCornerShape(4.dp)).border(if (on) 2.dp else 1.dp, if (on) c.accent else c.line, RoundedCornerShape(4.dp)).clickable(onClick = onClick)) {
        val q = 5.dp.toPx()
        drawRect(Color.White)
        for (y in 0..(size.height / q).toInt()) for (x in 0..(size.width / q).toInt()) if ((x + y) % 2 == 0) drawRect(Color(0xFFDADADC), Offset(x * q, y * q), Size(q, q))
        if (t != null) { val k = min(size.width / t.w, size.height / t.h); drawImage(t.bitmap.asImageBitmap(), IntOffset.Zero, IntSize(t.w, t.h), IntOffset(((size.width - t.w * k) / 2).toInt(), ((size.height - t.h * k) / 2).toInt()), IntSize((t.w * k).toInt(), (t.h * k).toInt())) }
    }
}

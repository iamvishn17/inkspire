package com.inkspire.studio.ui

import android.graphics.Bitmap
import android.util.LruCache
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.inkspire.studio.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun ToolRail(s: Studio, modifier: Modifier = Modifier) {
    val c = Ink.c
    Column(modifier.width(48.dp).fillMaxHeight().background(c.panel), horizontalAlignment = Alignment.CenterHorizontally) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(vertical = 4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Tool.entries.forEach { t ->
                if (t == Tool.PEN || t == Tool.FILL) Box(Modifier.padding(vertical = 3.dp).size(26.dp, 1.dp).background(c.line))
                IconBtn(t.icon, t.label, on = s.tool == t, size = 37.dp, glyph = 21.dp) { s.pickTool(t) }
            }
        }
        // always reachable, however short the screen is
        Box(Modifier.padding(vertical = 6.dp)) { ColorChips(s) }
    }
}

/** The two working colours. Tap the back one to swap. */
@Composable
fun ColorChips(s: Studio, onOpen: (() -> Unit)? = null) {
    val c = Ink.c
    Box(Modifier.size(40.dp)) {
        Box(Modifier.align(Alignment.BottomEnd).size(24.dp).clip(RoundedCornerShape(5.dp)).background(rgb(s.subColor)).border(1.dp, c.line, RoundedCornerShape(5.dp)).clickable { s.swapColors() }.semantics { contentDescription = "Swap colours" })
        Box(Modifier.align(Alignment.TopStart).size(27.dp).clip(RoundedCornerShape(6.dp)).background(rgb(s.color)).border(2.dp, c.panel, RoundedCornerShape(6.dp)).clickable { if (onOpen != null) onOpen() else s.swapColors() }.semantics { contentDescription = "Drawing colour" })
    }
}
fun rgb(c: Int) = androidx.compose.ui.graphics.Color(c or (0xFF shl 24))

private val previews = LruCache<String, Bitmap>(160)

@Composable
fun BrushPreview(b: Brush, modifier: Modifier = Modifier, height: Dp = 34.dp) {
    val tint = Ink.c.text
    val key = b.id + b.p.contentHashCode()
    var bmp by remember(b.id) { mutableStateOf(previews.get(key)) }
    LaunchedEffect(key) {
        previews.get(key)?.let { bmp = it; return@LaunchedEffect }
        kotlinx.coroutines.delay(30)
        bmp = withContext(Dispatchers.Default) { Bitmap.createBitmap(360, 92, Bitmap.Config.ARGB_8888).also { NativeEngine.brushPreview(b.p, -1, it) } }.also { previews.put(key, it) }
    }
    Box(modifier.height(height)) { bmp?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit, colorFilter = ColorFilter.tint(tint)) } }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun BrushList(s: Studio, group: String, modifier: Modifier = Modifier, onEdit: () -> Unit) {
    val c = Ink.c
    s.brushes.version
    val list = s.brushes.list(group)
    val current = s.brushFor(group).id
    val state = rememberLazyListState()
    LaunchedEffect(group) { state.scrollToItem(list.indexOfFirst { it.id == current }.coerceAtLeast(0)) }
    LazyColumn(modifier.fillMaxWidth(), state, contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        items(list, key = { it.id }) { b ->
            val on = b.id == current
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(7.dp)).background(if (on) c.accentSoft else c.field).then(if (on) Modifier.border(1.dp, c.accent, RoundedCornerShape(7.dp)) else Modifier)
                .combinedClickable(onLongClick = { s.pickBrush(b); onEdit() }) { s.pickBrush(b) }.padding(horizontal = 8.dp, vertical = 4.dp)) {
                Label(b.name, color = if (on) c.text else c.dim, style = Ink.small)
                BrushPreview(b, Modifier.fillMaxWidth())
            }
        }
    }
}

/** Settings for whatever tool is in hand. Brushes get their most-used controls; the editor has the rest. */
@Composable
fun ToolOptions(s: Studio, modifier: Modifier = Modifier, onEdit: () -> Unit) {
    val c = Ink.c
    Column(modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        if (s.tool.isBrush) {
            val b = s.activeBrush
            InkSlider("Size", b[BP.SIZE], 0.5f, 2000f, log = true, unit = "px") { s.setParam(BP.SIZE, it) }
            if (b.movesPixels) InkSlider("Strength", b[BP.STRENGTH], 0f, 1f, percent = true) { s.setParam(BP.STRENGTH, it) }
            else {
                InkSlider("Opacity", b[BP.OPACITY], 0.01f, 1f, percent = true) { s.setParam(BP.OPACITY, it) }
                InkSlider("Density", b[BP.FLOW], 0.01f, 1f, percent = true) { s.setParam(BP.FLOW, it) }
            }
            if (b[BP.TIP] == 0f) InkSlider("Hardness", b[BP.HARDNESS], 0f, 1f, percent = true) { s.setParam(BP.HARDNESS, it) }
            if (b[BP.MIX] > 0f) InkSlider("Colour mixing", b[BP.MIX], 0.01f, 1f, percent = true) { s.setParam(BP.MIX, it) }
            InkSlider("Stabiliser", b[BP.STABILIZER], 0f, 100f) { s.setParam(BP.STABILIZER, it) }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(Modifier.weight(1f).height(34.dp).clip(RoundedCornerShape(6.dp)).background(c.raised).clickable(onClick = onEdit), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) { Ico("sliders", c.text, 17.dp); Spacer(Modifier.width(7.dp)); Label("Edit brush") }
                if (s.brushes.isChanged(b.id)) IconBtn("reset", "Reset brush", size = 34.dp, glyph = 17.dp) { s.brushes.reset(b.id); s.syncBrush() }
            }
            SizeGrid(s)
        } else when (s.tool) {
            Tool.HAND -> { Segments(HandMode.entries, s.handMode, label = { it.label }, icon = { it.icon }) { s.handMode = it }
                InkSlider("Rotation", Math.toDegrees(s.view.rotation.toDouble()).toFloat(), -180f, 180f, unit = "°") { s.view.rotation = Math.toRadians(it.toDouble()).toFloat(); s.canvas?.requestRender() } }
            Tool.MOVE -> TransformOptions(s)
            Tool.SELECT -> {
                Segments(SelectMode.entries, s.selectMode, label = { it.label }, icon = { it.icon }) { s.selectMode = it; s.gesture.reset(); s.syncBrush() }
                Label(s.selectMode.label, color = c.dim, style = Ink.small)
                if (s.selectionPen) InkSlider("Size", s.activeBrush[BP.SIZE], 0.5f, 2000f, log = true, unit = "px") { s.setParam(BP.SIZE, it) }
                else { SelectionOps(s); InkSlider("Feather", s.selectFeather, 0f, 200f, unit = "px") { s.selectFeather = it } }
                if (s.selectMode == SelectMode.POLYGON) Hint("Tap to add corners. Tap the first one to close the shape.")
            }
            Tool.WAND -> { SelectionOps(s); FillOptions(s) }
            Tool.PICKER -> { Section("Pick from"); Segments(listOf(0, 1), s.pickSource, label = { if (it == 0) "Whole image" else "Current layer" }) { s.pickSource = it }
                Section("Sample size"); Segments(listOf(0, 1, 2, 5), s.pickRadius, label = { if (it == 0) "1 px" else "${it * 2 + 1} px" }) { s.pickRadius = it } }
            Tool.FILL -> { Segments(FillKind.entries, s.fillKind, label = { it.label }) { s.fillKind = it }; if (s.fillKind == FillKind.BUCKET) FillOptions(s) else Hint("Draw around an area to fill it.") }
            Tool.GRADIENT -> {
                Section("Shape"); Segments(listOf(0, 1, 2, 3), s.gradientKind, label = { listOf("Linear", "Radial", "Sweep", "Mirror")[it] }) { s.gradientKind = it }
                Section("Ends in"); Segments(listOf(false, true), s.gradientClear, label = { if (it) "Transparent" else "Second colour" }) { s.gradientClear = it }
                Hint("Drag across the canvas. It fills the layer, or the selection if there is one.")
            }
            Tool.SHAPE -> {
                Segments(ShapeKind.entries, s.shapeKind, label = { it.label }, icon = { it.icon }) { s.shapeKind = it }
                if (s.shapeKind != ShapeKind.LINE) Segments(ShapeFill.entries, s.shapeFill, label = { it.label }) { s.shapeFill = it }
                if (s.shapeKind == ShapeKind.POLYGON || s.shapeKind == ShapeKind.STAR) InkSlider(if (s.shapeKind == ShapeKind.STAR) "Points" else "Sides", s.shapeSides.toFloat(), 3f, 24f) { s.shapeSides = it.toInt() }
                Toggle(if (s.shapeKind == ShapeKind.LINE) "Snap to 15°" else "Equal width and height", s.shapeRegular) { s.shapeRegular = it }
                val b = s.brushFor("Pen")
                Section("Outline uses ${b.name}")
                InkSlider("Line width", b[BP.SIZE], 0.5f, 500f, log = true, unit = "px") { s.brushes.update(b.with(BP.SIZE, it)) }
                if (s.shapeFill == ShapeFill.BOTH && s.shapeKind != ShapeKind.LINE) Hint("The inside uses your second colour.")
            }
            Tool.TEXT -> Hint("Tap the canvas where the text should start.")
            else -> {}
        }
    }
}
@Composable private fun Hint(t: String) = Label(t, Modifier.padding(4.dp), Ink.c.dim, Ink.small, lines = 5)

@Composable
private fun SelectionOps(s: Studio) = Segments(listOf(0, 1, 2, 3), s.selectOp, label = { listOf("New", "Add", "Remove", "Overlap")[it] }) { s.selectOp = it }

@Composable
private fun FillOptions(s: Studio) {
    Section("Look at"); Segments(listOf(0, 1, 2), s.fillSource, label = { listOf("All layers", "This layer", "Reference")[it] }) { s.fillSource = it }
    InkSlider("Tolerance", s.fillTolerance, 0f, 1f, percent = true) { s.fillTolerance = it }
    InkSlider("Close gaps", s.fillGap, 0f, 40f, unit = "px") { s.fillGap = it }
    InkSlider("Expand area", s.fillExpand, -10f, 20f, unit = "px") { s.fillExpand = it }
    Toggle("Connected areas only", s.fillContiguous) { s.fillContiguous = it }
}

@Composable
fun TransformOptions(s: Studio) {
    val t = s.transform
    if (t == null) { TextBtn("Transform this layer", Modifier.fillMaxWidth(), primary = true) { s.beginTransform() }; Hint("Moves, scales, rotates or distorts the layer, or only the selected part."); return }
    Segments(listOf(false, true), t.distort, label = { if (it) "Distort" else "Scale & rotate" }) { t.distort = it }
    if (!t.distort) Toggle("Keep proportions", t.keepRatio) { t.keepRatio = it }
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) { TransformButtons(s) }
    TextBtn("Apply", Modifier.fillMaxWidth(), primary = true, icon = "check") { s.endTransform(true) }
    TextBtn("Cancel", Modifier.fillMaxWidth()) { s.endTransform(false) }
}
@Composable
fun TransformButtons(s: Studio) {
    IconBtn("flipH", "Flip horizontally") { s.transformBy { p, _ -> val a = p.map { it.first }.min() + p.map { it.first }.max(); p.map { a - it.first to it.second } } }
    IconBtn("flipV", "Flip vertically") { s.transformBy { p, _ -> val a = p.map { it.second }.min() + p.map { it.second }.max(); p.map { it.first to a - it.second } } }
    IconBtn("rotateLeft", "Rotate left 90°") { s.transformBy { p, o -> p.map { o.first + (it.second - o.second) to o.second - (it.first - o.first) } } }
    IconBtn("rotate", "Rotate right 90°") { s.transformBy { p, o -> p.map { o.first - (it.second - o.second) to o.second + (it.first - o.first) } } }
    IconBtn("fit", "Fit to canvas") { s.transform?.let { t -> val w = t.bounds[2] - t.bounds[0]; val h = t.bounds[3] - t.bounds[1]; val k = minOf(s.doc.w.toFloat() / w, s.doc.h.toFloat() / h); val x = (s.doc.w - w * k) / 2; val y = (s.doc.h - h * k) / 2; s.transformBy { _, _ -> listOf(x to y, x + w * k to y, x + w * k to y + h * k, x to y + h * k) } } }
    IconBtn("reset", "Reset") { s.transformBy { _, _ -> s.transform!!.rect() } }
}

private val SIZES = listOf(1f, 2f, 3f, 5f, 8f, 12f, 17f, 25f, 40f, 60f, 100f, 150f, 250f, 400f, 700f)

@Composable
private fun SizeGrid(s: Studio) {
    val c = Ink.c
    val z = s.activeBrush[BP.SIZE]
    Column(Modifier.padding(top = 3.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        SIZES.chunked(5).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                row.forEach { v ->
                    val on = kotlin.math.abs(z - v) < v * 0.04f
                    Column(Modifier.weight(1f).height(38.dp).clip(RoundedCornerShape(5.dp)).background(if (on) c.accentSoft else c.field).clickable { s.setParam(BP.SIZE, v) }, horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { Box(Modifier.size((2 + kotlin.math.ln(v + 1) * 2.7f).dp).clip(CircleShape).background(if (on) c.accent else c.text)) }
                        Label("${v.toInt()}", color = c.dim, style = Ink.small)
                    }
                }
            }
        }
    }
}

/** Every brush parameter, with a live sample stroke. */
@Composable
fun BrushEditor(s: Studio, onTip: () -> Unit, onClose: () -> Unit) {
    val c = Ink.c
    val b = s.activeBrush
    var naming by remember { mutableStateOf(false) }
    @Composable fun P(n: String, k: BP, a: Float = 0f, z: Float = 1f, pct: Boolean = true, unit: String = "", dec: Int = 0) = InkSlider(n, b[k], a, z, percent = pct, unit = unit, decimals = dec) { s.setParam(k, it) }
    @Composable fun Sw(n: String, k: BP) = Toggle(n, b[k] > 0.5f) { s.setParam(k, if (it) 1f else 0f) }
    InkDialog(b.name, { s.brushes.save(); onClose() }, width = 760.dp, confirm = "Done", cancel = null, onConfirm = { s.brushes.save(); onClose() }, extra = {
        IconBtn("duplicate", "Save as a new brush", size = 40.dp) { naming = true }
        if (s.brushes.isChanged(b.id)) IconBtn("reset", "Reset to original", size = 40.dp) { s.brushes.reset(b.id); s.syncBrush() }
        if (b.custom) IconBtn("trash", "Delete brush", size = 40.dp) { s.brushes.delete(b.id); s.syncBrush(); onClose() }
    }) {
        Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(c.field).padding(8.dp)) { BrushPreview(b, Modifier.fillMaxWidth(), 84.dp) }
        BoxWithConstraints {
            val two = maxWidth > 560.dp
            val left: @Composable ColumnScope.() -> Unit = {
                Section("Brush")
                InkSlider("Size", b[BP.SIZE], 0.5f, 2000f, log = true, unit = "px") { s.setParam(BP.SIZE, it) }
                P("Opacity", BP.OPACITY, 0.01f); P("Density", BP.FLOW, 0.01f); P("Hardness", BP.HARDNESS); P("Spacing", BP.SPACING, 0.01f, 3f)
                if (b.movesPixels) P("Strength", BP.STRENGTH)
                Section("Tip")
                val tips = TIP_NAMES.mapIndexed { i, n -> i.toFloat() to n } + s.brushes.customTips().map { it.toFloat() to "My tip ${it - 99}" }
                Dropdown(tips.firstOrNull { it.first == b[BP.TIP] }?.second ?: "Round", tips, b[BP.TIP]) { s.setParam(BP.TIP, it) }
                TextBtn("Make a tip from an image", Modifier.fillMaxWidth(), icon = "image", onClick = onTip)
                P("Roundness", BP.ROUNDNESS, 0.03f); P("Angle", BP.ANGLE, -180f, 180f, false, "°")
                Segments(listOf(0f, 1f, 2f, 3f), b[BP.ANGLE_MODE], label = { listOf("Fixed", "Direction", "Pen tilt", "Random")[it.toInt()] }) { s.setParam(BP.ANGLE_MODE, it) }
                Section("Paper")
                Dropdown(GRAIN_NAMES[b[BP.GRAIN].toInt().coerceIn(0, GRAIN_NAMES.size - 1)], GRAIN_NAMES.mapIndexed { i, n -> i.toFloat() to n }, b[BP.GRAIN]) { s.setParam(BP.GRAIN, it) }
                P("Strength", BP.GRAIN_STRENGTH); P("Scale", BP.GRAIN_SCALE, 0.2f, 5f)
                Segments(listOf(2f, 1f, 0f), b[BP.GRAIN_MODE], label = { listOf("Tint", "Peaks", "Tooth")[it.toInt()] }) { s.setParam(BP.GRAIN_MODE, it) }
                Section("Ink and character")
                P("Rough ink edge", BP.FRAY); P("Dry streaks", BP.STREAK); P("Ink pools when slow", BP.POOL); P("Unevenness", BP.UNEVEN)
                Section("Colour")
                BlendPicker(b[BP.BLEND].toInt(), false) { s.setParam(BP.BLEND, it.toFloat()) }
                P("Mix with canvas", BP.MIX); P("Colour stretch", BP.STRETCH, 0f, 0.98f); P("Watercolour edge", BP.WET_EDGE)
            }
            val right: @Composable ColumnScope.() -> Unit = {
                Section("Pen pressure")
                P("Smallest size", BP.SIZE_MIN); P("Size response", BP.SIZE_CURVE, 0.2f, 4f, false, dec = 1); P("Lightest opacity", BP.OPACITY_MIN); P("Lightest density", BP.FLOW_MIN)
                Section("Pen tilt and speed")
                P("Tilt widens", BP.TILT_SIZE, 0f, 2f); P("Tilt lightens", BP.TILT_OPACITY); P("Speed thins", BP.VELOCITY_SIZE, -1f, 1f)
                Section("Line")
                P("Stabiliser", BP.STABILIZER, 0f, 100f, false); P("Taper in", BP.TAPER_IN, 0f, 20f, false, "×", 1); P("Taper out", BP.TAPER_OUT, 0f, 20f, false, "×", 1)
                Section("Randomness")
                P("Size", BP.JITTER_SIZE); P("Angle", BP.JITTER_ANGLE); P("Density", BP.JITTER_FLOW); P("Scatter", BP.SCATTER, 0f, 6f); P("Marks per step", BP.COUNT, 1f, 16f, false)
                P("Hue", BP.JITTER_HUE); P("Saturation", BP.JITTER_SAT); P("Brightness", BP.JITTER_VAL); P("Second colour", BP.JITTER_SUB)
                Section("Behaviour")
                Sw("Smooth edges", BP.AA); Sw("Even tone within a stroke", BP.MAX_MODE); Sw("Keep spraying while held", BP.AIRBRUSH)
            }
            if (two) Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) { Column(Modifier.weight(1f), Arrangement.spacedBy(5.dp), content = left); Column(Modifier.weight(1f), Arrangement.spacedBy(5.dp), content = right) }
            else Column(verticalArrangement = Arrangement.spacedBy(5.dp)) { left(); right() }
        }
    }
    if (naming) {
        var n by remember { mutableStateOf(b.name + " 2") }
        InkDialog("New brush", { naming = false }, width = 340.dp, confirm = "Create", enabled = n.isNotBlank(), onConfirm = { s.pickBrush(s.brushes.duplicate(b, n.trim())); naming = false }) { Field(n, { n = it }, focus = true) }
    }
}

package com.inkspire.studio.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.inkspire.studio.*
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin

/** Dialogs and file pickers that several menus share. */
class Actions(val s: Studio) {
    val wheel = WheelState()
    var dialog by mutableStateOf<String?>(null)
    var saveAs: () -> Unit = {}
    var export: (ExportKind) -> Unit = {}
    var importLayer: () -> Unit = {}
    var importTip: () -> Unit = {}
    var report: () -> Unit = {}
    var share: () -> Unit = {}
    fun home() { if (s.hasUnsaved) dialog = "leave" else s.closeDocument(true) }
    fun save() = if (s.entry?.external == true) s.save() else saveAs()
}

@Composable
fun rememberActions(s: Studio): Actions {
    val a = remember { Actions(s) }
    val ctx = LocalContext.current
    var kind by remember { mutableStateOf(ExportKind.PNG) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { it?.let { u -> s.saveTo(u) } }
    val png = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/png")) { it?.let { u -> s.export(kind, u) } }
    val jpg = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/jpeg")) { it?.let { u -> s.export(kind, u) } }
    val webp = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/webp")) { it?.let { u -> s.export(kind, u) } }
    val psd = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { it?.let { u -> s.export(kind, u) } }
    val zip = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { it?.let(s::exportDiagnostics) }
    val img = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(s::importAsLayer) }
    val tip = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(s::importTip) }
    val name = s.entry?.name ?: "drawing"
    a.saveAs = { save.launch("$name.ink") }
    a.export = { k -> kind = k; val f = "$name.${k.ext}"; when (k) { ExportKind.JPEG -> jpg.launch(f); ExportKind.WEBP -> webp.launch(f); ExportKind.PSD -> psd.launch(f); else -> png.launch(f) } }
    a.importLayer = { img.launch(arrayOf("image/*")) }
    a.importTip = { tip.launch(arrayOf("image/*")) }
    a.report = { zip.launch("inkspire-report.zip") }
    a.share = { s.share { ctx.startActivity(it) } }
    return a
}

@Composable
fun Workspace(s: Studio) {
    val c = Ink.c
    val a = rememberActions(s)
    BackHandler { if (a.wheel.open) { a.wheel.open = false; a.wheel.pinned = false } else if (s.transform != null) s.endTransform(false) else if (s.filter != null) s.closeFilter(false) else a.home() }
    var root by remember { mutableStateOf(Offset.Zero) }
    BoxWithConstraints(Modifier.fillMaxSize().background(c.shell).windowInsetsPadding(WindowInsets.safeDrawing).onGloballyPositioned { root = it.positionInRoot() }) {
        if (maxWidth >= 840.dp && maxHeight >= 480.dp) TabletWorkspace(s, a, maxWidth >= 1100.dp) else PhoneWorkspace(s, a)
        WheelOverlay(s, a, a.wheel, root)
    }
    when (a.dialog) {
        "leave" -> LeaveDialog(s, a.saveAs) { a.dialog = null }
        "canvas" -> CanvasSizeDialog(s, false) { a.dialog = null }
        "image" -> CanvasSizeDialog(s, true) { a.dialog = null }
        "wheel" -> WheelEditor(s) { a.dialog = null }
        "settings" -> SettingsDialog(s, a.report, { a.dialog = "wheel" }) { a.dialog = null }
        "brush" -> BrushEditor(s, a.importTip) { a.dialog = null }
        "grow" -> NumberDialog("Expand selection, px", 4f, { a.dialog = null }) { s.select(Sel.GROW, it) }
        "shrink" -> NumberDialog("Shrink selection, px", 4f, { a.dialog = null }) { s.select(Sel.GROW, -it) }
        "feather" -> NumberDialog("Feather selection, px", 8f, { a.dialog = null }) { s.select(Sel.FEATHER, it) }
        "color" -> InkDialog("Colour", { a.dialog = null }, width = 340.dp, confirm = "Done", cancel = null, onConfirm = { a.dialog = null }) { ColorPanel(s) }
    }
    TextDialog(s)
}

// ---------------------------------------------------------------------- tablet
@Composable
private fun TabletWorkspace(s: Studio, a: Actions, wide: Boolean) {
    val c = Ink.c
    val p = s.prefs
    val left: @Composable () -> Unit = {
        ToolRail(s)
        if (p.leftDock) { Box(Modifier.width(1.dp).fillMaxHeight().background(c.line)); LeftDock(s, a, if (wide) 226.dp else 196.dp) }
    }
    val right: @Composable () -> Unit = { if (p.rightDock) RightDock(s, if (wide) 280.dp else 244.dp) }
    Column(Modifier.fillMaxSize()) {
        TopBar(s, a)
        Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))
        Row(Modifier.weight(1f)) {
            if (p.leftHanded) right() else left()
            Box(Modifier.weight(1f).fillMaxHeight()) { CanvasArea(s, a) }
            if (p.leftHanded) left() else right()
        }
        StatusBar(s)
    }
}

@Composable
private fun TopBar(s: Studio, a: Actions) {
    val c = Ink.c
    val d = s.doc
    val p = s.prefs
    Row(Modifier.fillMaxWidth().height(44.dp).background(c.panel).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        WheelButton(s, a, a.wheel)
        IconBtn("panelL", "Tool panels", size = 34.dp) { p.leftDock = !p.leftDock }
        MenuBar(s, a)
        Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
            Bar(); IconBtn("undo", "Undo", enabled = d.canUndo || s.transform != null) { s.undo() }; IconBtn("redo", "Redo", enabled = d.canRedo) { s.redo() }
            Bar(); IconBtn("trash", "Clear layer") { s.layer(Op.CLEAR) }; IconBtn("deselect", "Deselect", enabled = d.hasSelection) { s.deselect() }; IconBtn("invert", "Invert selection", enabled = d.hasSelection) { s.select(Sel.INVERT) }
            Bar(); IconBtn("flipH", "Mirror the view", on = s.view.flipped) { s.view.flipped = !s.view.flipped; s.canvas?.requestRender() }
            SymmetryButton(s)
            IconBtn("grid", "Grid", on = p.gridSize > 0) { p.gridSize = if (p.gridSize > 0) 0 else max(8, max(d.w, d.h) / 24); s.canvas?.requestRender() }
            IconBtn("fit", "Fit to screen") { s.view.fit(); s.canvas?.requestRender() }
        }
        Column(Modifier.widthIn(max = 200.dp).padding(horizontal = 8.dp), horizontalAlignment = Alignment.End) { Label(s.entry?.name ?: "", style = Ink.small); Label(saveLabel(s), color = if (s.saveState == SaveState.MODIFIED && s.entry?.external == true) c.warn else c.dim, style = Ink.small) }
        IconBtn("save", "Save") { a.save() }
        IconBtn("share", "Share as PNG") { a.share() }
        IconBtn("settings", "Settings") { a.dialog = "settings" }
        IconBtn("panelR", "Colour and layer panels", size = 34.dp) { p.rightDock = !p.rightDock }
    }
}
@Composable private fun Bar() = Box(Modifier.padding(horizontal = 6.dp).size(1.dp, 20.dp).background(Ink.c.line))

fun saveLabel(s: Studio) = when (s.saveState) {
    SaveState.NEW -> "Not saved yet"; SaveState.SAVING -> "Saving…"
    SaveState.SAVED -> if (s.entry?.external == true) "Saved to file" else "Saved in library"
    SaveState.MODIFIED -> if (s.entry?.external == true) "Modified" else "Saving soon"
}

@Composable
private fun SymmetryButton(s: Studio) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconBtn("symmetry", "Symmetry", on = s.symmetry != 0) { open = true }
        InkMenu(open, { open = false }) { SymmetryItems(s) }
    }
}
@Composable
private fun MenuScope.SymmetryItems(s: Studio) {
    listOf("Symmetry off", "Left and right", "Top and bottom", "Four-way", "Radial", "Kaleidoscope").forEachIndexed { i, n -> Item(n, checked = s.symmetry == i) { s.setSymmetry(i) } }
    if (s.symmetry >= 4) Box(Modifier.padding(10.dp)) { InkSlider("Segments", s.symmetryCount.toFloat(), 2f, 24f) { s.setSymmetry(s.symmetry, it.roundToInt()) } }
}

@Composable
private fun MenuBar(s: Studio, a: Actions) {
    val c = Ink.c
    var open by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(s.popupTick) { open = null }
    listOf("File", "Edit", "Layer", "Select", "View", "Filter").forEach { m ->
        Box {
            Box(Modifier.height(32.dp).clip(RoundedCornerShape(6.dp)).background(if (open == m) c.raised else Color.Transparent).clickable { open = m }.padding(horizontal = 9.dp), contentAlignment = Alignment.Center) { Label(m) }
            InkMenu(open == m, { open = null }, IntOffset(0, (34 * s.density).toInt()), 270.dp) { MenuContent(m, s, a) }
        }
    }
}

@Composable
fun MenuScope.MenuContent(m: String, s: Studio, a: Actions) {
    val d = s.doc
    val refresh = { s.canvas?.requestRender(); Unit }
    when (m) {
        "File" -> {
            Item("Save", "Ctrl S", "save") { a.save() }
            Item("Save as…", "Ctrl Shift S") { a.saveAs() }
            if (s.entry?.external == false) Item("Store in library now") { s.save() }
            MenuLine()
            Item("Import image as layer…", icon = "import") { a.importLayer() }
            MenuLine()
            ExportKind.entries.forEach { k -> Item("Export ${k.label}…") { a.export(k) } }
            Item("Share as PNG…", icon = "share") { a.share() }
            MenuLine()
            Item("Settings…", icon = "settings") { a.dialog = "settings" }
            Item("Close drawing", icon = "home") { a.home() }
        }
        "Edit" -> {
            Item("Undo", "Ctrl Z", "undo", d.canUndo) { s.undo() }
            Item("Redo", "Ctrl Y", "redo", d.canRedo) { s.redo() }
            MenuLine()
            Item("Cut", "Ctrl X", "cut") { s.layer(Op.COPY, a = 1) }
            Item("Copy", "Ctrl C", "copy") { s.layer(Op.COPY) }
            Item("Copy merged", "Ctrl Shift C") { s.layer(Op.COPY, b = 1) }
            Item("Paste", "Ctrl V", "paste") { s.layer(Op.PASTE) }
            MenuLine()
            Item("Clear", "Del", "trash") { s.layer(Op.CLEAR) }
            Item("Fill with drawing colour", "Alt Del", "bucket") { s.layer(Op.FILL, d.active, s.color) }
            Item("Transform", "Ctrl T", "move") { s.pickTool(Tool.MOVE) }
            MenuLine()
            Item("Image size…") { a.dialog = "image" }
            Item("Canvas size…") { a.dialog = "canvas" }
            Item("Rotate canvas right", icon = "rotate") { s.canvasOp(2, 1) }
            Item("Rotate canvas left", icon = "rotateLeft") { s.canvasOp(2, 3) }
            Item("Flip canvas horizontally", icon = "flipH") { s.canvasOp(3, 1) }
            Item("Flip canvas vertically", icon = "flipV") { s.canvasOp(3, 0) }
        }
        "Layer" -> {
            Item("New layer", "Ctrl Shift N", "plus") { s.addLayer(0) }
            Item("New folder", icon = "folder") { s.addLayer(1, "Folder") }
            Item("New layer from selection", enabled = d.hasSelection) { s.layer(Op.FROM_SELECTION) }
            Item("Cut selection to new layer", enabled = d.hasSelection) { s.layer(Op.FROM_SELECTION, a = 1) }
            Item("Merge down", "Ctrl E", "mergeDown") { s.layer(Op.MERGE_DOWN) }
            MenuLine()
            Label("Correction layers", Modifier.padding(horizontal = 14.dp, vertical = 6.dp), Ink.c.dim, Ink.small)
            (1..9).forEach { i -> Item(ADJUST_NAMES[i]) { s.addLayer(2, ADJUST_NAMES[i], i) } }
            MenuLine()
            LayerMenu(s)
        }
        "Select" -> {
            Item("Select all", "Ctrl A") { s.select(Sel.ALL) }
            Item("Deselect", "Ctrl D", "deselect", d.hasSelection) { s.deselect() }
            Item("Invert selection", "Ctrl Shift I", "invert") { s.select(Sel.INVERT) }
            MenuLine()
            Item("Expand…", icon = "grow", enabled = d.hasSelection) { a.dialog = "grow" }
            Item("Shrink…", icon = "shrink", enabled = d.hasSelection) { a.dialog = "shrink" }
            Item("Feather…", icon = "feather", enabled = d.hasSelection) { a.dialog = "feather" }
            MenuLine()
            Item("Select layer pixels") { s.select(Sel.FROM_LAYER, 0f, d.active) }
            Item("Select drawing colour everywhere") { s.select(Sel.COLOR, s.fillTolerance, s.color) }
        }
        "View" -> {
            Item("Fit to screen", "Ctrl 0", "fit") { s.view.fit(); refresh() }
            Item("Actual pixels", "Ctrl 1") { s.view.setZoom(1f); refresh() }
            Item("Reset rotation", icon = "reset") { s.view.rotation = 0f; refresh() }
            Item("Mirror the view", icon = "flipH", checked = s.view.flipped) { s.view.flipped = !s.view.flipped; refresh() }
            MenuLine()
            Item("Hide all panels", "Tab") { s.togglePanels() }
            MenuLine()
            Item("No grid", checked = s.prefs.gridSize == 0) { s.prefs.gridSize = 0; refresh() }
            listOf(16, 32, 64, 128, 256).forEach { g -> Item("Grid every $g px", checked = s.prefs.gridSize == g) { s.prefs.gridSize = g; refresh() } }
            MenuLine()
            SymmetryItems(s)
        }
        "Filter" -> {
            fun group(l: List<Filter>) = l
            group(BLUR_FILTERS).forEach { f -> Item("${f.name}…") { s.openFilter(f) } }
            MenuLine()
            group(EFFECT_FILTERS).forEach { f -> Item("${f.name}…") { s.openFilter(f) } }
            MenuLine()
            Label("Colour, applied to this layer", Modifier.padding(horizontal = 14.dp, vertical = 6.dp), Ink.c.dim, Ink.small)
            group(COLOR_FILTERS).forEach { f -> Item("${f.name}…") { s.openFilter(f) } }
        }
    }
}

@Composable
private fun LeftDock(s: Studio, a: Actions, width: androidx.compose.ui.unit.Dp) {
    val c = Ink.c
    Column(Modifier.width(width).fillMaxHeight().background(c.panel)) {
        val g = s.tool.group
        Panel(s.tool.label) { }
        Column(Modifier.weight(if (g != null) 1.15f else 1f, fill = g == null).verticalScroll(rememberScrollState())) { ToolOptions(s) { a.dialog = "brush" } }
        if (g != null) { Box(Modifier.fillMaxWidth().height(1.dp).background(c.line)); BrushList(s, g, Modifier.weight(1f)) { a.dialog = "brush" } }
    }
}

@Composable
private fun RightDock(s: Studio, width: androidx.compose.ui.unit.Dp) {
    val c = Ink.c
    var top by remember { mutableIntStateOf(0) }
    BoxWithConstraints(Modifier.width(width).fillMaxHeight().background(c.panel)) {
    // the wheel gives way on short screens; nothing below it is ever squeezed
    val wheel = minOf(maxHeight * 0.27f, maxWidth - 24.dp).coerceIn(130.dp, 260.dp)
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().height(36.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            listOf("Colour", "Navigator", "History").forEachIndexed { i, n ->
                Column(Modifier.weight(1f).fillMaxHeight().clickable { top = i }, horizontalAlignment = Alignment.CenterHorizontally) { Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { Label(n, color = if (top == i) c.text else c.dim, style = if (top == i) Ink.strong else Ink.body) }; Box(Modifier.size(28.dp, 2.dp).background(if (top == i) c.accent else Color.Transparent)) }
            }
        }
        Spacer(Modifier.height(4.dp))
        when (top) { 0 -> ColorPanel(s, wheel = wheel); 1 -> NavigatorPanel(s); else -> HistoryPanel(s, Modifier.height(260.dp)) }
        Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))
        Panel("Layers", Modifier.fillMaxWidth()) { }
        LayerPanel(s, Modifier.weight(1f))
    }
    }
}

@Composable
private fun StatusBar(s: Studio) {
    val c = Ink.c
    var info by remember { mutableStateOf("") }
    LaunchedEffect(Unit) { while (true) { info = memoryLine(s); delay(1500) } }
    Row(Modifier.fillMaxWidth().height(22.dp).background(c.panel).padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(18.dp)) {
        Label("${(s.view.scale * 100).roundToInt()}%", color = c.dim, style = Ink.number)
        Label("${Math.toDegrees(s.view.rotation.toDouble()).roundToInt()}°", color = c.dim, style = Ink.number)
        Label("${s.doc.w} × ${s.doc.h} px, ${s.doc.dpi} dpi", color = c.dim, style = Ink.number)
        Spacer(Modifier.weight(1f))
        Label(info, color = c.dim, style = Ink.number)
    }
}
private fun memoryLine(s: Studio): String = runCatching {
    val o = org.json.JSONObject(String(NativeEngine.stats(), Charsets.UTF_8))
    "Artwork in memory ${(o.getLong("raw") + o.getLong("packed")) shr 20} MB" + (if (o.getLong("spill") > 0) ", on storage ${o.getLong("spill") shr 20} MB" else "") + "   Frame ${"%.1f".format(s.meter.average)} ms"
}.getOrDefault("")

// ---------------------------------------------------------------------- phone
@Composable
private fun PhoneWorkspace(s: Studio, a: Actions) {
    val c = Ink.c
    var sheet by remember { mutableStateOf<String?>(null) }
    var menu by remember { mutableStateOf<String?>(null) }
    val d = s.doc
    LaunchedEffect(s.popupTick) { sheet = null }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().height(46.dp).background(c.panel).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            WheelButton(s, a, a.wheel)
            IconBtn("undo", "Undo", enabled = d.canUndo || s.transform != null) { s.undo() }; IconBtn("redo", "Redo", enabled = d.canRedo) { s.redo() }
            Label(saveLabel(s), Modifier.weight(1f).padding(horizontal = 6.dp), c.dim, Ink.small)
            SymmetryButton(s)
            IconBtn("save", "Save") { a.save() }
            Box {
                IconBtn("menu", "Menu") { menu = "" }
                InkMenu(menu != null, { menu = null }, align = Alignment.TopEnd) {
                    if (menu.isNullOrEmpty()) listOf("File", "Edit", "Layer", "Select", "View", "Filter").forEach { m -> Row(Modifier.fillMaxWidth().clickable { menu = m }.height(42.dp).padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) { Label(m, Modifier.weight(1f)); Ico("right", c.dim, 16.dp) } }
                    else { Row(Modifier.fillMaxWidth().clickable { menu = "" }.height(42.dp).padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) { Ico("left", c.dim, 16.dp); Spacer(Modifier.width(8.dp)); Label(menu!!, style = Ink.strong) }; MenuLine(); MenuContent(menu!!, s, a) }
                }
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            CanvasArea(s, a)
            if (s.tool.isBrush && sheet == null) Row(Modifier.align(Alignment.CenterStart).padding(start = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                val b = s.activeBrush
                VSlider("Size", kotlin.math.ln(b[BP.SIZE] / 0.5f) / kotlin.math.ln(4000f)) { s.setParam(BP.SIZE, 0.5f * Math.pow(4000.0, it.toDouble()).toFloat()) }
                VSlider("Opacity", if (b.movesPixels) b[BP.STRENGTH] else b[BP.OPACITY]) { s.setParam(if (b.movesPixels) BP.STRENGTH else BP.OPACITY, it.coerceAtLeast(0.01f)) }
            }
            if (sheet != null) Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().fillMaxHeight(if (sheet == "tools") 0.34f else 0.62f).shadow(16.dp).background(c.panel, RoundedCornerShape(topStart = 14.dp, topEnd = 14.dp)).padding(top = 6.dp)) {
                when (sheet) {
                    "brush" -> Row(Modifier.fillMaxSize()) {
                        s.tool.group?.let { BrushList(s, it, Modifier.weight(0.8f)) { a.dialog = "brush" } }
                        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) { ToolOptions(s) { a.dialog = "brush" } }
                    }
                    "tools" -> ToolGrid(s) { sheet = null }
                    "color" -> Column(Modifier.padding(top = 6.dp)) { ColorPanel(s) }
                    "layers" -> LayerPanel(s, Modifier.weight(1f))
                }
            }
        }
        Row(Modifier.fillMaxWidth().height(54.dp).background(c.panel), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
            fun flip(n: String) { sheet = if (sheet == n) null else n }
            IconBtn(s.tool.icon, "Tools", on = sheet == "tools", size = 44.dp, glyph = 24.dp) { flip("tools") }
            IconBtn("sliders", "Tool settings", on = sheet == "brush", size = 44.dp, glyph = 24.dp) { flip("brush") }
            IconBtn("eraser", "Eraser", on = s.tool == Tool.ERASER, size = 44.dp, glyph = 24.dp) { s.pickTool(if (s.tool == Tool.ERASER) Tool.PEN else Tool.ERASER) }
            ColorChips(s) { flip("color") }
            IconBtn("layers", "Layers", on = sheet == "layers", size = 44.dp, glyph = 24.dp) { flip("layers") }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ToolGrid(s: Studio, onPick: () -> Unit) = FlowRow(Modifier.fillMaxWidth().padding(8.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
    Tool.entries.forEach { t -> Column(Modifier.width(66.dp).padding(vertical = 4.dp), horizontalAlignment = Alignment.CenterHorizontally) { IconBtn(t.icon, t.label, on = s.tool == t, size = 42.dp, glyph = 23.dp) { s.pickTool(t); onPick() }; Label(t.label, color = Ink.c.dim, style = Ink.small) } }
}

@Composable
private fun VSlider(label: String, v: Float, onChange: (Float) -> Unit) {
    val c = Ink.c
    val now by rememberUpdatedState(v)
    val change by rememberUpdatedState(onChange)
    Box(Modifier.size(30.dp, 170.dp).clip(CircleShape).background(c.panel.copy(alpha = 0.86f)).semantics { contentDescription = label }.pointerInput(Unit) { var at = 0f; detectVerticalDragGestures(onDragStart = { at = now }) { ch, dy -> ch.consume(); at = (at - dy / size.height).coerceIn(0f, 1f); change(at) } }) {
        Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().fillMaxHeight(v.coerceIn(0f, 1f)).background(c.accent.copy(alpha = 0.55f)))
    }
}

// ---------------------------------------------------------------------- canvas and what floats over it
@Composable
private fun CanvasArea(s: Studio, a: Actions) {
    Box(Modifier.fillMaxSize().clipToBounds()) {
        AndroidView({ CanvasView(it, s).apply { contentDescription = "Canvas" } }, Modifier.fillMaxSize(), onRelease = { if (s.canvas === it) s.canvas = null })
        LaunchedEffect(s.prefs.theme, s.doc.w) { s.canvas?.requestRender() }
        Overlay(s)
        if (s.transform != null) Floating(Modifier.align(Alignment.BottomCenter)) {
            TransformButtons(s); Spacer(Modifier.width(6.dp)); IconBtn("close", "Cancel transform") { s.endTransform(false) }; IconBtn("check", "Apply transform", on = true) { s.endTransform(true) }
        } else if (s.tool == Tool.SELECT && s.selectMode == SelectMode.POLYGON && s.gesture.path.size > 2) Floating(Modifier.align(Alignment.BottomCenter)) {
            IconBtn("close", "Cancel polygon") { s.gesture.reset() }; IconBtn("check", "Close polygon", on = true) { s.commitSelection(s.gesture.path.toList()); s.gesture.reset() }
        } else if (s.doc.hasSelection && s.filter == null) Floating(Modifier.align(Alignment.BottomCenter)) {
            IconBtn("deselect", "Deselect") { s.deselect() }; IconBtn("invert", "Invert selection") { s.select(Sel.INVERT) }
            IconBtn("grow", "Expand") { a.dialog = "grow" }; IconBtn("shrink", "Shrink") { a.dialog = "shrink" }; IconBtn("feather", "Feather") { a.dialog = "feather" }
            IconBtn("copy", "Copy") { s.layer(Op.COPY) }; IconBtn("cut", "Cut") { s.layer(Op.COPY, a = 1) }; IconBtn("trash", "Clear") { s.layer(Op.CLEAR) }
            IconBtn("bucket", "Fill") { s.layer(Op.FILL, s.doc.active, s.color) }; IconBtn("move", "Transform") { s.pickTool(Tool.MOVE) }; IconBtn("mask", "Make a mask") { s.layer(Op.MASK, s.doc.active, MaskOp.FROM_SELECTION) }
        }
        FilterPanel(s, Modifier.align(Alignment.TopEnd).padding(12.dp))
    }
}
@Composable
private fun Floating(modifier: Modifier, content: @Composable RowScope.() -> Unit) {
    val c = Ink.c
    Row(modifier.padding(bottom = 14.dp, start = 8.dp, end = 8.dp).shadow(10.dp, RoundedCornerShape(12.dp)).clip(RoundedCornerShape(12.dp)).background(c.panel).border(1.dp, c.line, RoundedCornerShape(12.dp)).horizontalScroll(rememberScrollState()).padding(5.dp), verticalAlignment = Alignment.CenterVertically, content = content)
}

@Composable
private fun Overlay(s: Studio) {
    val c = Ink.c
    val g = s.gesture
    Canvas(Modifier.fillMaxSize()) {
        val v = s.view
        v.width; v.height
        fun P(p: Pt) = v.toScreen(p.first, p.second).let { Offset(it.first, it.second) }
        val dash = PathEffect.dashPathEffect(floatArrayOf(7.dp.toPx(), 5.dp.toPx()))
        fun outline(p: Path) { drawPath(p, Color.Black.copy(alpha = 0.6f), style = Stroke(2.5.dp.toPx())); drawPath(p, Color.White, style = Stroke(1.2.dp.toPx())) }

        if (s.symmetry != 0 && s.doc.w > 0) {
            val o = P(s.doc.w / 2f to s.doc.h / 2f); val len = size.maxDimension * 2
            fun axis(a: Float) { val d = Offset(cos(a + v.rotation), sin(a + v.rotation)); drawLine(c.accent.copy(alpha = 0.7f), o - d * len, o + d * len, 1.2.dp.toPx(), pathEffect = dash) }
            when (s.symmetry) { 1 -> axis((PI / 2).toFloat()); 2 -> axis(0f); 3 -> { axis(0f); axis((PI / 2).toFloat()) }; else -> for (i in 0 until s.symmetryCount) { val a = (2 * PI * i / s.symmetryCount).toFloat(); val d = Offset(cos(a + v.rotation), sin(a + v.rotation)); drawLine(c.accent.copy(alpha = 0.6f), o, o + d * len, 1.dp.toPx(), pathEffect = dash) } }
        }
        val pts = g.previewPath(s)
        if (pts.size > 1) {
            val p = Path().apply { pts.forEachIndexed { i, q -> val o = P(q); if (i == 0) moveTo(o.x, o.y) else lineTo(o.x, o.y) }; if (s.tool == Tool.SHAPE && s.shapeKind != ShapeKind.LINE || s.tool == Tool.SELECT && g.from != null) close() }
            outline(p)
            if (s.tool == Tool.GRADIENT) { drawCircle(Color.White, 7.dp.toPx(), P(pts[0])); drawCircle(rgb(s.color), 5.dp.toPx(), P(pts[0])); drawCircle(Color.White, 7.dp.toPx(), P(pts[1])); drawCircle(rgb(s.subColor), 5.dp.toPx(), P(pts[1])) }
        }
        if (s.tool == Tool.SELECT && s.selectMode == SelectMode.POLYGON) g.path.forEachIndexed { i, q -> drawCircle(Color.White, (if (i == 0) 7 else 4).dp.toPx(), P(q)); drawCircle(c.accent, (if (i == 0) 5 else 2.5f).toFloat().dp.toPx(), P(q)) }

        s.transform?.let { t ->
            val q = t.corners.map { P(it) }
            outline(Path().apply { moveTo(q[0].x, q[0].y); for (i in 1..3) lineTo(q[i].x, q[i].y); close() })
            val h = g.rotateHandle(s, q.map { it.x to it.y }).let { Offset(it.first, it.second) }
            val top = (q[0] + q[1]) / 2f
            drawLine(Color.White, top, h, 1.5.dp.toPx())
            fun knob(o: Offset, r: Float) { drawCircle(Color.Black.copy(alpha = 0.5f), r + 1.5.dp.toPx(), o); drawCircle(Color.White, r, o); drawCircle(c.accent, r - 2.dp.toPx(), o) }
            knob(h, 7.dp.toPx())
            q.forEach { knob(it, 8.dp.toPx()) }
            for (i in 0..3) knob((q[i] + q[(i + 1) % 4]) / 2f, 5.5.dp.toPx())
        }

        s.hover?.let { (x, y) ->
            if (s.prefs.showCursor && (s.tool.isBrush || s.selectionPen)) {
                val b = s.activeBrush
                val r = (b[BP.SIZE] / 2 * v.scale).coerceAtLeast(1.5f)
                if (b[BP.TIP] == 0f && b[BP.ROUNDNESS] < 0.95f) rotate(b[BP.ANGLE] + Math.toDegrees(v.rotation.toDouble()).toFloat(), Offset(x, y)) {
                    val z = Size(r * 2, r * 2 * b[BP.ROUNDNESS]); val o = Offset(x - r, y - r * b[BP.ROUNDNESS])
                    drawOval(Color.Black.copy(alpha = 0.5f), o, z, style = Stroke(2.2.dp.toPx())); drawOval(Color.White, o, z, style = Stroke(1.dp.toPx()))
                } else { drawCircle(Color.Black.copy(alpha = 0.5f), r, Offset(x, y), style = Stroke(2.2.dp.toPx())); drawCircle(Color.White, r, Offset(x, y), style = Stroke(1.dp.toPx())) }
            }
        }
        s.picked?.let { (x, y, k) ->
            val o = Offset(x, y - 56.dp.toPx()); val r = 26.dp.toPx()
            drawCircle(Color.White, r + 3.dp.toPx(), o); drawCircle(if (k ushr 24 > 8) rgb(k) else Color.Transparent, r, o); drawCircle(Color.Black.copy(alpha = 0.35f), r + 3.dp.toPx(), o, style = Stroke(1.dp.toPx()))
        }
    }
}

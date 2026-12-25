package com.inkspire.studio.ui

import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.inkspire.studio.*
import kotlin.math.ceil
import kotlin.math.min
import kotlin.math.roundToInt

private class Preset(val name: String, val w: Int, val h: Int, val dpi: Int)
private val PRESETS = listOf(
    Preset("Illustration", 3508, 2480, 300), Preset("Portrait A4", 2480, 3508, 300), Preset("Square", 3000, 3000, 300), Preset("Manga B4", 6071, 8598, 600),
    Preset("Webtoon", 1600, 12000, 300), Preset("4K screen", 3840, 2160, 72), Preset("Phone wallpaper", 1440, 3120, 72), Preset("Poster", 8000, 8000, 300)
)

@Composable
fun NewCanvasDialog(onClose: () -> Unit, onCreate: (String, Int, Int, Int, Int, Boolean) -> Unit) {
    val c = Ink.c
    var name by remember { mutableStateOf("Untitled") }
    var w by remember { mutableStateOf("3508") }
    var h by remember { mutableStateOf("2480") }
    var dpi by remember { mutableStateOf("300") }
    var unit by remember { mutableIntStateOf(0) }
    var paper by remember { mutableIntStateOf(0) }
    val papers = listOf("White" to -1, "Warm" to 0xFFF6EFE2.toInt(), "Grey" to 0xFF9A9A9E.toInt(), "None" to 0)
    val d = dpi.toIntOrNull()?.coerceIn(1, 2400) ?: 300
    fun px(t: String) = (t.toFloatOrNull() ?: 0f).let { when (unit) { 1 -> it / 2.54f * d; 2 -> it * d; else -> it } }.roundToInt()
    val pw = px(w); val ph = px(h)
    val total = pw.toLong() * ph
    val problem = when { pw < 1 || ph < 1 -> "Enter a width and height"; pw > 32768 || ph > 32768 -> "The longest side can be 32,768 px"; total > 400_000_000 -> "That is over the 400 megapixel limit"; else -> null }
    InkDialog("New canvas", onClose, width = 560.dp, confirm = "Create", enabled = problem == null, onConfirm = { onCreate(name, pw, ph, d, if (paper == 3) -1 else papers[paper].second, paper != 3) }) {
        Field(name, { name = it }, hint = "Name")
        PRESETS.chunked(4).forEach { r ->
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                r.forEach { p ->
                    val on = pw == p.w && ph == p.h
                    Column(Modifier.weight(1f).clip(RoundedCornerShape(8.dp)).background(if (on) c.accentSoft else c.field).clickable { unit = 0; w = "${p.w}"; h = "${p.h}"; dpi = "${p.dpi}" }.padding(6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        val k = 34f / maxOf(p.w, p.h)
                        Box(Modifier.size(36.dp), contentAlignment = Alignment.Center) { Box(Modifier.size((p.w * k).dp, (p.h * k).dp).background(if (on) c.accent else c.dim, RoundedCornerShape(2.dp))) }
                        Label(p.name, style = Ink.small); Label("${p.w}×${p.h}", color = c.dim, style = Ink.small)
                    }
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Bottom) {
            Column(Modifier.weight(1f)) { Section("Width"); Field(w, { w = it }, number = true) }
            IconBtn("swap", "Swap width and height", size = 40.dp) { val t = w; w = h; h = t }
            Column(Modifier.weight(1f)) { Section("Height"); Field(h, { h = it }, number = true) }
            Column(Modifier.weight(1f)) { Section("Resolution, dpi"); Field(dpi, { dpi = it }, number = true) }
        }
        Segments(listOf(0, 1, 2), unit, label = { listOf("Pixels", "Centimetres", "Inches")[it] }) { u ->
            val a = pw; val b = ph; unit = u
            fun back(v: Int) = when (u) { 1 -> "%.2f".format(java.util.Locale.US, v * 2.54f / d); 2 -> "%.2f".format(java.util.Locale.US, v.toFloat() / d); else -> "$v" }
            w = back(a); h = back(b)
        }
        Section("Paper")
        Segments(listOf(0, 1, 2, 3), paper, label = { papers[it].first }) { paper = it }
        Label(problem ?: "$pw × $ph px, ${"%.1f".format(total / 1e6)} megapixels", color = if (problem != null) c.warn else c.dim, style = Ink.small)
    }
}

@Composable
fun CanvasSizeDialog(s: Studio, scale: Boolean, onClose: () -> Unit) {
    var w by remember { mutableStateOf("${s.doc.w}") }
    var h by remember { mutableStateOf("${s.doc.h}") }
    var lock by remember { mutableStateOf(scale) }
    var ax by remember { mutableIntStateOf(1) }
    var ay by remember { mutableIntStateOf(1) }
    val pw = w.toFloatOrNull()?.roundToInt() ?: 0; val ph = h.toFloatOrNull()?.roundToInt() ?: 0
    val ok = pw in 1..32768 && ph in 1..32768 && pw.toLong() * ph <= 400_000_000
    InkDialog(if (scale) "Image size" else "Canvas size", onClose, width = 400.dp, confirm = "Apply", enabled = ok, onConfirm = {
        if (scale) s.canvasOp(1, pw, ph) else s.canvasOp(0, -(pw - s.doc.w) * ax / 2, -(ph - s.doc.h) * ay / 2, pw, ph)
        onClose()
    }) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.weight(1f)) { Section("Width, px"); Field(w, { w = it; if (lock) it.toFloatOrNull()?.let { v -> h = "${(v * s.doc.h / s.doc.w).roundToInt()}" } }, number = true) }
            Column(Modifier.weight(1f)) { Section("Height, px"); Field(h, { h = it; if (lock) it.toFloatOrNull()?.let { v -> w = "${(v * s.doc.w / s.doc.h).roundToInt()}" } }, number = true) }
        }
        Toggle("Keep proportions", lock) { lock = it }
        if (!scale) {
            Section("Keep the artwork at")
            Column(Modifier.align(Alignment.CenterHorizontally), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                for (y in 0..2) Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) { for (x in 0..2) Box(Modifier.size(40.dp).clip(RoundedCornerShape(5.dp)).background(if (x == ax && y == ay) Ink.c.accent else Ink.c.field).clickable { ax = x; ay = y }) }
            }
        }
    }
}

@Composable
fun FilterPanel(s: Studio, modifier: Modifier = Modifier) {
    val f = s.filter ?: return
    val c = Ink.c
    Column(modifier.width(300.dp).clip(RoundedCornerShape(12.dp)).background(c.panel).padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Label(f.name, style = Ink.strong)
        f.knobs.forEachIndexed { i, k -> if (k.name == "One colour") Toggle(k.name, s.filterValues[i] > 0.5f) { s.setFilterValue(i, if (it) 1f else 0f) } else KnobSlider(k, s.filterValues[i]) { s.setFilterValue(i, it) } }
        if (f.kind == 9) Label("Uses your drawing colour", color = c.dim, style = Ink.small)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { TextBtn("Cancel", Modifier.weight(1f)) { s.closeFilter(false) }; TextBtn("Apply", Modifier.weight(1f), primary = true) { s.closeFilter(true) } }
    }
}

@Composable
fun SettingsDialog(s: Studio, onReport: () -> Unit, onWheel: (() -> Unit)? = null, onClose: () -> Unit) {
    val p = s.prefs
    InkDialog("Settings", onClose, width = 520.dp, confirm = "Done", cancel = null, onConfirm = onClose) {
        Section("Look")
        Segments(listOf(0, 1, 2), p.theme, label = { listOf("Dark", "Grey", "Light")[it] }) { p.theme = it; s.canvas?.requestRender() }
        Section("Interface size")
        val sizes = listOf(0.7f, 0.8f, 0.9f, 1f, 1.15f, 1.3f)
        Segments(sizes, sizes.minByOrNull { kotlin.math.abs(it - p.uiScale) }!!, label = { "${(it * 100).roundToInt()}%" }) { p.uiScale = it }
        Section("Undo steps to keep")
        Segments(listOf(7, 15, 30, 60, 150), p.undoSteps, label = { "$it" }) { s.setUndoSteps(it) }
        Label("Older steps are deleted straight away. Fewer steps use less memory.", color = Ink.c.dim, style = Ink.small)
        if (onWheel != null) TextBtn("Customise the quick wheel", Modifier.fillMaxWidth(), icon = "wheel", onClick = onWheel)
        Toggle("Left-handed layout", p.leftHanded, detail = "Tools and brushes on the right, colour and layers on the left") { p.leftHanded = it }
        Toggle("Show the brush outline", p.showCursor) { p.showCursor = it }
        Toggle("Pixel grid when zoomed far in", p.pixelGrid) { p.pixelGrid = it; s.canvas?.requestRender() }
        Section("Pen and touch")
        InkSlider("Pen pressure", p.pressureCurve, 0.3f, 3f, decimals = 1) { p.pressureCurve = it }
        Label("Lower reacts to a light touch. Higher needs a firmer hand.", color = Ink.c.dim, style = Ink.small)
        Toggle("Draw with a finger", p.fingerDraws, detail = "Turns off by itself the first time you use a pen, so fingers move the canvas") { p.fingerDraws = it }
        Toggle("Two-finger tap undoes, three-finger tap redoes", p.tapUndo) { p.tapUndo = it }
        Toggle("Hold a finger to pick a colour", p.holdPicks) { p.holdPicks = it }
        Section("Pen button")
        Segments(listOf(0, 1, 2), p.stylusButton, label = { listOf("Eyedropper", "Eraser", "Move canvas")[it] }) { p.stylusButton = it }
        Section("First autosave of a new drawing")
        Segments(listOf(0, 1, 5, 10), p.autosaveDelay, label = { if (it == 0) "At once" else "$it min" }) { p.autosaveDelay = it }
        Label("Until then an unsaved drawing exists only in memory. After that, every change is stored within seconds.", color = Ink.c.dim, style = Ink.small, lines = 3)
        Section("Help")
        TextBtn("Save a problem report", Modifier.fillMaxWidth(), icon = "file", onClick = onReport)
        val past = remember { Diagnostics.summary().take(3) }
        past.forEach { Label(it, color = Ink.c.dim, style = Ink.small) }
        Label("Inkspire ${BuildConfig.VERSION_NAME}", color = Ink.c.dim, style = Ink.small)
    }
}

private val FONTS = listOf("sans-serif" to "Sans", "serif" to "Serif", "monospace" to "Mono", "casual" to "Casual", "cursive" to "Script", "sans-serif-condensed" to "Narrow", "serif-monospace" to "Typewriter", "sans-serif-smallcaps" to "Small caps")

@Composable
fun TextDialog(s: Studio) {
    if (s.textAt == null) return
    var t by remember { mutableStateOf("") }
    var font by remember { mutableStateOf("sans-serif") }
    var size by remember { mutableFloatStateOf((s.doc.h / 14f).coerceIn(12f, 1200f)) }
    var bold by remember { mutableStateOf(false) }
    var italic by remember { mutableStateOf(false) }
    var align by remember { mutableIntStateOf(0) }
    var space by remember { mutableFloatStateOf(1.1f) }
    var outline by remember { mutableFloatStateOf(0f) }
    InkDialog("Text", { s.textAt = null }, width = 480.dp, confirm = "Place", enabled = t.isNotBlank(), onConfirm = {
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            color = s.color; textSize = size
            typeface = Typeface.create(font, (if (bold) Typeface.BOLD else 0) or (if (italic) Typeface.ITALIC else 0))
        }
        val wide = t.lines().maxOf { paint.measureText(it) }
        val a = listOf(Layout.Alignment.ALIGN_NORMAL, Layout.Alignment.ALIGN_CENTER, Layout.Alignment.ALIGN_OPPOSITE)[align]
        val l = StaticLayout.Builder.obtain(t, 0, t.length, paint, ceil(wide).toInt() + 2).setAlignment(a).setLineSpacing(0f, space).setIncludePad(false).build()
        val pad = (size * 0.3f + outline * 2).toInt() + 4
        val k = min(1f, 8000f / maxOf(l.width + pad * 2, l.height + pad * 2))
        val b = Bitmap.createBitmap(((l.width + pad * 2) * k).toInt().coerceAtLeast(1), ((l.height + pad * 2) * k).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        android.graphics.Canvas(b).apply {
            scale(k, k); translate(pad.toFloat(), pad.toFloat())
            if (outline > 0) { paint.style = Paint.Style.STROKE; paint.strokeWidth = outline * 2; paint.strokeJoin = Paint.Join.ROUND; paint.color = s.subColor; l.draw(this); paint.style = Paint.Style.FILL; paint.color = s.color }
            l.draw(this)
        }
        s.placeText(b, t.lines().first())
    }) {
        Field(t, { t = it }, Modifier.heightIn(min = 90.dp), hint = "Type here", singleLine = false, focus = true)
        Dropdown(FONTS.first { it.first == font }.second, FONTS, font) { font = it }
        InkSlider("Size", size, 6f, 2000f, log = true, unit = "px") { size = it }
        InkSlider("Line spacing", space, 0.6f, 2.5f, decimals = 1) { space = it }
        InkSlider("Outline in second colour", outline, 0f, 60f, unit = "px") { outline = it }
        Segments(listOf(0, 1, 2), align, label = { listOf("Left", "Centre", "Right")[it] }) { align = it }
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) { Toggle("Bold", bold, Modifier.weight(1f)) { bold = it }; Toggle("Italic", italic, Modifier.weight(1f)) { italic = it } }
    }
}

@Composable
fun LeaveDialog(s: Studio, onSaveAs: () -> Unit, onClose: () -> Unit) {
    val e = s.entry ?: return
    InkDialog(if (e.external) "Save your changes?" else "Keep this drawing?", onClose, width = 440.dp, cancel = "Stay") {
        Label(if (e.external) "${e.name} has changes that are not in its file yet." else "It has not been stored yet.", color = Ink.c.dim, lines = 3)
        if (e.external) TextBtn("Save to the file", Modifier.fillMaxWidth(), primary = true, icon = "save") { onClose(); s.saveAndClose() }
        else { TextBtn("Keep in library", Modifier.fillMaxWidth(), primary = true, icon = "home") { onClose(); s.closeDocument(true) }; TextBtn("Save to a file", Modifier.fillMaxWidth(), icon = "save") { onClose(); onSaveAs() } }
        TextBtn(if (e.external) "Discard changes" else "Discard drawing", Modifier.fillMaxWidth(), icon = "trash") { onClose(); s.closeDocument(false) }
    }
}

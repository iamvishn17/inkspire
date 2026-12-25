package com.inkspire.studio

import android.app.ActivityManager
import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.Executors
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

enum class ExportKind(val label: String, val ext: String, val mime: String) {
    PNG("PNG", "png", "image/png"), PNG_CLEAR("PNG, transparent", "png", "image/png"), JPEG("JPEG", "jpg", "image/jpeg"), WEBP("WebP", "webp", "image/webp"), PSD("Photoshop, with layers", "psd", "application/octet-stream")
}
enum class SaveState { NEW, SAVED, MODIFIED, SAVING }

/** App state and every action the interface can take. Engine work runs on one background thread, in order. */
class Studio(app: Application) : AndroidViewModel(app) {
    val prefs = Prefs(app)
    val library: Library
    val brushes: BrushLibrary
    val view = Viewport()
    val gesture = Gestures()
    val meter = FrameMeter()
    val density = app.resources.displayMetrics.density
    var canvas: CanvasView? = null

    private val engine = Executors.newSingleThreadExecutor { Thread(it, "ink-engine") }.asCoroutineDispatcher()
    private val saver = Executors.newSingleThreadExecutor { Thread(it, "ink-saver") }.asCoroutineDispatcher()
    private val saveLock = Mutex()

    var doc by mutableStateOf(DocState()); private set
    var entry by mutableStateOf<Entry?>(null); private set
    var saveState by mutableStateOf(SaveState.NEW); private set
    var message by mutableStateOf<String?>(null)
    var busy by mutableStateOf<String?>(null); private set
    var popupTick by mutableIntStateOf(0); private set

    init {
        val am = app.getSystemService(ActivityManager::class.java)
        val ram = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }.totalMem
        // Decoded tiles take at most a tenth of memory; colder ones are packed, then moved to storage.
        NativeEngine.configure(app.cacheDir.path.u8, (ram / 10).coerceIn(160L shl 20, 768L shl 20), (ram / 24).coerceIn(80L shl 20, 384L shl 20))
        NativeEngine.setHistoryLimit(prefs.undoSteps)
        library = Library(app)
        brushes = BrushLibrary(app)
    }

    /** Runs engine work in order and then publishes the new document state. */
    fun op(refresh: Boolean = true, f: () -> Unit) = viewModelScope.launch(engine) {
        try {
            f()
            if (refresh) publish()
        } catch (e: CancellationException) { throw e } catch (e: Exception) { Diagnostics.log("op failed: $e"); android.util.Log.w("Inkspire", "op failed", e); message = e.message ?: "That did not work" }
        canvas?.requestRender()
    }
    private suspend fun publish() {
        val s = DocState.parse(String(NativeEngine.state(), Charsets.UTF_8))
        withContext(Dispatchers.Main) {
            val changed = s.revision != doc.revision
            if (s.w != doc.w || s.h != doc.h) view.setDoc(s.w, s.h)
            doc = s
            if (changed) touched()
        }
        refreshImages(s)
        withContext(Dispatchers.Main) { packWhenIdle() }
    }
    fun onStrokeDone() { op {} }
    fun setUndoSteps(n: Int) { prefs.undoSteps = n; op { NativeEngine.setHistoryLimit(n) } }

    private var idle: Job? = null
    /** Shortly after the last change, pack the artwork in memory. Drawing unpacks only what it touches. */
    private fun packWhenIdle() {
        idle?.cancel()
        idle = viewModelScope.launch {
            delay(2500)
            withContext(engine) {
                val raw = org.json.JSONObject(String(NativeEngine.stats(), Charsets.UTF_8)).getLong("raw")
                if (raw < 128L shl 20) NativeEngine.trimMemory(true)     // bigger documents are kept in check by the budget
            }
        }
    }
    fun showBlockReason() { val s = String(NativeEngine.blockReason(), Charsets.UTF_8); if (s.isNotEmpty()) message = s }
    fun closePopups() { popupTick++ }

    // ------------------------------------------------------------------ thumbnails
    class Thumb(val bitmap: Bitmap, val w: Int, val h: Int, val signature: Long)
    val thumbs = mutableStateMapOf<Int, Thumb>()
    val maskThumbs = mutableStateMapOf<Int, Thumb>()
    var navigator by mutableStateOf<Thumb?>(null); private set
    private fun refreshImages(s: DocState) {
        val ids = s.layers.map { it.id }.toSet()
        thumbs.keys.filter { it !in ids }.forEach { thumbs.remove(it) }
        for (l in s.layers) {
            if (l.type == 0 && thumbs[l.id]?.signature != l.signature) thumb(l.id, false, l.signature)?.let { thumbs[l.id] = it }
            if (l.hasMask && maskThumbs[l.id]?.signature != l.signature) thumb(l.id, true, l.signature)?.let { maskThumbs[l.id] = it }
        }
        if (navigator?.signature != s.revision) {
            val b = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888)
            val r = NativeEngine.navigator(b)
            navigator = Thumb(b, r ushr 16, r and 0xFFFF, s.revision)
        }
    }
    private fun thumb(id: Int, mask: Boolean, sig: Long): Thumb? {
        val b = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
        val r = NativeEngine.layerThumb(id, mask, b)
        return if (r == 0) null else Thumb(b, r ushr 16, r and 0xFFFF, sig)
    }

    // ------------------------------------------------------------------ colour
    var color by mutableIntStateOf(prefs.color1); private set
    var subColor by mutableIntStateOf(prefs.color2); private set
    var hue by mutableStateOf(0f); private set
    var recent by mutableStateOf(prefs.recentColors.split(',').mapNotNull { it.toLongOrNull(16)?.toInt() }); private set
    var swatches by mutableStateOf(prefs.swatches.split(',').mapNotNull { it.toLongOrNull(16)?.toInt() }.ifEmpty { DEFAULT_SWATCHES }); private set
    init { hue = hsv(color)[0] }

    fun hsv(c: Int) = FloatArray(3).also { android.graphics.Color.colorToHSV(c, it) }
    fun pickColor(c: Int) { val h = hsv(c); if (h[1] > 0.01f && h[2] > 0.01f) hue = h[0]; color = c or (0xFF shl 24); prefs.color1 = color; syncBrush() }
    fun pickHsv(h: Float, s: Float, v: Float) { hue = h; color = android.graphics.Color.HSVToColor(floatArrayOf(h, s, v)); prefs.color1 = color; syncBrush() }
    fun swapColors() { val c = color; color = subColor; subColor = c; prefs.color1 = color; prefs.color2 = subColor; hue = hsv(color)[0]; syncBrush() }
    fun setSub(c: Int) { subColor = c or (0xFF shl 24); prefs.color2 = subColor; syncBrush() }
    private fun rememberColor() {
        if (recent.firstOrNull() == color) return
        recent = (listOf(color) + recent.filter { it != color }).take(24)
        prefs.recentColors = recent.joinToString(",") { hex(it) }
    }
    fun addSwatch(c: Int) { if (c !in swatches) { swatches = swatches + c; prefs.swatches = swatches.joinToString(",") { hex(it) } } }
    fun removeSwatch(c: Int) { swatches = swatches - c; prefs.swatches = swatches.joinToString(",") { hex(it) } }
    private fun hex(c: Int) = (c.toLong() and 0xFFFFFFFFL).toString(16)

    // ------------------------------------------------------------------ tools
    var tool by mutableStateOf(Tool.PEN); private set
    private var previousTool = Tool.PEN
    var selectMode by mutableStateOf(SelectMode.LASSO)
    var selectOp by mutableIntStateOf(0)                 // replace, add, subtract, intersect
    var selectFeather by mutableStateOf(0f)
    var shapeKind by mutableStateOf(ShapeKind.LINE)
    var shapeFill by mutableStateOf(ShapeFill.STROKE)
    var shapeRegular by mutableStateOf(false)
    var shapeSides by mutableIntStateOf(6)
    var fillKind by mutableStateOf(FillKind.BUCKET)
    var fillTolerance by mutableStateOf(0.12f)
    var fillExpand by mutableStateOf(1f)
    var fillGap by mutableStateOf(0f)
    var fillSource by mutableIntStateOf(0)
    var fillContiguous by mutableStateOf(true)
    var gradientKind by mutableIntStateOf(0)
    var gradientClear by mutableStateOf(false)           // fade to transparent instead of the sub colour
    var pickSource by mutableIntStateOf(0)
    var pickRadius by mutableIntStateOf(0)
    var handMode by mutableStateOf(HandMode.PAN)
    var spaceDown = false
    var hover by mutableStateOf<Pt?>(null)
    var picked by mutableStateOf<Triple<Float, Float, Int>?>(null); private set
    var symmetry by mutableIntStateOf(0); private set
    var symmetryCount by mutableIntStateOf(6); private set
    var textAt by mutableStateOf<Pt?>(null)
    val canvasBackdrop get() = when (prefs.theme) { 0 -> 0x161617; 1 -> 0x4A4A4C; else -> 0xB9B9BC }

    private val chosen = mutableStateMapOf<String, String>().apply {
        prefs.toolBrushes.split('\n').forEach { val p = it.split('\t'); if (p.size == 2) put(p[0], p[1]) }
    }
    /** Last brush used in each group, so switching tools brings it back. */
    fun brushFor(group: String): Brush = chosen[group]?.let { brushes[it] } ?: brushes.first(group)
    private var brushGroup by mutableStateOf("Pen")
    val activeBrush: Brush get() = brushFor(brushGroup)
    val selectionPen get() = tool == Tool.SELECT && (selectMode == SelectMode.PEN || selectMode == SelectMode.ERASE)

    fun pickTool(t: Tool) {
        if (transform != null && t != Tool.MOVE) endTransform(true)
        if (t != tool) { previousTool = tool; gesture.reset() }
        tool = t
        t.group?.let { brushGroup = it }
        syncBrush()
        if (t == Tool.MOVE && transform == null && doc.w > 0) beginTransform()
    }
    fun pickLastTool() = pickTool(previousTool)
    fun togglePanels() { val on = prefs.leftDock || prefs.rightDock; prefs.leftDock = !on; prefs.rightDock = !on }

    val wheel: List<String> get() = prefs.wheel.split('\n').filter { it.isNotEmpty() }.ifEmpty { DEFAULT_WHEEL.split('\n') }
    fun setWheelSlot(i: Int, id: String) { prefs.wheel = wheel.toMutableList().also { it[i] = id }.joinToString("\n") }
    fun setWheelSize(n: Int) { val spare = listOf("undo", "tool:FILL", "tool:BLEND", "swap", "fit", "newLayer"); prefs.wheel = (wheel + spare.filter { it !in wheel } + List(9) { "undo" }).take(n).joinToString("\n") }
    fun resetWheel() { prefs.wheel = DEFAULT_WHEEL }

    fun pickBrush(b: Brush) {
        chosen[b.group] = b.id
        prefs.toolBrushes = chosen.entries.joinToString("\n") { "${it.key}\t${it.value}" }
        brushGroup = b.group
        Tool.entries.firstOrNull { it.group == b.group }?.let { if (tool != it) { previousTool = tool; tool = it } }
        syncBrush()
    }
    fun setParam(k: BP, v: Float) { brushes.update(activeBrush.with(k, v)); syncBrush() }
    fun stepSize(up: Boolean) { val z = activeBrush[BP.SIZE]; setParam(BP.SIZE, if (up) min(2000f, max(z + 1, z * 1.12f)) else max(1f, min(z - 1, z / 1.12f))) }

    fun syncBrush() {
        var b = activeBrush
        if (selectionPen) b = Brush("sel", "", "", brushFor("Pen").p.copyOf()).with(BP.TARGET, 1f).with(BP.KIND, if (selectMode == SelectMode.ERASE) 1f else 0f).with(BP.SIZE, max(8f, activeBrush[BP.SIZE])).with(BP.SIZE_MIN, 1f)
        NativeEngine.setBrush(b.p, color, subColor)
    }
    /** Called as the pen touches down. */
    fun beforeStroke(eraser: Boolean) {
        if (eraser) NativeEngine.setBrush(brushFor("Eraser").p, color, subColor) else syncBrush()
        if (!eraser && !selectionPen && !activeBrush.movesPixels && activeBrush[BP.KIND] == 0f) rememberColor()
        lastTouch = 0f
    }
    private var lastTouch = 0f
    private var ltx = 0f
    private var lty = 0f
    private var ltt = 0L
    /** Fingers and mice have no pressure, so lines get weight from how they are drawn. */
    fun touchPressure(x: Float, y: Float, t: Long, type: Int): Float {
        if (type == 0) { lastTouch = 0.35f; ltx = x; lty = y; ltt = t; return lastTouch }
        val v = hypot(x - ltx, y - lty) / density / max(1L, t - ltt)
        ltx = x; lty = y; ltt = t
        lastTouch += ((0.85f - (v * 0.16f).coerceAtMost(0.45f)) - lastTouch) * 0.18f
        return lastTouch
    }

    fun setSymmetry(mode: Int, count: Int = symmetryCount) { symmetry = mode; symmetryCount = count; op(false) { NativeEngine.setSymmetry(mode, count, doc.w / 2f, doc.h / 2f, 0f) } }

    fun pickAt(sx: Float, sy: Float, live: Boolean) {
        val (x, y) = view.toCanvas(sx, sy)
        val c = NativeEngine.pickColor(x.toInt(), y.toInt(), pickSource, pickRadius)
        picked = Triple(sx, sy, c)
        if (live && c ushr 24 > 8) pickColor(c)
    }
    fun pickDone() { picked = null; rememberColor(); if (tool == Tool.PICKER && previousTool.isBrush) pickTool(previousTool) }

    // ------------------------------------------------------------------ canvas tools
    private fun flat(p: List<Pt>) = FloatArray(p.size * 2) { if (it % 2 == 0) p[it / 2].first else p[it / 2].second }
    private fun fillOptions() = floatArrayOf(fillTolerance, fillExpand, fillGap, fillSource.toFloat(), if (fillContiguous) 1f else 0f, 1f)
    fun bucket(p: Pt) { val o = fillOptions(); rememberColor(); working("Filling") { if (!NativeEngine.floodFill(p.first.toInt(), p.second.toInt(), color, o)) showLater() } }
    private fun showLater() { viewModelScope.launch { showBlockReason() } }
    fun lassoFill(p: List<Pt>) { rememberColor(); val a = flat(p); op { NativeEngine.fillPolygon(a, color, true, 1f) } }
    fun commitSelection(p: List<Pt>) { val a = flat(p); val m = selectOp; val f = selectFeather; op { NativeEngine.selectPolygon(a, m, true, f) } }
    fun wand(p: Pt) { val o = fillOptions(); val m = selectOp; working("Selecting") { NativeEngine.selectWand(p.first.toInt(), p.second.toInt(), m, o) } }
    fun select(k: Int, v: Float = 0f, a: Int = 0) = op { NativeEngine.selectOp(k, v, a) }
    fun deselect() { if (doc.hasSelection) select(Sel.NONE) }

    fun commitShape(p: List<Pt>) {
        rememberColor()
        val line = shapeKind == ShapeKind.LINE
        val fill = !line && shapeFill != ShapeFill.STROKE
        val stroke = line || shapeFill != ShapeFill.FILL
        val path = if (stroke) outline(p, !line) else null
        val b = brushFor("Pen")
        op {
            if (fill) NativeEngine.fillPolygon(flat(p), if (stroke) subColor else color, true, 1f)
            if (path != null) { NativeEngine.setBrush(b.p, color, subColor); NativeEngine.strokePath(path) }
        }
    }
    /** Dense points along an outline, so brush spacing stays even and corners stay sharp. */
    private fun outline(p: List<Pt>, close: Boolean): FloatArray {
        val out = ArrayList<Float>()
        val n = if (close) p.size else p.size - 1
        for (i in 0 until n) {
            val a = p[i]; val b = p[(i + 1) % p.size]; val d = hypot(b.first - a.first, b.second - a.second); val steps = max(1, (d / 2f).toInt())
            for (k in 0 until steps) { val t = k.toFloat() / steps; out += a.first + (b.first - a.first) * t; out += a.second + (b.second - a.second) * t; out += 1f }
        }
        val e = if (close) p[0] else p.last()
        out += e.first; out += e.second; out += 1f
        return out.toFloatArray()
    }

    private var gradientJob: Job? = null
    fun applyGradient(a: Pt, b: Pt, live: Boolean) {
        if (live && gradientJob?.isActive == true) return        // skip frames instead of queueing them
        val end = if (gradientClear) color and 0xFFFFFF else subColor
        val line = floatArrayOf(a.first, a.second, b.first, b.second)
        val k = gradientKind
        if (!live) rememberColor()
        gradientJob = op(!live) { NativeEngine.gradient(line, k, intArrayOf(color, end), floatArrayOf(0f, 1f), live, 0, 1f); if (!live) showLater() }
    }

    // ------------------------------------------------------------------ transform
    var transform by mutableStateOf<TransformState?>(null); private set
    private var transformJob: Job? = null
    private var transformPending = false
    private var starting = false
    fun beginTransform() {
        if (transform != null || starting) return
        starting = true
        op { val b = NativeEngine.transformBegin(); viewModelScope.launch { starting = false; if (b != null) transform = TransformState(b) else showBlockReason() } }
    }
    fun updateTransform(preview: Boolean) {
        val t = transform ?: return
        if (preview && transformJob?.isActive == true) { transformPending = true; return }
        transformPending = false
        transformJob = viewModelScope.launch(engine) {
            NativeEngine.transformUpdate(t.bounds, t.array(), preview)
            canvas?.requestRender()
            withContext(Dispatchers.Main) { transformJob = null; if (transformPending && transform === t) updateTransform(true) }
        }
    }
    fun transformBy(f: (List<Pt>, Pt) -> List<Pt>) { transform?.let { it.corners = f(it.corners, it.center); updateTransform(false) } }
    fun endTransform(commit: Boolean) {
        val t = transform ?: return
        transform = null
        transformPending = false
        val moved = t.corners != t.rect()
        op { if (commit && moved) NativeEngine.transformUpdate(t.bounds, t.array(), false); NativeEngine.transformEnd(commit && moved) }
        if (tool == Tool.MOVE) tool = if (previousTool == Tool.MOVE) Tool.PEN else previousTool
        gesture.reset()
        syncBrush()
    }

    // ------------------------------------------------------------------ filters
    var filter by mutableStateOf<Filter?>(null); private set
    var filterValues by mutableStateOf(emptyList<Float>()); private set
    private var filterJob: Job? = null
    private var filterPending = false
    fun openFilter(f: Filter) {
        val l = doc.activeLayer
        if (l == null || l.type != 0) { message = "Pick a drawing layer first"; return }
        if (l.locked) { message = "This layer is locked"; return }
        if (transform != null) endTransform(true)
        filter = f
        filterValues = f.knobs.map { it.default }
        viewModelScope.launch(engine) { NativeEngine.filterBegin() }
        runFilter()
    }
    fun setFilterValue(i: Int, v: Float) { filterValues = filterValues.toMutableList().also { it[i] = v }; runFilter() }
    private fun runFilter() {
        val f = filter ?: return
        if (filterJob?.isActive == true) { filterPending = true; return }
        filterPending = false
        val p = FloatArray(16)
        val v = filterValues
        if (f.adjust > 0) { p[0] = f.adjust.toFloat(); v.forEachIndexed { i, x -> p[i + 1] = x } } else v.forEachIndexed { i, x -> p[i] = x }
        if (f.kind == 9) { p[1] = (color shr 16 and 255) / 255f; p[2] = (color shr 8 and 255) / 255f; p[3] = (color and 255) / 255f }
        filterJob = viewModelScope.launch(engine) {
            NativeEngine.filterPreview(f.kind, p)
            canvas?.requestRender()
            withContext(Dispatchers.Main) { filterJob = null; if (filterPending) runFilter() }
        }
    }
    fun closeFilter(apply: Boolean) { filter = null; filterPending = false; op { NativeEngine.filterEnd(apply) } }

    // ------------------------------------------------------------------ layers & history
    fun undo() { if (transform != null) endTransform(false) else op { NativeEngine.undo() } }
    fun redo() = op { NativeEngine.redo() }
    fun undoSteps(n: Int) = op { repeat(n) { NativeEngine.undo() } }
    fun redoSteps(n: Int) = op { repeat(n) { NativeEngine.redo() } }
    fun layer(o: Int, id: Int = doc.active, a: Int = 0, b: Int = 0) { if (transform != null) endTransform(true); op { NativeEngine.layerOp(o, id, a, b) } }
    fun addLayer(type: Int, name: String = "", adjust: Int = 0) { if (transform != null) endTransform(true); op { NativeEngine.addLayer(type, name.u8, adjust) } }
    fun prop(p: Int, v: Float, id: Int = doc.active) = op { NativeEngine.setLayerProp(id, p, v) }
    fun prop(p: Int, v: Boolean, id: Int = doc.active) = prop(p, if (v) 1f else 0f, id)
    fun rename(id: Int, n: String) = op { NativeEngine.setLayerName(id, n.u8) }
    private var adjustJob: Job? = null
    fun setAdjust(l: LayerInfo, i: Int, v: Float) { val p = l.adjustParams.toFloatArray().also { it[i] = v }; adjustJob?.cancel(); adjustJob = op { NativeEngine.setAdjust(l.id, l.adjust, p) } }
    fun endGesture() = op(false) { NativeEngine.endGesture() }
    fun canvasOp(o: Int, a: Int = 0, b: Int = 0, c: Int = 0, d: Int = 0) { if (transform != null) endTransform(true); working("Working on the canvas") { NativeEngine.canvasOp(o, a, b, c, d) } }
    private fun working(label: String, f: () -> Unit) {
        viewModelScope.launch {
            val shown = launch { delay(350); busy = label }
            try { op(f = f).join() } finally { shown.cancel(); busy = null }
        }
    }

    fun askText(p: Pt) { textAt = p }
    fun placeText(b: Bitmap, name: String) {
        val p = textAt ?: (doc.w / 2f to doc.h / 2f)
        textAt = null
        op { NativeEngine.pasteBitmap(b, p.first.toInt(), p.second.toInt(), name.take(40).u8) }
        pickTool(Tool.MOVE)
    }

    // ------------------------------------------------------------------ documents
    private var openedAt = 0L
    private var savedRevision = 0L
    private var autosave: Job? = null
    val isOpen get() = entry != null

    private fun touched() {
        if (entry == null) return
        if (doc.revision == savedRevision) return
        if (saveState != SaveState.SAVING) saveState = if (saveState == SaveState.NEW) SaveState.NEW else SaveState.MODIFIED
        scheduleAutosave()
    }

    /**
     * Drawings kept in the app save themselves shortly after each change. A new one waits until it
     * has been open for the grace period, and one saved to a file only changes when Save is pressed.
     */
    private fun scheduleAutosave() {
        val e = entry ?: return
        if (e.external || autosave?.isActive == true) return
        autosave = viewModelScope.launch {
            val fresh = !library.project(e.id).exists()
            val wait = if (fresh) openedAt + prefs.autosaveDelay * 60_000L - SystemClock.elapsedRealtime() else 0L
            delay(max(4000L, wait))
            if (entry?.id == e.id && entry?.external == false) runCatching { storeInternal() }.onFailure { message = it.message }
            autosave = null
            if (doc.revision != savedRevision) scheduleAutosave()
        }
    }

    private suspend fun storeInternal() = saveLock.withLock {
        val e = entry ?: return@withLock
        val rev = doc.revision
        saveState = SaveState.SAVING
        try {
            withContext(NonCancellable + saver) { check(NativeEngine.saveInk(library.project(e.id).path.u8)); keepThumb(e.id) }
            savedRevision = rev
            library.put((library[e.id] ?: e).copy(w = doc.w, h = doc.h, modified = System.currentTimeMillis()))
            entry = library[e.id]
            saveState = if (doc.revision == rev) SaveState.SAVED else SaveState.MODIFIED
        } catch (x: Exception) { saveState = SaveState.MODIFIED; throw x }
    }
    private fun check(r: ByteArray) { if (r.isNotEmpty()) throw IOException(String(r, Charsets.UTF_8)) }
    private fun keepThumb(id: String) { navigator?.let { library.saveThumb(id, Bitmap.createBitmap(it.bitmap, 0, 0, max(1, it.w), max(1, it.h))) } }

    fun newDocument(name: String, w: Int, h: Int, dpi: Int, paper: Int, paperOn: Boolean) {
        val now = System.currentTimeMillis()
        val e = Entry(UUID.randomUUID().toString(), name.ifBlank { "Untitled" }, w, h, now, now)
        op { NativeEngine.newDoc(w, h, dpi, paper, paperOn) }.invokeOnCompletion { viewModelScope.launch { opened(e, SaveState.NEW) } }
    }
    private fun opened(e: Entry, state: SaveState) {
        autosave?.cancel()
        autosave = null
        transform = null; filter = null; gesture.reset()
        entry = e
        library.put(e)
        openedAt = SystemClock.elapsedRealtime()
        savedRevision = if (state == SaveState.SAVED) doc.revision else -1
        saveState = state
        view.setDoc(doc.w, doc.h)
        if (tool == Tool.MOVE) tool = Tool.PEN
        setSymmetry(0)
        syncBrush()
        prefs.cleanExit = false
        Diagnostics.log("opened ${doc.w}x${doc.h}, ${doc.layers.size} layers, ${if (e.external) "file" else "library"}")
        if (state != SaveState.SAVED) scheduleAutosave()
    }

    private fun load(label: String, f: suspend () -> Unit) {
        viewModelScope.launch {
            busy = label
            try { f() } catch (e: Exception) { message = e.message ?: "Can't open this file" } finally { busy = null }
        }
    }
    fun openEntry(e: Entry) = load("Opening ${e.name}") {
        val u = e.uri
        if (u == null) { loadFile(library.project(e.id)); opened(e, SaveState.SAVED) }
        else {
            val t = library.temp("ink")
            try {
                withContext(Dispatchers.IO) { runCatching { library.copyIn(Uri.parse(u), t) }.onFailure { throw IOException("The file was moved, deleted, or is no longer shared with Inkspire") } }
                loadFile(t)
                opened(e.copy(w = doc.w, h = doc.h), SaveState.SAVED)
            } finally { t.delete() }
        }
    }
    private suspend fun loadFile(f: File) = withContext(engine) {
        val r = String(NativeEngine.loadInk(f.path.u8), Charsets.UTF_8)
        if (r.startsWith("warn:")) message = r.removePrefix("warn:") else if (r.isNotEmpty()) throw IOException(r)
        publish()
    }

    /** Opens any supported file: Inkspire, PSD, or an image. */
    fun openUri(uri: Uri) = load("Opening") {
        val name = withContext(Dispatchers.IO) { library.displayName(uri) }
        val base = name.substringBeforeLast('.')
        val now = System.currentTimeMillis()
        val t = library.temp("bin")
        try {
            withContext(Dispatchers.IO) { library.copyIn(uri, t) }
            val head = ByteArray(8).also { b -> t.inputStream().use { it.read(b) } }
            when {
                String(head, Charsets.ISO_8859_1).startsWith("INKSTD") -> {
                    runCatching { getApplication<Application>().contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
                    loadFile(t)
                    val old = library.entries.firstOrNull { it.uri == uri.toString() }
                    opened(old?.copy(w = doc.w, h = doc.h) ?: Entry(UUID.randomUUID().toString(), base, doc.w, doc.h, now, now, uri.toString()), SaveState.SAVED)
                }
                String(head, Charsets.ISO_8859_1).startsWith("8BPS") -> {
                    withContext(engine) { check(NativeEngine.importPsd(t.path.u8)); publish() }
                    opened(Entry(UUID.randomUUID().toString(), base, doc.w, doc.h, now, now), SaveState.NEW)
                }
                else -> {
                    val b = withContext(Dispatchers.IO) { decode(t) }
                    withContext(engine) { NativeEngine.newDoc(b.width, b.height, 300, -1, false); NativeEngine.pasteBitmap(b, 0, 0, base.u8); publish() }
                    opened(Entry(UUID.randomUUID().toString(), base, doc.w, doc.h, now, now), SaveState.NEW)
                }
            }
        } finally { t.delete() }
    }
    private fun decode(f: File, maxPixels: Long = 100_000_000): Bitmap {
        val soft = try {
            if (Build.VERSION.SDK_INT >= 28) ImageDecoder.decodeBitmap(ImageDecoder.createSource(f)) { d, i, _ ->
                d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                d.setTargetColorSpace(android.graphics.ColorSpace.get(android.graphics.ColorSpace.Named.SRGB))
                val px = i.size.width.toLong() * i.size.height
                if (px > maxPixels) { val k = sqrt(maxPixels.toDouble() / px); d.setTargetSize((i.size.width * k).toInt(), (i.size.height * k).toInt()) }
            } else android.graphics.BitmapFactory.decodeFile(f.path)
        } catch (e: Exception) { null } ?: throw IOException("This kind of file can't be opened")
        return if (soft.config == Bitmap.Config.ARGB_8888) soft else soft.copy(Bitmap.Config.ARGB_8888, false)
    }
    fun importAsLayer(uri: Uri) = load("Importing") {
        val t = library.temp("bin")
        try {
            val name = withContext(Dispatchers.IO) { library.copyIn(uri, t); library.displayName(uri).substringBeforeLast('.') }
            val b = withContext(Dispatchers.IO) { decode(t) }
            op { NativeEngine.pasteBitmap(b, (doc.w - b.width) / 2, (doc.h - b.height) / 2, name.u8) }.join()
            pickTool(Tool.MOVE)
        } finally { t.delete() }
    }
    fun importTip(uri: Uri) = load("Reading image") {
        val t = library.temp("bin")
        try {
            val id = withContext(Dispatchers.IO) { library.copyIn(uri, t); brushes.addTip(decode(t, 1_000_000)) }
            setParam(BP.TIP, id.toFloat())
            brushes.save()
        } finally { t.delete() }
    }

    fun save() { val u = entry?.uri; if (u != null) saveTo(Uri.parse(u)) else viewModelScope.launch { runCatching { storeInternal() }.onSuccess { message = "Saved in your library" }.onFailure { message = it.message } } }

    /** Save to a file: write, read back, compare, and only then let go of the internal copy. */
    fun saveTo(uri: Uri, then: () -> Unit = {}) {
        if (transform != null) endTransform(true)
        viewModelScope.launch {
            op {}.join()
            saveLock.withLock {
                val e = entry ?: return@withLock
                val rev = doc.revision
                val t = library.temp("ink")
                saveState = SaveState.SAVING
                busy = "Saving"
                try {
                    withContext(NonCancellable + saver) {
                        check(NativeEngine.saveInk(t.path.u8))
                        check(NativeEngine.verifyInk(t.path.u8))
                        library.copyOut(t, uri)
                        keepThumb(e.id)
                    }
                    runCatching { getApplication<Application>().contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
                    val n = e.copy(name = library.displayName(uri).substringBeforeLast('.'), uri = uri.toString(), w = doc.w, h = doc.h, modified = System.currentTimeMillis())
                    autosave?.cancel(); autosave = null
                    library.put(n)
                    entry = n
                    savedRevision = rev
                    saveState = if (doc.revision == rev) SaveState.SAVED else SaveState.MODIFIED
                    library.project(e.id).delete()          // the file is verified, so the internal copy can go
                    message = "Saved ${n.name}"
                    Diagnostics.log("saved to file")
                    then()
                } catch (x: Exception) {
                    saveState = SaveState.MODIFIED
                    message = "Not saved: ${x.message}"
                    Diagnostics.log("save failed: $x")
                    if (entry?.external == false) scheduleAutosave()
                } finally { t.delete(); busy = null }
            }
        }
    }

    fun saveAndClose() { val u = entry?.uri ?: return; saveTo(Uri.parse(u)) { closeDocument(true) } }
    fun duplicate(e: Entry) = load("Duplicating") { withContext(Dispatchers.IO) { library.duplicate(e.id) } }

    private fun render(kind: ExportKind, t: File) {
        when (kind) {
            ExportKind.PNG, ExportKind.PNG_CLEAR -> check(NativeEngine.exportPng(t.path.u8, kind == ExportKind.PNG_CLEAR, 0))
            ExportKind.PSD -> check(NativeEngine.exportPsd(t.path.u8))
            else -> {
                if (doc.w.toLong() * doc.h > 120_000_000) throw IOException("This canvas is too large for ${kind.label}. Use PNG.")
                if (kind == ExportKind.WEBP && max(doc.w, doc.h) > 16383) throw IOException("WebP images can't be larger than 16,383 pixels per side")
                val b = Bitmap.createBitmap(doc.w, doc.h, Bitmap.Config.ARGB_8888)
                try {
                    if (!NativeEngine.renderTo(b, false)) throw IOException("Export failed")
                    val f = if (kind == ExportKind.JPEG) Bitmap.CompressFormat.JPEG else if (Build.VERSION.SDK_INT >= 30) Bitmap.CompressFormat.WEBP_LOSSY else @Suppress("DEPRECATION") Bitmap.CompressFormat.WEBP
                    t.outputStream().use { b.compress(f, 94, it) }
                } finally { b.recycle() }
            }
        }
    }
    fun export(kind: ExportKind, uri: Uri) = load("Exporting ${kind.label}") {
        if (transform != null) endTransform(true)
        op {}.join()
        val t = library.temp(kind.ext)
        try { withContext(saver) { render(kind, t); library.copyOut(t, uri) }; message = "Exported" } finally { t.delete() }
    }
    fun share(start: (Intent) -> Unit) = load("Preparing image") {
        op {}.join()
        val t = File(library.share, (entry?.name ?: "drawing").replace(Regex("[^\\p{L}\\p{N} _-]"), "_") + ".png")
        withContext(saver) { render(ExportKind.PNG, t) }
        val u = FileProvider.getUriForFile(getApplication(), BuildConfig.APPLICATION_ID + ".files", t)
        start(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_STREAM, u).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), null))
    }
    fun exportDiagnostics(uri: Uri) = load("Collecting") {
        val t = library.temp("zip")
        try { withContext(Dispatchers.IO) { Diagnostics.writeZip(t, String(NativeEngine.stats(), Charsets.UTF_8), meter); library.copyOut(t, uri) }; message = "Report saved" } finally { t.delete() }
    }

    val hasUnsaved get() = entry != null && doc.revision != savedRevision
    /** Leave the drawing. keep = store it in the library first. */
    fun closeDocument(keep: Boolean) {
        if (transform != null) endTransform(true)
        load("Closing") {
            op {}.join()
            autosave?.cancel(); autosave = null
            val e = entry ?: return@load
            if (keep && !e.external && hasUnsaved) storeInternal()
            if (!keep && !e.external && !library.project(e.id).exists()) library.remove(e.id)
            entry = null
            prefs.cleanExit = true
            doc = DocState()
            navigator = null
            thumbs.clear(); maskThumbs.clear()
            withContext(engine) { NativeEngine.newDoc(16, 16, 72, -1, true) }
        }
    }

    /** The app went to the background. Drawings past the grace period are stored right away. */
    fun onBackground() {
        brushes.save()
        val e = entry ?: return
        val eligible = library.project(e.id).exists() || SystemClock.elapsedRealtime() - openedAt > prefs.autosaveDelay * 60_000L
        if (!e.external && eligible && hasUnsaved) viewModelScope.launch { runCatching { storeInternal() } }
    }
    fun onLowMemory() = op(false) { NativeEngine.trimMemory(true) }

    companion object {
        val DEFAULT_SWATCHES = listOf(0xFF1B1B1F, 0xFF4A4A52, 0xFF8B8B94, 0xFFC9C9CF, 0xFFFFFFFF, 0xFF6B2D1A, 0xFFB5532F, 0xFFE58A5B, 0xFFF6C39B, 0xFFFBE3CF,
            0xFF7A1024, 0xFFD62F3C, 0xFFF0746E, 0xFFF7B32B, 0xFFFFE27A, 0xFF23512F, 0xFF4E9B47, 0xFFA8D672, 0xFF0F4C5C, 0xFF2A9D9A, 0xFF8ED8D0,
            0xFF1D2F6F, 0xFF3F6FD9, 0xFF93B7F5, 0xFF43256B, 0xFF8455C4, 0xFFC9A3EA, 0xFF8E2A63, 0xFFE063A0, 0xFFF6B6D2).map { it.toInt() }
    }
}

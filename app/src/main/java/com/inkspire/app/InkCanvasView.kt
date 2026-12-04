package com.inkspire.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.Path
import android.graphics.BitmapShader
import android.graphics.Shader
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.Canvas as NativeCanvas
import android.view.MotionEvent
import android.view.View
import com.inkspire.app.format.InkDocumentV2
import com.inkspire.app.format.InkLayerMeta
import kotlin.math.max

data class LayerUiState(
    val id: Int,
    val name: String,
    val visible: Boolean,
    val opacity: Float,
    val selected: Boolean,
    val locked: Boolean = false,
    val blendMode: String = "normal"
)

private data class CanvasLayer(
    val id: Int,
    var name: String,
    var tiles: TileBitmapStore,
    var visible: Boolean = true,
    var opacity: Float = 1f,
    var blendMode: String = "normal",
    var locked: Boolean = false
) {
    constructor(id: Int, name: String, bitmap: Bitmap, visible: Boolean = true, opacity: Float = 1f) :
        this(id, name, TileBitmapStore.fromBitmap(bitmap), visible, opacity) {
        if (!bitmap.isRecycled) bitmap.recycle()
    }
}

private data class CanvasHistoryLayer(
    val id: Int,
    val name: String,
    val tiles: TileBitmapStore,
    val visible: Boolean,
    val opacity: Float,
    val blendMode: String = "normal",
    val locked: Boolean = false
)

private data class CanvasHistory(
    val layers: List<CanvasHistoryLayer>? = null,
    val selectedId: Int,
    val tileLayerId: Int? = null,
    val tileDelta: TileDelta? = null,
    val tileDeltas: Map<Int, TileDelta>? = null
) {
    val memoryBytes: Long
        get() = (layers?.sumOf { it.tiles.allocatedPixelCount() * 4L } ?: 0L) +
            (tileDelta?.memoryBytes ?: 0L) + (tileDeltas?.values?.sumOf { it.memoryBytes } ?: 0L)
}

class InkCanvasView(context: Context, initialWidth: Int = 3000, initialHeight: Int = 3000) : View(context) {
    private var documentWidth = initialWidth.coerceAtLeast(1)
    private var documentHeight = initialHeight.coerceAtLeast(1)
    private var documentBackground = "white"
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        isAntiAlias = true
        isDither = true
    }
    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG).apply {
        isFilterBitmap = true
        isAntiAlias = true
        isDither = true
    }
    private val checkerboardPaint = Paint().apply {
        val pattern = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        pattern.eraseColor(android.graphics.Color.rgb(238, 238, 238))
        NativeCanvas(pattern).apply {
            val dark = Paint().apply { color = android.graphics.Color.rgb(205, 205, 205) }
            drawRect(0f, 0f, 32f, 32f, dark)
            drawRect(32f, 32f, 64f, 64f, dark)
        }
        shader = android.graphics.BitmapShader(
            pattern,
            android.graphics.Shader.TileMode.REPEAT,
            android.graphics.Shader.TileMode.REPEAT
        )
    }
    private val path = Path()
    private val layers = mutableListOf<CanvasLayer>()
    private val undoStack = ArrayDeque<CanvasHistory>()
    private val redoStack = ArrayDeque<CanvasHistory>()
    private val maxHistoryBytes = EngineLimits.MAX_HISTORY_BYTES
    private var nextLayerId = 1
    private var selectedLayerId = 1
    private var opacityEditActive = false
    private var color = android.graphics.Color.BLACK
    private var size = 7f
    private var eraser = false
    private var activeTool = "Pen"
    private val pencilTexture = createPencilTexture()
    private var brushOpacity = 1f
    private var pressureSensitivity = 1f
    private var pressureEnabled = true
    var onContentChanged: (() -> Unit)? = null
    var onLayersChanged: ((List<LayerUiState>) -> Unit)? = null
    private var zoom = 1f
    private var offsetX = 0f
    private var offsetY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var lastMidX = 0f
    private var lastMidY = 0f
    private var lastFingerX = 0f
    private var lastFingerY = 0f
    private var lastPinchDistance = 0f
    private var drawing = false
    private var activeStrokeStartedAtNs = 0L
    private var activeStrokeEdit: TileEditTransaction? = null
    private var pinching = false
    private val activeLayer: CanvasLayer
        get() = layers.first { it.id == selectedLayerId }

    init {
        InkspireTileStorage.initialize(context)
        layers.add(CanvasLayer(nextLayerId++, "Layer 1", TileBitmapStore(documentWidth, documentHeight)))
        publishLayers()
    }

    private fun fitScale(): Float =
        (minOf(width / documentWidth.toFloat(), height / documentHeight.toFloat()) * 0.88f).coerceAtLeast(0.01f)

    private fun documentX(screenX: Float): Float =
        documentWidth / 2f + (screenX - width / 2f - offsetX) / (fitScale() * zoom)

    private fun documentY(screenY: Float): Float =
        documentHeight / 2f + (screenY - height / 2f - offsetY) / (fitScale() * zoom)

    private fun createPencilTexture(): Bitmap {
        val bitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        val random = java.util.Random(0x1A2B3CL)
        val pixels = IntArray(16 * 16) { index ->
            val alpha = if (random.nextFloat() < 0.22f) 0 else 75 + random.nextInt(150)
            (alpha shl 24) or 0x00FFFFFF
        }
        bitmap.setPixels(pixels, 0, 16, 0, 0, 16, 16)
        return bitmap
    }

    fun setTool(tool: String) {
        activeTool = tool
        invalidate()
    }

    fun setBrush(c: Int, s: Float, e: Boolean, opacity: Float = 1f) {
        color = c
        size = s
        eraser = e
        brushOpacity = opacity.coerceIn(0f, 1f)
        invalidate()
    }

    fun setPressureSensitivity(value: Float) { pressureSensitivity = value.coerceIn(0.1f, 2f) }
    fun setPressureEnabled(enabled: Boolean) { pressureEnabled = enabled }
    fun setEraser(enabled: Boolean) { eraser = enabled }
    fun setZoom(value: Float) { zoom = value.coerceIn(0.2f, 8f); invalidate() }
    fun fitToScreen() { zoom = 1f; offsetX = 0f; offsetY = 0f; invalidate() }
    fun viewportState() = CanvasViewportState(zoom, offsetX, offsetY)
    fun canUndo() = undoStack.isNotEmpty()
    fun canRedo() = redoStack.isNotEmpty()
    fun selectedLayerKey() = selectedLayerId.toString()

    private fun applyLayerPaint(layer: CanvasLayer) {
        bitmapPaint.alpha = (layer.opacity * 255f).toInt().coerceIn(0, 255)
        bitmapPaint.xfermode = when (layer.blendMode) {
            "multiply" -> android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.MULTIPLY)
            "screen" -> android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.SCREEN)
            "overlay" -> android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.OVERLAY)
            "darken" -> android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.DARKEN)
            "lighten" -> android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.LIGHTEN)
            "add" -> android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.ADD)
            else -> null
        }
    }

    private fun makeComposite(): Bitmap {
        val materializedBytes = documentWidth.toLong() * documentHeight.toLong() * 4L
        require(materializedBytes <= EngineLimits.MAX_MATERIALIZED_BITMAP_BYTES) {
            "This canvas is too large for a single in-memory export bitmap. Tiled export is required."
        }
        val result = Bitmap.createBitmap(documentWidth, documentHeight, Bitmap.Config.ARGB_8888)
        val target = NativeCanvas(result)
        if (documentBackground != "transparent") {
            val backgroundColor = if (documentBackground == "white") android.graphics.Color.WHITE else android.graphics.Color.parseColor(documentBackground)
            target.drawColor(backgroundColor)
        }
        for (layer in layers) {
            if (!layer.visible || layer.opacity <= 0f) continue
            applyLayerPaint(layer)
            layer.tiles.drawTo(target, paint = bitmapPaint)
        }
        bitmapPaint.alpha = 255
        bitmapPaint.xfermode = null
        return result
    }

    fun snapshot(): Bitmap = makeComposite()

    /** Render one document-space tile for streaming export; never allocates the full canvas. */
    internal fun renderCompositeTile(tileX: Int, tileY: Int, includeBackground: Boolean): Bitmap {
        require(tileX >= 0 && tileY >= 0)
        val left = tileX * EngineLimits.TILE_SIZE
        val top = tileY * EngineLimits.TILE_SIZE
        require(left < documentWidth && top < documentHeight)
        val tileWidth = minOf(EngineLimits.TILE_SIZE, documentWidth - left)
        val tileHeight = minOf(EngineLimits.TILE_SIZE, documentHeight - top)
        val bitmap = Bitmap.createBitmap(tileWidth, tileHeight, Bitmap.Config.ARGB_8888)
        val target = NativeCanvas(bitmap)
        if (includeBackground && documentBackground != "transparent") {
            val backgroundColor = if (documentBackground == "white") android.graphics.Color.WHITE
                else android.graphics.Color.parseColor(documentBackground)
            target.drawColor(backgroundColor)
        }
        target.save()
        target.translate(-left.toFloat(), -top.toFloat())
        val visible = android.graphics.RectF(
            left.toFloat(), top.toFloat(),
            (left + tileWidth).toFloat(), (top + tileHeight).toFloat()
        )
        for (layer in layers) {
            if (!layer.visible || layer.opacity <= 0f) continue
            applyLayerPaint(layer)
            layer.tiles.drawTo(target, visible, bitmapPaint)
        }
        target.restore()
        bitmapPaint.alpha = 255
        bitmapPaint.xfermode = null
        return bitmap
    }

    fun currentLayerBitmap(): Bitmap = activeLayer.tiles.toBitmap()

    fun syncLayersUi() { publishLayers() }

    fun resetDocument(width: Int, height: Int, background: String = "white") {
        require(width in 1..EngineLimits.MAX_DIMENSION && height in 1..EngineLimits.MAX_DIMENSION)
        require(width.toLong() * height.toLong() <= EngineLimits.MAX_PIXELS) {
            "Canvas exceeds the raster engine memory safety limit."
        }
        layers.forEach { it.tiles.release() }
        layers.clear()
        clearHistory()
        documentWidth = width
        documentHeight = height
        documentBackground = background
        nextLayerId = 1
        selectedLayerId = nextLayerId++
        layers.add(CanvasLayer(selectedLayerId, "Layer 1", TileBitmapStore(width, height)))
        zoom = 1f
        offsetX = 0f
        offsetY = 0f
        publishLayers()
        onContentChanged?.invoke()
        invalidate()
    }

    fun layerUiState(): List<LayerUiState> = layers.map {
        LayerUiState(it.id, it.name, it.visible, it.opacity, it.id == selectedLayerId, it.locked, it.blendMode)
    }
    fun documentSize() = documentWidth to documentHeight
    fun documentBackground() = documentBackground

    /** Load a raster-only .ink v2 document without materializing a full canvas bitmap. */
    internal fun loadInkDocument(document: InkDocumentV2): Map<String, Int> {
        val manifest = document.manifest
        val layerPixelCount = manifest.document.width.toLong() *
            manifest.document.height.toLong() * manifest.layers.size.toLong()
        require(layerPixelCount <= EngineLimits.MAX_PIXELS) {
            "This document exceeds this device engine's total layer-pixel budget."
        }
        require(manifest.layers.size <= EngineLimits.MAX_LAYERS) {
            "This document has more layers than the current engine supports."
        }
        val supportedBlendModes = setOf("normal", "multiply", "screen", "overlay", "darken", "lighten", "add")
        require(manifest.layers.all {
            it.type == "raster" && it.mask == null &&
                it.offsetX == 0 && it.offsetY == 0 &&
                it.blendMode.lowercase() in supportedBlendModes
        }) {
            "This document contains groups, masks, offsets or blend modes that the current raster workspace cannot render yet."
        }
        val loaded = mutableListOf<CanvasLayer>()
        val idMap = linkedMapOf<String, Int>()
        try {
            manifest.layers.forEachIndexed { index, meta ->
                val canvasId = index + 1
                val store = TileBitmapStore(manifest.document.width, manifest.document.height)
                loaded.add(CanvasLayer(canvasId, meta.name, store, meta.visible, meta.opacity, meta.blendMode, meta.locked))
                idMap[meta.id] = canvasId
                document.tileCoordinates(meta.id).forEach { (tx, ty) ->
                    val source = document.getTile(meta.id, tx, ty)
                        ?: throw IllegalStateException("A tile in layer '${meta.name}' could not be decoded.")
                    val copy = source.copy(Bitmap.Config.ARGB_8888, true)
                        ?: throw IllegalStateException("Not enough memory to load a document tile.")
                    store.putTile(tx, ty, copy)
                }
                store.clearChangedTiles()
            }
        } catch (error: Throwable) {
            loaded.forEach { it.tiles.release() }
            throw error
        }

        layers.forEach { it.tiles.release() }
        layers.clear()
        layers.addAll(loaded)
        documentWidth = manifest.document.width
        documentHeight = manifest.document.height
        documentBackground = manifest.document.background
        nextLayerId = loaded.size + 1
        selectedLayerId = manifest.selectedLayerId?.let { idMap[it] } ?: loaded.last().id
        clearHistory()
        zoom = 1f
        offsetX = 0f
        offsetY = 0f
        publishLayers()
        invalidate()
        post { fitToScreen() }
        return idMap
    }

    /**
     * Copy modified canvas tiles into the durable format store, one tile at a
     * time. The returned coordinates can be re-queued if the disk commit fails.
     */
    internal fun exportChangedTilesTo(
        document: InkDocumentV2,
        formatLayerIds: Map<Int, String>
    ): Map<Int, List<Pair<Int, Int>>> {
        val committed = linkedMapOf<Int, List<Pair<Int, Int>>>()
        layers.forEach { layer ->
            val formatId = formatLayerIds[layer.id]
                ?: throw IllegalStateException("Layer identity mapping is missing for '${layer.name}'.")
            val changed = layer.tiles.exportChangedTiles { tx, ty, bitmap ->
                if (bitmap == null) document.discardTile(formatId, tx, ty)
                else document.putTile(formatId, tx, ty, bitmap)
            }
            committed[layer.id] = changed
        }
        // Only acknowledge dirty tiles after every layer has been copied.
        layers.forEach { layer ->
            committed[layer.id]?.let { layer.tiles.clearExportedTiles(it) }
        }
        return committed
    }

    internal fun requeueChangedTiles(committed: Map<Int, List<Pair<Int, Int>>>) {
        layers.forEach { layer ->
            committed[layer.id]?.let { layer.tiles.requeueChangedTiles(it) }
        }
    }


    private fun publishLayers() {
        onLayersChanged?.invoke(layers.map {
            LayerUiState(it.id, it.name, it.visible, it.opacity, it.id == selectedLayerId, it.locked, it.blendMode)
        })
    }

    private fun saveHistoryState() {
        val estimatedBytes = layers.sumOf { it.tiles.allocatedPixelCount() * 4L }
        if (estimatedBytes <= maxHistoryBytes) {
            val copy = CanvasHistory(
                layers.map { CanvasHistoryLayer(it.id, it.name, it.tiles.deepCopy(), it.visible, it.opacity, it.blendMode, it.locked) },
                selectedLayerId
            )
            undoStack.addLast(copy)
            trimHistory(undoStack)
        } else {
            clearHistory()
        }
        redoStack.forEach { recycleHistory(it) }
        redoStack.clear()
    }

    private fun trimHistory(stack: ArrayDeque<CanvasHistory>) {
        var total = stack.sumOf { it.memoryBytes }
        while (stack.isNotEmpty() && total > maxHistoryBytes) {
            val removed = stack.removeFirst()
            total -= removed.memoryBytes
            recycleHistory(removed)
        }
    }

    private fun recycleHistory(history: CanvasHistory) {
        history.layers?.forEach { it.tiles.release() }
        history.tileDelta?.release()
        history.tileDeltas?.values?.forEach { it.release() }
    }

    private fun restoreHistory(history: CanvasHistory) {
        val snapshot = history.layers ?: return
        layers.forEach { it.tiles.release() }
        layers.clear()
        snapshot.forEach { layers.add(CanvasLayer(it.id, it.name, it.tiles, it.visible, it.opacity, it.blendMode, it.locked)) }
        selectedLayerId = history.selectedId.takeIf { id -> layers.any { it.id == id } } ?: layers.last().id
        nextLayerId = maxOf(nextLayerId, (layers.maxOfOrNull { it.id } ?: 0) + 1)
        publishLayers()
        onContentChanged?.invoke()
        invalidate()
    }

    private fun snapshotHistory(): CanvasHistory? {
        val estimatedBytes = layers.sumOf { it.tiles.allocatedPixelCount() * 4L }
        if (estimatedBytes > maxHistoryBytes) return null
        return CanvasHistory(
            layers.map { CanvasHistoryLayer(it.id, it.name, it.tiles.deepCopy(), it.visible, it.opacity, it.blendMode, it.locked) },
            selectedLayerId
        )
    }

    private fun pushStrokeHistory(layerId: Int, delta: TileDelta) {
        if (delta.truncated) {
            delta.release()
            clearHistory()
            return
        }
        if (delta.before.isEmpty()) {
            delta.release()
            return
        }
        redoStack.forEach { recycleHistory(it) }
        redoStack.clear()
        val history = CanvasHistory(selectedId = selectedLayerId, tileDeltas = mapOf(layerId to delta))
        if (history.memoryBytes <= maxHistoryBytes) {
            undoStack.addLast(history)
            trimHistory(undoStack)
        } else {
            recycleHistory(history)
            clearHistory()
        }
    }

    fun undo() {
        if (undoStack.isEmpty()) return
        val history = undoStack.removeLast()
        val deltas = history.tileDeltas ?: history.tileLayerId?.let { id -> history.tileDelta?.let { mapOf(id to it) } }
        if (deltas != null) {
            deltas.forEach { (layerId, delta) -> layers.firstOrNull { it.id == layerId }?.tiles?.applyDelta(delta, useAfter = false) }
            redoStack.addLast(history)
            trimHistory(redoStack)
            publishLayers()
            onContentChanged?.invoke()
            invalidate()
        } else {
            snapshotHistory()?.let { redoSnapshot ->
                redoStack.addLast(redoSnapshot)
                trimHistory(redoStack)
            }
            restoreHistory(history)
        }
    }

    fun redo() {
        if (redoStack.isEmpty()) return
        val history = redoStack.removeLast()
        val deltas = history.tileDeltas ?: history.tileLayerId?.let { id -> history.tileDelta?.let { mapOf(id to it) } }
        if (deltas != null) {
            deltas.forEach { (layerId, delta) -> layers.firstOrNull { it.id == layerId }?.tiles?.applyDelta(delta, useAfter = true) }
            undoStack.addLast(history)
            trimHistory(undoStack)
            publishLayers()
            onContentChanged?.invoke()
            invalidate()
        } else {
            snapshotHistory()?.let { undoSnapshot ->
                undoStack.addLast(undoSnapshot)
                trimHistory(undoStack)
            }
            restoreHistory(history)
        }
    }

    fun clearUndoHistory() { clearHistory() }

    private fun clearHistory() {
        undoStack.forEach { recycleHistory(it) }
        redoStack.forEach { recycleHistory(it) }
        undoStack.clear()
        redoStack.clear()
    }

    fun addLayer() {
        if (layers.size >= EngineLimits.MAX_LAYERS) return
        if (documentWidth.toLong() * documentHeight.toLong() * (layers.size + 1L) > EngineLimits.MAX_PIXELS) return
        saveHistoryState()
        val layer = CanvasLayer(nextLayerId++, "Layer ${nextLayerId - 1}", TileBitmapStore(documentWidth, documentHeight))
        layers.add(layer)
        selectedLayerId = layer.id
        publishLayers()
        onContentChanged?.invoke()
        invalidate()
    }

    fun duplicateLayer() {
        if (layers.size >= EngineLimits.MAX_LAYERS) return
        if (documentWidth.toLong() * documentHeight.toLong() * (layers.size + 1L) > EngineLimits.MAX_PIXELS) return
        saveHistoryState()
        val source = activeLayer
        val copy = CanvasLayer(nextLayerId++, source.name + " copy", source.tiles.deepCopy(), source.visible, source.opacity, source.blendMode, source.locked)
        layers.add(layers.indexOf(source) + 1, copy)
        selectedLayerId = copy.id
        publishLayers()
        onContentChanged?.invoke()
        invalidate()
    }

    fun deleteLayer() {
        if (layers.size <= 1) return
        saveHistoryState()
        val index = layers.indexOf(activeLayer)
        val removed = layers.removeAt(index)
        removed.tiles.release()
        selectedLayerId = layers[(index - 1).coerceAtLeast(0)].id
        publishLayers()
        onContentChanged?.invoke()
        invalidate()
    }

    fun selectLayer(id: Int) {
        if (layers.any { it.id == id }) {
            selectedLayerId = id
            publishLayers()
            onContentChanged?.invoke()
            invalidate()
        }
    }

    fun renameLayer(id: Int, name: String) {
        val layer = layers.firstOrNull { it.id == id } ?: return
        if (layer.locked) return
        val clean = name.trim().take(80)
        if (clean.isBlank() || clean == layer.name) return
        saveHistoryState()
        layer.name = clean
        publishLayers()
        onContentChanged?.invoke()
    }

    fun toggleLayerVisibility(id: Int) {
        val layer = layers.firstOrNull { it.id == id } ?: return
        saveHistoryState()
        layer.visible = !layer.visible
        publishLayers()
        onContentChanged?.invoke()
        invalidate()
    }

    fun toggleLayerLock(id: Int) {
        val layer = layers.firstOrNull { it.id == id } ?: return
        saveHistoryState()
        layer.locked = !layer.locked
        publishLayers()
        onContentChanged?.invoke()
    }

    fun setLayerBlendMode(id: Int, mode: String) {
        val allowed = setOf("normal", "multiply", "screen", "overlay", "darken", "lighten", "add")
        val layer = layers.firstOrNull { it.id == id } ?: return
        val normalized = mode.lowercase()
        if (normalized !in allowed || layer.blendMode == normalized) return
        saveHistoryState()
        layer.blendMode = normalized
        publishLayers()
        onContentChanged?.invoke()
        invalidate()
    }

    fun beginLayerOpacityEdit() {
        if (!opacityEditActive) {
            saveHistoryState()
            opacityEditActive = true
        }
    }

    fun endLayerOpacityEdit() { opacityEditActive = false }

    fun setLayerOpacity(id: Int, opacity: Float) {
        val layer = layers.firstOrNull { it.id == id } ?: return
        if (layer.locked) return
        val value = opacity.coerceIn(0f, 1f)
        if (kotlin.math.abs(layer.opacity - value) < 0.001f) return
        layer.opacity = value
        publishLayers()
        onContentChanged?.invoke()
        invalidate()
    }

    fun moveLayer(id: Int, direction: Int) {
        val index = layers.indexOfFirst { it.id == id }
        val target = index + direction
        if (index < 0 || target !in layers.indices) return
        saveHistoryState()
        val item = layers.removeAt(index)
        layers.add(target, item)
        publishLayers()
        onContentChanged?.invoke()
        invalidate()
    }

    fun replaceBitmap(source: Bitmap) {
        val sourcePixels = source.width.toLong() * source.height.toLong()
        val scaleForPixels = if (sourcePixels > EngineLimits.MAX_PIXELS) {
            kotlin.math.sqrt(EngineLimits.MAX_PIXELS.toDouble() / sourcePixels).toFloat()
        } else 1f
        val scaleForWidth = EngineLimits.MAX_DIMENSION.toFloat() / source.width
        val scaleForHeight = EngineLimits.MAX_DIMENSION.toFloat() / source.height
        val scale = minOf(1f, scaleForPixels, scaleForWidth, scaleForHeight)
        val targetWidth = (source.width * scale).toInt().coerceAtLeast(1)
        val targetHeight = (source.height * scale).toInt().coerceAtLeast(1)
        val imported = if (targetWidth != source.width || targetHeight != source.height) {
            Bitmap.createScaledBitmap(source, targetWidth, targetHeight, true)
        } else source
        val fitted = try {
            TileBitmapStore.fromBitmap(imported)
        } finally {
            if (!imported.isRecycled) imported.recycle()
            if (source !== imported && !source.isRecycled) source.recycle()
        }
        documentWidth = targetWidth
        documentHeight = targetHeight
        documentBackground = "white"
        layers.forEach { it.tiles.release() }
        layers.clear()
        clearHistory()
        val id = nextLayerId++
        layers.add(CanvasLayer(id, "Layer 1", fitted))
        selectedLayerId = id
        publishLayers()
        invalidate()
    }

    fun mergeBitmap(source: Bitmap) {
        if (layers.size >= EngineLimits.MAX_LAYERS ||
            documentWidth.toLong() * documentHeight.toLong() * (layers.size + 1L) > EngineLimits.MAX_PIXELS
        ) {
            if (!source.isRecycled) source.recycle()
            return
        }
        val importedTiles = try {
            TileBitmapStore.fromBitmapFitted(source, documentWidth, documentHeight)
        } finally {
            if (!source.isRecycled) source.recycle()
        }
        saveHistoryState()
        val layer = CanvasLayer(nextLayerId++, "Imported layer", importedTiles)
        layers.add(layer)
        selectedLayerId = layer.id
        publishLayers()
        onContentChanged?.invoke()
        invalidate()
    }

    fun fillCanvas(fillColor: Int) {
        if (activeLayer.locked) return
        val edit = activeLayer.tiles.beginFullEdit(includeEmptyTiles = true)
        activeLayer.tiles.fill(fillColor, edit)
        pushStrokeHistory(activeLayer.id, activeLayer.tiles.finishEdit(edit))
        onContentChanged?.invoke()
        invalidate()
    }

    private fun fillBucketAt(x: Int, y: Int) {
        if (activeLayer.locked || x !in 0 until documentWidth || y !in 0 until documentHeight) return
        val edit = activeLayer.tiles.beginEdit()
        val changed = try {
            activeLayer.tiles.floodFill(x, y, color, tolerance = 24, edit = edit)
        } catch (error: Throwable) {
            edit.before.values.forEach { bitmap -> if (bitmap != null && !bitmap.isRecycled) bitmap.recycle() }
            throw error
        }
        if (changed) {
            pushStrokeHistory(activeLayer.id, activeLayer.tiles.finishEdit(edit))
            onContentChanged?.invoke()
            invalidate()
        } else {
            activeLayer.tiles.releaseDelta(activeLayer.tiles.finishEdit(edit))
        }
    }

    fun clearCanvas() {
        val deltas = LinkedHashMap<Int, TileDelta>()
        var historyTruncated = false
        layers.filterNot { it.locked }.forEach { layer ->
            val edit = layer.tiles.beginFullEdit()
            layer.tiles.clear(edit)
            val delta = layer.tiles.finishEdit(edit)
            if (delta.truncated) {
                historyTruncated = true
                delta.release()
            } else if (delta.before.isNotEmpty()) deltas[layer.id] = delta else delta.release()
        }
        if (historyTruncated) {
            deltas.values.forEach { it.release() }
            clearHistory()
        } else if (deltas.isNotEmpty()) {
            redoStack.forEach { recycleHistory(it) }
            redoStack.clear()
            val history = CanvasHistory(selectedId = selectedLayerId, tileDeltas = deltas)
            if (history.memoryBytes <= maxHistoryBytes) {
                undoStack.addLast(history)
                trimHistory(undoStack)
            } else {
                recycleHistory(history)
                clearHistory()
            }
        }
        onContentChanged?.invoke()
        invalidate()
    }

    fun rotateCanvas90() {
        saveHistoryState()
        val oldWidth = documentWidth
        val oldHeight = documentHeight
        layers.forEach { layer ->
            val transformed = layer.tiles.transformed(TileTransform.ROTATE_CW)
            layer.tiles.release()
            layer.tiles = transformed
        }
        documentWidth = oldHeight
        documentHeight = oldWidth
        publishLayers()
        onContentChanged?.invoke()
        invalidate()
    }

    fun flipCanvasHorizontal() = transformCanvas(TileTransform.FLIP_HORIZONTAL)

    fun flipCanvasVertical() = transformCanvas(TileTransform.FLIP_VERTICAL)

    private fun transformCanvas(operation: TileTransform) {
        saveHistoryState()
        layers.forEach { layer ->
            val transformed = layer.tiles.transformed(operation)
            layer.tiles.release()
            layer.tiles = transformed
        }
        publishLayers()
        onContentChanged?.invoke()
        invalidate()
    }

    override fun onDraw(target: NativeCanvas) {
        super.onDraw(target)
        target.drawColor(android.graphics.Color.rgb(55, 57, 61))
        val scale = fitScale() * zoom
        target.save()
        target.translate(width / 2f + offsetX, height / 2f + offsetY)
        target.scale(scale, scale)
        target.translate(-documentWidth / 2f, -documentHeight / 2f)
        if (documentBackground == "transparent") {
            target.drawRect(0f, 0f, documentWidth.toFloat(), documentHeight.toFloat(), checkerboardPaint)
        } else {
            val backgroundColor = if (documentBackground == "white") android.graphics.Color.WHITE else android.graphics.Color.parseColor(documentBackground)
            val paper = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = backgroundColor }
            target.drawRect(0f, 0f, documentWidth.toFloat(), documentHeight.toFloat(), paper)
        }
        for (layer in layers) {
            if (!layer.visible || layer.opacity <= 0f) continue
            applyLayerPaint(layer)
            val visible = android.graphics.RectF(
                documentX(0f).coerceAtLeast(0f),
                documentY(0f).coerceAtLeast(0f),
                documentX(width.toFloat()).coerceAtMost(documentWidth.toFloat()),
                documentY(height.toFloat()).coerceAtMost(documentHeight.toFloat())
            )
            layer.tiles.drawTo(target, visible, bitmapPaint)
        }
        bitmapPaint.alpha = 255
        bitmapPaint.xfermode = null
        target.restore()
    }

    private fun beginStroke(event: MotionEvent) {
        if (activeLayer.locked) return
        val x = documentX(event.x)
        val y = documentY(event.y)
        activeStrokeEdit = activeLayer.tiles.beginEdit()
        paint.color = color
        paint.alpha = (brushOpacity * 255f).toInt().coerceIn(0, 255)
        paint.strokeWidth = size * (if (pressureEnabled) max(0.15f, event.pressure) else 1f) * pressureSensitivity
        if (activeTool == "Pencil" && !eraser) {
            paint.shader = android.graphics.BitmapShader(pencilTexture, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
            paint.colorFilter = android.graphics.PorterDuffColorFilter(color, PorterDuff.Mode.SRC_IN)
            paint.alpha = (brushOpacity * 210f).toInt().coerceIn(0, 255)
        } else {
            paint.shader = null
            paint.colorFilter = null
        }
        paint.xfermode = if (eraser) android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.CLEAR) else null
        path.reset()
        path.moveTo(x, y)
        lastX = x
        lastY = y
        lastMidX = x
        lastMidY = y
        drawing = true
        activeStrokeStartedAtNs = System.nanoTime()
        Sentinel.recordEvent("stroke_started", "canvas=${documentWidth}x${documentHeight} layers=${layers.size} brush_px=${size} eraser=${eraser}")
        parent?.requestDisallowInterceptTouchEvent(true)
    }

    private fun continueStroke(event: MotionEvent) {
        if (!drawing) return
        val x = documentX(event.x)
        val y = documentY(event.y)
        paint.strokeWidth = size * max(0.15f, event.pressure) * pressureSensitivity
        val midX = (lastX + x) / 2f
        val midY = (lastY + y) / 2f
        path.reset()
        path.moveTo(lastMidX, lastMidY)
        path.quadTo(lastX, lastY, midX, midY)
        activeLayer.tiles.drawPath(path, paint, activeStrokeEdit)
        lastX = x
        lastY = y
        lastMidX = midX
        lastMidY = midY
        invalidate()
    }

    internal fun finishActiveStrokeForSave() {
        if (drawing) finishStroke()
    }

    private fun finishStroke() {
        if (drawing) {
            path.reset()
            path.moveTo(lastMidX, lastMidY)
            path.lineTo(lastX, lastY)
            activeLayer.tiles.drawPath(path, paint, activeStrokeEdit)
        }
        paint.xfermode = null
        paint.shader = null
        paint.colorFilter = null
        val edit = activeStrokeEdit
        activeStrokeEdit = null
        if (edit != null) pushStrokeHistory(selectedLayerId, activeLayer.tiles.finishEdit(edit))
        drawing = false
        val strokeDurationMs = if (activeStrokeStartedAtNs == 0L) 0L else (System.nanoTime() - activeStrokeStartedAtNs) / 1_000_000L
        activeStrokeStartedAtNs = 0L
        Sentinel.recordEvent("stroke_finished", "duration_ms=${strokeDurationMs} allocated_tiles=${activeLayer.tiles.allocatedTileCount()} resident_tiles=${activeLayer.tiles.residentTileCount()} layers=${layers.size}")
        parent?.requestDisallowInterceptTouchEvent(false)
        onContentChanged?.invoke()
        invalidate()
    }

    private fun distance(event: MotionEvent): Float {
        val dx = event.getX(1) - event.getX(0)
        val dy = event.getY(1) - event.getY(0)
        return kotlin.math.sqrt(dx * dx + dy * dy).coerceAtLeast(1f)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (activeTool == "Fill") {
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                fillBucketAt(documentX(event.x).toInt(), documentY(event.y).toInt())
            }
            return true
        }
        val toolType = event.getToolType(event.actionIndex.coerceIn(0, event.pointerCount - 1))
        val isStylus = toolType == MotionEvent.TOOL_TYPE_STYLUS || toolType == MotionEvent.TOOL_TYPE_ERASER
        if (isStylus || (drawing && event.pointerCount == 1)) {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> beginStroke(event)
                MotionEvent.ACTION_MOVE -> continueStroke(event)
                MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_CANCEL -> finishStroke()
            }
            return true
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                pinching = false
                lastFingerX = event.x
                lastFingerY = event.y
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (event.pointerCount >= 2) {
                    pinching = true
                    lastPinchDistance = distance(event)
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (event.pointerCount >= 2) {
                    val midX = (event.getX(0) + event.getX(1)) / 2f
                    val midY = (event.getY(0) + event.getY(1)) / 2f
                    val newDistance = distance(event)
                    if (!pinching) {
                        pinching = true
                        lastPinchDistance = newDistance
                    } else {
                        val oldZoom = zoom
                        val factor = newDistance / lastPinchDistance
                        zoom = (zoom * factor).coerceIn(0.2f, 8f)
                        val docX = documentWidth / 2f + (midX - width / 2f - offsetX) / (fitScale() * oldZoom)
                        val docY = documentHeight / 2f + (midY - height / 2f - offsetY) / (fitScale() * oldZoom)
                        offsetX = midX - width / 2f - (docX - documentWidth / 2f) * fitScale() * zoom
                        offsetY = midY - height / 2f - (docY - documentHeight / 2f) * fitScale() * zoom
                        lastPinchDistance = newDistance
                    }
                    lastFingerX = midX
                    lastFingerY = midY
                } else if (!pinching) {
                    offsetX += event.x - lastFingerX
                    offsetY += event.y - lastFingerY
                    lastFingerX = event.x
                    lastFingerY = event.y
                }
                invalidate()
            }
            MotionEvent.ACTION_POINTER_UP -> {
                pinching = false
                val remaining = if (event.actionIndex == 0) 1 else 0
                if (event.pointerCount > 1) {
                    lastFingerX = event.getX(remaining)
                    lastFingerY = event.getY(remaining)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                pinching = false
                parent?.requestDisallowInterceptTouchEvent(false)
            }
        }
        return true
    }
}
package com.inkspire.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Adapter between the DeepSeek workspace contracts and the extracted legacy
 * raster canvas. The canvas is the source of truth for pixels, layers and history.
 */
class RasterEngineBundle(private val context: Context) {
    private val host = RasterEngineHost(context)
    val bundle = EngineBundle(
        drawing = RasterDrawingEngine(host),
        layers = RasterLayerController(host),
        history = RasterHistoryController(host),
        document = RasterDocumentController(host),
        autosave = RasterAutosaveController(host),
        io = RasterImportExportController(host, context),
        attachCanvas = ::attach
    )

    fun attach(view: InkCanvasView) = host.attach(view)
}

private class RasterEngineHost(internal val context: Context) {
    var canvas: InkCanvasView? = null
        private set
    val layers = MutableStateFlow<List<LayerInfo>>(emptyList())
    val selectedLayerId = MutableStateFlow<String?>(null)
    val canUndo = MutableStateFlow(false)
    val canRedo = MutableStateFlow(false)
    val dirty = MutableStateFlow(false)
    val autosaveStatus = MutableStateFlow(AutosaveStatus.Saved)
    val current = MutableStateFlow(DocumentInfo("Untitled", 2000, 2000, "px", 300, BackgroundSpec.White))

    fun attach(view: InkCanvasView) {
        if (canvas === view) return
        canvas = view
        val doc = current.value
        view.resetDocument(doc.width, doc.height, backgroundKey(doc.background))
        view.onLayersChanged = { updateLayers(it) }
        view.onContentChanged = {
            dirty.value = true
            autosaveStatus.value = AutosaveStatus.Unsaved
            refreshHistory()
            view.syncLayersUi()
        }
        view.syncLayersUi()
        refreshHistory()
    }

    fun updateLayers(source: List<LayerUiState>) {
        layers.value = source.map {
            LayerInfo(it.id.toString(), it.name, it.visible, it.locked, it.opacity, blendMode(it.blendMode))
        }
        selectedLayerId.value = source.firstOrNull { it.selected }?.id?.toString()
    }

    fun refreshHistory() {
        canUndo.value = canvas?.canUndo() == true
        canRedo.value = canvas?.canRedo() == true
    }

    fun setDocument(info: DocumentInfo) {
        current.value = info
        canvas?.resetDocument(info.width, info.height, backgroundKey(info.background))
        dirty.value = false
        autosaveStatus.value = AutosaveStatus.Saved
        refreshHistory()
    }

    fun changed() {
        dirty.value = true
        autosaveStatus.value = AutosaveStatus.Unsaved
        refreshHistory()
    }

    private fun blendMode(value: String): BlendModeId = when (value.lowercase()) {
        "multiply" -> BlendModeId.Multiply
        "screen" -> BlendModeId.Screen
        "overlay" -> BlendModeId.Overlay
        "darken" -> BlendModeId.Darken
        "lighten" -> BlendModeId.Lighten
        "add" -> BlendModeId.Add
        else -> BlendModeId.Normal
    }
}

private fun backgroundKey(background: BackgroundSpec): String = when (background) {
    BackgroundSpec.White -> "white"
    BackgroundSpec.Transparent -> "transparent"
    is BackgroundSpec.Hex -> String.format("#%08X", background.argb)
}

private class RasterDrawingEngine(private val host: RasterEngineHost) : DrawingEngine {
    private var activeTool = ToolId.Pen
    private var brush = BrushState()
    override val isAttached: Boolean get() = host.canvas != null

    override fun setTool(tool: ToolId) {
        activeTool = tool
        applyBrush()
    }

    override fun setBrush(brush: BrushState) {
        this.brush = brush
        applyBrush()
    }

    private fun applyBrush() {
        val view = host.canvas ?: return
        view.setBrush(brush.color.toArgb(), brush.size, activeTool == ToolId.Eraser, brush.opacity)
        view.setPressureEnabled(brush.pressureEnabled)
        view.setPressureSensitivity(1f)
    }

    override fun fillCanvas(color: Color) {
        host.canvas?.fillCanvas(color.toArgb())
        host.changed()
    }
    override fun clearCanvas() { host.canvas?.clearCanvas(); host.changed() }
    override fun rotate90() { host.canvas?.rotateCanvas90(); host.changed() }
    override fun flipHorizontal() { host.canvas?.flipCanvasHorizontal(); host.changed() }
    override fun flipVertical() { host.canvas?.flipCanvasVertical(); host.changed() }
    override fun fitToScreen() { host.canvas?.fitToScreen() }
    override fun setZoom(zoom: Float) { host.canvas?.setZoom(zoom) }
    override fun currentViewport(): CanvasViewportState = host.canvas?.viewportState() ?: CanvasViewportState()
}

private class RasterLayerController(private val host: RasterEngineHost) : LayerController {
    override val layers: StateFlow<List<LayerInfo>> = host.layers.asStateFlow()
    override val selectedLayerId: StateFlow<String?> = host.selectedLayerId.asStateFlow()
    private fun view() = host.canvas
    override fun select(id: String) { view()?.selectLayer(id.toIntOrNull() ?: return) }
    override fun add(name: String) {
        val v = view() ?: return
        v.addLayer()
        val id = v.selectedLayerKey().toIntOrNull() ?: return
        if (name != "New Layer") v.renameLayer(id, name)
        host.changed()
    }
    override fun duplicate(id: String) { val v = view() ?: return; v.selectLayer(id.toIntOrNull() ?: return); v.duplicateLayer(); host.changed() }
    override fun delete(id: String) { view()?.selectLayer(id.toIntOrNull() ?: return); view()?.deleteLayer(); host.changed() }
    override fun rename(id: String, name: String) { view()?.renameLayer(id.toIntOrNull() ?: return, name); host.changed() }
    override fun setVisibility(id: String, visible: Boolean) {
        val v = view() ?: return
        val key = id.toIntOrNull() ?: return
        val current = layers.value.firstOrNull { it.id == id }?.visible ?: return
        if (current != visible) v.toggleLayerVisibility(key)
        host.changed()
    }
    override fun setLocked(id: String, locked: Boolean) {
        val v = view() ?: return
        val key = id.toIntOrNull() ?: return
        val current = layers.value.firstOrNull { it.id == id }?.locked ?: return
        if (current != locked) v.toggleLayerLock(key)
        host.changed()
    }
    override fun setOpacity(id: String, opacity: Float) { view()?.setLayerOpacity(id.toIntOrNull() ?: return, opacity); host.changed() }
    override fun setBlendMode(id: String, mode: BlendModeId) {
        view()?.setLayerBlendMode(id.toIntOrNull() ?: return, mode.name.lowercase())
        host.changed()
    }
    override fun moveUp(id: String) { view()?.moveLayer(id.toIntOrNull() ?: return, 1); host.changed() }
    override fun moveDown(id: String) { view()?.moveLayer(id.toIntOrNull() ?: return, -1); host.changed() }
}

private class RasterHistoryController(private val host: RasterEngineHost) : HistoryController {
    override val canUndo: StateFlow<Boolean> = host.canUndo.asStateFlow()
    override val canRedo: StateFlow<Boolean> = host.canRedo.asStateFlow()
    override fun undo() { host.canvas?.undo(); host.refreshHistory() }
    override fun redo() { host.canvas?.redo(); host.refreshHistory() }
    override fun clear() { host.canvas?.clearUndoHistory(); host.refreshHistory() }
}

private class RasterDocumentController(private val host: RasterEngineHost) : DocumentController {
    override val current: StateFlow<DocumentInfo?> = host.current.asStateFlow()
    override val isDirty: StateFlow<Boolean> = host.dirty.asStateFlow()
    override suspend fun createNew(info: DocumentInfo) {
        require(info.width in 1..EngineLimits.MAX_DIMENSION && info.height in 1..EngineLimits.MAX_DIMENSION)
        require(info.width.toLong() * info.height.toLong() <= EngineLimits.MAX_PIXELS)
        host.setDocument(info)
    }
    override suspend fun open(uri: String): Result<Unit> = runCatching {
        val bitmap = host.context.contentResolver.openInputStream(Uri.parse(uri)).use { stream ->
            requireNotNull(BitmapFactory.decodeStream(stream)) { "Unsupported or unreadable image." }
        }
        host.canvas?.replaceBitmap(bitmap) ?: bitmap.recycle()
        val size = host.canvas?.documentSize()
        if (size != null) host.current.value = host.current.value.copy(width = size.first, height = size.second)
        host.changed()
    }
    override suspend fun save(): Result<Unit> = Result.failure(UnsupportedOperationException("Project-file saving is not enabled. Export the artwork as an image instead."))
    override suspend fun saveAs(uri: String): Result<Unit> = Result.failure(UnsupportedOperationException("Project-file saving is not enabled. Export the artwork as an image instead."))
    override suspend fun revert(): Result<Unit> = Result.failure(UnsupportedOperationException("There is no saved project state to revert to."))
    override fun close() { host.dirty.value = false }
}

private class RasterAutosaveController(private val host: RasterEngineHost) : AutosaveController {
    override val status: StateFlow<AutosaveStatus> = host.autosaveStatus.asStateFlow()
    override val recoverable: StateFlow<List<RecoveryEntry>> = MutableStateFlow<List<RecoveryEntry>>(emptyList()).asStateFlow()
    override fun scheduleAutosave() { /* In-memory engine only: no false claim of disk autosave. */ }
    override suspend fun recover(id: String): Result<Unit> = Result.failure(UnsupportedOperationException("Recovery is unavailable without a project-file format."))
    override suspend fun discard(id: String) {}
    override fun refreshRecoverable() {}
}

private class RasterImportExportController(
    private val host: RasterEngineHost,
    private val context: Context
) : ImportExportController {
    override suspend fun importAsNewDocument(uri: String): Result<Unit> = host.runImport(uri, asLayer = false)
    override suspend fun importAsLayer(uri: String): Result<Unit> = host.runImport(uri, asLayer = true)

    override suspend fun exportFullImage(format: ExportFormat, uri: String, includeBackground: Boolean, quality: Int): Result<Unit> =
        export(uri, format, quality) { it.snapshot() }

    override suspend fun exportCurrentLayer(format: ExportFormat, uri: String, includeBackground: Boolean, quality: Int): Result<Unit> =
        export(uri, format, quality) { it.currentLayerBitmap() }

    private fun export(uri: String, format: ExportFormat, quality: Int, bitmap: (InkCanvasView) -> Bitmap): Result<Unit> = runCatching {
        val view = requireNotNull(host.canvas) { "Canvas is not attached." }
        val compress = when (format) {
            ExportFormat.Png -> Bitmap.CompressFormat.PNG
            ExportFormat.Jpeg -> Bitmap.CompressFormat.JPEG
            ExportFormat.WebP -> Bitmap.CompressFormat.WEBP
            else -> error("This build currently exports PNG, JPEG and WebP only.")
        }
        val image = bitmap(view)
        try {
            context.contentResolver.openOutputStream(Uri.parse(uri), "w").use { output ->
                requireNotNull(output) { "Could not open destination." }
                check(image.compress(compress, quality.coerceIn(1, 100), output)) { "Image encoding failed." }
            }
        } finally { image.recycle() }
    }
}

private suspend fun RasterEngineHost.runImport(uri: String, asLayer: Boolean): Result<Unit> = runCatching {
    val bitmap = context.contentResolver.openInputStream(Uri.parse(uri)).use { stream ->
        requireNotNull(BitmapFactory.decodeStream(stream)) { "Unsupported or unreadable image." }
    }
    val view = requireNotNull(canvas) { "Canvas is not attached." }
    if (asLayer) view.mergeBitmap(bitmap) else view.replaceBitmap(bitmap)
    val size = view.documentSize()
    current.value = current.value.copy(width = size.first, height = size.second)
    changed()
}

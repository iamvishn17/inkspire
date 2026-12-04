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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.UUID
import com.inkspire.app.format.InkCodecV2
import com.inkspire.app.format.InkDocumentMeta
import com.inkspire.app.format.InkDocumentV2
import com.inkspire.app.format.InkFormat
import com.inkspire.app.format.InkLayerMeta
import com.inkspire.app.format.InkManifest
import com.inkspire.app.format.InkRenderingMeta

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
    companion object {
        private const val NEW_DOCUMENT_AUTOSAVE_GRACE_MS = 5 * 60 * 1000L
    }

    var canvas: InkCanvasView? = null
        private set
    val layers = MutableStateFlow<List<LayerInfo>>(emptyList())
    val selectedLayerId = MutableStateFlow<String?>(null)
    val canUndo = MutableStateFlow(false)
    val canRedo = MutableStateFlow(false)
    val dirty = MutableStateFlow(false)
    val autosaveStatus = MutableStateFlow(AutosaveStatus.Saved)
    val current = MutableStateFlow(DocumentInfo("Untitled", 2000, 2000, "px", 300, BackgroundSpec.White))
    val recoverable = MutableStateFlow<List<RecoveryEntry>>(emptyList())
    val library = MutableStateFlow<List<LibraryEntry>>(emptyList())

    private val documentsRoot = File(context.filesDir, "inkspire/documents")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val saveMutex = Mutex()
    private var autosaveJob: Job? = null
    private var inkDocument: InkDocumentV2? = null
    private val formatLayerIds = linkedMapOf<Int, String>()
    private val projectPrefs = context.getSharedPreferences("inkspire_project_storage", Context.MODE_PRIVATE)
    private val libraryPrefs = context.getSharedPreferences("inkspire_library", Context.MODE_PRIVATE)
    // A file target belongs to the currently open in-memory document only.
    // It must not silently carry over to a fresh document after process death.
    private var activeSaveUri: String? = null
    // A brand-new blank document is not worth creating a recovery file for
    // immediately. Start its first autosave only after it has remained open
    // for five minutes.
    private var newDocumentAutosaveAtMillis: Long? = null
    private var mutationGeneration = 0L

    init {
        check(documentsRoot.exists() || documentsRoot.mkdirs()) { "Cannot create Inkspire document storage." }
        cleanupPreviousProcessWorkingCopy()
        projectPrefs.edit().remove("active_save_uri").apply()
        refreshRecoverable()
    }

    private fun cleanupPreviousProcessWorkingCopy() {
        val previousPid = projectPrefs.getInt("active_work_pid", -1)
        val currentPid = android.os.Process.myPid()
        if (previousPid == currentPid) return
        val previousPath = projectPrefs.getString("active_work_dir", null)
        if (previousPid != -1 && !previousPath.isNullOrBlank()) {
            runCatching {
                val candidate = File(previousPath).canonicalFile
                require(candidate.parentFile == documentsRoot.canonicalFile)
                require(candidate.name.endsWith(InkFormat.WORK_DIR_SUFFIX))
                candidate.deleteRecursively()
            }
        }
        projectPrefs.edit().remove("active_work_pid").remove("active_work_dir").apply()
    }

    fun attach(view: InkCanvasView) {
        if (canvas === view) return
        canvas = view
        val doc = current.value
        view.onLayersChanged = { updateLayers(it) }
        val existingDocument = inkDocument
        if (existingDocument != null) {
            val mapping = view.loadInkDocument(existingDocument)
            formatLayerIds.clear()
            mapping.forEach { (formatId, canvasId) -> formatLayerIds[canvasId] = formatId }
        } else {
            formatLayerIds.clear()
            view.resetDocument(doc.width, doc.height, backgroundKey(doc.background))
        }
        view.onContentChanged = {
            changed()
            view.syncLayersUi()
        }
        view.syncLayersUi()
        refreshHistory()
        if (dirty.value && activeSaveUri == null) scheduleAutosave()
    }

    fun updateLayers(source: List<LayerUiState>) {
        val activeIds = source.map { it.id }.toSet()
        formatLayerIds.keys.retainAll(activeIds)
        source.forEach { state -> formatLayerIds.getOrPut(state.id) { UUID.randomUUID().toString() } }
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
        autosaveJob?.cancel()
        runCatching { inkDocument?.close() }
        inkDocument = null
        activeSaveUri = null
        newDocumentAutosaveAtMillis = System.currentTimeMillis() + NEW_DOCUMENT_AUTOSAVE_GRACE_MS
        projectPrefs.edit().remove("active_save_uri").remove("active_work_pid").remove("active_work_dir").apply()
        formatLayerIds.clear()
        current.value = info
        canvas?.resetDocument(info.width, info.height, backgroundKey(info.background))
        dirty.value = true
        autosaveStatus.value = AutosaveStatus.Unsaved
        refreshHistory()
        if (canvas != null && activeSaveUri == null) scheduleAutosave()
        canvas?.syncLayersUi()
        refreshRecoverable()
    }

    fun changed() {
        mutationGeneration++
        dirty.value = true
        autosaveStatus.value = AutosaveStatus.Unsaved
        refreshHistory()
        if (activeSaveUri == null) scheduleAutosave()
    }

    fun scheduleAutosave() {
        // Externally linked documents are manually saved. Their working tile
        // store remains available, but it is not periodically checkpointed.
        if (activeSaveUri != null) return
        // Do not debounce forever during continuous drawing. Start one coalesced
        // worker that checkpoints after the idle delay, then periodically while
        // the document remains dirty.
        if (autosaveJob?.isActive == true) return
        autosaveJob = scope.launch {
            val firstAutosaveDelay = newDocumentAutosaveAtMillis
                ?.let { (it - System.currentTimeMillis()).coerceAtLeast(0L) }
                ?: 700L
            delay(firstAutosaveDelay)
            newDocumentAutosaveAtMillis = null
            while (dirty.value) {
                val result = runCatching { persist() }
                if (result.isFailure) {
                    autosaveStatus.value = AutosaveStatus.Unsaved
                    break
                }
                if (dirty.value) delay(1_500)
            }
        }
    }

    fun flushAutosaveNow() {
        if (activeSaveUri != null) return
        autosaveJob?.cancel()
        autosaveJob = scope.launch {
            canvas?.finishActiveStrokeForSave()
            runCatching { persist() }.onFailure {
                autosaveStatus.value = AutosaveStatus.Unsaved
            }
        }
    }

    private fun makeLayerMetadata(view: InkCanvasView): Pair<List<InkLayerMeta>, String?> {
        val states = view.layerUiState()
        val metas = states.map { state ->
            InkLayerMeta(
                id = formatLayerIds.getOrPut(state.id) { UUID.randomUUID().toString() },
                type = "raster",
                name = state.name,
                visible = state.visible,
                opacity = state.opacity,
                blendMode = state.blendMode,
                locked = state.locked
            )
        }
        val selected = states.firstOrNull { it.selected }?.let { formatLayerIds[it.id] }
        return metas to selected
    }

    private fun ensureInkDocument(view: InkCanvasView): InkDocumentV2 {
        val (layerMetadata, selectedFormatId) = makeLayerMetadata(view)
        val existing = inkDocument
        if (existing != null) {
            existing.updateDocumentMeta(
                existing.manifest.document.copy(
                    name = current.value.name.trim().take(InkFormat.MAX_LAYER_NAME).ifBlank { "Untitled" },
                    width = view.documentSize().first,
                    height = view.documentSize().second,
                    unit = current.value.unit,
                    dpi = current.value.dpi,
                    background = view.documentBackground()
                )
            )
            existing.syncLayerMetadata(layerMetadata, selectedFormatId)
            return existing
        }

        val size = view.documentSize()
        val metadata = InkDocumentMeta(
            id = UUID.randomUUID().toString(),
            name = current.value.name,
            width = size.first,
            height = size.second,
            unit = current.value.unit,
            dpi = current.value.dpi,
            background = view.documentBackground()
        )
        val manifest = InkManifest(
            document = metadata,
            rendering = InkRenderingMeta(tileCodec = InkFormat.TILE_CODEC_PNG),
            layers = layerMetadata,
            selectedLayerId = selectedFormatId
        )
        return InkCodecV2.createFromManifest(documentsRoot, manifest).also { inkDocument = it }
    }

    /**
     * Serialize only dirty canvas tiles. Each tile is copied, committed to the
     * document store, and released before the next tile is visited.
     */
    suspend fun persist() = saveMutex.withLock {
        val view = withContext(Dispatchers.Main.immediate) {
            requireNotNull(canvas) { "Canvas is not attached." }
        }
        val snapshot = withContext(Dispatchers.Main.immediate) {
            val generation = mutationGeneration
            val doc = ensureInkDocument(view)
            val changedTiles = view.exportChangedTilesTo(doc, formatLayerIds.toMap())
            Triple(doc, changedTiles, generation)
        }
        autosaveStatus.value = AutosaveStatus.Saving
        try {
            withContext(Dispatchers.IO) { snapshot.first.saveIncremental() }
        } catch (error: Throwable) {
            withContext(Dispatchers.Main.immediate) {
                view.requeueChangedTiles(snapshot.second)
                dirty.value = true
                autosaveStatus.value = AutosaveStatus.Unsaved
            }
            throw error
        }
        withContext(Dispatchers.Main.immediate) {
            if (mutationGeneration == snapshot.third) {
                dirty.value = false
                autosaveStatus.value = AutosaveStatus.Saved
                refreshLibraryFromDisk()
            } else {
                dirty.value = true
                autosaveStatus.value = AutosaveStatus.Unsaved
                scheduleAutosave()
            }
        }
    }

    suspend fun saveToUri(uri: String?) = saveMutex.withLock {
        val view = withContext(Dispatchers.Main.immediate) {
            requireNotNull(canvas) { "Canvas is not attached." }
        }
        val snapshot = withContext(Dispatchers.Main.immediate) {
            val generation = mutationGeneration
            val doc = ensureInkDocument(view)
            val changedTiles = view.exportChangedTilesTo(doc, formatLayerIds.toMap())
            Triple(doc, changedTiles, generation)
        }
        try {
            withContext(Dispatchers.IO) {
                snapshot.first.saveIncremental()
                if (uri != null) exportDocumentToUri(snapshot.first, uri)
            }
        } catch (error: Throwable) {
            withContext(Dispatchers.Main.immediate) {
                view.requeueChangedTiles(snapshot.second)
                dirty.value = true
                autosaveStatus.value = AutosaveStatus.Unsaved
            }
            throw error
        }
        withContext(Dispatchers.Main.immediate) {
            if (mutationGeneration == snapshot.third) {
                dirty.value = false
                autosaveStatus.value = AutosaveStatus.Saved
            } else {
                dirty.value = true
                autosaveStatus.value = AutosaveStatus.Unsaved
                scheduleAutosave()
            }
        }
    }

    private fun exportDocumentToUri(document: InkDocumentV2, uriString: String) {
        val temp = File(context.cacheDir, "inkspire-export-${UUID.randomUUID()}.ink")
        try {
            InkCodecV2.exportToZip(document, temp)
            val uri = Uri.parse(uriString)
            val output = context.contentResolver.openOutputStream(uri, "w")
                ?: throw IllegalStateException("Could not open the selected .ink destination.")
            output.use { target ->
                val copied = FileInputStream(temp).use { source -> source.copyTo(target, 64 * 1024) }
                target.flush()
                check(copied == temp.length()) {
                    "The destination did not accept the complete .ink archive."
                }
            }
        } finally {
            temp.delete()
        }
    }

    suspend fun openProject(uriString: String) {
        if (dirty.value) persist()
        val uri = Uri.parse(uriString)
        val archive = File(context.cacheDir, "inkspire-import-${UUID.randomUUID()}.ink")
        val imported = try {
            withContext(Dispatchers.IO) {
                val input = context.contentResolver.openInputStream(uri)
                    ?: throw IllegalStateException("Could not read the selected .ink file.")
                input.use { source -> FileOutputStream(archive).use { target -> source.copyTo(target, 64 * 1024); target.fd.sync() } }
                val workDir = File(documentsRoot, "opened-${UUID.randomUUID()}.inkwork")
                InkCodecV2.importFromZip(archive, workDir)
            }
        } finally {
            archive.delete()
        }
        withContext(Dispatchers.Main.immediate) {
            val view = requireNotNull(canvas) { "Canvas is not attached." }
            newDocumentAutosaveAtMillis = null
            val previousDocument = inkDocument
            val mapping = try {
                view.loadInkDocument(imported)
            } catch (error: Throwable) {
                runCatching { imported.close() }
                runCatching { imported.workDir.deleteRecursively() }
                throw error
            }
            runCatching { previousDocument?.close() }
            formatLayerIds.clear()
            mapping.forEach { (formatId, canvasId) -> formatLayerIds[canvasId] = formatId }
            inkDocument = imported
            val meta = imported.manifest.document
            current.value = DocumentInfo(
                meta.name, meta.width, meta.height, meta.unit, meta.dpi, backgroundFromKey(meta.background)
            )
            setActiveSaveTarget(uriString)
            rememberExternalDocument(uriString)
            dirty.value = false
            autosaveStatus.value = AutosaveStatus.Saved
            view.syncLayersUi()
            refreshHistory()
            refreshRecoverable()
        }
    }

    fun activeSaveTarget(): String? = activeSaveUri
    fun setActiveSaveTarget(uri: String) {
        activeSaveUri = uri
        val activeWorkDir = inkDocument?.workDir?.absolutePath
        projectPrefs.edit().apply {
            putString("active_save_uri", uri)
            if (activeWorkDir != null) {
                putString("active_work_dir", activeWorkDir)
                putInt("active_work_pid", android.os.Process.myPid())
            }
        }.apply()
        runCatching {
            context.contentResolver.takePersistableUriPermission(
                Uri.parse(uri),
                android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        }
    }

    suspend fun openImage(uriString: String) {
        if (dirty.value) persist()
        val uri = Uri.parse(uriString)
        val bitmap = withContext(Dispatchers.IO) { BoundedBitmapDecoder.decode(context, uri) }
        withContext(Dispatchers.Main.immediate) {
            val view = requireNotNull(canvas) { "Canvas is not attached." }
            runCatching { inkDocument?.close() }
            inkDocument = null
            activeSaveUri = null
            newDocumentAutosaveAtMillis = null
            projectPrefs.edit().remove("active_save_uri").remove("active_work_pid").remove("active_work_dir").apply()
            formatLayerIds.clear()
            view.replaceBitmap(bitmap)
            val size = view.documentSize()
            current.value = current.value.copy(
                name = (queryDisplayName(uri)?.takeIf { it.isNotBlank() } ?: current.value.name).take(InkFormat.MAX_LAYER_NAME),
                width = size.first,
                height = size.second
            )
            changed()
        }
    }

    private fun queryDisplayName(uri: Uri): String? =
        context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0)?.substringBeforeLast('.', cursor.getString(0)) else null
            }

    suspend fun revertToExternalSave() {
        val uri = activeSaveUri ?: throw IllegalStateException("This document has no external .ink save point to revert to.")
        val previousWorkDir = inkDocument?.workDir
        openProject(uri)
        if (previousWorkDir != null && previousWorkDir != inkDocument?.workDir) {
            withContext(Dispatchers.IO) { previousWorkDir.deleteRecursively() }
            refreshRecoverable()
        }
    }

    private fun backgroundFromKey(value: String): BackgroundSpec = when (value.lowercase()) {
        "white" -> BackgroundSpec.White
        "transparent" -> BackgroundSpec.Transparent
        else -> BackgroundSpec.Hex(android.graphics.Color.parseColor(value).toLong() and 0xffffffffL)
    }

    fun refreshRecoverable() {
        refreshLibraryFromDisk()
        scope.launch(Dispatchers.IO) {
            val activePath = inkDocument?.workDir?.absolutePath
            val entries = documentsRoot.listFiles()
                ?.filter { it.isDirectory && it.name.endsWith(InkFormat.WORK_DIR_SUFFIX) && it.absolutePath != activePath }
                ?.mapNotNull { dir ->
                    runCatching {
                        val doc = InkCodecV2.openWorkDir(dir)
                        val meta = doc.manifest.document
                        val modified = File(dir, "manifest.json").lastModified().takeIf { it > 0L } ?: dir.lastModified()
                        doc.close()
                        RecoveryEntry(dir.name, meta.name, modified, meta.width, meta.height)
                    }.getOrNull()
                }?.sortedByDescending { it.modifiedAt } ?: emptyList()
            withContext(Dispatchers.Main.immediate) { recoverable.value = entries }
        }
    }

    private fun refreshLibraryFromDisk() {
        scope.launch {
            val (activePath, hasExternalTarget) = withContext(Dispatchers.Main.immediate) {
                inkDocument?.workDir?.absolutePath to (activeSaveUri != null)
            }
            val internalEntries = withContext(Dispatchers.IO) {
                documentsRoot.listFiles()
                    ?.filter { it.isDirectory && it.name.endsWith(InkFormat.WORK_DIR_SUFFIX) }
                    ?.mapNotNull { dir ->
                        runCatching {
                            val doc = InkCodecV2.openWorkDir(dir)
                            val meta = doc.manifest.document
                            val modified = File(dir, "manifest.json").lastModified().takeIf { it > 0L } ?: dir.lastModified()
                            doc.close()
                            if (hasExternalTarget && dir.absolutePath == activePath) null
                            else LibraryEntry(dir.name, meta.name, meta.width, meta.height, modified, null, true)
                        }.getOrNull()
                    } ?: emptyList()
            }
            val externalEntries = withContext(Dispatchers.IO) {
                runCatching {
                    val array = org.json.JSONArray(libraryPrefs.getString("external_documents", "[]") ?: "[]")
                    (0 until array.length()).mapNotNull { index ->
                        val item = array.optJSONObject(index) ?: return@mapNotNull null
                        val uri = item.optString("uri").takeIf { it.isNotBlank() } ?: return@mapNotNull null
                        LibraryEntry(
                            id = "external-" + uri.hashCode().toUInt().toString(16),
                            name = item.optString("name", "Untitled"),
                            width = item.optInt("width", 0),
                            height = item.optInt("height", 0),
                            modifiedAt = item.optLong("modifiedAt", 0L),
                            uri = uri,
                            isInternal = false
                        )
                    }
                }.getOrDefault(emptyList())
            }
            withContext(Dispatchers.Main.immediate) {
                library.value = (internalEntries + externalEntries)
                    .distinctBy { it.id }
                    .sortedByDescending { it.modifiedAt }
            }
        }
    }

    fun rememberExternalDocument(uri: String) {
        val existing = runCatching {
            org.json.JSONArray(libraryPrefs.getString("external_documents", "[]") ?: "[]")
        }.getOrDefault(org.json.JSONArray())
        val updated = org.json.JSONArray()
        for (i in 0 until existing.length()) {
            val item = existing.optJSONObject(i) ?: continue
            if (item.optString("uri") != uri) updated.put(item)
        }
        updated.put(org.json.JSONObject().apply {
            put("uri", uri)
            put("name", current.value.name)
            put("width", current.value.width)
            put("height", current.value.height)
            put("modifiedAt", System.currentTimeMillis())
        })
        libraryPrefs.edit().putString("external_documents", updated.toString()).apply()
        refreshLibraryFromDisk()
    }

    suspend fun recover(id: String) {
        if (dirty.value) persist()
        require(id.matches(Regex("[A-Za-z0-9_-]{1,128}\\.inkwork"))) { "Invalid recovery document ID." }
        val dir = File(documentsRoot, id)
        require(dir.parentFile?.canonicalFile == documentsRoot.canonicalFile && dir.isDirectory) {
            "Recovery document was not found."
        }
        val doc = withContext(Dispatchers.IO) { InkCodecV2.openWorkDir(dir) }
        withContext(Dispatchers.Main.immediate) {
            val view = requireNotNull(canvas) { "Canvas is not attached." }
            newDocumentAutosaveAtMillis = null
            val previousDocument = inkDocument
            val mapping = try {
                view.loadInkDocument(doc)
            } catch (error: Throwable) {
                runCatching { doc.close() }
                throw error
            }
            runCatching { previousDocument?.close() }
            formatLayerIds.clear()
            mapping.forEach { (formatId, canvasId) -> formatLayerIds[canvasId] = formatId }
            inkDocument = doc
            val meta = doc.manifest.document
            current.value = DocumentInfo(meta.name, meta.width, meta.height, meta.unit, meta.dpi, backgroundFromKey(meta.background))
            activeSaveUri = null
            projectPrefs.edit().remove("active_save_uri").remove("active_work_pid").remove("active_work_dir").apply()
            dirty.value = false
            autosaveStatus.value = AutosaveStatus.Saved
            view.syncLayersUi()
            refreshHistory()
            refreshRecoverable()
        }
    }

    suspend fun discardRecovery(id: String) {
        require(id.matches(Regex("[A-Za-z0-9_-]{1,128}\\.inkwork"))) { "Invalid recovery document ID." }
        val dir = File(documentsRoot, id)
        require(dir.parentFile?.canonicalFile == documentsRoot.canonicalFile) { "Invalid recovery path." }
        if (dir.absolutePath == inkDocument?.workDir?.absolutePath) return
        withContext(Dispatchers.IO) { dir.deleteRecursively() }
        refreshRecoverable()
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
        view.setTool(activeTool.name)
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
        val previousId = v.selectedLayerKey()
        v.addLayer()
        val id = v.selectedLayerKey().toIntOrNull() ?: return
        if (id.toString() == previousId) return // Layer limit prevented the add.
        if (name != "New Layer") v.renameLayer(id, name)
        host.changed()
    }
    override fun duplicate(id: String) {
        val v = view() ?: return
        if (layers.value.none { it.id == id }) return
        v.selectLayer(id.toIntOrNull() ?: return)
        val previousId = v.selectedLayerKey()
        v.duplicateLayer()
        if (v.selectedLayerKey() != previousId) host.changed()
    }
    override fun delete(id: String) {
        val v = view() ?: return
        if (layers.value.none { it.id == id } || layers.value.size <= 1) return
        v.selectLayer(id.toIntOrNull() ?: return)
        v.deleteLayer()
        host.changed()
    }
    override fun rename(id: String, name: String) {
        val v = view() ?: return
        if (layers.value.none { it.id == id }) return
        v.renameLayer(id.toIntOrNull() ?: return, name)
        host.changed()
    }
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
    override fun setOpacity(id: String, opacity: Float) { if (layers.value.none { it.id == id }) return; view()?.setLayerOpacity(id.toIntOrNull() ?: return, opacity); host.changed() }
    override fun setBlendMode(id: String, mode: BlendModeId) {
        if (layers.value.none { it.id == id }) return
        view()?.setLayerBlendMode(id.toIntOrNull() ?: return, mode.name.lowercase())
        host.changed()
    }
    override fun moveUp(id: String) { if (layers.value.none { it.id == id }) return; view()?.moveLayer(id.toIntOrNull() ?: return, 1); host.changed() }
    override fun moveDown(id: String) { if (layers.value.none { it.id == id }) return; view()?.moveLayer(id.toIntOrNull() ?: return, -1); host.changed() }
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
        if (host.dirty.value) host.persist()
        host.setDocument(info)
    }

    override suspend fun open(uri: String): Result<Unit> = runCatching {
        val parsed = Uri.parse(uri)
        val name = host.context.contentResolver.query(
            parsed, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null
        )?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
        val mime = host.context.contentResolver.getType(parsed)
        if (name?.endsWith(".ink", ignoreCase = true) == true || mime == "application/x-inkspire" || mime == "application/zip") {
            host.openProject(uri)
        } else {
            host.openImage(uri)
        }
    }

    override suspend fun save(): Result<Unit> = runCatching {
        val target = host.activeSaveTarget()
            ?: throw IllegalStateException("This document has not been saved to a file yet. Use Save As…")
        host.saveToUri(target)
        host.rememberExternalDocument(target)
    }

    override fun hasExternalSaveTarget(): Boolean = host.activeSaveTarget() != null

    override suspend fun saveAs(uri: String): Result<Unit> = runCatching {
        host.saveToUri(uri)
        host.setActiveSaveTarget(uri)
        host.rememberExternalDocument(uri)
    }

    override suspend fun saveCopy(uri: String): Result<Unit> = runCatching {
        host.saveToUri(uri)
    }

    override suspend fun revert(): Result<Unit> = runCatching { host.revertToExternalSave() }
    override fun close() { host.scheduleAutosave() }
}

private class RasterAutosaveController(private val host: RasterEngineHost) : AutosaveController {
    override val status: StateFlow<AutosaveStatus> = host.autosaveStatus.asStateFlow()
    override val recoverable: StateFlow<List<RecoveryEntry>> = host.recoverable.asStateFlow()
    override val library: StateFlow<List<LibraryEntry>> = host.library.asStateFlow()
    override fun scheduleAutosave() = host.scheduleAutosave()
    override fun flushNow() = host.flushAutosaveNow()
    override suspend fun recover(id: String): Result<Unit> = runCatching { host.recover(id) }
    override suspend fun discard(id: String) { host.discardRecovery(id) }
    override fun refreshRecoverable() = host.refreshRecoverable()
}

private class RasterImportExportController(
    private val host: RasterEngineHost,
    private val context: Context
) : ImportExportController {
    override suspend fun importAsNewDocument(uri: String): Result<Unit> = host.runImport(uri, asLayer = false)
    override suspend fun importAsLayer(uri: String): Result<Unit> = host.runImport(uri, asLayer = true)

    override suspend fun exportFullImage(format: ExportFormat, uri: String, includeBackground: Boolean, quality: Int): Result<Unit> {
        if (format != ExportFormat.Png) return export(uri, format, quality) { it.snapshot() }
        return runCatching {
            val view = requireNotNull(host.canvas) { "Canvas is not attached." }
            val staged = withContext(Dispatchers.Main.immediate) {
                TiledPngExporter.stage(view, includeBackground, context.cacheDir)
            }
            try {
                withContext(Dispatchers.IO) {
                    val output = context.contentResolver.openOutputStream(Uri.parse(uri), "w")
                        ?: throw IllegalStateException("Could not open destination.")
                    output.use { TiledPngExporter.encode(staged, it) }
                }
            } finally {
                withContext(NonCancellable + Dispatchers.IO) { TiledPngExporter.discard(staged) }
            }
        }
    }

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
    val bitmap = BoundedBitmapDecoder.decode(context, Uri.parse(uri))
    val view = requireNotNull(canvas) { "Canvas is not attached." }
    if (asLayer) view.mergeBitmap(bitmap) else view.replaceBitmap(bitmap)
    val size = view.documentSize()
    current.value = current.value.copy(width = size.first, height = size.second)
    changed()
}

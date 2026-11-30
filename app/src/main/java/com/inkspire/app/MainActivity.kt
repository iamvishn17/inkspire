package com.inkspire.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas as NativeCanvas
import android.graphics.Paint
import android.graphics.Path
import android.view.MotionEvent
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Brush
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Redo
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Undo
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import java.io.File
import java.io.FileOutputStream
import kotlin.math.max

private val AppBg = Color(0xFF202124)
private val Panel = Color(0xFF2A2C30)
private val Panel2 = Color(0xFF34373C)
private val Accent = Color(0xFFB6A0FF)
private val TextMain = Color(0xFFE8E8EA)
private val TextMuted = Color(0xFF9A9DA3)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: android.os.Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = android.graphics.Color.rgb(32, 33, 36)
        window.navigationBarColor = android.graphics.Color.rgb(32, 33, 36)
        setContent { InkspireApp() }
    }
}

@Composable
private fun InkspireApp() {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("inkspire_local", Context.MODE_PRIVATE) }
    var screen by remember { mutableStateOf("home") }
    val accountId = ""
    var projectName by remember { mutableStateOf("Untitled") }
    var projectWidth by remember { mutableIntStateOf(3000) }
    var projectHeight by remember { mutableIntStateOf(3000) }
    var projectDpi by remember { mutableIntStateOf(300) }
    var projectUnit by remember { mutableStateOf("px") }
    var openExistingProject by remember { mutableStateOf(false) }
    var showCreate by remember { mutableStateOf(false) }
    var recent by remember { mutableStateOf(prefs.getStringSet("recent_projects", emptySet())?.toList() ?: emptyList()) }

    MaterialTheme(colorScheme = darkColorScheme(
        primary = Accent, background = AppBg, surface = Panel,
        onBackground = TextMain, onSurface = TextMain
    )) {
        Surface(Modifier.fillMaxSize(), color = AppBg) {
            when (screen) {
                "home" -> HomeScreen(
                    accountId = accountId,
                    recent = recent,
                    onCreate = { showCreate = true },
                    onOpen = { name -> projectName = name; openExistingProject = true; screen = "workspace" }
                )
                else -> WorkspaceScreen(
                    name = projectName,
                    loadExisting = openExistingProject,
                    canvasWidth = projectWidth,
                    canvasHeight = projectHeight,
                    canvasDpi = projectDpi,
                    canvasUnit = projectUnit,
                    onBack = { screen = "home" },
                    onNewDocument = { screen = "home"; showCreate = true },
                    onSave = { document ->
                        val safe = document.metadata.name.replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { "Artwork" }
                        val file = File(context.filesDir, "$safe.ink")
                        InkDocumentBridge.writeAtomically(document, file)
                        recent = (listOf(document.metadata.name) + recent.filterNot { it == document.metadata.name }).take(12)
                        prefs.edit().putStringSet("recent_projects", recent.toSet()).apply()
                    }
                )
            }
            if (showCreate) {
                NewDocumentDialog(
                    onDismiss = { showCreate = false },
                    onCreate = { name, width, height, dpi, unit ->
                        projectName = name.ifBlank { "Untitled" }
                        openExistingProject = false
                        projectWidth = width
                        projectHeight = height
                        projectDpi = dpi
                        projectUnit = unit
                        prefs.edit().putInt("last_width", width).putInt("last_height", height).putInt("last_dpi", dpi).apply()
                        showCreate = false
                        screen = "workspace"
                    }
                )
            }
        }
    }
}

@Composable
private fun DarkField(value: String, onValue: (String) -> Unit, hint: String) {
    Box(Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(8.dp)).padding(15.dp)) {
        if (value.isEmpty()) Text(hint, color = TextMuted)
        BasicTextField(value, onValue, singleLine = true, textStyle = androidx.compose.ui.text.TextStyle(color = TextMain, fontSize = 15.sp))
    }
}

@Composable
private fun HomeScreen(accountId: String, recent: List<String>, onCreate: () -> Unit, onOpen: (String) -> Unit) {
    Column(Modifier.fillMaxSize().background(AppBg).padding(22.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("INKSPIRE", color = TextMain, fontSize = 25.sp, fontWeight = FontWeight.Bold, letterSpacing = 3.sp)
                Text("Your creative workspace", color = TextMuted, fontSize = 12.sp)
            }
            Box(Modifier.size(42.dp).background(Panel2, CircleShape), contentAlignment = Alignment.Center) {
                Text(accountId.take(1).uppercase().ifBlank { "I" }, color = Accent, fontWeight = FontWeight.Bold)
            }
        }
        Spacer(Modifier.height(30.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Recent projects", color = TextMain, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.weight(1f))
            Text("NEW PROJECT", color = Accent, fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.clickable { onCreate() })
        }
        Spacer(Modifier.height(14.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Card(
                Modifier.weight(1f).height(155.dp).clickable { onCreate() },
                colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(12.dp)
            ) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(Icons.Default.Add, null, tint = Accent, modifier = Modifier.size(36.dp))
                        Text("Create new", color = TextMain, fontWeight = FontWeight.Medium)
                    }
                }
            }
            recent.take(1).forEach { name ->
                Card(Modifier.weight(1f).height(155.dp).clickable { onOpen(name) }, colors = CardDefaults.cardColors(containerColor = Panel)) {
                    Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.Bottom) {
                        Icon(Icons.Default.Image, null, tint = Accent)
                        Text(name, color = TextMain, fontWeight = FontWeight.Medium)
                        Text("PNG project preview", color = TextMuted, fontSize = 10.sp)
                    }
                }
            }
        }
        if (recent.size > 1) {
            Spacer(Modifier.height(22.dp))
            Text("More projects", color = TextMain, fontWeight = FontWeight.SemiBold)
            recent.drop(1).forEach { name ->
                Row(Modifier.fillMaxWidth().clickable { onOpen(name) }.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Image, null, tint = Accent)
                    Spacer(Modifier.width(12.dp))
                    Text(name, color = TextMain)
                }
            }
        }
        Spacer(Modifier.weight(1f))
        Text("INKSPIRE • VERSION 0.0.4 DEV", color = TextMuted, fontSize = 10.sp, letterSpacing = 1.sp)
    }
}

@Composable
private fun NewDocumentDialog(onDismiss: () -> Unit, onCreate: (String, Int, Int, Int, String) -> Unit) {
    var name by remember { mutableStateOf("Untitled") }
    var width by remember { mutableStateOf("3000") }
    var height by remember { mutableStateOf("3000") }
    var dpi by remember { mutableStateOf("300") }
    var unit by remember { mutableStateOf("px") }
    var unitMenu by remember { mutableStateOf(false) }
    var dimensionError by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Panel,
        title = { Text("New document", color = TextMain) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
                DarkField(name, { name = it }, "File name")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Column(Modifier.weight(1f)) { Text("Width ($unit)", color = TextMuted, fontSize = 11.sp); DarkField(width, { width = it }, "3000") }
                    Column(Modifier.weight(1f)) { Text("Height ($unit)", color = TextMuted, fontSize = 11.sp); DarkField(height, { height = it }, "3000") }
                }
                Box {
                    Text("Units: $unit  ▾", color = Accent, modifier = Modifier.clickable { unitMenu = true }.padding(vertical = 4.dp))
                    DropdownMenu(expanded = unitMenu, onDismissRequest = { unitMenu = false }) {
                        listOf("px", "in", "cm", "mm").forEach { option ->
                            DropdownMenuItem(text = { Text(option) }, onClick = { unit = option; unitMenu = false })
                        }
                    }
                }
                Text("Resolution (DPI)", color = TextMuted, fontSize = 11.sp)
                DarkField(dpi, { dpi = it }, "300")
                Text("Canvas: white • Default format: .ink", color = TextMuted, fontSize = 10.sp)
                if (dimensionError.isNotBlank()) Text(dimensionError, color = Color(0xFFFF8A80), fontSize = 11.sp)
            }
        },
        confirmButton = {
            TextButton(onClick = {
                runCatching {
                    val resolution = dpi.toIntOrNull()?.coerceIn(1, 9600) ?: 300
                    fun toPixels(raw: String): Int {
                        val value = raw.toDoubleOrNull()?.takeIf { it > 0.0 } ?: error("Enter a valid canvas dimension.")
                        val pixels = when (unit) {
                            "in" -> value * resolution
                            "cm" -> value * resolution / 2.54
                            "mm" -> value * resolution / 25.4
                            else -> value
                        }
                        require(pixels.isFinite() && pixels >= 1.0) { "Canvas dimension is invalid." }
                        return pixels.toLong().coerceIn(1L, InkDocumentFormat.MAX_DIMENSION.toLong()).toInt()
                    }
                    val w = toPixels(width)
                    val h = toPixels(height)
                    require(w.toLong() * h.toLong() <= InkDocumentFormat.MAX_PIXELS) { "Canvas exceeds the current memory safety limit." }
                    onCreate(name, w, h, resolution, unit)
                }.onFailure { dimensionError = it.message ?: "Could not create this canvas." }
            }) { Text("Create", color = Accent) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel", color = TextMuted) } }
    )
}

@Composable
private fun WorkspaceScreen(name: String, loadExisting: Boolean, canvasWidth: Int, canvasHeight: Int, canvasDpi: Int, canvasUnit: String, onBack: () -> Unit, onNewDocument: () -> Unit, onSave: (InkDocumentFormat.TiledDocument) -> Unit) {
    var selectedTool by remember { mutableStateOf("Pen") }
    var selectedColor by remember { mutableIntStateOf(android.graphics.Color.BLACK) }
    var brushSize by remember { mutableFloatStateOf(7f) }
    var opacity by remember { mutableFloatStateOf(1f) }
    var layerStates by remember { mutableStateOf<List<LayerUiState>>(emptyList()) }
    var renameLayerId by remember { mutableIntStateOf(-1) }
    var renameLayerText by remember { mutableStateOf("") }
    var surface by remember { mutableStateOf<InkCanvasView?>(null) }
    var leftPanelVisible by remember { mutableStateOf(true) }
    var rightPanelVisible by remember { mutableStateOf(true) }
    var showLayersDialog by remember { mutableStateOf(false) }
    val screenWidthDp = LocalConfiguration.current.screenWidthDp
    val screenHeightDp = LocalConfiguration.current.screenHeightDp
    // Three workspace modes: phone/short-window, medium tablet, and full tablet workspace.
    val compactLayout = screenWidthDp < 760 || screenHeightDp < 500
    val wideLayout = screenWidthDp >= 1000 && screenHeightDp >= 560
    var openMenu by remember { mutableStateOf("") }
    var showColorPalette by remember { mutableStateOf(false) }
    var activeDocumentName by remember(name) { mutableStateOf(name) }
    var activeDpi by remember { mutableIntStateOf(canvasDpi) }
    var activeUnit by remember { mutableStateOf(canvasUnit) }
    var lastSavedBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var currentSaveUri by remember { mutableStateOf<android.net.Uri?>(null) }
    var hasUnsavedChanges by remember { mutableStateOf(false) }
    var showClosePrompt by remember { mutableStateOf(false) }
    var fileDialog by remember { mutableStateOf("") }
    var pressureSensitivity by remember { mutableFloatStateOf(1f) }
    val context = LocalContext.current
    fun updateLastSavedBitmap(bitmap: Bitmap?) {
        val previous = lastSavedBitmap
        if (previous !== bitmap && previous != null && !previous.isRecycled) previous.recycle()
        lastSavedBitmap = bitmap
    }
    fun saveToUri(uri: android.net.Uri, view: InkCanvasView) {
        val extension = uri.lastPathSegment?.substringAfterLast('.', "")?.lowercase()
        if (extension == "ink") {
            InkDocumentBridge.writeTiledToUri(context, uri, view.tiledDocument(activeDocumentName, activeDpi, activeUnit))
        } else {
            val composite = view.snapshot()
            val layerBitmaps = view.layerData()
            try {
                InkDocumentBridge.writeToUri(context, uri, layerBitmaps, composite, activeDocumentName, activeDpi, activeUnit)
            } finally {
                layerBitmaps.forEach { if (!it.bitmap.isRecycled) it.bitmap.recycle() }
                if (!composite.isRecycled) composite.recycle()
            }
        }
    }
    val autosaveStore = remember(context) { InkAutosaveStore(File(context.filesDir, "inkspire-recovery")) }
    fun clearRecoveryCopies() { autosaveStore.recoverableDocuments().forEach { autosaveStore.discard(it) } }
    val autosaveExecutor = remember { java.util.concurrent.Executors.newSingleThreadExecutor() }
    val autosaveHandler = remember { android.os.Handler(android.os.Looper.getMainLooper()) }
    val autosaveInFlight = remember { java.util.concurrent.atomic.AtomicBoolean(false) }
    val autosaveDirty = remember { java.util.concurrent.atomic.AtomicBoolean(false) }
    var pendingRecovery by remember { mutableStateOf(autosaveStore.recoverableDocuments().firstOrNull()) }
    val autosaveTask = remember {
        lateinit var task: Runnable
        task = Runnable {
            val view = surface ?: return@Runnable
            // Never queue multiple full tile snapshots: on lower-memory tablets this
            // can otherwise retain several copies while the previous ZIP is written.
            if (!autosaveInFlight.compareAndSet(false, true)) {
                autosaveDirty.set(true)
                return@Runnable
            }
            val recoveryDocument = try {
                view.tiledDocument(activeDocumentName, activeDpi, activeUnit, copyTiles = true)
            } catch (_: Throwable) {
                autosaveInFlight.set(false)
                return@Runnable
            }
            try {
                autosaveExecutor.execute {
                    try {
                        runCatching { autosaveStore.save(recoveryDocument) }
                    } finally {
                        recoveryDocument.layers.forEach { it.tiles.release() }
                        autosaveInFlight.set(false)
                        if (autosaveDirty.getAndSet(false)) {
                            autosaveHandler.postDelayed(task, 400L)
                        }
                    }
                }
            } catch (_: java.util.concurrent.RejectedExecutionException) {
                recoveryDocument.layers.forEach { it.tiles.release() }
                autosaveInFlight.set(false)
            }
        }
        task
    }
    DisposableEffect(Unit) {
        onDispose {
            autosaveHandler.removeCallbacks(autosaveTask)
            autosaveExecutor.shutdown()
        }
    }
    val toolNames = listOf("Move", "Pen", "Pencil", "Brush", "Marker", "Airbrush", "Watercolor", "Eraser", "Selection", "Eyedropper", "Fill", "Text")
    val colors = listOf(android.graphics.Color.BLACK, android.graphics.Color.WHITE, android.graphics.Color.RED,
        android.graphics.Color.rgb(255, 145, 0), android.graphics.Color.YELLOW, android.graphics.Color.GREEN,
        android.graphics.Color.BLUE, android.graphics.Color.MAGENTA, android.graphics.Color.rgb(120, 80, 210), android.graphics.Color.GRAY)
    val menuItems = when (openMenu) {
        "File" -> emptyList()
        "Edit" -> listOf("Undo", "Redo", "Fill Canvas", "Clear Canvas", "Rotate Canvas 90°", "Flip Canvas Horizontally", "Flip Canvas Vertically")
        "View" -> listOf("Toggle left tools", "Toggle right panel", "Reset workspace panels")
        "Layer" -> listOf("New layer", "Duplicate layer", "Delete layer")
        "Select" -> listOf("Select all", "Deselect")
        "Filter" -> listOf("No filters available yet")
        else -> emptyList()
    }

    Column(Modifier.fillMaxSize().background(AppBg)) {
        WorkspaceMenuBar {
            Row(
                Modifier.fillMaxWidth().height(54.dp).background(Color(0xFF1B1C20)).padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("INK", color = Accent, fontSize = 17.sp, fontWeight = FontWeight.Black, letterSpacing = 1.sp)
                Spacer(Modifier.width(9.dp))
                Column(Modifier.weight(1f)) {
                    Text(activeDocumentName, color = TextMain, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                    Text("$canvasWidth × $canvasHeight px  •  $activeDpi DPI", color = TextMuted, fontSize = 9.sp, maxLines = 1)
                }
                Text("Undo", color = TextMuted, fontSize = 11.sp, modifier = Modifier.clickable { surface?.undo() }.padding(horizontal = 8.dp, vertical = 10.dp))
                Text("Redo", color = TextMuted, fontSize = 11.sp, modifier = Modifier.clickable { surface?.redo() }.padding(horizontal = 8.dp, vertical = 10.dp))
                Text("Save", color = Accent, fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.clickable {
                    surface?.let { view ->
                        val snap = view.snapshot()
                        val target = currentSaveUri
                        if (target != null) saveToUri(target, view) else onSave(view.tiledDocument(activeDocumentName, activeDpi, activeUnit))
                        updateLastSavedBitmap(snap)
                        clearRecoveryCopies()
                        hasUnsavedChanges = false
                    }
                }.padding(horizontal = 9.dp, vertical = 10.dp))
                Text("⌂", color = TextMain, fontSize = 20.sp, modifier = Modifier.clickable(onClick = onBack).padding(start = 7.dp, end = 2.dp))
            }
            // Dedicated, always-visible application menu strip. Keep a real touch target
            // height so the labels cannot be clipped by short Compose row constraints.
            Row(
                Modifier.fillMaxWidth()
                    .height(48.dp)
                    .background(Color(0xFF242529))
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 8.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(Modifier.height(44.dp), contentAlignment = Alignment.Center) {
                InkspireFileMenu(
                    documentName = activeDocumentName,
                    onNew = onNewDocument,
                    onClose = { if (hasUnsavedChanges) showClosePrompt = true else onBack() },
                    onOpen = { uri ->
                        runCatching {
                            val display = uri.lastPathSegment?.substringAfterLast('/') ?: "Untitled"
                            val extension = display.substringAfterLast('.', "").lowercase()
                            val isInk = extension == "ink"
                            val isPsd = extension == "psd"
                            val nativeDocument = if (isInk) context.contentResolver.openInputStream(uri)?.use { InkDocumentBridge.readTiled(it) } else null
                            if (nativeDocument != null) {
                                surface?.replaceTiledDocument(nativeDocument)
                                activeDpi = nativeDocument.metadata.dpi
                                activeUnit = nativeDocument.metadata.unit
                                activeDocumentName = display
                                currentSaveUri = uri
                                updateLastSavedBitmap(surface?.snapshot())
                                hasUnsavedChanges = false
                            } else {
                                val importedLayers = if (isPsd) runCatching {
                                    context.contentResolver.openInputStream(uri)?.use { PsdCodec.readLayers(it) }
                                }.getOrNull() else null
                                if (!importedLayers.isNullOrEmpty()) {
                                    surface?.replaceLayers(importedLayers)
                                    activeDpi = 300
                                    activeUnit = "px"
                                    activeDocumentName = display
                                    currentSaveUri = uri
                                    updateLastSavedBitmap(surface?.snapshot())
                                    hasUnsavedChanges = false
                                } else {
                                    val loaded = context.contentResolver.openInputStream(uri)?.use { input ->
                                        if (isPsd) PsdCodec.readFlattened(input) else BitmapFactory.decodeStream(input)
                                    }
                                    if (loaded != null) {
                                        surface?.replaceBitmap(loaded)
                                        activeDocumentName = display
                                        currentSaveUri = uri
                                        updateLastSavedBitmap(surface?.snapshot())
                                        hasUnsavedChanges = false
                                    }
                                }
                            }
                        }
                    },
                    onSave = {
                        surface?.let { view ->
                            val snap = view.snapshot()
                            val target = currentSaveUri
                            if (target != null) saveToUri(target, view)
                            else onSave(view.tiledDocument(activeDocumentName, activeDpi, activeUnit))
                            updateLastSavedBitmap(snap)
                            clearRecoveryCopies()
                            hasUnsavedChanges = false
                        }
                    },
                    onSaveAs = { uri ->
                        surface?.snapshot()?.let { snap ->
                            saveToUri(uri, surface ?: return@let)
                            updateLastSavedBitmap(snap)
                            currentSaveUri = uri
                            hasUnsavedChanges = false
                            activeDocumentName = uri.lastPathSegment?.substringAfterLast('/') ?: activeDocumentName
                        }
                    },
                    onSaveDuplicate = { uri ->
                        surface?.let { view -> saveToUri(uri, view) }
                    },
                    onRevert = {
                        runCatching {
                            val uri = currentSaveUri
                            val extension = uri?.lastPathSegment?.substringAfterLast('.', "")?.lowercase()
                            when {
                                uri != null && extension == "ink" -> {
                                    val document = context.contentResolver.openInputStream(uri)!!.use { InkDocumentBridge.readTiled(it) }
                                    surface?.replaceTiledDocument(document)
                                    activeDpi = document.metadata.dpi
                                    activeUnit = document.metadata.unit
                                }
                                uri != null && extension == "psd" -> {
                                    val layers = context.contentResolver.openInputStream(uri)!!.use { PsdCodec.readLayers(it) }
                                    surface?.replaceLayers(layers)
                                }
                                uri != null -> {
                                    val bitmap = context.contentResolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it) }
                                    if (bitmap != null) surface?.replaceBitmap(bitmap)
                                }
                                else -> {
                                    val safe = activeDocumentName.replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { "Artwork" }
                                    val file = File(context.filesDir, "$safe.ink")
                                    if (file.exists()) {
                                        val document = file.inputStream().buffered().use { InkDocumentBridge.readTiled(it) }
                                        surface?.replaceTiledDocument(document)
                                        activeDpi = document.metadata.dpi
                                        activeUnit = document.metadata.unit
                                    } else lastSavedBitmap?.let { saved -> surface?.replaceBitmap(saved.copy(Bitmap.Config.ARGB_8888, false)) }
                                }
                            }
                            hasUnsavedChanges = false
                            autosaveHandler.removeCallbacks(autosaveTask)
                            clearRecoveryCopies()
                        }
                    },
                    onExport = { uri, mime ->
                        val view = surface
                        if (view != null) {
                            val currentLayerOnly = mime == "application/x-inkspire-current-layer-png"
                            val exportBitmap = if (currentLayerOnly) view.currentLayerBitmap() else view.snapshot()
                            try {
                                context.contentResolver.openOutputStream(uri)?.use { output ->
                                    when (mime) {
                                        "image/vnd.adobe.photoshop" -> {
                                            val exportLayers = view.layerData()
                                            try {
                                                PsdCodec.writeLayers(exportLayers, exportBitmap, output)
                                            } finally {
                                                exportLayers.forEach { if (!it.bitmap.isRecycled) it.bitmap.recycle() }
                                            }
                                        }
                                        "image/tiff" -> PsdCodec.writeTiff(exportBitmap, output)
                                        "image/jpeg" -> exportBitmap.compress(Bitmap.CompressFormat.JPEG, 95, output)
                                        "image/webp" -> exportBitmap.compress(Bitmap.CompressFormat.WEBP, 95, output)
                                        else -> exportBitmap.compress(Bitmap.CompressFormat.PNG, 100, output)
                                    }
                                }
                            } finally {
                                if (!exportBitmap.isRecycled) exportBitmap.recycle()
                            }
                        }
                    },
                    onImport = { uri, asLayer ->
                        runCatching {
                            val display = uri.lastPathSegment?.substringAfterLast('/') ?: "Imported"
                            val loaded = context.contentResolver.openInputStream(uri)?.use { input ->
                                if (display.substringAfterLast('.', "").equals("psd", true)) PsdCodec.readFlattened(input)
                                else BitmapFactory.decodeStream(input)
                            }
                            if (loaded != null) {
                                if (asLayer) { surface?.mergeBitmap(loaded); hasUnsavedChanges = true } else {
                                    surface?.replaceBitmap(loaded)
                                    activeDocumentName = display
                                    currentSaveUri = null
                                    updateLastSavedBitmap(surface?.snapshot())
                                    hasUnsavedChanges = false
                                }
                            }
                        }
                    },
                    onPreferences = { fileDialog = "Preferences" },
                    onShortcuts = { fileDialog = "Shortcut Settings" },
                    onPenPressure = { fileDialog = "Pen Pressure Settings" },
                    onManageFonts = { fileDialog = "Manage Fonts" }
                )
                }
                listOf("Edit", "View", "Layer", "Select", "Filter").forEach { menu ->
                    Box {
                        Text(
                            menu,
                            color = if (openMenu == menu) Accent else TextMain,
                            fontSize = 13.sp,
                            fontWeight = if (openMenu == menu) FontWeight.SemiBold else FontWeight.Medium,
                            modifier = Modifier
                                .height(44.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .clickable { openMenu = if (openMenu == menu) "" else menu }
                                .padding(horizontal = 12.dp, vertical = 12.dp)
                        )
                        DropdownMenu(expanded = openMenu == menu, onDismissRequest = { openMenu = "" }, modifier = Modifier.background(Panel)) {
                            menuItems.forEach { item ->
                                DropdownMenuItem(text = { Text(item, color = TextMain, fontSize = 13.sp) }, onClick = {
                                    when (item) {
                                        "Undo" -> surface?.undo()
                                        "Redo" -> surface?.redo()
                                        "Fill Canvas" -> surface?.fillCanvas(selectedColor)
                                        "Clear Canvas" -> surface?.clearCanvas()
                                        "Rotate Canvas 90°" -> surface?.rotateCanvas90()
                                        "Flip Canvas Horizontally" -> surface?.flipCanvasHorizontal()
                                        "Flip Canvas Vertically" -> surface?.flipCanvasVertical()
                                        "Toggle left tools" -> leftPanelVisible = !leftPanelVisible
                                        "Toggle right panel" -> rightPanelVisible = !rightPanelVisible
                                        "Reset workspace panels" -> { leftPanelVisible = true; rightPanelVisible = true }
                                        "New layer" -> surface?.addLayer()
                                        "Duplicate layer" -> surface?.duplicateLayer()
                                        "Delete layer" -> surface?.deleteLayer()
                                    }
                                    openMenu = ""
                                })
                            }
                        }
                    }
                }
            }
        }

        if (pendingRecovery != null && surface != null) {
            AlertDialog(
                onDismissRequest = { },
                containerColor = Panel,
                title = { Text("Recover unsaved artwork?", color = TextMain) },
                text = { Text("Inkspire found a recovery copy from an interrupted session.", color = TextMuted) },
                confirmButton = {
                    TextButton(onClick = {
                        runCatching {
                            val recovered = autosaveStore.loadTiled(pendingRecovery!!)
                            surface?.replaceTiledDocument(recovered)
                            activeDpi = recovered.metadata.dpi
                            activeUnit = recovered.metadata.unit
                            activeDocumentName = recovered.metadata.name
                            hasUnsavedChanges = true
                            autosaveHandler.removeCallbacks(autosaveTask)
                            autosaveHandler.postDelayed(autosaveTask, 1200L)
                        }
                        autosaveStore.discard(pendingRecovery!!)
                        pendingRecovery = null
                    }) { Text("Recover", color = Accent) }
                },
                dismissButton = {
                    TextButton(onClick = {
                        autosaveStore.discard(pendingRecovery!!)
                        pendingRecovery = null
                    }) { Text("Discard", color = TextMuted) }
                }
            )
        }

        if (showLayersDialog) {
            AlertDialog(
                onDismissRequest = { showLayersDialog = false },
                containerColor = Panel,
                title = { Text("Layers", color = TextMain) },
                text = {
                    Column(Modifier.fillMaxWidth().heightIn(max = 420.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Manage layers", color = TextMuted, fontSize = 11.sp, modifier = Modifier.weight(1f))
                            Text("+ Add", color = Accent, modifier = Modifier.clickable { surface?.addLayer() }.padding(6.dp))
                            Text("Duplicate", color = TextMain, fontSize = 11.sp, modifier = Modifier.clickable { surface?.duplicateLayer() }.padding(6.dp))
                            Text("Delete", color = Color(0xFFFF8A80), fontSize = 11.sp, modifier = Modifier.clickable { surface?.deleteLayer() }.padding(6.dp))
                        }
                        layerStates.asReversed().forEach { layer ->
                            Row(Modifier.fillMaxWidth().background(if (layer.selected) Color(0xFF45404F) else Panel2, RoundedCornerShape(6.dp)).padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(if (layer.visible) "◉" else "○", color = if (layer.visible) Accent else TextMuted, modifier = Modifier.clickable { surface?.toggleLayerVisibility(layer.id) }.padding(end = 8.dp))
                                Text(if (layer.locked) "🔒" else "🔓", color = TextMuted, modifier = Modifier.clickable { surface?.toggleLayerLock(layer.id) }.padding(end = 8.dp))
                                Text(layer.name, color = if (layer.selected) Accent else TextMain, modifier = Modifier.weight(1f).clickable { surface?.selectLayer(layer.id); renameLayerId = layer.id; renameLayerText = layer.name })
                                Text("↑", color = TextMain, modifier = Modifier.clickable { surface?.moveLayer(layer.id, 1) }.padding(horizontal = 5.dp))
                                Text("↓", color = TextMain, modifier = Modifier.clickable { surface?.moveLayer(layer.id, -1) }.padding(horizontal = 5.dp))
                            }
                        }
                        val activeLayer = layerStates.firstOrNull { it.selected }
                        if (activeLayer != null) {
                            Text("Opacity • ${(activeLayer.opacity * 100).toInt()}%", color = TextMain, fontSize = 12.sp)
                            Slider(value = activeLayer.opacity, onValueChange = { surface?.beginLayerOpacityEdit(); surface?.setLayerOpacity(activeLayer.id, it) }, onValueChangeFinished = { surface?.endLayerOpacityEdit() }, valueRange = 0f..1f)
                            var compactBlendExpanded by remember(activeLayer.id) { mutableStateOf(false) }
                            Box {
                                Text("Blend: ${activeLayer.blendMode.replaceFirstChar { it.uppercase() }} ▾", color = TextMain, modifier = Modifier.clickable { compactBlendExpanded = true }.padding(6.dp))
                                DropdownMenu(expanded = compactBlendExpanded, onDismissRequest = { compactBlendExpanded = false }) {
                                    listOf("normal", "multiply", "screen", "overlay", "darken", "lighten", "add").forEach { mode -> DropdownMenuItem(text = { Text(mode.replaceFirstChar { it.uppercase() }) }, onClick = { surface?.setLayerBlendMode(activeLayer.id, mode); compactBlendExpanded = false }) }
                                }
                            }
                        }
                        Divider(color = Panel2)
                        Text("Brush size • ${brushSize.toInt()} px", color = TextMain, fontSize = 12.sp)
                        Slider(value = brushSize, onValueChange = { brushSize = it; surface?.setBrush(selectedColor, it, selectedTool == "Eraser", opacity) }, valueRange = 1f..100f)
                        Text("Brush opacity • ${(opacity * 100).toInt()}%", color = TextMain, fontSize = 12.sp)
                        Slider(value = opacity, onValueChange = { opacity = it; surface?.setBrush(selectedColor, brushSize, selectedTool == "Eraser", it) }, valueRange = 0f..1f)
                    }
                },
                confirmButton = { TextButton(onClick = { showLayersDialog = false }) { Text("Done", color = Accent) } }
            )
        }

        if (showClosePrompt) {
            AlertDialog(
                onDismissRequest = { showClosePrompt = false },
                containerColor = Panel,
                title = { Text("Unsaved changes", color = TextMain) },
                text = { Text("Save your changes before closing this document?", color = TextMuted) },
                confirmButton = {
                    TextButton(onClick = {
                        surface?.let { view ->
                            val target = currentSaveUri
                            if (target != null) saveToUri(target, view) else onSave(view.tiledDocument(activeDocumentName, activeDpi, activeUnit))
                        }
                        showClosePrompt = false
                        hasUnsavedChanges = false
                        onBack()
                    }) { Text("Save & Close", color = Accent) }
                },
                dismissButton = {
                    Row {
                        TextButton(onClick = { showClosePrompt = false; onBack() }) { Text("Discard") }
                        TextButton(onClick = { showClosePrompt = false }) { Text("Cancel") }
                    }
                }
            )
        }

        if (renameLayerId >= 0) {
            AlertDialog(onDismissRequest = { renameLayerId = -1 }, containerColor = Panel,
                title = { Text("Rename layer", color = TextMain) },
                text = { DarkField(renameLayerText, { renameLayerText = it }, "Layer name") },
                confirmButton = { TextButton(onClick = { surface?.renameLayer(renameLayerId, renameLayerText); renameLayerId = -1 }) { Text("Rename", color = Accent) } },
                dismissButton = { TextButton(onClick = { renameLayerId = -1 }) { Text("Cancel", color = TextMuted) } }
            )
        }

        if (fileDialog.isNotBlank()) {
            AlertDialog(
                onDismissRequest = { fileDialog = "" },
                containerColor = Panel,
                title = { Text(fileDialog, color = TextMain) },
                text = {
                    when (fileDialog) {
                        "Preferences" -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("Default document format: .ink", color = TextMain)
                            Text("Recent documents: last 5 opened files", color = TextMuted, fontSize = 12.sp)
                        }
                        "Shortcut Settings" -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("New document — Ctrl + N", color = TextMain, fontSize = 12.sp)
                            Text("Open — Ctrl + O", color = TextMain, fontSize = 12.sp)
                            Text("Save — Ctrl + S", color = TextMain, fontSize = 12.sp)
                            Text("Close — Ctrl + W", color = TextMain, fontSize = 12.sp)
                        }
                        "Pen Pressure Settings" -> Column {
                            Text("Pressure response: " + (pressureSensitivity * 100).toInt() + "%", color = TextMain)
                            Slider(value = pressureSensitivity, onValueChange = { pressureSensitivity = it; surface?.setPressureSensitivity(it) }, valueRange = 0.1f..2f)
                        }
                        else -> Text("Font management will connect to editable text layers when the text tool is implemented.", color = TextMuted, fontSize = 12.sp)
                    }
                },
                confirmButton = { TextButton(onClick = { fileDialog = "" }) { Text("Done", color = Accent) } }
            )
        }

        WorkspaceBrushBar {
            Row(
                Modifier.fillMaxWidth()
                    .height(if (compactLayout) 66.dp else 64.dp)
                    .then(if (compactLayout) Modifier.horizontalScroll(rememberScrollState()) else Modifier.padding(horizontal = 14.dp)),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(selectedTool.uppercase(), color = Accent, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                Spacer(Modifier.width(12.dp))
                Box {
                    Box(Modifier.size(27.dp).background(Color(selectedColor), RoundedCornerShape(7.dp))
                        .clickable { showColorPalette = true })
                    DropdownMenu(expanded = showColorPalette, onDismissRequest = { showColorPalette = false }) {
                        colors.forEach { color ->
                            DropdownMenuItem(
                                text = { Row(verticalAlignment = Alignment.CenterVertically) {
                                    Box(Modifier.size(17.dp).background(Color(color), CircleShape))
                                    Spacer(Modifier.width(9.dp))
                                    Text("Color", fontSize = 12.sp)
                                } },
                                onClick = { selectedColor = color; showColorPalette = false; surface?.setBrush(color, brushSize, selectedTool == "Eraser", opacity) }
                            )
                        }
                    }
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.width(if (compactLayout) 118.dp else 160.dp)) {
                    Text("SIZE  ${brushSize.toInt()} px", color = TextMain, fontSize = 10.sp)
                    Slider(value = brushSize, onValueChange = {
                        brushSize = it
                        surface?.setBrush(selectedColor, it, selectedTool == "Eraser", opacity)
                    }, valueRange = 1f..100f)
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.width(if (compactLayout) 112.dp else 150.dp)) {
                    Text("OPACITY  ${(opacity * 100).toInt()}%", color = TextMain, fontSize = 10.sp)
                    Slider(value = opacity, onValueChange = {
                        opacity = it
                        surface?.setBrush(selectedColor, brushSize, selectedTool == "Eraser", it)
                    }, valueRange = 0f..1f)
                }
                Spacer(Modifier.width(12.dp))
                Text("−", color = TextMain, fontSize = 19.sp, modifier = Modifier.clickable {
                    brushSize = (brushSize - 1f).coerceAtLeast(1f)
                    surface?.setBrush(selectedColor, brushSize, selectedTool == "Eraser", opacity)
                }.padding(horizontal = 5.dp))
                Text("+", color = TextMain, fontSize = 19.sp, modifier = Modifier.clickable {
                    brushSize = (brushSize + 1f).coerceAtMost(100f)
                    surface?.setBrush(selectedColor, brushSize, selectedTool == "Eraser", opacity)
                }.padding(horizontal = 5.dp))
                if (!compactLayout) Spacer(Modifier.weight(1f))
                Text("Layers", color = Accent, fontSize = 11.sp, modifier = Modifier.clickable {
                    if (wideLayout) rightPanelVisible = !rightPanelVisible else showLayersDialog = true
                }.padding(horizontal = 10.dp, vertical = 9.dp))
                if (compactLayout) {
                    Text("Undo", color = TextMuted, fontSize = 11.sp, modifier = Modifier.clickable { surface?.undo() }.padding(horizontal = 8.dp))
                }
            }
        }

        if (compactLayout) {
            Row(Modifier.fillMaxWidth().height(58.dp).background(Panel).horizontalScroll(rememberScrollState()).padding(horizontal = 6.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                toolNames.forEach { tool ->
                    val selected = selectedTool == tool
                    Column(Modifier.width(58.dp).fillMaxHeight().padding(horizontal = 2.dp)
                        .background(if (selected) Panel2 else Color.Transparent, RoundedCornerShape(7.dp))
                        .clickable { selectedTool = tool; surface?.setBrush(selectedColor, brushSize, tool == "Eraser", opacity) },
                        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                        Text(when (tool) { "Move" -> "✥"; "Pen" -> "✎"; "Pencil" -> "✐"; "Brush" -> "●"; "Marker" -> "▰"; "Airbrush" -> "◌"; "Watercolor" -> "◍"; "Eraser" -> "▱"; "Selection" -> "⬚"; "Eyedropper" -> "⌖"; "Fill" -> "▨"; else -> "T" }, color = if (selected) Accent else TextMain, fontSize = 16.sp)
                        Text(tool, color = if (selected) Accent else TextMuted, fontSize = 9.sp, maxLines = 1)
                    }
                }
            }
        }

        Row(Modifier.weight(1f).fillMaxWidth()) {
            if (!compactLayout && leftPanelVisible) {
                Column(Modifier.width(82.dp).fillMaxHeight().background(Panel).verticalScroll(rememberScrollState()).padding(horizontal = 5.dp, vertical = 9.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("TOOLS", color = TextMuted, fontSize = 9.sp, letterSpacing = 1.sp, modifier = Modifier.padding(bottom = 6.dp))
                    toolNames.forEach { tool ->
                        val selected = selectedTool == tool
                        Column(Modifier.fillMaxWidth().padding(vertical = 2.dp)
                            .background(if (selected) Panel2 else Color.Transparent, RoundedCornerShape(7.dp))
                            .clickable { selectedTool = tool; surface?.setBrush(selectedColor, brushSize, tool == "Eraser", opacity) }
                            .padding(vertical = 7.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(when (tool) {
                                "Move" -> "✥"; "Pen" -> "✎"; "Pencil" -> "✐"; "Brush" -> "●"
                                "Marker" -> "▰"; "Airbrush" -> "◌"; "Watercolor" -> "◍"; "Eraser" -> "▱"
                                "Selection" -> "⬚"; "Eyedropper" -> "⌖"; "Fill" -> "▨"; else -> "T"
                            }, color = if (selected) Accent else TextMain, fontSize = 17.sp)
                            Text(tool, color = if (selected) Accent else TextMuted, fontSize = 9.sp, maxLines = 1)
                        }
                    }
                    Divider(color = Panel2)
                    Text("COLOR", color = TextMuted, fontSize = 9.sp, letterSpacing = 1.sp, modifier = Modifier.padding(vertical = 7.dp))
                    Box(Modifier.size(30.dp).background(Color(selectedColor), RoundedCornerShape(5.dp)).clickable { showColorPalette = !showColorPalette })
                    if (showColorPalette) colors.forEach { color ->
                        Box(Modifier.padding(top = 5.dp).size(20.dp).background(Color(color), CircleShape)
                            .clickable { selectedColor = color; showColorPalette = false; surface?.setBrush(color, brushSize, selectedTool == "Eraser", opacity) })
                    }
                }
            }

            Box(Modifier.weight(1f).fillMaxHeight().background(Color(0xFF303238)).padding(if (compactLayout) 7.dp else 14.dp), contentAlignment = Alignment.Center) {
                AndroidView(factory = { ctx -> InkCanvasView(ctx, canvasWidth, canvasHeight).also { view ->
                    surface = view
                    view.onContentChanged = {
                        hasUnsavedChanges = true
                        autosaveHandler.removeCallbacks(autosaveTask)
                        autosaveHandler.postDelayed(autosaveTask, 1800L)
                    }
                    view.onLayersChanged = { layerStates = it }
                    view.syncLayersUi()
                    view.setBrush(selectedColor, brushSize, selectedTool == "Eraser", opacity)
                    val safeName = activeDocumentName.replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { "Artwork" }
                    val localDocument = File(context.filesDir, "$safeName.ink")
                    if (loadExisting && localDocument.exists()) {
                        runCatching {
                            val loaded = localDocument.inputStream().buffered().use { InkDocumentBridge.readTiled(it) }
                            view.replaceTiledDocument(loaded)
                            activeDpi = loaded.metadata.dpi
                            activeUnit = loaded.metadata.unit
                            hasUnsavedChanges = false
                        }
                    }
                    updateLastSavedBitmap(null)
                } },
                    modifier = Modifier.fillMaxSize(),
                    update = { it.setBrush(selectedColor, brushSize, selectedTool == "Eraser", opacity) })
            }

            if (wideLayout && rightPanelVisible) {
                WorkspaceLayersPanel(Modifier.width(260.dp).fillMaxHeight()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Layers, null, tint = Accent, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(7.dp))
                        Text("Layers", color = TextMain, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                        Spacer(Modifier.weight(1f))
                        Text("+", color = Accent, fontSize = 22.sp, modifier = Modifier.clickable { surface?.addLayer() }.padding(horizontal = 5.dp))
                        Text("▣", color = TextMain, fontSize = 17.sp, modifier = Modifier.clickable { surface?.duplicateLayer() }.padding(horizontal = 4.dp))
                        Text("−", color = TextMain, fontSize = 20.sp, modifier = Modifier.clickable { surface?.deleteLayer() }.padding(horizontal = 4.dp))
                    }
                    Spacer(Modifier.height(8.dp))
                    layerStates.asReversed().forEachIndexed { index, layer ->
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 2.dp)
                                .background(if (layer.selected) Color(0xFF45404F) else Panel2, RoundedCornerShape(6.dp))
                                .clickable { surface?.selectLayer(layer.id) }
                                .padding(horizontal = 7.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(if (layer.visible) "◉" else "○", color = if (layer.visible) Accent else TextMuted,
                                fontSize = 14.sp, modifier = Modifier.clickable { surface?.toggleLayerVisibility(layer.id) })
                            Spacer(Modifier.width(7.dp))
                            Text(if (layer.locked) "🔒" else "🔓", color = TextMuted, fontSize = 10.sp, modifier = Modifier.clickable { surface?.toggleLayerLock(layer.id) }.padding(end = 4.dp))
                            Text(layer.name, color = if (layer.selected) Accent else TextMain, fontSize = 11.sp,
                                maxLines = 1, modifier = Modifier.weight(1f).clickable {
                                    surface?.selectLayer(layer.id)
                                    renameLayerId = layer.id
                                    renameLayerText = layer.name
                                })
                            Text("↑", color = TextMain, modifier = Modifier.clickable { surface?.moveLayer(layer.id, 1) }.padding(horizontal = 3.dp))
                            Text("↓", color = TextMain, modifier = Modifier.clickable { surface?.moveLayer(layer.id, -1) }.padding(horizontal = 3.dp))
                        }
                    }
                    val activeLayer = layerStates.firstOrNull { it.selected }
                    if (activeLayer != null) {
                        Spacer(Modifier.height(8.dp))
                        Text(activeLayer.name, color = TextMain, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                        Text("Layer opacity • ${(activeLayer.opacity * 100).toInt()}%", color = TextMuted, fontSize = 10.sp)
                        var blendMenuExpanded by remember(activeLayer.id) { mutableStateOf(false) }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Blend", color = TextMuted, fontSize = 10.sp)
                            Spacer(Modifier.width(8.dp))
                            Box {
                                Text(activeLayer.blendMode.replaceFirstChar { it.uppercase() } + " ▾", color = TextMain, fontSize = 10.sp,
                                    modifier = Modifier.clickable { blendMenuExpanded = true }.padding(5.dp))
                                DropdownMenu(expanded = blendMenuExpanded, onDismissRequest = { blendMenuExpanded = false }) {
                                    listOf("normal", "multiply", "screen", "overlay", "darken", "lighten", "add").forEach { mode ->
                                        DropdownMenuItem(text = { Text(mode.replaceFirstChar { it.uppercase() }) }, onClick = {
                                            surface?.setLayerBlendMode(activeLayer.id, mode)
                                            blendMenuExpanded = false
                                        })
                                    }
                                }
                            }
                        }
                        Slider(value = activeLayer.opacity,
                            onValueChange = { surface?.beginLayerOpacityEdit(); surface?.setLayerOpacity(activeLayer.id, it) },
                            onValueChangeFinished = { surface?.endLayerOpacityEdit() }, valueRange = 0f..1f)
                        Text("Tap a layer name to rename it", color = TextMuted, fontSize = 9.sp)
                    }
                    Spacer(Modifier.height(10.dp))
                    Divider(color = Panel2)
                    Text("TOOL PROPERTIES", color = TextMuted, fontSize = 9.sp, letterSpacing = 1.sp, modifier = Modifier.padding(top = 10.dp, bottom = 6.dp))
                    Text("Brush size • ${brushSize.toInt()} px", color = TextMain, fontSize = 11.sp)
                    Slider(value = brushSize, onValueChange = { brushSize = it; surface?.setBrush(selectedColor, it, selectedTool == "Eraser", opacity) }, valueRange = 1f..100f)
                    Text("Brush opacity • ${(opacity * 100).toInt()}%", color = TextMain, fontSize = 11.sp)
                    Slider(value = opacity, onValueChange = { opacity = it }, valueRange = 0f..1f)
                }
            }
        }
    }
}

@Composable
private fun WorkspaceMenuBar(content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color(0xFF242529)),
        content = content
    )
    Divider(color = Panel2, thickness = 1.dp)
}

@Composable
private fun WorkspaceBrushBar(content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(Panel2),
        content = content
    )
}

@Composable
private fun WorkspaceLayersPanel(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(
        modifier = modifier
            .background(Panel)
            .verticalScroll(rememberScrollState())
            .padding(10.dp),
        content = content
    )
}

internal data class LayerUiState(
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

private class InkCanvasView(context: Context, initialWidth: Int = 3000, initialHeight: Int = 3000) : View(context) {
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
    private val maxHistoryBytes = 64L * 1024L * 1024L
    private var nextLayerId = 1
    private var selectedLayerId = 1
    private var opacityEditActive = false
    private var color = android.graphics.Color.BLACK
    private var size = 7f
    private var eraser = false
    private var brushOpacity = 1f
    private var pressureSensitivity = 1f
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
    private var activeStrokeEdit: TileEditTransaction? = null
    private var pinching = false
    private val activeLayer: CanvasLayer
        get() = layers.first { it.id == selectedLayerId }

    init {
        layers.add(CanvasLayer(nextLayerId++, "Layer 1", TileBitmapStore(documentWidth, documentHeight)))
        publishLayers()
    }

    private fun fitScale(): Float =
        (minOf(width / documentWidth.toFloat(), height / documentHeight.toFloat()) * 0.88f).coerceAtLeast(0.01f)

    private fun documentX(screenX: Float): Float =
        documentWidth / 2f + (screenX - width / 2f - offsetX) / (fitScale() * zoom)

    private fun documentY(screenY: Float): Float =
        documentHeight / 2f + (screenY - height / 2f - offsetY) / (fitScale() * zoom)

    fun setBrush(c: Int, s: Float, e: Boolean, opacity: Float = 1f) {
        color = c
        size = s
        eraser = e
        brushOpacity = opacity.coerceIn(0f, 1f)
        invalidate()
    }

    fun setPressureSensitivity(value: Float) { pressureSensitivity = value.coerceIn(0.1f, 2f) }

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

    fun currentLayerBitmap(): Bitmap = activeLayer.tiles.toBitmap()

    fun layerData(): List<PsdLayer> =
        layers.map { PsdLayer(it.name, it.tiles.toBitmap(), it.visible, it.opacity) }

    fun tiledDocument(name: String, dpi: Int, unit: String, copyTiles: Boolean = false): InkDocumentFormat.TiledDocument =
        InkDocumentFormat.TiledDocument(
            InkDocumentFormat.Metadata(name.substringBeforeLast('.', name).ifBlank { "Untitled" }, documentWidth, documentHeight, dpi, unit, background = documentBackground),
            layers.map { layer ->
                InkDocumentFormat.TiledLayer(
                    layer.id.toString(), layer.name, layer.visible, layer.opacity,
                    blendMode = layer.blendMode, locked = layer.locked,
                    tiles = if (copyTiles) layer.tiles.deepCopy() else layer.tiles
                )
            },
            selectedLayerId.toString()
        )

    fun syncLayersUi() { publishLayers() }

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

    private fun clearHistory() {
        undoStack.forEach { recycleHistory(it) }
        redoStack.forEach { recycleHistory(it) }
        undoStack.clear()
        redoStack.clear()
    }

    fun addLayer() {
        if (documentWidth.toLong() * documentHeight.toLong() * (layers.size + 1L) > InkDocumentFormat.MAX_PIXELS) return
        saveHistoryState()
        val layer = CanvasLayer(nextLayerId++, "Layer ${nextLayerId - 1}", TileBitmapStore(documentWidth, documentHeight))
        layers.add(layer)
        selectedLayerId = layer.id
        publishLayers()
        onContentChanged?.invoke()
        invalidate()
    }

    fun duplicateLayer() {
        if (documentWidth.toLong() * documentHeight.toLong() * (layers.size + 1L) > InkDocumentFormat.MAX_PIXELS) return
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

    fun replaceTiledDocument(document: InkDocumentFormat.TiledDocument) {
        require(document.layers.isNotEmpty())
        documentWidth = document.metadata.width
        documentHeight = document.metadata.height
        documentBackground = document.metadata.background
        layers.forEach { it.tiles.release() }
        layers.clear()
        clearHistory()
        val usedIds = mutableSetOf<Int>()
        val idMap = mutableMapOf<String, Int>()
        nextLayerId = 1
        document.layers.forEach { source ->
            val parsedId = source.id.toIntOrNull()?.takeIf { it > 0 && it !in usedIds }
            val id = parsedId ?: run {
                while (nextLayerId in usedIds) nextLayerId++
                nextLayerId
            }
            usedIds.add(id)
            nextLayerId = maxOf(nextLayerId, id + 1)
            idMap[source.id] = id
            layers.add(CanvasLayer(id, source.name, source.tiles, source.visible, source.opacity, source.blendMode, source.locked))
        }
        selectedLayerId = document.selectedLayerId?.let { idMap[it] } ?: layers.last().id
        zoom = 1f
        offsetX = 0f
        offsetY = 0f
        publishLayers()
        invalidate()
    }

    fun replaceNativeDocument(document: InkDocumentFormat.Document) {
        require(document.layers.isNotEmpty())
        val newWidth = document.metadata.width
        val newHeight = document.metadata.height
        require(newWidth in 1..InkDocumentFormat.MAX_DIMENSION && newHeight in 1..InkDocumentFormat.MAX_DIMENSION)
        require(newWidth.toLong() * newHeight.toLong() * document.layers.size.toLong() <= InkDocumentFormat.MAX_PIXELS)
        val prepared = mutableListOf<CanvasLayer>()
        try {
            document.layers.forEach { source ->
                prepared.add(CanvasLayer(nextLayerId++, source.name, TileBitmapStore.fromBitmap(source.bitmap),
                    source.visible, source.opacity, source.blendMode, source.locked))
            }
        } catch (error: Throwable) {
            prepared.forEach { it.tiles.release() }
            throw error
        }
        layers.forEach { it.tiles.release() }
        layers.clear()
        clearHistory()
        layers.addAll(prepared)
        documentWidth = newWidth
        documentHeight = newHeight
        documentBackground = document.metadata.background
        document.layers.forEach { if (!it.bitmap.isRecycled) it.bitmap.recycle() }
        selectedLayerId = layers.last().id
        zoom = 1f
        offsetX = 0f
        offsetY = 0f
        publishLayers()
        invalidate()
    }

    fun replaceLayers(sourceLayers: List<PsdLayer>) {
        if (sourceLayers.isEmpty()) return
        val newWidth = sourceLayers.first().bitmap.width
        val newHeight = sourceLayers.first().bitmap.height
        require(sourceLayers.all { it.bitmap.width == newWidth && it.bitmap.height == newHeight }) {
            "Imported layers must share the same dimensions."
        }
        require(newWidth.toLong() * newHeight.toLong() * sourceLayers.size.toLong() <= InkDocumentFormat.MAX_PIXELS) {
            "Imported document exceeds Inkspire's memory safety limit."
        }
        val prepared = mutableListOf<CanvasLayer>()
        try {
            sourceLayers.forEach { source ->
                prepared.add(CanvasLayer(nextLayerId++, source.name, TileBitmapStore.fromBitmap(source.bitmap), source.visible, source.opacity))
            }
        } catch (error: Throwable) {
            prepared.forEach { it.tiles.release() }
            throw error
        }
        layers.forEach { it.tiles.release() }
        layers.clear()
        clearHistory()
        layers.addAll(prepared)
        documentWidth = newWidth
        documentHeight = newHeight
        documentBackground = "white"
        sourceLayers.forEach { if (!it.bitmap.isRecycled) it.bitmap.recycle() }
        selectedLayerId = layers.last().id
        publishLayers()
        invalidate()
    }

    fun replaceBitmap(source: Bitmap) {
        val sourcePixels = source.width.toLong() * source.height.toLong()
        val scaleForPixels = if (sourcePixels > InkDocumentFormat.MAX_PIXELS) {
            kotlin.math.sqrt(InkDocumentFormat.MAX_PIXELS.toDouble() / sourcePixels).toFloat()
        } else 1f
        val scaleForWidth = InkDocumentFormat.MAX_DIMENSION.toFloat() / source.width
        val scaleForHeight = InkDocumentFormat.MAX_DIMENSION.toFloat() / source.height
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
        if (documentWidth.toLong() * documentHeight.toLong() * (layers.size + 1L) > InkDocumentFormat.MAX_PIXELS) {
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
        paint.strokeWidth = size * max(0.15f, event.pressure) * pressureSensitivity
        paint.xfermode = if (eraser) android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.CLEAR) else null
        path.reset()
        path.moveTo(x, y)
        lastX = x
        lastY = y
        lastMidX = x
        lastMidY = y
        drawing = true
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

    private fun finishStroke() {
        if (drawing) {
            path.reset()
            path.moveTo(lastMidX, lastMidY)
            path.lineTo(lastX, lastY)
            activeLayer.tiles.drawPath(path, paint, activeStrokeEdit)
        }
        paint.xfermode = null
        val edit = activeStrokeEdit
        activeStrokeEdit = null
        if (edit != null) pushStrokeHistory(selectedLayerId, activeLayer.tiles.finishEdit(edit))
        drawing = false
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

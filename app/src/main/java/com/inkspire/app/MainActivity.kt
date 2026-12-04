// app/src/main/java/com/inkspire/app/MainActivity.kt
package com.inkspire.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Restore
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.zIndex
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// ============================================================================
// THEME
// ============================================================================

object InkspirePalette {
    val Bg             = Color(0xFF0F1115)
    val Surface        = Color(0xFF171A21)
    val SurfaceVar     = Color(0xFF1F232B)
    val Elevated       = Color(0xFF252A34)
    val Outline        = Color(0xFF2F3540)
    val OnSurface      = Color(0xFFE6E8EC)
    val OnSurfaceVar   = Color(0xFF9CA3AF)
    val OnSurfaceMuted = Color(0xFF6B7280)
    val Accent         = Color(0xFF7C5CFF)
    val AccentDim      = Color(0xFF5B45C2)
    val OnAccent       = Color(0xFFFFFFFF)
    val Danger         = Color(0xFFEF4444)
    val Warning        = Color(0xFFF59E0B)
    val Success        = Color(0xFF10B981)

    // Light
    val LBg            = Color(0xFFF5F6F8)
    val LSurface       = Color(0xFFFFFFFF)
    val LSurfaceVar    = Color(0xFFEEF0F4)
    val LOutline       = Color(0xFFD6DAE1)
    val LOnSurface     = Color(0xFF14171C)
    val LOnSurfaceVar  = Color(0xFF4B5563)
}

data class InkspireColors(
    val bg: Color, val surface: Color, val surfaceVar: Color, val elevated: Color,
    val outline: Color, val onSurface: Color, val onSurfaceVar: Color, val onSurfaceMuted: Color,
    val accent: Color, val accentDim: Color, val onAccent: Color,
    val danger: Color, val warning: Color, val success: Color, val isDark: Boolean
)

val DarkInkspire = InkspireColors(
    bg = InkspirePalette.Bg, surface = InkspirePalette.Surface, surfaceVar = InkspirePalette.SurfaceVar,
    elevated = InkspirePalette.Elevated, outline = InkspirePalette.Outline,
    onSurface = InkspirePalette.OnSurface, onSurfaceVar = InkspirePalette.OnSurfaceVar,
    onSurfaceMuted = InkspirePalette.OnSurfaceMuted,
    accent = InkspirePalette.Accent, accentDim = InkspirePalette.AccentDim, onAccent = InkspirePalette.OnAccent,
    danger = InkspirePalette.Danger, warning = InkspirePalette.Warning, success = InkspirePalette.Success,
    isDark = true
)

val LightInkspire = InkspireColors(
    bg = InkspirePalette.LBg, surface = InkspirePalette.LSurface, surfaceVar = InkspirePalette.LSurfaceVar,
    elevated = InkspirePalette.LSurface, outline = InkspirePalette.LOutline,
    onSurface = InkspirePalette.LOnSurface, onSurfaceVar = InkspirePalette.LOnSurfaceVar,
    onSurfaceMuted = InkspirePalette.LOnSurfaceVar,
    accent = InkspirePalette.Accent, accentDim = InkspirePalette.AccentDim, onAccent = InkspirePalette.OnAccent,
    danger = InkspirePalette.Danger, warning = InkspirePalette.Warning, success = InkspirePalette.Success,
    isDark = false
)

val LocalInkspireColors = androidx.compose.runtime.staticCompositionLocalOf { DarkInkspire }

val InkspireTypography = Typography(
    displayLarge  = TextStyle(fontWeight = FontWeight.Bold,     fontSize = 40.sp, letterSpacing = (-0.5).sp),
    displayMedium = TextStyle(fontWeight = FontWeight.Bold,     fontSize = 30.sp),
    headlineLarge = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 24.sp),
    headlineSmall = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 18.sp),
    titleLarge    = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 16.sp),
    titleMedium   = TextStyle(fontWeight = FontWeight.Medium,   fontSize = 14.sp),
    bodyLarge     = TextStyle(fontWeight = FontWeight.Normal,   fontSize = 14.sp),
    bodyMedium    = TextStyle(fontWeight = FontWeight.Normal,   fontSize = 13.sp),
    labelLarge    = TextStyle(fontWeight = FontWeight.Medium,   fontSize = 12.sp, letterSpacing = 0.3.sp),
    labelMedium   = TextStyle(fontWeight = FontWeight.Medium,   fontSize = 11.sp),
    labelSmall    = TextStyle(fontWeight = FontWeight.Medium,   fontSize = 10.sp)
)

val InkspireShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small      = RoundedCornerShape(6.dp),
    medium     = RoundedCornerShape(10.dp),
    large      = RoundedCornerShape(14.dp),
    extraLarge = RoundedCornerShape(14.dp)
)

object Dimens {
    val Xs = 4.dp; val Sm = 8.dp; val Md = 12.dp; val Lg = 16.dp; val Xl = 24.dp
    val RadiusSm = 6.dp; val RadiusMd = 10.dp; val RadiusLg = 14.dp
    val ToolButton = 44.dp
    val MenuBarHeight = 44.dp
    val PropertyBarHeight = 52.dp
    val RightPanelWidth = 280.dp
    val ToolRailWidth = 56.dp
    const val BREAKPOINT_WIDE_DP = 600
}

@Composable
fun InkspireTheme(darkTheme: Boolean = true, content: @Composable () -> Unit) {
    val palette = if (darkTheme) DarkInkspire else LightInkspire
    val scheme = if (darkTheme) {
        darkColorScheme(
            primary = palette.accent, onPrimary = palette.onAccent,
            background = palette.bg, onBackground = palette.onSurface,
            surface = palette.surface, onSurface = palette.onSurface,
            surfaceVariant = palette.surfaceVar, onSurfaceVariant = palette.onSurfaceVar,
            outline = palette.outline, error = palette.danger,
            primaryContainer = palette.accentDim, onPrimaryContainer = palette.onAccent
        )
    } else {
        lightColorScheme(
            primary = palette.accent, onPrimary = palette.onAccent,
            background = palette.bg, onBackground = palette.onSurface,
            surface = palette.surface, onSurface = palette.onSurface,
            surfaceVariant = palette.surfaceVar, onSurfaceVariant = palette.onSurfaceVar,
            outline = palette.outline, error = palette.danger,
            primaryContainer = palette.accentDim, onPrimaryContainer = palette.onAccent
        )
    }
    androidx.compose.runtime.CompositionLocalProvider(LocalInkspireColors provides palette) {
        MaterialTheme(colorScheme = scheme, typography = InkspireTypography, shapes = InkspireShapes, content = content)
    }
}

// ============================================================================
// ENGINE MODELS & INTERFACES (stubs — replace with real engine later)
// ============================================================================

enum class ToolId(val label: String, val isWip: Boolean = false) {
    Move("Move"),
    Pen("Pen"),
    Pencil("Pencil", isWip = true),
    Brush("Brush", isWip = true),
    Marker("Marker", isWip = true),
    Airbrush("Airbrush", isWip = true),
    Watercolor("Watercolor", isWip = true),
    Eraser("Eraser"),
    Selection("Selection", isWip = true),
    Eyedropper("Eyedropper"),
    Fill("Fill"),
    Text("Text", isWip = true)
}

enum class BlendModeId(val label: String) {
    Normal("Normal"), Multiply("Multiply"), Screen("Screen"),
    Overlay("Overlay"), Darken("Darken"), Lighten("Lighten"), Add("Add")
}

data class LayerInfo(
    val id: String, val name: String, val visible: Boolean, val locked: Boolean,
    val opacity: Float, val blendMode: BlendModeId
)

data class DocumentInfo(
    val name: String, val width: Int, val height: Int, val unit: String,
    val dpi: Int, val background: BackgroundSpec
)

sealed interface BackgroundSpec {
    data object White : BackgroundSpec
    data object Transparent : BackgroundSpec
    data class Hex(val argb: Long) : BackgroundSpec
}

enum class AutosaveStatus { Saved, Saving, Unsaved, RecoveryAvailable }

data class CanvasViewportState(val zoom: Float = 1f, val offsetX: Float = 0f, val offsetY: Float = 0f)

data class BrushState(
    val size: Float = 8f, val opacity: Float = 1f, val color: Color = Color.Black,
    val pressureEnabled: Boolean = true, val hardness: Float = 0.8f
)

interface DrawingEngine {
    fun setTool(tool: ToolId)
    fun setBrush(brush: BrushState)
    fun fillCanvas(color: Color)
    fun clearCanvas()
    fun rotate90()
    fun flipHorizontal()
    fun flipVertical()
    fun fitToScreen()
    fun setZoom(zoom: Float)
    fun currentViewport(): CanvasViewportState
    val isAttached: Boolean
}

interface LayerController {
    val layers: StateFlow<List<LayerInfo>>
    val selectedLayerId: StateFlow<String?>
    fun select(id: String)
    fun add(name: String = "New Layer")
    fun duplicate(id: String)
    fun delete(id: String)
    fun rename(id: String, name: String)
    fun setVisibility(id: String, visible: Boolean)
    fun setLocked(id: String, locked: Boolean)
    fun setOpacity(id: String, opacity: Float)
    fun setBlendMode(id: String, mode: BlendModeId)
    fun moveUp(id: String)
    fun moveDown(id: String)
}

interface HistoryController {
    val canUndo: StateFlow<Boolean>
    val canRedo: StateFlow<Boolean>
    fun undo()
    fun redo()
    fun clear()
}

interface DocumentController {
    val current: StateFlow<DocumentInfo?>
    val isDirty: StateFlow<Boolean>
    suspend fun createNew(info: DocumentInfo)
    suspend fun open(uri: String): Result<Unit>
    suspend fun save(): Result<Unit>
    suspend fun saveAs(uri: String): Result<Unit>
    suspend fun saveCopy(uri: String): Result<Unit>
    fun hasExternalSaveTarget(): Boolean
    suspend fun revert(): Result<Unit>
    fun close()
}

data class RecoveryEntry(val id: String, val name: String, val modifiedAt: Long, val width: Int, val height: Int)

data class LibraryEntry(
    val id: String, val name: String, val width: Int, val height: Int,
    val modifiedAt: Long, val uri: String? = null, val isInternal: Boolean = true
)

interface AutosaveController {
    val status: StateFlow<AutosaveStatus>
    val recoverable: StateFlow<List<RecoveryEntry>>
    val library: StateFlow<List<LibraryEntry>>
    fun scheduleAutosave()
    fun flushNow()
    suspend fun recover(id: String): Result<Unit>
    suspend fun discard(id: String)
    fun refreshRecoverable()
}

enum class ExportFormat(val label: String, val extension: String, val mime: String) {
    Png("PNG", "png", "image/png"),
    Jpeg("JPEG", "jpg", "image/jpeg"),
    WebP("WebP", "webp", "image/webp"),
    Tiff("TIFF (experimental)", "tif", "image/tiff"),
    Psd("PSD (limited compatibility)", "psd", "image/vnd.adobe.photoshop")
}

interface ImportExportController {
    suspend fun importAsNewDocument(uri: String): Result<Unit>
    suspend fun importAsLayer(uri: String): Result<Unit>
    suspend fun exportFullImage(format: ExportFormat, uri: String, includeBackground: Boolean, quality: Int): Result<Unit>
    suspend fun exportCurrentLayer(format: ExportFormat, uri: String, includeBackground: Boolean, quality: Int): Result<Unit>
}

/** Shared engine contract consumed by the workspace UI. */
data class EngineBundle(
    val drawing: DrawingEngine,
    val layers: LayerController,
    val history: HistoryController,
    val document: DocumentController,
    val autosave: AutosaveController,
    val io: ImportExportController,
    val attachCanvas: ((InkCanvasView) -> Unit)? = null
)

// ============================================================================
// SHARED COMPONENTS
// ============================================================================

@Composable
fun AutosaveStatusPill(status: AutosaveStatus, modifier: Modifier = Modifier) {
    val c = LocalInkspireColors.current
    val (label, dot) = when (status) {
        AutosaveStatus.Saved -> "Saved" to c.success
        AutosaveStatus.Saving -> "Saving…" to c.warning
        AutosaveStatus.Unsaved -> "Unsaved" to c.warning
        AutosaveStatus.RecoveryAvailable -> "Recovery available" to c.accent
    }
    Row(
        modifier = modifier
            .background(c.surfaceVar, RoundedCornerShape(999.dp))
            .padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Box(Modifier.size(6.dp).background(dot, RoundedCornerShape(999.dp)))
        Text(label, color = c.onSurfaceVar, fontSize = 11.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
fun StepperField(
    value: Float, onValueChange: (Float) -> Unit, modifier: Modifier = Modifier,
    min: Float = 1f, max: Float = 100f, step: Float = 1f, suffix: String = "", enabled: Boolean = true
) {
    val c = LocalInkspireColors.current
    Row(
        modifier = modifier
            .background(c.surfaceVar, RoundedCornerShape(8.dp))
            .border(1.dp, c.outline, RoundedCornerShape(8.dp))
            .padding(2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        StepButton(Icons.Default.Remove, enabled) { onValueChange((value - step).coerceIn(min, max)) }
        Box(Modifier.widthIn(min = 46.dp).padding(horizontal = 4.dp), contentAlignment = Alignment.Center) {
            Text(
                "${value.toInt()}$suffix",
                color = if (enabled) c.onSurface else c.onSurfaceMuted,
                fontSize = 12.sp, fontWeight = FontWeight.SemiBold
            )
        }
        StepButton(Icons.Default.Add, enabled) { onValueChange((value + step).coerceIn(min, max)) }
    }
}

@Composable
private fun StepButton(icon: ImageVector, enabled: Boolean, onClick: () -> Unit) {
    val c = LocalInkspireColors.current
    Box(
        modifier = Modifier
            .size(28.dp)
            .background(if (enabled) c.elevated else c.surface, RoundedCornerShape(6.dp))
            .clickable(enabled = enabled) { onClick() },
        contentAlignment = Alignment.Center
    ) {
        Icon(icon, null, tint = if (enabled) c.onSurface else c.onSurfaceMuted, modifier = Modifier.size(14.dp))
    }
}

@Composable
fun ColorSwatchButton(color: Color, onClick: () -> Unit, modifier: Modifier = Modifier, size: Int = 32) {
    val c = LocalInkspireColors.current
    Box(
        modifier = modifier
            .size(size.dp)
            .background(color, RoundedCornerShape(8.dp))
            .border(2.dp, c.outline, RoundedCornerShape(8.dp))
            .clickable { onClick() }
    )
}

@Composable
fun EmptyState(icon: ImageVector, title: String, body: String, modifier: Modifier = Modifier) {
    val c = LocalInkspireColors.current
    Column(
        modifier = modifier.padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically)
    ) {
        Icon(icon, null, tint = c.onSurfaceMuted, modifier = Modifier.size(40.dp))
        Text(title, color = c.onSurface, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
        Text(body, color = c.onSurfaceMuted, fontSize = 12.sp, textAlign = TextAlign.Center)
    }
}

@Composable
fun ConfirmDialog(
    title: String, message: String,
    confirmLabel: String = "Confirm", dismissLabel: String = "Cancel",
    destructive: Boolean = false,
    onConfirm: () -> Unit, onDismiss: () -> Unit
) {
    val c = LocalInkspireColors.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, color = c.onSurface) },
        text = { Text(message, color = c.onSurfaceVar) },
        confirmButton = { TextButton(onClick = onConfirm) { Text(confirmLabel, color = if (destructive) c.danger else c.accent) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(dismissLabel, color = c.onSurfaceVar) } },
        containerColor = c.surface
    )
}

// ============================================================================
// NAVIGATION
// ============================================================================

object Routes {
    const val HOME = "home"
    const val WORKSPACE = "workspace"
}

@Composable
fun InkspireNavHost(engine: EngineBundle) {
    val nav = rememberNavController()
    val scope = rememberCoroutineScope()
    val context = androidx.compose.ui.platform.LocalContext.current
    NavHost(navController = nav, startDestination = Routes.HOME) {
        composable(Routes.HOME) {
            HomeScreen(engine = engine, onOpenWorkspace = { info ->
                if (info != null) scope.launch { engine.document.createNew(info) }
                nav.navigate(Routes.WORKSPACE)
            }, onOpenDocument = { locator, isInternal ->
                nav.navigate(Routes.WORKSPACE)
                scope.launch {
                    val attached = kotlinx.coroutines.withTimeoutOrNull(15_000L) {
                        while (!engine.drawing.isAttached) kotlinx.coroutines.delay(50)
                        true
                    } ?: false
                    val result = if (!attached) null else if (isInternal) {
                        engine.autosave.recover(locator)
                    } else {
                        engine.document.open(locator)
                    }
                    val message = result?.exceptionOrNull()?.message ?: if (attached) "Project opened" else "Canvas did not initialize in time"
                    android.widget.Toast.makeText(context, message, android.widget.Toast.LENGTH_LONG).show()
                }
            })
        }
        composable(Routes.WORKSPACE) {
            WorkspaceScreen(engine = engine, onExit = { nav.popBackStack() })
        }
    }
}

// ============================================================================
// HOME SCREEN
// ============================================================================

data class RecentProject(
    val id: String, val name: String, val width: Int, val height: Int,
    val modifiedAt: Long, val previewColor: Long
)

fun sampleRecents() = listOf(
    RecentProject("1", "Sunset Study", 2000, 3000, System.currentTimeMillis() - 86_400_000L, 0xFFB45309),
    RecentProject("2", "Character Sketch", 3508, 2480, System.currentTimeMillis() - 172_800_000L, 0xFF0F766E),
    RecentProject("3", "Untitled", 2000, 2000, System.currentTimeMillis() - 604_800_000L, 0xFF7C3AED)
)

@Composable
fun HomeScreen(
    engine: EngineBundle,
    onOpenWorkspace: (DocumentInfo?) -> Unit,
    onOpenDocument: (String, Boolean) -> Unit
) {
    val c = LocalInkspireColors.current
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    val library by engine.autosave.library.collectAsState()
    val openLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            onOpenDocument(uri.toString(), false)
        }
    }
    val diagnosticsLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { destination ->
        if (destination != null) scope.launch {
            val result = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { Sentinel.exportDiagnostics(context, destination) }
            val message = result.fold(
                { "Diagnostics ZIP exported (" + (it / 1024) + " KB)" },
                { "Diagnostics export failed: " + (it.message ?: "unknown error") }
            )
            android.widget.Toast.makeText(context, message, android.widget.Toast.LENGTH_LONG).show()
        }
    }
    var showNewDoc by remember { mutableStateOf(false) }
    var showPreferences by remember { mutableStateOf(false) }
    var showProfile by remember { mutableStateOf(false) }
    var showSentinel by remember { mutableStateOf(false) }
    var showCrashLogs by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { engine.autosave.refreshRecoverable() }

    Box(Modifier.fillMaxSize().background(c.bg)) {
        Column(Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("INKSPIRE", color = c.accent, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 4.sp)
                    Text("Creative workspace", color = c.onSurfaceVar, fontSize = 13.sp)
                }
                Box(
                    Modifier.size(40.dp).background(c.surfaceVar, CircleShape).border(1.dp, c.outline, CircleShape)
                        .clickable { showProfile = true },
                    contentAlignment = Alignment.Center
                ) { Icon(Icons.Outlined.Person, "Profile", tint = c.onSurfaceVar, modifier = Modifier.size(20.dp)) }
            }
            Spacer(Modifier.height(24.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(
                    Modifier.weight(1f).height(88.dp)
                        .background(Brush.linearGradient(listOf(c.accent, c.accentDim)), RoundedCornerShape(16.dp))
                        .clickable { showNewDoc = true },
                    contentAlignment = Alignment.CenterStart
                ) {
                    Row(Modifier.padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Outlined.Add, null, tint = c.onAccent, modifier = Modifier.size(28.dp))
                        Spacer(Modifier.width(12.dp))
                        Column {
                            Text("New Project", color = c.onAccent, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                            Text("Start a fresh canvas", color = c.onAccent.copy(alpha = 0.85f), fontSize = 12.sp)
                        }
                    }
                }
                Box(
                    Modifier.height(88.dp).width(88.dp)
                        .background(c.surface, RoundedCornerShape(16.dp))
                        .border(1.dp, c.outline, RoundedCornerShape(16.dp))
                        .clickable { openLauncher.launch(arrayOf("application/zip", "application/x-inkspire", "image/*", "application/octet-stream")) },
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(Icons.Outlined.FolderOpen, "Open", tint = c.onSurfaceVar)
                        Text("Open", color = c.onSurfaceMuted, fontSize = 10.sp)
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("YOUR FILES", color = c.onSurfaceMuted, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.5.sp)
                Spacer(Modifier.weight(1f))
                Text("${library.size} items", color = c.onSurfaceMuted, fontSize = 11.sp)
            }
            Spacer(Modifier.height(12.dp))
            if (library.isEmpty()) {
                EmptyState(Icons.Outlined.FolderOpen, "No projects yet", "Create a canvas or open an existing image or .ink project")
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = 160.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    items(library, key = { it.id }) { entry ->
                        LibraryProjectCard(entry) {
                            onOpenDocument(if (entry.isInternal) entry.id else entry.uri.orEmpty(), entry.isInternal)
                        }
                    }
                }
            }
        }
    }
    if (showNewDoc) NewDocumentDialog(
        onDismiss = { showNewDoc = false },
        onCreate = { info -> showNewDoc = false; onOpenWorkspace(info) }
    )
    if (showProfile) ProfileHubDialog(
        onDismiss = { showProfile = false },
        onPreferences = { showProfile = false; showPreferences = true },
        onDiagnostics = { showProfile = false; showSentinel = true },
        onCrashLogs = { showProfile = false; showCrashLogs = true },
        onExportDiagnostics = {
            diagnosticsLauncher.launch("Inkspire-Diagnostics-" + java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US).format(java.util.Date()) + ".zip")
        }
    )
    if (showPreferences) PreferencesDialog(
        onDismiss = { showPreferences = false },
        onOpenShortcuts = {}, onOpenPenPressure = {}, onOpenFonts = {}, onOpenAbout = {}
    )
    if (showSentinel) SentinelDashboardDialog(onDismiss = { showSentinel = false })
    if (showCrashLogs) SentinelCrashLogsDialog(onDismiss = { showCrashLogs = false })
}

@Composable
private fun LibraryProjectCard(entry: LibraryEntry, onClick: () -> Unit) {
    val c = LocalInkspireColors.current
    Column(
        Modifier.background(c.surface, RoundedCornerShape(12.dp))
            .border(1.dp, c.outline, RoundedCornerShape(12.dp))
            .clickable { onClick() }
    ) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(4f / 3f)
                .background(Brush.linearGradient(listOf(c.elevated, c.surfaceVar)), RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp)),
            contentAlignment = Alignment.Center
        ) {
            Icon(if (entry.isInternal) Icons.Outlined.Restore else Icons.Outlined.FolderOpen, null, tint = c.onSurfaceMuted, modifier = Modifier.size(34.dp))
        }
        Column(Modifier.padding(10.dp)) {
            Text(entry.name, color = c.onSurface, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("${entry.width}×${entry.height} • ${fmtDate(entry.modifiedAt)}", color = c.onSurfaceMuted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(if (entry.isInternal) "Autosaved recovery" else "Saved file", color = if (entry.isInternal) c.warning else c.success, fontSize = 10.sp)
        }
    }
}

private fun fmtDate(millis: Long): String =
    SimpleDateFormat("MMM d", Locale.getDefault()).format(Date(millis))

// ============================================================================
// WORKSPACE
// ============================================================================

data class WorkspaceUiState(
    val activeTool: ToolId = ToolId.Pen,
    val brush: BrushState = BrushState(color = Color.Black),
    val secondaryColor: Color = Color.White,
    val showLeftTools: Boolean = true,
    val showRightPanel: Boolean = true,
    val showLayersSheet: Boolean = false,
    val showColorSheet: Boolean = false
)

enum class WorkspaceLayoutMode { Compact, Wide }

@Composable
fun WorkspaceResponsive(content: @Composable (WorkspaceLayoutMode) -> Unit) {
    BoxWithConstraints {
        val mode = if (maxWidth < Dimens.BREAKPOINT_WIDE_DP.dp) WorkspaceLayoutMode.Compact else WorkspaceLayoutMode.Wide
        content(mode)
    }
}

// Tools
data class ToolEntry(val id: ToolId, val icon: ImageVector)

val AllTools: List<ToolEntry> = listOf(
    ToolEntry(ToolId.Move, Icons.Default.OpenWith),
    ToolEntry(ToolId.Pen, Icons.Default.Create),
    ToolEntry(ToolId.Pencil, Icons.Default.Edit),
    ToolEntry(ToolId.Brush, Icons.Default.Brush),
    ToolEntry(ToolId.Marker, Icons.Default.Highlight),
    ToolEntry(ToolId.Airbrush, Icons.Default.BlurOn),
    ToolEntry(ToolId.Watercolor, Icons.Default.WaterDrop),
    ToolEntry(ToolId.Eraser, Icons.Default.AutoFixOff),
    ToolEntry(ToolId.Selection, Icons.Default.CropFree),
    ToolEntry(ToolId.Eyedropper, Icons.Default.Colorize),
    ToolEntry(ToolId.Fill, Icons.Default.FormatColorFill),
    ToolEntry(ToolId.Text, Icons.Default.TextFields)
)

@Composable
fun ToolRail(active: ToolId, onSelect: (ToolId) -> Unit) {
    val c = LocalInkspireColors.current
    Column(
        Modifier
            .width(Dimens.ToolRailWidth)
            .fillMaxHeight()
            .zIndex(1f)
            .background(c.surface)
            .verticalScroll(rememberScrollState())
            .padding(vertical = Dimens.Sm),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        AllTools.forEach { entry ->
            val selected = entry.id == active
            Box(
                Modifier.size(Dimens.ToolButton)
                    .background(if (selected) c.accent.copy(alpha = 0.2f) else Color.Transparent, RoundedCornerShape(10.dp))
                    .border(1.dp, if (selected) c.accent else Color.Transparent, RoundedCornerShape(10.dp))
                    .clickable { onSelect(entry.id) },
                contentAlignment = Alignment.Center
            ) {
                Icon(entry.icon, entry.id.label, tint = if (selected) c.accent else c.onSurfaceVar, modifier = Modifier.size(20.dp))
                if (entry.id.isWip) {
                    Text("W", color = c.warning, fontSize = 8.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier.align(Alignment.TopEnd).padding(top = 3.dp, end = 4.dp))
                }
            }
        }
    }
}

@Composable
fun ToolStrip(active: ToolId, onSelect: (ToolId) -> Unit) {
    val c = LocalInkspireColors.current
    Row(
        Modifier
            .fillMaxWidth()
            .background(c.surface)
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 8.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        AllTools.forEach { entry ->
            val selected = entry.id == active
            Box(
                Modifier.size(44.dp)
                    .background(if (selected) c.accent.copy(alpha = 0.2f) else Color.Transparent, RoundedCornerShape(10.dp))
                    .border(1.dp, if (selected) c.accent else Color.Transparent, RoundedCornerShape(10.dp))
                    .clickable { onSelect(entry.id) },
                contentAlignment = Alignment.Center
            ) {
                Icon(entry.icon, entry.id.label, tint = if (selected) c.accent else c.onSurfaceVar, modifier = Modifier.size(20.dp))
                if (entry.id.isWip) {
                    Text("W", color = c.warning, fontSize = 8.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier.align(Alignment.TopEnd).padding(top = 3.dp, end = 4.dp))
                }
            }
        }
    }
}

// Menu
enum class MenuId(val label: String) { File("File"), Edit("Edit"), View("View"), Layer("Layer"), Select("Select"), Filter("Filter") }

data class MenuItemModel(
    val label: String,
    val onClick: () -> Unit,
    val enabled: Boolean = true,
    val wip: Boolean = false
) { companion object { fun divider() = MenuItemModel("-", {}, enabled = false) } }

@Composable
fun MenuBar(
    fileItems: List<MenuItemModel>, editItems: List<MenuItemModel>, viewItems: List<MenuItemModel>,
    layerItems: List<MenuItemModel>, selectItems: List<MenuItemModel>, filterItems: List<MenuItemModel>
) {
    val c = LocalInkspireColors.current
    var openMenu by remember { mutableStateOf<MenuId?>(null) }
    val itemsByMenu = mapOf(
        MenuId.File to fileItems, MenuId.Edit to editItems, MenuId.View to viewItems,
        MenuId.Layer to layerItems, MenuId.Select to selectItems, MenuId.Filter to filterItems
    )
    Row(
        Modifier.fillMaxWidth().height(Dimens.MenuBarHeight).zIndex(2f).background(c.surface),
        verticalAlignment = Alignment.CenterVertically
    ) {
        MenuId.entries.forEach { menu ->
            Box {
                Row(
                    Modifier.fillMaxHeight()
                        .clickable { openMenu = if (openMenu == menu) null else menu }
                        .padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        menu.label,
                        color = if (openMenu == menu) c.accent else c.onSurface,
                        fontSize = 13.sp, fontWeight = FontWeight.Medium
                    )
                }
                DropdownMenu(
                    expanded = openMenu == menu,
                    onDismissRequest = { openMenu = null },
                    modifier = Modifier.background(c.elevated)
                ) {
                    itemsByMenu[menu].orEmpty().forEach { item ->
                        if (item.label == "-") {
                            HorizontalDivider(color = c.outline)
                        } else {
                            DropdownMenuItem(
                                enabled = item.enabled,
                                text = {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            item.label,
                                            color = if (item.enabled) c.onSurface else c.onSurfaceMuted,
                                            fontSize = 13.sp
                                        )
                                        if (item.wip) {
                                            Spacer(Modifier.width(8.dp))
                                            Text("WIP", color = c.warning, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                                        }
                                    }
                                },
                                onClick = { openMenu = null; if (item.enabled) item.onClick() }
                            )
                        }
                    }
                }
            }
        }
    }
}

// Property Bar
@Composable
fun PropertyBar(
    activeTool: ToolId, brush: BrushState, onBrushChange: (BrushState) -> Unit,
    canUndo: Boolean, canRedo: Boolean,
    onUndo: () -> Unit, onRedo: () -> Unit,
    onOpenColor: () -> Unit, onOpenLayers: () -> Unit, showLayersShortcut: Boolean
) {
    val c = LocalInkspireColors.current
    Row(
        Modifier.fillMaxWidth().height(Dimens.PropertyBarHeight).zIndex(2f).background(c.surfaceVar).padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(activeTool.label, color = c.onSurface, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.widthIn(min = 60.dp))
        StepperField(value = brush.size, onValueChange = { onBrushChange(brush.copy(size = it)) }, suffix = "px")
        StepperField(value = brush.opacity * 100f, onValueChange = { onBrushChange(brush.copy(opacity = it / 100f)) }, suffix = "%")
        ColorSwatchButton(color = brush.color, onClick = onOpenColor)
        Spacer(Modifier.weight(1f))
        IconButton(onClick = onUndo, enabled = canUndo) {
            Icon(Icons.AutoMirrored.Filled.Undo, "Undo", tint = if (canUndo) c.onSurface else c.onSurfaceMuted)
        }
        IconButton(onClick = onRedo, enabled = canRedo) {
            Icon(Icons.AutoMirrored.Filled.Redo, "Redo", tint = if (canRedo) c.onSurface else c.onSurfaceMuted)
        }
        if (showLayersShortcut) {
            IconButton(onClick = onOpenLayers) { Icon(Icons.Default.Layers, "Layers", tint = c.onSurfaceVar) }
        }
    }
}

// Canvas HUD + Host
@Composable
fun CanvasHud(
    zoom: Float, width: Int, height: Int, dpi: Int,
    autosaveStatus: AutosaveStatus, modifier: Modifier = Modifier
) {
    val c = LocalInkspireColors.current
    Row(
        modifier
            .background(c.surface.copy(alpha = 0.92f), RoundedCornerShape(8.dp))
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text("${(zoom * 100).toInt()}%", color = c.onSurfaceVar, fontSize = 11.sp, fontWeight = FontWeight.Medium)
        Text("•", color = c.onSurfaceMuted, fontSize = 11.sp)
        Text("${width}×${height} px @ ${dpi} dpi", color = c.onSurfaceVar, fontSize = 11.sp)
        AutosaveStatusPill(autosaveStatus)
    }
}

@Composable
fun CanvasHost(engine: EngineBundle, canvasWidth: Int, canvasHeight: Int, background: BackgroundSpec, modifier: Modifier = Modifier) {
    val c = LocalInkspireColors.current
    Box(
        modifier.fillMaxSize().clipToBounds().background(c.bg),
        contentAlignment = Alignment.Center
    ) {
        AndroidView(
            modifier = Modifier.fillMaxSize().clipToBounds(),
            factory = { context ->
                InkCanvasView(context, canvasWidth, canvasHeight).also { view ->
                    engine.attachCanvas?.invoke(view)
                }
            },
            update = { view ->
                // The document controller owns document resets; this update only
                // reattaches callbacks after AndroidView reuse.
                engine.attachCanvas?.invoke(view)
            }
        )
    }
}

private fun DrawScope.drawCheckerboard(x: Float, y: Float, w: Float, h: Float, cell: Float = 16f) {
    val light = Color(0xFF2A2F39)
    val dark = Color(0xFF1F232B)
    var cy = y
    var row = 0
    while (cy < y + h) {
        var cx = x
        var col = 0
        while (cx < x + w) {
            val colr = if ((row + col) % 2 == 0) light else dark
            val cw = minOf(cell, x + w - cx)
            val ch = minOf(cell, y + h - cy)
            drawRect(color = colr, topLeft = Offset(cx, cy), size = Size(cw, ch))
            cx += cell; col++
        }
        cy += cell; row++
    }
}

// Layers Panel
@Composable
fun LayersPanel(
    layers: List<LayerInfo>, selectedId: String?,
    onSelect: (String) -> Unit, onAdd: () -> Unit, onDuplicate: (String) -> Unit,
    onDelete: (String) -> Unit, onRename: (String) -> Unit,
    onToggleVisibility: (String, Boolean) -> Unit, onToggleLock: (String, Boolean) -> Unit,
    onOpacity: (String, Float) -> Unit, onBlendMode: (String, BlendModeId) -> Unit,
    modifier: Modifier = Modifier
) {
    val c = LocalInkspireColors.current
    val selected = layers.find { it.id == selectedId }

    Column(modifier.fillMaxHeight().zIndex(1f).background(c.surface)) {
        Row(
            Modifier.fillMaxWidth().height(44.dp).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text("Layers", color = c.onSurface, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            IconButton(onClick = onAdd) { Icon(Icons.Default.Add, "Add", tint = c.onSurfaceVar, modifier = Modifier.size(18.dp)) }
            IconButton(onClick = { selected?.let { onDuplicate(it.id) } }, enabled = selected != null) {
                Icon(Icons.Default.ContentCopy, "Duplicate", tint = c.onSurfaceVar, modifier = Modifier.size(18.dp))
            }
            IconButton(onClick = { selected?.let { onDelete(it.id) } }, enabled = selected != null && layers.size > 1) {
                Icon(Icons.Default.Delete, "Delete", tint = c.danger, modifier = Modifier.size(18.dp))
            }
        }
        HorizontalDivider(color = c.outline)

        LazyColumn(Modifier.weight(1f)) {
            items(layers.reversed()) { layer ->
                LayerRowItem(
                    layer, layer.id == selectedId,
                    onClick = { onSelect(layer.id) },
                    onToggleVisibility = { onToggleVisibility(layer.id, it) },
                    onToggleLock = { onToggleLock(layer.id, it) },
                    onRename = { onRename(layer.id) }
                )
            }
        }

        if (selected != null) {
            HorizontalDivider(color = c.outline)
            Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("OPACITY", color = c.onSurfaceMuted, fontSize = 10.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.sp)
                Slider(
                    value = selected.opacity, onValueChange = { onOpacity(selected.id, it) },
                    valueRange = 0f..1f,
                    colors = SliderDefaults.colors(thumbColor = c.accent, activeTrackColor = c.accent, inactiveTrackColor = c.outline)
                )
                Text("BLEND MODE", color = c.onSurfaceMuted, fontSize = 10.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.sp)
                var expanded by remember { mutableStateOf(false) }
                Box {
                    Row(
                        Modifier.fillMaxWidth()
                            .background(c.surfaceVar, RoundedCornerShape(8.dp))
                            .border(1.dp, c.outline, RoundedCornerShape(8.dp))
                            .clickable { expanded = true }
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(selected.blendMode.label, color = c.onSurface, fontSize = 12.sp, modifier = Modifier.weight(1f))
                        Icon(Icons.Default.ArrowDropDown, null, tint = c.onSurfaceVar)
                    }
                    DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
                        BlendModeId.entries.forEach { mode ->
                            DropdownMenuItem(
                                text = { Text(mode.label, color = c.onSurface) },
                                onClick = { onBlendMode(selected.id, mode); expanded = false }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LayerRowItem(
    layer: LayerInfo, isSelected: Boolean,
    onClick: () -> Unit, onToggleVisibility: (Boolean) -> Unit,
    onToggleLock: (Boolean) -> Unit, onRename: () -> Unit
) {
    val c = LocalInkspireColors.current
    Row(
        Modifier.fillMaxWidth()
            .background(if (isSelected) c.accent.copy(alpha = 0.12f) else Color.Transparent)
            .clickable { onClick() }
            .padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(36.dp).background(c.surfaceVar, RoundedCornerShape(6.dp)).border(1.dp, c.outline, RoundedCornerShape(6.dp)))
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                layer.name, color = c.onSurface, fontSize = 13.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                modifier = Modifier.clickable { onRename() }
            )
            Text(layer.blendMode.label + " • ${(layer.opacity * 100).toInt()}%", color = c.onSurfaceMuted, fontSize = 10.sp)
        }
        IconButton(onClick = { onToggleVisibility(!layer.visible) }, modifier = Modifier.size(32.dp)) {
            Icon(
                if (layer.visible) Icons.Default.Visibility else Icons.Default.VisibilityOff,
                "Toggle visibility",
                tint = if (layer.visible) c.onSurfaceVar else c.onSurfaceMuted,
                modifier = Modifier.size(16.dp)
            )
        }
        IconButton(onClick = { onToggleLock(!layer.locked) }, modifier = Modifier.size(32.dp)) {
            Icon(
                if (layer.locked) Icons.Default.Lock else Icons.Default.LockOpen,
                "Toggle lock",
                tint = if (layer.locked) c.warning else c.onSurfaceVar,
                modifier = Modifier.size(16.dp)
            )
        }
    }
}

// Color palette
val DefaultPalette = listOf(
    Color(0xFF000000), Color(0xFF3B3B3B), Color(0xFF7A7A7A), Color(0xFFB5B5B5), Color(0xFFFFFFFF),
    Color(0xFF7C5CFF), Color(0xFFDB2777), Color(0xFFEF4444), Color(0xFFF59E0B), Color(0xFF10B981),
    Color(0xFF06B6D4), Color(0xFF3B82F6), Color(0xFF8B5CF6), Color(0xFFEC4899), Color(0xFFA16207)
)

@Composable
fun ColorPaletteContent(current: Color, onPick: (Color) -> Unit) {
    val c = LocalInkspireColors.current
    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Color", color = c.onSurface, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        Box(
            Modifier.fillMaxWidth().height(60.dp)
                .background(current, RoundedCornerShape(10.dp))
                .border(1.dp, c.outline, RoundedCornerShape(10.dp))
        )
        Text("PALETTE", color = c.onSurfaceMuted, fontSize = 10.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.sp)
        DefaultPalette.chunked(5).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { color ->
                    Box(
                        Modifier.weight(1f).aspectRatio(1f)
                            .background(color, RoundedCornerShape(8.dp))
                            .border(2.dp, if (color == current) c.accent else c.outline, RoundedCornerShape(8.dp))
                            .clickable { onPick(color) }
                    )
                }
            }
        }
    }
}

// ============================================================================
// WORKSPACE SCREEN
// ============================================================================

private data class WorkspaceMenuActions(
    val onNew: () -> Unit, val onOpen: () -> Unit,
    val onSave: () -> Unit, val onSaveAs: () -> Unit, val onSaveCopy: () -> Unit,
    val onRevert: () -> Unit, val onClose: () -> Unit,
    val onImport: () -> Unit, val onExport: () -> Unit,
    val onUndo: () -> Unit, val onRedo: () -> Unit,
    val onFill: () -> Unit, val onClear: () -> Unit,
    val onRotate90: () -> Unit, val onFlipH: () -> Unit, val onFlipV: () -> Unit,
    val onToggleLeft: () -> Unit, val onToggleRight: () -> Unit, val onResetPanels: () -> Unit,
    val onLayerNew: () -> Unit, val onLayerDuplicate: () -> Unit, val onLayerDelete: () -> Unit,
    val notImplemented: () -> Unit
) {
    fun fileItems() = listOf(
        MenuItemModel("New…", onNew),
        MenuItemModel("Open…", onOpen),
        MenuItemModel.divider(),
        MenuItemModel("Save", onSave),
        MenuItemModel("Save As…", onSaveAs),
        MenuItemModel("Save a Copy…", onSaveCopy),
        MenuItemModel("Revert", onRevert),
        MenuItemModel("Close", onClose),
        MenuItemModel.divider(),
        MenuItemModel("Import…", onImport),
        MenuItemModel("Export…", onExport),
        MenuItemModel.divider(),
        MenuItemModel("Preferences", notImplemented),
        MenuItemModel("Shortcuts", notImplemented),
        MenuItemModel("Pen Pressure", notImplemented),
        MenuItemModel("Font Management", notImplemented)
    )
    fun editItems() = listOf(
        MenuItemModel("Undo", onUndo),
        MenuItemModel("Redo", onRedo),
        MenuItemModel.divider(),
        MenuItemModel("Fill Canvas", onFill),
        MenuItemModel("Clear Canvas", onClear),
        MenuItemModel.divider(),
        MenuItemModel("Rotate 90°", onRotate90),
        MenuItemModel("Flip Horizontal", onFlipH),
        MenuItemModel("Flip Vertical", onFlipV)
    )
    fun viewItems() = listOf(
        MenuItemModel("Toggle Left Tools", onToggleLeft),
        MenuItemModel("Toggle Right Panel", onToggleRight),
        MenuItemModel("Reset Panels", onResetPanels)
    )
    fun layerItems() = listOf(
        MenuItemModel("New Layer", onLayerNew),
        MenuItemModel("Duplicate Layer", onLayerDuplicate),
        MenuItemModel("Delete Layer", onLayerDelete)
    )
    fun selectItems() = listOf(
        MenuItemModel("Select All", notImplemented, wip = true),
        MenuItemModel("Deselect", notImplemented, wip = true),
        MenuItemModel.divider(),
        MenuItemModel("Rectangular", notImplemented, wip = true),
        MenuItemModel("Lasso", notImplemented, wip = true)
    )
    fun filterItems() = listOf(
        MenuItemModel("Gaussian Blur", notImplemented, wip = true),
        MenuItemModel("Brightness/Contrast", notImplemented, wip = true),
        MenuItemModel("Hue/Saturation", notImplemented, wip = true)
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WorkspaceScreen(engine: EngineBundle, onExit: () -> Unit) {
    val c = LocalInkspireColors.current
    val layers by engine.layers.layers.collectAsState()
    val selectedId by engine.layers.selectedLayerId.collectAsState()
    val doc by engine.document.current.collectAsState()
    val autosaveStatus by engine.autosave.status.collectAsState()
    val canUndo by engine.history.canUndo.collectAsState()
    val canRedo by engine.history.canRedo.collectAsState()
    val recoverable by engine.autosave.recoverable.collectAsState()
    var showRecovery by remember { mutableStateOf(false) }
    var recoveryPromptHandled by remember { mutableStateOf(false) }

    LaunchedEffect(recoverable) {
        if (recoverable.isNotEmpty() && !recoveryPromptHandled) showRecovery = true
    }

    var showNewDocumentDialog by remember { mutableStateOf(false) }
    var ui by remember { mutableStateOf(WorkspaceUiState()) }

    LaunchedEffect(ui.brush) { engine.drawing.setBrush(ui.brush) }
    LaunchedEffect(ui.activeTool) { engine.drawing.setTool(ui.activeTool) }

    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    fun toast(msg: String) { scope.launch { snackbar.showSnackbar(msg) } }
    fun notImplemented() { toast("Not yet available") }

    val openImage = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            val result = engine.document.open(uri.toString())
            toast(result.exceptionOrNull()?.message ?: "Document opened")
        }
    }
    val importLayer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            val result = engine.io.importAsLayer(uri.toString())
            toast(result.exceptionOrNull()?.message ?: "Image imported as layer")
        }
    }
    val saveInk = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) scope.launch {
            val result = engine.document.saveAs(uri.toString())
            toast(result.exceptionOrNull()?.message ?: "Inkspire project saved")
        }
    }
    val saveCopyInk = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) scope.launch {
            val result = engine.document.saveCopy(uri.toString())
            toast(result.exceptionOrNull()?.message ?: "Project copy exported")
        }
    }
    val exportPng = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/png")) { uri ->
        if (uri != null) scope.launch {
            val result = engine.io.exportFullImage(ExportFormat.Png, uri.toString(), true, 100)
            toast(result.exceptionOrNull()?.message ?: "PNG exported")
        }
    }

    val menuActions = remember {
        WorkspaceMenuActions(
            onNew = { showNewDocumentDialog = true },
            onOpen = { openImage.launch(arrayOf("image/*", "application/zip", "application/octet-stream")) },
            onSave = {
                if (engine.document.hasExternalSaveTarget()) {
                    scope.launch {
                        val result = engine.document.save()
                        toast(result.exceptionOrNull()?.message ?: "Project saved")
                    }
                } else {
                    saveInk.launch((doc?.name ?: "Inkspire") + ".ink")
                }
            },
            onSaveAs = { saveInk.launch("Inkspire.ink") },
            onSaveCopy = { saveCopyInk.launch("Inkspire copy.ink") },
            onRevert = {
                scope.launch {
                    val result = engine.document.revert()
                    toast(result.exceptionOrNull()?.message ?: "Reverted to saved project")
                }
            },
            onClose = { engine.autosave.flushNow(); onExit() },
            onImport = { importLayer.launch(arrayOf("image/*")) }, onExport = { exportPng.launch("Inkspire.png") },
            onUndo = { engine.history.undo() }, onRedo = { engine.history.redo() },
            onFill = { engine.drawing.fillCanvas(ui.brush.color); toast("Fill applied") },
            onClear = { engine.drawing.clearCanvas(); toast("Canvas cleared") },
            onRotate90 = { engine.drawing.rotate90(); toast("Rotated 90°") },
            onFlipH = { engine.drawing.flipHorizontal() }, onFlipV = { engine.drawing.flipVertical() },
            onToggleLeft = { ui = ui.copy(showLeftTools = !ui.showLeftTools) },
            onToggleRight = { ui = ui.copy(showRightPanel = !ui.showRightPanel) },
            onResetPanels = { ui = ui.copy(showLeftTools = true, showRightPanel = true) },
            onLayerNew = { engine.layers.add(); engine.autosave.scheduleAutosave() },
            onLayerDuplicate = { selectedId?.let { engine.layers.duplicate(it) } },
            onLayerDelete = { selectedId?.let { engine.layers.delete(it) } },
            notImplemented = ::notImplemented
        )
    }

    Box(Modifier.fillMaxSize()) {
        WorkspaceResponsive { layoutMode ->
            Column(Modifier.fillMaxSize().background(c.bg)) {
                MenuBar(
                    fileItems = menuActions.fileItems(), editItems = menuActions.editItems(),
                    viewItems = menuActions.viewItems(), layerItems = menuActions.layerItems(),
                    selectItems = menuActions.selectItems(), filterItems = menuActions.filterItems()
                )
                HorizontalDivider(color = c.outline)
                PropertyBar(
                    activeTool = ui.activeTool, brush = ui.brush,
                    onBrushChange = { ui = ui.copy(brush = it) },
                    canUndo = canUndo, canRedo = canRedo,
                    onUndo = { engine.history.undo() }, onRedo = { engine.history.redo() },
                    onOpenColor = { ui = ui.copy(showColorSheet = true) },
                    onOpenLayers = { ui = ui.copy(showLayersSheet = true) },
                    showLayersShortcut = layoutMode == WorkspaceLayoutMode.Compact
                )
                HorizontalDivider(color = c.outline)

                Row(Modifier.weight(1f)) {
                    if (layoutMode == WorkspaceLayoutMode.Wide && ui.showLeftTools) {
                        ToolRail(ui.activeTool) { ui = ui.copy(activeTool = it) }
                        Box(Modifier.width(1.dp).fillMaxHeight().background(c.outline))
                    }

                    Box(Modifier.weight(1f)) {
                        CanvasHost(
                            engine = engine,
                            canvasWidth = doc?.width ?: 2000,
                            canvasHeight = doc?.height ?: 2000,
                            background = doc?.background ?: BackgroundSpec.White
                        )
                        CanvasHud(
                            zoom = 1f,
                            width = doc?.width ?: 2000,
                            height = doc?.height ?: 2000,
                            dpi = doc?.dpi ?: 300,
                            autosaveStatus = autosaveStatus,
                            modifier = Modifier.align(Alignment.BottomStart).padding(12.dp)
                        )
                    }

                    if (layoutMode == WorkspaceLayoutMode.Wide && ui.showRightPanel) {
                        Box(Modifier.width(1.dp).fillMaxHeight().background(c.outline))
                        LayersPanel(
                            layers = layers, selectedId = selectedId,
                            onSelect = { engine.layers.select(it) },
                            onAdd = { engine.layers.add() },
                            onDuplicate = { engine.layers.duplicate(it) },
                            onDelete = { engine.layers.delete(it) },
                            onRename = { notImplemented() },
                            onToggleVisibility = { id, v -> engine.layers.setVisibility(id, v) },
                            onToggleLock = { id, v -> engine.layers.setLocked(id, v) },
                            onOpacity = { id, v -> engine.layers.setOpacity(id, v) },
                            onBlendMode = { id, m -> engine.layers.setBlendMode(id, m) },
                            modifier = Modifier.width(Dimens.RightPanelWidth)
                        )
                    }
                }

                if (layoutMode == WorkspaceLayoutMode.Compact) {
                    HorizontalDivider(color = c.outline)
                    ToolStrip(ui.activeTool) { ui = ui.copy(activeTool = it) }
                }
            }
        }

        if (ui.showLayersSheet) {
            ModalBottomSheet(
                onDismissRequest = { ui = ui.copy(showLayersSheet = false) },
                containerColor = c.surface
            ) {
                LayersPanel(
                    layers = layers, selectedId = selectedId,
                    onSelect = { engine.layers.select(it) },
                    onAdd = { engine.layers.add() },
                    onDuplicate = { engine.layers.duplicate(it) },
                    onDelete = { engine.layers.delete(it) },
                    onRename = { notImplemented() },
                    onToggleVisibility = { id, v -> engine.layers.setVisibility(id, v) },
                    onToggleLock = { id, v -> engine.layers.setLocked(id, v) },
                    onOpacity = { id, v -> engine.layers.setOpacity(id, v) },
                    onBlendMode = { id, m -> engine.layers.setBlendMode(id, m) },
                    modifier = Modifier.fillMaxHeight(0.7f)
                )
            }
        }

        if (ui.showColorSheet) {
            ModalBottomSheet(
                onDismissRequest = { ui = ui.copy(showColorSheet = false) },
                containerColor = c.surface
            ) {
                ColorPaletteContent(ui.brush.color) { ui = ui.copy(brush = ui.brush.copy(color = it)) }
            }
        }

        if (showNewDocumentDialog) {
            NewDocumentDialog(
                onDismiss = { showNewDocumentDialog = false },
                onCreate = { info ->
                    scope.launch {
                        val result = runCatching { engine.document.createNew(info) }
                        toast(result.exceptionOrNull()?.message ?: "New document created")
                        if (result.isSuccess) showNewDocumentDialog = false
                    }
                }
            )
        }

        if (showRecovery && recoverable.isNotEmpty()) {
            AlertDialog(
                onDismissRequest = {
                    showRecovery = false
                    recoveryPromptHandled = true
                },
                title = { Text("Previous Inkspire documents", color = c.onSurface) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("A previous working copy is available. You can reopen it or remove it.", color = c.onSurfaceVar)
                        recoverable.take(5).forEach { entry ->
                            Row(
                                Modifier.fillMaxWidth().background(c.surfaceVar, RoundedCornerShape(8.dp)).padding(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(entry.name, color = c.onSurface, fontWeight = FontWeight.Medium)
                                    Text("${entry.width} × ${entry.height}", color = c.onSurfaceMuted, fontSize = 11.sp)
                                }
                                TextButton(onClick = {
                                    scope.launch {
                                        val result = engine.autosave.recover(entry.id)
                                        toast(result.exceptionOrNull()?.message ?: "Document reopened")
                                        if (result.isSuccess) {
                                            showRecovery = false
                                            recoveryPromptHandled = true
                                        }
                                    }
                                }) { Text("Open", color = c.accent) }
                                TextButton(onClick = {
                                    scope.launch {
                                        engine.autosave.discard(entry.id)
                                        engine.autosave.refreshRecoverable()
                                    }
                                }) { Text("Delete", color = c.danger) }
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        showRecovery = false
                        recoveryPromptHandled = true
                    }) { Text("Later", color = c.accent) }
                },
                containerColor = c.surface
            )
        }

        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
            SnackbarHost(snackbar)
        }
    }
}

// ============================================================================
// DIALOGS
// ============================================================================

data class DocPreset(val label: String, val w: Int, val h: Int, val dpi: Int)

val DocPresets = listOf(
    DocPreset("Square 2K", 2000, 2000, 300),
    DocPreset("A4 300 DPI", 2480, 3508, 300),
    DocPreset("Letter 300 DPI", 2550, 3300, 300),
    DocPreset("1080p", 1920, 1080, 72),
    DocPreset("Tab P12 @ 300", 2048, 3000, 300),
    DocPreset("HD 300", 3508, 2480, 300)
)

@Composable
fun NewDocumentDialog(onDismiss: () -> Unit, onCreate: (DocumentInfo) -> Unit) {
    val c = LocalInkspireColors.current
    var name by remember { mutableStateOf("Untitled") }
    var width by remember { mutableStateOf("2000") }
    var height by remember { mutableStateOf("2000") }
    var dpi by remember { mutableStateOf("300") }
    var unit by remember { mutableStateOf("px") }
    var background by remember { mutableStateOf<BackgroundSpec>(BackgroundSpec.White) }

    val wInt = width.toIntOrNull() ?: 0
    val hInt = height.toIntOrNull() ?: 0
    val dpiInt = dpi.toIntOrNull() ?: 0

    val dimensionOk = wInt in 1..100_000 && hInt in 1..100_000
    val dpiOk = dpiInt in 1..9_600
    val pixelBudget = wInt.toLong() * hInt.toLong()
    val budgetOk = pixelBudget in 1..40_000_000L
    val nameOk = name.isNotBlank() && name.length <= 256
    val valid = dimensionOk && dpiOk && budgetOk && nameOk

    val error = when {
        !nameOk -> "Name must be 1–256 characters"
        !dimensionOk -> "Width/Height must be 1–100,000 px"
        !dpiOk -> "DPI must be 1–9,600"
        !budgetOk -> "Canvas exceeds 40M-pixel budget"
        else -> null
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Card(
            Modifier.fillMaxWidth(0.94f).fillMaxHeight(0.9f),
            colors = CardDefaults.cardColors(containerColor = c.surface)
        ) {
            Column(Modifier.fillMaxSize().padding(20.dp).verticalScroll(rememberScrollState())) {
                Text("New Document", color = c.onSurface, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(16.dp))

                OutlinedTextField(
                    value = name, onValueChange = { name = it }, label = { Text("Name") },
                    singleLine = true, modifier = Modifier.fillMaxWidth(),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = c.accent, unfocusedBorderColor = c.outline,
                        focusedTextColor = c.onSurface, unfocusedTextColor = c.onSurface,
                        focusedLabelColor = c.accent, unfocusedLabelColor = c.onSurfaceVar
                    )
                )
                Spacer(Modifier.height(12.dp))

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        width, { width = it.filter { ch -> ch.isDigit() } }, label = { Text("Width") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f), singleLine = true,
                        colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = c.accent, unfocusedBorderColor = c.outline)
                    )
                    OutlinedTextField(
                        height, { height = it.filter { ch -> ch.isDigit() } }, label = { Text("Height") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f), singleLine = true,
                        colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = c.accent, unfocusedBorderColor = c.outline)
                    )
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        dpi, { dpi = it.filter { ch -> ch.isDigit() } }, label = { Text("DPI") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f), singleLine = true,
                        colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = c.accent, unfocusedBorderColor = c.outline)
                    )
                    Column(Modifier.weight(1f)) {
                        Text("UNIT", color = c.onSurfaceMuted, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            listOf("px", "in", "cm", "mm").forEach { u ->
                                Box(
                                    Modifier.weight(1f)
                                        .background(if (unit == u) c.accent else c.surfaceVar, RoundedCornerShape(6.dp))
                                        .border(1.dp, c.outline, RoundedCornerShape(6.dp))
                                        .clickable { unit = u }
                                        .padding(vertical = 10.dp),
                                    contentAlignment = Alignment.Center
                                ) { Text(u, color = if (unit == u) c.onAccent else c.onSurfaceVar, fontSize = 11.sp) }
                            }
                        }
                    }
                }

                Spacer(Modifier.height(16.dp))
                Text("BACKGROUND", color = c.onSurfaceMuted, fontSize = 10.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.sp)
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    BgChip("White", Color.White, background is BackgroundSpec.White) { background = BackgroundSpec.White }
                    BgChip("Transparent", Color.Transparent, background is BackgroundSpec.Transparent) { background = BackgroundSpec.Transparent }
                }

                Spacer(Modifier.height(16.dp))
                Text("PRESETS", color = c.onSurfaceMuted, fontSize = 10.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.sp)
                Spacer(Modifier.height(6.dp))
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    DocPresets.chunked(2).forEach { pair ->
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            pair.forEach { p ->
                                Box(
                                    Modifier.weight(1f)
                                        .background(c.surfaceVar, RoundedCornerShape(8.dp))
                                        .border(1.dp, c.outline, RoundedCornerShape(8.dp))
                                        .clickable {
                                            width = p.w.toString(); height = p.h.toString(); dpi = p.dpi.toString()
                                        }
                                        .padding(8.dp)
                                ) {
                                    Column {
                                        Text(p.label, color = c.onSurface, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                                        Text("${p.w}×${p.h} · ${p.dpi} dpi", color = c.onSurfaceMuted, fontSize = 10.sp)
                                    }
                                }
                            }
                        }
                    }
                }

                if (error != null) {
                    Spacer(Modifier.height(12.dp))
                    Text(error, color = c.danger, fontSize = 11.sp)
                }

                Spacer(Modifier.height(20.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = onDismiss, modifier = Modifier.weight(1f)) {
                        Text("Cancel", color = c.onSurfaceVar)
                    }
                    Button(
                        onClick = { onCreate(DocumentInfo(name.ifBlank { "Untitled" }, wInt, hInt, unit, dpiInt, background)) },
                        enabled = valid,
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(containerColor = c.accent, disabledContainerColor = c.surfaceVar)
                    ) { Text("Create", color = c.onAccent) }
                }
            }
        }
    }
}

@Composable
private fun BgChip(label: String, swatch: Color, selected: Boolean, onClick: () -> Unit) {
    val c = LocalInkspireColors.current
    Row(
        Modifier
            .background(if (selected) c.accent.copy(alpha = 0.2f) else c.surfaceVar, RoundedCornerShape(8.dp))
            .border(1.dp, if (selected) c.accent else c.outline, RoundedCornerShape(8.dp))
            .clickable { onClick() }
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(16.dp).background(swatch, RoundedCornerShape(4.dp)).border(1.dp, c.outline, RoundedCornerShape(4.dp)))
        Spacer(Modifier.width(6.dp))
        Text(label, color = if (selected) c.accent else c.onSurfaceVar, fontSize = 12.sp)
    }
}

@Composable
fun PreferencesDialog(
    onDismiss: () -> Unit,
    onOpenShortcuts: () -> Unit, onOpenPenPressure: () -> Unit,
    onOpenFonts: () -> Unit, onOpenAbout: () -> Unit
) {
    val c = LocalInkspireColors.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Preferences", color = c.onSurface) },
        text = {
            Column {
                PrefRow("Shortcuts", onOpenShortcuts)
                PrefRow("Pen Pressure", onOpenPenPressure)
                PrefRow("Font Management", onOpenFonts)
                PrefRow("About Inkspire", onOpenAbout)
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close", color = c.accent) } },
        containerColor = c.surface
    )
}

@Composable
private fun PrefRow(label: String, onClick: () -> Unit) {
    val c = LocalInkspireColors.current
    Text(label, color = c.onSurface, modifier = Modifier.fillMaxWidth().clickable { onClick() }.padding(vertical = 12.dp))
    HorizontalDivider(color = c.outline)
}

// ============================================================================
// MAIN ACTIVITY
// ============================================================================

class MainActivity : ComponentActivity() {
    private var engineBundle: EngineBundle? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        Sentinel.recordEvent("activity_created")
        val engine: EngineBundle = RasterEngineBundle(this).bundle
        engineBundle = engine
        setContent {
            InkspireTheme(darkTheme = true) {
                Box(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
                    InkspireNavHost(engine = remember { engine })
                }
            }
        }
    }

    override fun onStop() {
        Sentinel.recordEvent("activity_stopped")
        engineBundle?.autosave?.flushNow()
        super.onStop()
    }

    override fun onDestroy() {
        if (isFinishing) Sentinel.markCleanExit()
        super.onDestroy()
    }
}
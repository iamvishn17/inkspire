package com.inkspire.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas as NativeCanvas
import android.graphics.Paint
import android.graphics.Path
import android.view.MotionEvent
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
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
    var hasAccount by remember { mutableStateOf(prefs.getBoolean("account_created", false)) }
    var screen by remember { mutableStateOf(if (hasAccount) "home" else "account") }
    var accountId by remember { mutableStateOf(prefs.getString("account_id", "") ?: "") }
    var projectName by remember { mutableStateOf("Untitled") }
    var showCreate by remember { mutableStateOf(false) }
    var recent by remember { mutableStateOf(prefs.getStringSet("recent_projects", emptySet())?.toList() ?: emptyList()) }

    MaterialTheme(colorScheme = darkColorScheme(
        primary = Accent, background = AppBg, surface = Panel,
        onBackground = TextMain, onSurface = TextMain
    )) {
        Surface(Modifier.fillMaxSize(), color = AppBg) {
            when (screen) {
                "account" -> AccountScreen(
                    onCreate = { id, password ->
                        prefs.edit()
                            .putBoolean("account_created", true)
                            .putString("account_id", id)
                            .putString("password_hash", sha256(password))
                            .apply()
                        accountId = id
                        hasAccount = true
                        screen = "home"
                    }
                )
                "home" -> HomeScreen(
                    accountId = accountId,
                    recent = recent,
                    onCreate = { showCreate = true },
                    onOpen = { name -> projectName = name; screen = "workspace" }
                )
                else -> WorkspaceScreen(
                    name = projectName,
                    onBack = { screen = "home" },
                    onSave = { bitmap ->
                        val safe = projectName.replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { "Artwork" }
                        val file = File(context.filesDir, "$safe.png")
                        FileOutputStream(file).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                        recent = (listOf(projectName) + recent.filterNot { it == projectName }).take(12)
                        prefs.edit().putStringSet("recent_projects", recent.toSet()).apply()
                    }
                )
            }
            if (showCreate) {
                NewDocumentDialog(
                    onDismiss = { showCreate = false },
                    onCreate = { name, width, height, dpi ->
                        projectName = name.ifBlank { "Untitled" }
                        prefs.edit().putInt("last_width", width).putInt("last_height", height).putInt("last_dpi", dpi).apply()
                        showCreate = false
                        screen = "workspace"
                    }
                )
            }
        }
    }
}

private fun sha256(value: String): String =
    MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString("") { "%02x".format(it) }

@Composable
private fun AccountScreen(onCreate: (String, String) -> Unit) {
    var id by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    Column(
        Modifier.fillMaxSize().background(AppBg).padding(28.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text("INKSPIRE", color = TextMain, fontSize = 34.sp, fontWeight = FontWeight.Bold, letterSpacing = 5.sp)
        Text("PROFESSIONAL DIGITAL ART", color = TextMuted, fontSize = 11.sp, letterSpacing = 2.sp)
        Spacer(Modifier.height(36.dp))
        Text("Create your account", color = TextMain, fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(18.dp))
        DarkField(id, { id = it }, "Account ID")
        Spacer(Modifier.height(10.dp))
        DarkField(password, { password = it }, "Password")
        Spacer(Modifier.height(18.dp))
        Button(
            onClick = { onCreate(id.trim(), password) },
            enabled = id.trim().length >= 3 && password.length >= 6,
            modifier = Modifier.fillMaxWidth().height(50.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Color(0xFF17151D))
        ) { Text("Create account", fontWeight = FontWeight.Bold) }
        Spacer(Modifier.height(10.dp))
        Text("Developer build • Local profile only", color = TextMuted, fontSize = 11.sp)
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
        Text("INKSPIRE • VERSION 0.0.1 DEV", color = TextMuted, fontSize = 10.sp, letterSpacing = 1.sp)
    }
}

@Composable
private fun NewDocumentDialog(onDismiss: () -> Unit, onCreate: (String, Int, Int, Int) -> Unit) {
    var name by remember { mutableStateOf("Untitled") }
    var width by remember { mutableStateOf("3000") }
    var height by remember { mutableStateOf("3000") }
    var dpi by remember { mutableStateOf("300") }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Panel,
        title = { Text("New document", color = TextMain) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
                DarkField(name, { name = it }, "File name")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Column(Modifier.weight(1f)) { Text("Width (px)", color = TextMuted, fontSize = 11.sp); DarkField(width, { width = it }, "3000") }
                    Column(Modifier.weight(1f)) { Text("Height (px)", color = TextMuted, fontSize = 11.sp); DarkField(height, { height = it }, "3000") }
                }
                Text("Resolution (DPI)", color = TextMuted, fontSize = 11.sp)
                DarkField(dpi, { dpi = it }, "300")
                Text("Canvas: transparent • Format: Inkspire working document (development)", color = TextMuted, fontSize = 10.sp)
            }
        },
        confirmButton = {
            TextButton(onClick = {
                onCreate(name, width.toIntOrNull()?.coerceIn(64, 8192) ?: 3000,
                    height.toIntOrNull()?.coerceIn(64, 8192) ?: 3000, dpi.toIntOrNull()?.coerceIn(72, 1200) ?: 300)
            }) { Text("Create", color = Accent) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel", color = TextMuted) } }
    )
}

@Composable
private fun WorkspaceScreen(name: String, onBack: () -> Unit, onSave: (Bitmap) -> Unit) {
    var selectedTool by remember { mutableStateOf("Pen") }
    var selectedColor by remember { mutableStateOf(android.graphics.Color.BLACK) }
    var brushSize by remember { mutableFloatStateOf(7f) }
    var layerCount by remember { mutableIntStateOf(1) }
    var layerName by remember { mutableStateOf("Layer 1") }
    var surface by remember { mutableStateOf<InkCanvasView?>(null) }
    val tools = listOf("Pen", "Pencil", "Brush", "Eraser")
    Column(Modifier.fillMaxSize().background(AppBg)) {
        Row(Modifier.fillMaxWidth().background(Panel).padding(horizontal = 10.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("INKSPIRE", color = TextMain, fontWeight = FontWeight.Bold, letterSpacing = 1.5.sp)
            Spacer(Modifier.width(18.dp))
            listOf("File", "Edit", "View", "Layer", "Select", "Filter").forEach {
                Text(it, color = TextMuted, fontSize = 11.sp, modifier = Modifier.clickable {
                    if (it == "File") surface?.let { view -> onSave(view.snapshot()) }
                    if (it == "Edit") surface?.undo()
                }.padding(horizontal = 5.dp, vertical = 8.dp))
            }
            Spacer(Modifier.weight(1f))
            Icon(Icons.Default.Save, "Save PNG", tint = Accent, modifier = Modifier.clickable { surface?.let { view -> onSave(view.snapshot()) } }.size(22.dp))
            Spacer(Modifier.width(10.dp))
            Text("Home", color = TextMuted, fontSize = 11.sp, modifier = Modifier.clickable(onClick = onBack))
        }
        Row(Modifier.fillMaxWidth().background(Panel2).padding(7.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.Undo, "Undo", tint = TextMain, modifier = Modifier.clickable { surface?.undo() }.size(21.dp))
            Spacer(Modifier.width(12.dp))
            Icon(Icons.Default.Redo, "Redo", tint = TextMain, modifier = Modifier.size(21.dp))
            Spacer(Modifier.width(18.dp))
            Text(name, color = TextMain, fontSize = 12.sp)
            Spacer(Modifier.weight(1f))
            Text("100%", color = TextMuted, fontSize = 11.sp)
        }
        Row(Modifier.weight(1f).fillMaxWidth()) {
            Column(Modifier.width(58.dp).fillMaxHeight().background(Panel).padding(vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                tools.forEach { tool ->
                    Box(Modifier.fillMaxWidth().padding(3.dp).background(if (selectedTool == tool) Panel2 else Color.Transparent, RoundedCornerShape(7.dp)).clickable { selectedTool = tool }.padding(vertical = 12.dp), contentAlignment = Alignment.Center) {
                        Icon(if (tool == "Pen") Icons.Default.Edit else Icons.Default.Brush, tool, tint = if (selectedTool == tool) Accent else TextMain)
                    }
                }
                Icon(Icons.Default.Palette, "Color", tint = Accent, modifier = Modifier.padding(top = 12.dp))
                listOf(android.graphics.Color.BLACK, android.graphics.Color.WHITE, android.graphics.Color.RED, android.graphics.Color.BLUE).forEach { c ->
                    Box(Modifier.padding(5.dp).size(23.dp).background(Color(c), CircleShape).clickable { selectedColor = c })
                }
            }
            Box(Modifier.weight(1f).fillMaxHeight().background(Color(0xFF17181A)).padding(10.dp), contentAlignment = Alignment.Center) {
                AndroidView(
                    factory = { ctx -> InkCanvasView(ctx).also { surface = it; it.setBrush(selectedColor, brushSize, selectedTool == "Eraser") } },
                    modifier = Modifier.fillMaxSize()
                , update = { it.setBrush(selectedColor, brushSize, selectedTool == "Eraser") })
            }
            Column(Modifier.width(176.dp).fillMaxHeight().background(Panel).padding(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Layers, null, tint = Accent, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(7.dp))
                    Text("Layers", color = TextMain, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.weight(1f))
                    Icon(Icons.Default.Add, "Add layer", tint = Accent, modifier = Modifier.clickable { layerCount++; layerName = "Layer $layerCount" })
                }
                Spacer(Modifier.height(12.dp))
                repeat(layerCount) { index ->
                    Row(Modifier.fillMaxWidth().background(if (index == layerCount - 1) Panel2 else Color.Transparent, RoundedCornerShape(6.dp)).padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Image, null, tint = TextMuted, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(if (index == layerCount - 1) layerName else "Layer ${index + 1}", color = TextMain, fontSize = 11.sp)
                    }
                }
                Spacer(Modifier.height(18.dp))
                Text("Brush size", color = TextMuted, fontSize = 11.sp)
                Slider(value = brushSize, onValueChange = { brushSize = it; surface?.setBrush(selectedColor, it, selectedTool == "Eraser") }, valueRange = 1f..50f)
                Text("Opacity 100%", color = TextMuted, fontSize = 11.sp)
                Spacer(Modifier.height(12.dp))
                Text("Blend mode", color = TextMuted, fontSize = 11.sp)
                Text("Normal", color = TextMain, fontSize = 12.sp)
                Text("Layer properties (dev)", color = TextMuted, fontSize = 10.sp, modifier = Modifier.padding(top = 12.dp))
            }
        }
    }
}

private class InkCanvasView(context: Context) : View(context) {
    private val bitmap = Bitmap.createBitmap(2048, 2048, Bitmap.Config.ARGB_8888)
    private val canvas = NativeCanvas(bitmap)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val path = Path()
    private val undoStack = ArrayDeque<Bitmap>()
    private var color = android.graphics.Color.BLACK
    private var size = 7f
    private var eraser = false

    fun setBrush(c: Int, s: Float, e: Boolean) { color = c; size = s; eraser = e; invalidate() }\n    fun snapshot(): Bitmap = bitmap.copy(Bitmap.Config.ARGB_8888, false)
    fun undo() {
        if (undoStack.isNotEmpty()) {
            val previous = undoStack.removeLast()
            canvas.drawColor(android.graphics.Color.TRANSPARENT, android.graphics.PorterDuff.Mode.CLEAR)
            canvas.drawBitmap(previous, 0f, 0f, null)
            invalidate()
        }
    }
    override fun onDraw(target: NativeCanvas) {
        super.onDraw(target)
        target.drawColor(android.graphics.Color.WHITE)
        val scale = minOf(width / 2048f, height / 2048f)
        val left = (width - 2048f * scale) / 2f
        val top = (height - 2048f * scale) / 2f
        target.save()
        target.translate(left, top)
        target.scale(scale, scale)
        target.drawBitmap(bitmap, 0f, 0f, null)
        target.restore()
    }
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val scale = minOf(width / 2048f, height / 2048f)
        if (scale <= 0f) return true
        val x = (event.x - (width - 2048f * scale) / 2f) / scale
        val y = (event.y - (height - 2048f * scale) / 2f) / scale
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (event.getToolType(0) == MotionEvent.TOOL_TYPE_STYLUS || event.getToolType(0) == MotionEvent.TOOL_TYPE_FINGER) {
                    undoStack.addLast(bitmap.copy(Bitmap.Config.ARGB_8888, false))
                    while (undoStack.size > 20) undoStack.removeFirst().recycle()
                    paint.color = if (eraser) android.graphics.Color.WHITE else color
                    path.reset()
                    path.moveTo(x, y)
                    paint.strokeWidth = size * max(0.15f, event.pressure)
                    parent?.requestDisallowInterceptTouchEvent(true)
                    invalidate()
                }
            }
            MotionEvent.ACTION_MOVE -> {
                val pressure = max(0.15f, event.pressure)
                paint.strokeWidth = size * pressure
                path.lineTo(x, y)
                canvas.drawPath(path, paint)
                path.reset()
                path.moveTo(x, y)
                invalidate()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> parent?.requestDisallowInterceptTouchEvent(false)
        }
        return true
    }
}

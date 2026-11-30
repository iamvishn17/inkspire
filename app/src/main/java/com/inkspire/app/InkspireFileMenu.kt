package com.inkspire.app

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private data class RecentFile(val uri: String, val label: String)

@Composable
internal fun InkspireFileMenu(
    documentName: String,
    onNew: () -> Unit,
    onClose: () -> Unit,
    onOpen: (Uri) -> Unit,
    onSave: () -> Unit,
    onSaveAs: (Uri) -> Unit,
    onSaveDuplicate: (Uri) -> Unit,
    onRevert: () -> Unit,
    onExport: (Uri, String) -> Unit,
    onImport: (Uri, Boolean) -> Unit,
    onPreferences: () -> Unit,
    onShortcuts: () -> Unit,
    onPenPressure: () -> Unit,
    onManageFonts: () -> Unit
) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("inkspire_file_menu", Context.MODE_PRIVATE) }
    var expanded by remember { mutableStateOf(false) }
    var submenu by remember { mutableStateOf("") }
    var importMode by remember { mutableStateOf<Boolean?>(null) }
    var pendingImport by remember { mutableStateOf<Uri?>(null) }
    var showFontManager by remember { mutableStateOf(false) }
    var fontUris by remember { mutableStateOf(prefs.getStringSet("font_uris", emptySet())?.toList() ?: emptyList()) }
    var recent by remember { mutableStateOf(readRecent(prefs)) }
    val focusRequester = remember { FocusRequester() }

    val openLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching { context.contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }.onFailure { runCatching { context.contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) } }
            rememberRecent(prefs, uri, displayName(context, uri))
            recent = readRecent(prefs)
            onOpen(uri)
        }
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching { context.contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            val mode = importMode
            importMode = null
            if (mode == null) pendingImport = uri else onImport(uri, mode)
        }
    }
    val galleryLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) { val mode = importMode; importMode = null; if (mode == null) pendingImport = uri else onImport(uri, mode) }
    }
    var createPurpose by remember { mutableStateOf("") }
    val createLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/vnd.inkspire.document")) { uri ->
        if (uri != null) {
            when (createPurpose) {
                "save" -> onSaveAs(uri)
                "duplicate" -> onSaveDuplicate(uri)
            }
        }
        createPurpose = ""
    }
    var exportMime by remember { mutableStateOf("") }
    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) onExport(uri, exportMime)
        exportMime = ""
    }
    val fontLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching { context.contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            val fonts = (prefs.getStringSet("font_uris", emptySet()) ?: emptySet()).toMutableSet()
            fonts.add(uri.toString())
            prefs.edit().putStringSet("font_uris", fonts).apply()
            fontUris = fonts.toList()
        }
    }

    Box(Modifier.focusRequester(focusRequester).focusable().onPreviewKeyEvent { event ->
        if (event.type == KeyEventType.KeyDown && event.isCtrlPressed) {
            when (event.key) {
                Key.S -> { onSave(); true }
                Key.O -> { openLauncher.launch(arrayOf("*/*")); true }
                Key.N -> { onNew(); true }
                Key.W -> { onClose(); true }
                else -> false
            }
        } else false
    }) {
        Text(
            "File",
            color = if (expanded) Color(0xFFB6A0FF) else Color(0xFFE8E8EA),
            fontSize = 13.sp,
            fontWeight = if (expanded) FontWeight.SemiBold else FontWeight.Normal,
            modifier = Modifier.clickable { focusRequester.requestFocus(); expanded = true; submenu = "" }.padding(horizontal = 10.dp, vertical = 15.dp)
        )
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false; submenu = "" },
            modifier = Modifier.width(260.dp).background(Color(0xFF2A2C30))
        ) {
            FileMenuItem("New…", "Ctrl+N") { expanded = false; onNew() }
            FileMenuItem("Open…", "Ctrl+O") { expanded = false; openLauncher.launch(arrayOf("*/*")) }
            Box {
                DropdownMenuItem(
                    text = { Text("Recent", color = Color(0xFFE8E8EA), fontSize = 13.sp) },
                    trailingIcon = { Text("›", color = Color(0xFF9A9DA3)) },
                    onClick = { submenu = if (submenu == "recent") "" else "recent" }
                )
                DropdownMenu(
                    expanded = submenu == "recent",
                    onDismissRequest = { submenu = "" },
                    modifier = Modifier.width(280.dp).background(Color(0xFF34373C))
                ) {
                    if (recent.isEmpty()) {
                        DropdownMenuItem(text = { Text("No recently opened documents", color = Color(0xFF9A9DA3), fontSize = 12.sp) }, enabled = false, onClick = {})
                    } else {
                        recent.take(5).forEach { item ->
                            DropdownMenuItem(
                                text = { Text(item.label, color = Color(0xFFE8E8EA), maxLines = 1) },
                                onClick = {
                                    expanded = false; submenu = ""
                                    val uri = Uri.parse(item.uri)
                                    rememberRecent(prefs, uri, item.label)
                                    recent = readRecent(prefs)
                                    onOpen(uri)
                                }
                            )
                        }
                        HorizontalDivider(color = Color(0xFF45484E))
                        DropdownMenuItem(
                            text = { Text("Clear Recent", color = Color(0xFFE8E8EA), fontSize = 12.sp) },
                            onClick = {
                                prefs.edit().remove("recent_opened").apply()
                                recent = emptyList()
                                submenu = ""
                            }
                        )
                    }
                }
            }
            HorizontalDivider(color = Color(0xFF45484E))
            FileMenuItem("Close", "Ctrl+W") { expanded = false; onClose() }
            FileMenuItem("Save", "Ctrl+S") { expanded = false; onSave() }
            FileMenuItem("Save As…") {
                expanded = false
                createPurpose = "save"
                createLauncher.launch(fileBaseName(documentName) + ".ink")
            }
            FileMenuItem("Save Duplicate") {
                expanded = false
                createPurpose = "duplicate"
                createLauncher.launch(fileBaseName(documentName) + " copy.ink")
            }
            FileMenuItem("Revert") { expanded = false; onRevert() }
            HorizontalDivider(color = Color(0xFF45484E))
            Box {
                DropdownMenuItem(
                    text = { Text("Export", color = Color(0xFFE8E8EA), fontSize = 13.sp) },
                    trailingIcon = { Text("›", color = Color(0xFF9A9DA3)) },
                    onClick = { submenu = if (submenu == "export") "" else "export" }
                )
                DropdownMenu(expanded = submenu == "export", onDismissRequest = { submenu = "" }, modifier = Modifier.width(240.dp).background(Color(0xFF34373C))) {
                    ExportMenuItem("Export as PNG…", "image/png", "png", documentName) { mime, name -> exportMime = mime; exportLauncher.launch(name) }
                    ExportMenuItem("Export as JPEG…", "image/jpeg", "jpg", documentName) { mime, name -> exportMime = mime; exportLauncher.launch(name) }
                    ExportMenuItem("Export as WebP…", "image/webp", "webp", documentName) { mime, name -> exportMime = mime; exportLauncher.launch(name) }
                    ExportMenuItem("Export as TIFF…", "image/tiff", "tiff", documentName) { mime, name -> exportMime = mime; exportLauncher.launch(name) }
                    ExportMenuItem("Export as PSD…", "image/vnd.adobe.photoshop", "psd", documentName) { mime, name -> exportMime = mime; exportLauncher.launch(name) }
                    ExportMenuItem("Export Current Layer…", "application/x-inkspire-current-layer-png", "png", documentName + "-layer") { mime, name -> exportMime = mime; exportLauncher.launch(name) }
                }
            }
            Box {
                DropdownMenuItem(
                    text = { Text("Import", color = Color(0xFFE8E8EA), fontSize = 13.sp) },
                    trailingIcon = { Text("›", color = Color(0xFF9A9DA3)) },
                    onClick = { submenu = if (submenu == "import") "" else "import" }
                )
                DropdownMenu(expanded = submenu == "import", onDismissRequest = { submenu = "" }, modifier = Modifier.width(260.dp).background(Color(0xFF34373C))) {
                    DropdownMenuItem(text = { Text("Import Image as Layer…", color = Color(0xFFE8E8EA), fontSize = 12.sp) }, onClick = { expanded = false; submenu = ""; importMode = true; importLauncher.launch(arrayOf("image/*")) })
                    DropdownMenuItem(text = { Text("Import Image as New Document…", color = Color(0xFFE8E8EA), fontSize = 12.sp) }, onClick = { expanded = false; submenu = ""; importMode = false; importLauncher.launch(arrayOf("image/*")) })
                    DropdownMenuItem(text = { Text("Import PSD…", color = Color(0xFFE8E8EA), fontSize = 12.sp) }, onClick = { expanded = false; submenu = ""; importMode = false; importLauncher.launch(arrayOf("image/vnd.adobe.photoshop", "application/octet-stream", "*/*")) })
                    DropdownMenuItem(text = { Text("Import from Gallery…", color = Color(0xFFE8E8EA), fontSize = 12.sp) }, onClick = { expanded = false; submenu = ""; importMode = null; galleryLauncher.launch("image/*") })
                    DropdownMenuItem(text = { Text("Import from Files…", color = Color(0xFFE8E8EA), fontSize = 12.sp) }, onClick = { expanded = false; submenu = ""; importMode = null; importLauncher.launch(arrayOf("image/*", "application/octet-stream")) })
                }
            }
            HorizontalDivider(color = Color(0xFF45484E))
            FileMenuItem("Preferences…") { expanded = false; onPreferences() }
            FileMenuItem("Shortcut Settings…") { expanded = false; onShortcuts() }
            FileMenuItem("Pen Pressure Settings…") { expanded = false; onPenPressure() }
            FileMenuItem("Manage Fonts…") { expanded = false; showFontManager = true }
        }
    }

    if (showFontManager) {
        AlertDialog(
            onDismissRequest = { showFontManager = false },
            title = { Text("Manage Fonts") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Imported font files are stored as references on this device.", color = Color(0xFF9A9DA3), fontSize = 12.sp)
                    if (fontUris.isEmpty()) Text("No custom fonts imported.", color = Color(0xFF9A9DA3), fontSize = 12.sp)
                    fontUris.forEach { fontUri ->
                        Text(Uri.parse(fontUri).lastPathSegment?.substringAfterLast('/') ?: "Custom font", color = Color(0xFFE8E8EA), fontSize = 12.sp)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { fontLauncher.launch(arrayOf("font/ttf", "font/otf", "application/octet-stream")) }) { Text("Import Font") }
            },
            dismissButton = { TextButton(onClick = { showFontManager = false }) { Text("Done") } }
        )
    }

    if (pendingImport != null) {
        AlertDialog(
            onDismissRequest = { pendingImport = null },
            title = { Text("Import image") },
            text = { Text("Add this image to the current artwork as a layer, or open it as a separate document?") },
            confirmButton = { TextButton(onClick = { val uri = pendingImport!!; pendingImport = null; onImport(uri, true) }) { Text("Import as Layer") } },
            dismissButton = {
                Row {
                    TextButton(onClick = { val uri = pendingImport!!; pendingImport = null; onImport(uri, false) }) { Text("New Document") }
                    TextButton(onClick = { pendingImport = null }) { Text("Cancel") }
                }
            }
        )
    }
}

@Composable
private fun FileMenuItem(label: String, shortcut: String? = null, onClick: () -> Unit) {
    DropdownMenuItem(
        text = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(label, color = Color(0xFFE8E8EA), fontSize = 13.sp)
                Spacer(Modifier.weight(1f))
                if (shortcut != null) Text(shortcut, color = Color(0xFF9A9DA3), fontSize = 10.sp)
            }
        },
        onClick = onClick
    )
}

@Composable
private fun ExportMenuItem(label: String, mime: String, extension: String, documentName: String, launch: (String, String) -> Unit) {
    DropdownMenuItem(
        text = { Text(label, color = Color(0xFFE8E8EA), fontSize = 12.sp) },
        onClick = { launch(mime, fileBaseName(documentName) + "." + extension) }
    )
}

private fun fileBaseName(name: String): String =
    name.substringBeforeLast('.', name).replace(Regex("[^A-Za-z0-9._ -]"), "_").ifBlank { "Artwork" }

private fun displayName(context: Context, uri: Uri): String {
    return runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/') ?: "Untitled"
}

private fun readRecent(prefs: android.content.SharedPreferences): List<RecentFile> {
    return (prefs.getString("recent_opened", "") ?: "").split("\n")
        .filter { it.contains("|") }
        .mapNotNull {
            val parts = it.split("|", limit = 2)
            if (parts.size == 2) RecentFile(parts[0], parts[1]) else null
        }.take(5)
}

private fun rememberRecent(prefs: android.content.SharedPreferences, uri: Uri, label: String) {
    val encoded = uri.toString() + "|" + label.replace("|", " ")
    val next = (listOf(encoded) + (prefs.getString("recent_opened", "") ?: "").split("\n").filter { it.isNotBlank() && !it.startsWith(uri.toString() + "|") }).take(5)
    prefs.edit().putString("recent_opened", next.joinToString("\n")).apply()
}

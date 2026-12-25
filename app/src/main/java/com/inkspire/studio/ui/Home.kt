package com.inkspire.studio.ui

import android.graphics.BitmapFactory
import android.text.format.DateUtils
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.inkspire.studio.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun Home(s: Studio) {
    val c = Ink.c
    var creating by remember { mutableStateOf(false) }
    var settings by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<Entry?>(null) }
    var renaming by remember { mutableStateOf<Entry?>(null) }
    var search by remember { mutableStateOf("") }
    var filter by remember { mutableIntStateOf(0) }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(s::openUri) }
    val report = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { it?.let(s::exportDiagnostics) }
    val list = s.library.entries.filter { (search.isBlank() || it.name.contains(search, true)) && when (filter) { 1 -> it.favorite; 2 -> !it.external; 3 -> it.external; else -> true } }.sortedByDescending { it.modified }

    BoxWithConstraints(Modifier.fillMaxSize().background(c.shell).windowInsetsPadding(WindowInsets.safeDrawing)) {
        val wide = maxWidth > 720.dp
        LazyVerticalGrid(GridCells.Adaptive(if (wide) 210.dp else 150.dp), Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = if (wide) 36.dp else 16.dp, vertical = if (wide) 28.dp else 16.dp), horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Label("Inkspire", Modifier.weight(1f), style = Ink.display)
                        IconBtn("settings", "Settings", size = 44.dp, glyph = 22.dp) { settings = true }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        TextBtn("New canvas", primary = true, icon = "plus") { creating = true }
                        TextBtn("Open file", icon = "folderOpen") { open.launch(arrayOf("*/*")) }
                    }
                    if (s.library.entries.isNotEmpty()) {
                        if (wide) Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) { Field(search, { search = it }, Modifier.weight(1f), "Search your drawings"); Filters(filter, Modifier.width(420.dp)) { filter = it } }
                        else { Field(search, { search = it }, hint = "Search your drawings"); Filters(filter, Modifier) { filter = it } }
                    }
                }
            }
            if (list.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
                Column(Modifier.fillMaxWidth().padding(top = 90.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Ico("pen", c.faint, 44.dp)
                    Label(if (s.library.entries.isEmpty()) "Nothing here yet" else "No drawings match", style = Ink.strong)
                    Label(if (s.library.entries.isEmpty()) "Start a new canvas, or open an Inkspire, PSD or image file." else "Try another name or filter.", color = c.dim, lines = 3)
                }
            }
            items(list, key = { it.id }) { e -> Card(s, e, { renaming = e }, { deleting = e }) }
        }
    }
    if (creating) NewCanvasDialog({ creating = false }) { n, w, h, d, p, on -> creating = false; s.newDocument(n, w, h, d, p, on) }
    if (settings) SettingsDialog(s, { report.launch("inkspire-report.zip") }, null) { settings = false }
    deleting?.let { e ->
        InkDialog(if (e.external) "Remove from library?" else "Delete this drawing?", { deleting = null }, width = 400.dp, confirm = if (e.external) "Remove" else "Delete", onConfirm = { s.library.remove(e.id); deleting = null }) {
            Label(if (e.external) "${e.name} disappears from this list. The file itself stays where it is." else "${e.name} is stored only in this app. Deleting it can't be undone.", color = c.dim, lines = 4)
        }
    }
    renaming?.let { e ->
        var n by remember(e.id) { mutableStateOf(e.name) }
        InkDialog("Rename", { renaming = null }, width = 340.dp, confirm = "Rename", enabled = n.isNotBlank(), onConfirm = { s.library.edit(e.id) { it.copy(name = n.trim()) }; renaming = null }) { Field(n, { n = it }, focus = true) }
    }
}

@Composable
private fun Filters(v: Int, modifier: Modifier, onPick: (Int) -> Unit) = Segments(listOf(0, 1, 2, 3), v, modifier, label = { listOf("All", "Favourites", "In app", "Files")[it] }, onPick = onPick)

@Composable
private fun Card(s: Studio, e: Entry, onRename: () -> Unit, onDelete: () -> Unit) {
    val c = Ink.c
    var img by remember(e.id, e.modified) { mutableStateOf<ImageBitmap?>(null) }
    var menu by remember { mutableStateOf(false) }
    LaunchedEffect(e.id, e.modified) { img = withContext(Dispatchers.IO) { runCatching { BitmapFactory.decodeFile(s.library.thumb(e.id).path)?.asImageBitmap() }.getOrNull() } }
    Column(Modifier.clip(RoundedCornerShape(12.dp)).background(c.panel).clickable { s.openEntry(e) }.semantics { contentDescription = "Open ${e.name}" }) {
        Box(Modifier.fillMaxWidth().aspectRatio(1.15f).background(c.field), contentAlignment = Alignment.Center) {
            val i = img
            if (i != null) Image(i, null, Modifier.fillMaxSize().padding(10.dp), contentScale = ContentScale.Fit) else Ico("image", c.faint, 30.dp)
            if (e.favorite) Ico("heartOn", c.accent, 18.dp, Modifier.align(Alignment.TopEnd).padding(0.dp).offset((-8).dp, 8.dp))
        }
        Row(Modifier.padding(start = 12.dp, top = 6.dp, bottom = 8.dp, end = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Label(e.name, style = Ink.strong)
                Label(DateUtils.getRelativeTimeSpanString(e.modified, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString(), color = c.dim, style = Ink.small)
                Label((if (e.w > 0) "${e.w} × ${e.h}, " else "") + if (e.external) "file" else "in app", color = c.dim, style = Ink.small)
            }
            Box {
                IconBtn("more", "Actions for ${e.name}", size = 38.dp) { menu = true }
                InkMenu(menu, { menu = false }, align = Alignment.TopEnd, width = 210.dp) {
                    Item(if (e.favorite) "Remove favourite" else "Favourite", icon = if (e.favorite) "heartOn" else "heart") { s.library.edit(e.id) { it.copy(favorite = !it.favorite) } }
                    Item("Rename", icon = "text", onClick = onRename)
                    Item("Duplicate", icon = "duplicate") { s.duplicate(e) }
                    Item(if (e.external) "Remove from list" else "Delete", icon = "trash", onClick = onDelete)
                }
            }
        }
    }
}

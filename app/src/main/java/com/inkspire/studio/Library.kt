package com.inkspire.studio

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.zip.CRC32

data class Entry(
    val id: String, val name: String, val w: Int, val h: Int, val modified: Long, val created: Long, val uri: String? = null, val favorite: Boolean = false
) {
    val external get() = uri != null
}

/**
 * The Home library. A drawing lives either inside the app (autosaved) or in a file the artist
 * picked. Once a file has been written and checked, it is the only copy that counts and the
 * internal one is removed.
 */
class Library(private val context: Context) {
    private val index = File(context.filesDir, "library.json")
    private val projects = File(context.filesDir, "projects").apply { mkdirs() }
    private val thumbs = File(context.filesDir, "thumbs").apply { mkdirs() }
    private val cache = File(context.cacheDir, "work").apply { deleteRecursively(); mkdirs() }
    val share = File(context.cacheDir, "share").apply { deleteRecursively(); mkdirs() }
    var entries by mutableStateOf<List<Entry>>(emptyList()); private set

    fun project(id: String) = File(projects, "$id.ink")
    fun thumb(id: String) = File(thumbs, "$id.png")
    fun temp(ext: String) = File(cache, "${UUID.randomUUID()}.$ext")

    init {
        runCatching {
            if (index.exists()) JSONArray(index.readText()).let { a ->
                entries = List(a.length()) { a.getJSONObject(it) }.map { o ->
                    Entry(o.getString("id"), o.getString("name"), o.getInt("w"), o.getInt("h"), o.getLong("modified"), o.getLong("created"), o.optString("uri").ifEmpty { null }, o.optBoolean("favorite"))
                }
            }
        }
        // A new drawing that was never stored anywhere left nothing to open.
        entries = entries.filter { it.external || project(it.id).exists() }
        val known = entries.map { it.id }.toSet()
        // Never lose a project file because the index was damaged.
        projects.listFiles { f -> f.extension == "ink" }?.filter { it.nameWithoutExtension !in known }?.forEach {
            entries = entries + Entry(it.nameWithoutExtension, "Recovered drawing", 0, 0, it.lastModified(), it.lastModified())
        }
        projects.listFiles { f -> f.extension == "tmp" }?.forEach { it.delete() }
        thumbs.listFiles()?.filter { it.nameWithoutExtension !in known }?.forEach { it.delete() }
    }

    @Synchronized private fun write() {
        val a = JSONArray()
        entries.forEach { e -> a.put(JSONObject().put("id", e.id).put("name", e.name).put("w", e.w).put("h", e.h).put("modified", e.modified).put("created", e.created).put("uri", e.uri ?: "").put("favorite", e.favorite)) }
        val t = File(index.path + ".tmp")
        t.writeText(a.toString())
        t.renameTo(index)
    }
    fun put(e: Entry) { entries = listOf(e) + entries.filter { it.id != e.id && (e.uri == null || it.uri != e.uri) }; write() }
    fun edit(id: String, f: (Entry) -> Entry) { entries = entries.map { if (it.id == id) f(it) else it }; write() }
    operator fun get(id: String) = entries.firstOrNull { it.id == id }
    fun remove(id: String) { entries = entries.filter { it.id != id }; write(); project(id).delete(); thumb(id).delete() }
    fun duplicate(id: String) {
        val e = this[id] ?: return
        val n = Entry(UUID.randomUUID().toString(), e.name + " copy", e.w, e.h, System.currentTimeMillis(), System.currentTimeMillis())
        if (e.uri != null) copyIn(Uri.parse(e.uri), project(n.id)) else project(id).copyTo(project(n.id))
        if (thumb(id).exists()) thumb(id).copyTo(thumb(n.id), true)
        put(n)
    }
    fun saveThumb(id: String, b: Bitmap) { val t = File(thumbs, "$id.tmp"); t.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }; t.renameTo(thumb(id)) }

    fun displayName(uri: Uri): String = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
    }.getOrNull() ?: uri.lastPathSegment ?: "Untitled"

    fun copyIn(uri: Uri, to: File) {
        val input = context.contentResolver.openInputStream(uri) ?: throw IOException("Can't read the file")
        input.use { i -> to.outputStream().use { o -> i.copyTo(o, 1 shl 16); o.fd.sync() } }
    }
    private fun crc(s: java.io.InputStream): Pair<Long, Long> { val c = CRC32(); val b = ByteArray(1 shl 16); var n = 0L; s.use { while (true) { val r = it.read(b); if (r < 0) break; c.update(b, 0, r); n += r } }; return c.value to n }

    /** Writes a finished file to the chosen place, then reads it back and compares. */
    fun copyOut(from: File, uri: Uri) {
        val out = context.contentResolver.openOutputStream(uri, "wt") ?: throw IOException("Can't write there")
        out.use { o -> from.inputStream().use { it.copyTo(o, 1 shl 16) }; o.flush() }
        val back = context.contentResolver.openInputStream(uri) ?: throw IOException("Can't read the saved file back")
        if (crc(back) != crc(from.inputStream())) throw IOException("The saved file does not match. Your work is still safe in the app.")
    }
}

// app/src/main/java/com/inkspire/app/format/InkFormatV2.kt
package com.inkspire.app.format

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import java.util.zip.Deflater
import java.util.zip.InflaterInputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * ============================================================================
 * INKSPIRE .INK FORMAT — VERSION 2
 * ============================================================================
 *
 * Design goals (each addresses a specific flaw in v1):
 *
 *  1. Stable layer identity in paths — `layers/<uuid>/tiles/...` never ordinal.
 *     Reordering layers is now a manifest-only operation. No tile rewrite.
 *
 *  2. Disk-backed tile store — tiles live on disk; only a bounded LRU of
 *     decoded tiles is in RAM. No "compressed inactive tiles in RAM" bandaid.
 *     No full-canvas bitmaps anywhere in this file.
 *
 *  3. Write-ahead log for crash safety — every tile write goes through
 *     `wal/<key>.pending` → fsync → atomic rename. A crash leaves either
 *     the old tile or the new tile, never a corrupt one.
 *
 *  4. Incremental save — only dirty tiles are flushed. The manifest is
 *     rewritten atomically; tile files are untouched otherwise.
 *
 *  5. Per-tile codec choice — raw (fastest), deflate (compressed), png
 *     (portable). Set per document; default raw for editing.
 *
 *  6. Layer groups and masks are in the schema from day one. Engine can
 *     ignore them; the format round-trips them regardless.
 *
 *  7. Capabilities array + minor version — additive extensions do not
 *     break older readers. Reader ignores unknown capabilities.
 *
 *  8. Loosened validity limits — the 40M pixel cap in v1 was an
 *     implementation limit masquerading as a format rule. Now the format
 *     accepts up to 100k×100k; the *device* warns at 40M layer-pixels.
 *
 * Two storage forms:
 *
 *   Working directory  (<id>.inkwork/)  — the live source of truth during
 *     editing. Tiles are individual files; writes are incremental and
 *     crash-safe. Never shipped, never opened by other apps.
 *
 *   Export archive     (.ink, ZIP)      — portable snapshot. Packed only
 *     when the user explicitly exports or shares. Written to a temp file,
 *     verified, then atomically moved into place.
 *
 * On-disk layout (working directory):
 *
 *   <doc-id>.inkwork/
 *     manifest.json
 *     thumbnail.png                 (optional)
 *     layers/
 *       <layer-uuid>/
 *         tiles/
 *           <x>_<y>.tile          (codec from manifest.rendering.tileCodec)
 *         wal/
 *           <x>_<y>.pending       (transient — deleted on successful write)
 *
 * Export ZIP layout — identical minus the wal/ directory.
 *
 * Usage:
 *
 *   val doc = InkCodecV2.createNew(filesDir, InkDocumentMeta("My art", 3000, 3000))
 *   doc.putTile(layerId, 0, 0, bitmap)         // marks tile dirty
 *   doc.saveIncremental()                      // flushes only dirty tiles
 *   InkCodecV2.exportToZip(doc, File(cacheDir, "share.ink"))
 *
 *   // Next session:
 *   val reloaded = InkCodecV2.openWorkDir(File(filesDir, "${meta.id}.inkwork"))
 *
 * All operations are synchronous. Callers should wrap in Dispatchers.IO.
 * ============================================================================
 */

// ============================================================================
// CONSTANTS
// ============================================================================

object InkFormat {
    const val FORMAT_NAME = "Inkspire"
    const val MAJOR_VERSION = 2
    const val MINOR_VERSION = 0
    const val TILE_SIZE = 512
    const val THUMBNAIL_MAX_DIM = 512

    /** What this writer can produce. Unknown readers ignore unknown capabilities. */
    val WRITER_CAPABILITIES: Set<String> = setOf(
        "sparse-tiles",
        "stable-layer-ids",
        "layer-groups",
        "incremental-save",
        "blend-modes-v1"
    )

    // Format validity limits — these define what a *valid file* may contain,
    // not what any particular device can comfortably render.
    const val MAX_DIMENSION = 100_000
    const val MAX_LAYERS = 4_000
    const val MAX_ENTRY_BYTES = 256L * 1024 * 1024
    const val MAX_TOTAL_BYTES = 4L * 1024 * 1024 * 1024
    const val MAX_DPI = 9_600
    const val MIN_DPI = 1
    const val MAX_LAYER_NAME = 256

    /** Advisory, used by UI to warn — NOT enforced by the format. */
    const val RECOMMENDED_MAX_LAYER_PIXELS = 40_000_000L

    const val TILE_CODEC_RAW = "raw"
    const val TILE_CODEC_DEFLATE = "deflate"
    const val TILE_CODEC_PNG = "png"

    const val WORK_DIR_SUFFIX = ".inkwork"
    const val FILE_EXTENSION = ".ink"

    // Default cache tuning. Sized for a mid-range tablet with 5-8 visible
    // tiles per layer at 3 visible layers.
    const val DEFAULT_MAX_CACHED_TILES = 4
    const val DEFAULT_MAX_CACHE_BYTES = 16L * 1024 * 1024
    const val MAX_GLOBAL_CACHED_TILE_BYTES = 256L * 1024 * 1024
}

// ============================================================================
// EXCEPTIONS
// ============================================================================

class InkFormatException(message: String, cause: Throwable? = null) : Exception(message, cause)
class InkValidationException(message: String) : Exception(message)

private val INK_SAFE_ID = Regex("[A-Za-z0-9_-]{1,128}")

// ============================================================================
// MANIFEST DATA MODEL
// ============================================================================

data class InkManifest(
    val format: String = InkFormat.FORMAT_NAME,
    val formatVersion: Int = InkFormat.MAJOR_VERSION,
    val minorVersion: Int = InkFormat.MINOR_VERSION,
    val capabilities: List<String> = InkFormat.WRITER_CAPABILITIES.toList(),
    val document: InkDocumentMeta,
    val rendering: InkRenderingMeta = InkRenderingMeta(),
    val layers: List<InkLayerMeta>,
    val selectedLayerId: String? = null,
    val dirtyTiles: List<String> = emptyList()
) {
    fun validate() {
        if (format != InkFormat.FORMAT_NAME)
            throw InkValidationException("Wrong format identifier: $format")
        if (formatVersion < 1 || formatVersion > InkFormat.MAJOR_VERSION)
            throw InkValidationException("Unsupported formatVersion: $formatVersion")
        if (document.width !in 1..InkFormat.MAX_DIMENSION)
            throw InkValidationException("Invalid width: ${document.width}")
        if (document.height !in 1..InkFormat.MAX_DIMENSION)
            throw InkValidationException("Invalid height: ${document.height}")
        if (document.dpi !in InkFormat.MIN_DPI..InkFormat.MAX_DPI)
            throw InkValidationException("Invalid dpi: ${document.dpi}")
        if (document.unit !in setOf("px", "in", "cm", "mm"))
            throw InkValidationException("Unsupported document unit: ${document.unit}")
        if (document.colorSpace != "sRGB")
            throw InkValidationException("Unsupported color space: ${document.colorSpace}")
        if (document.background !in setOf("white", "transparent") &&
            !document.background.matches(Regex("#[0-9A-Fa-f]{6}([0-9A-Fa-f]{2})?")))
            throw InkValidationException("Invalid document background")
        if (document.name.isBlank() || document.name.length > InkFormat.MAX_LAYER_NAME)
            throw InkValidationException("Invalid document name")
        if (layers.isEmpty())
            throw InkValidationException("At least one layer is required")
        if (layers.size > InkFormat.MAX_LAYERS)
            throw InkValidationException("Layer count exceeds ${InkFormat.MAX_LAYERS}")
        val ids = layers.map { it.id }
        if (ids.toSet().size != ids.size)
            throw InkValidationException("Duplicate layer IDs")
        layers.forEach { layer ->
            if (layer.id.isBlank())
                throw InkValidationException("Blank layer ID")
            if (layer.name.isBlank() || layer.name.length > InkFormat.MAX_LAYER_NAME)
                throw InkValidationException("Invalid layer name")
            if (layer.opacity !in 0f..1f)
                throw InkValidationException("Invalid layer opacity")
            if (layer.type !in setOf("raster", "group"))
                throw InkValidationException("Unsupported layer type: ${layer.type}")
            if (layer.mask != null && !INK_SAFE_ID.matches(layer.mask.id))
                throw InkValidationException("Invalid layer mask ID")
        }
        if (rendering.tileSize != InkFormat.TILE_SIZE)
            throw InkValidationException("Unsupported tile size: ${rendering.tileSize}")
        if (rendering.tileCodec !in setOf(InkFormat.TILE_CODEC_RAW, InkFormat.TILE_CODEC_DEFLATE, InkFormat.TILE_CODEC_PNG))
            throw InkValidationException("Unsupported tile codec: ${rendering.tileCodec}")
        if (!INK_SAFE_ID.matches(document.id)) throw InkValidationException("Invalid document ID")
        layers.forEach { layer ->
            if (!INK_SAFE_ID.matches(layer.id)) throw InkValidationException("Invalid layer ID")
            if (layer.parentId != null) {
                val parent = layers.firstOrNull { it.id == layer.parentId && it.type == "group" }
                    ?: throw InkValidationException("Layer parent must be an existing group")
                if (parent.children?.contains(layer.id) != true)
                    throw InkValidationException("Layer parent/child references are inconsistent")
            }
            if (layer.children != null && layer.children.toSet().size != layer.children.size)
                throw InkValidationException("Group contains duplicate child references")
        }
        layers.forEach { layer ->
            if (layer.type != "group" && layer.children != null)
                throw InkValidationException("Only group layers may contain children")
            if (layer.children != null && layer.children.any { child -> layers.firstOrNull { it.id == child }?.parentId != layer.id })
                throw InkValidationException("Group child references are inconsistent")
            var ancestor = layer.parentId
            val visited = HashSet<String>()
            while (ancestor != null) {
                if (ancestor == layer.id || !visited.add(ancestor))
                    throw InkValidationException("Layer hierarchy contains a cycle")
                ancestor = layers.firstOrNull { it.id == ancestor }?.parentId
            }
        }
        if (selectedLayerId != null && ids.none { it == selectedLayerId })
            throw InkValidationException("selectedLayerId does not match a layer")
    }
}

data class InkDocumentMeta(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val width: Int,
    val height: Int,
    val unit: String = "px",
    val dpi: Int = 300,
    val colorSpace: String = "sRGB",
    val background: String = "white"
)

data class InkRenderingMeta(
    val tileSize: Int = InkFormat.TILE_SIZE,
    val tileCodec: String = InkFormat.TILE_CODEC_RAW
)

data class InkLayerMeta(
    val id: String = UUID.randomUUID().toString(),
    val type: String = "raster",                 // "raster" | "group" | future
    val parentId: String? = null,                // for grouping
    val children: List<String>? = null,          // for groups
    val name: String,
    val visible: Boolean = true,
    val opacity: Float = 1f,
    val blendMode: String = "normal",
    val locked: Boolean = false,
    val mask: InkLayerMask? = null,              // schema-ready for masks
    val offsetX: Int = 0,                        // schema-ready for layer transforms
    val offsetY: Int = 0
)

data class InkLayerMask(
    val id: String = UUID.randomUUID().toString(),
    val enabled: Boolean = true,
    val linked: Boolean = true
)

// ============================================================================
// MANIFEST JSON CODEC (org.json — no external dependency)
// ============================================================================

object InkManifestCodec {

    fun toJson(manifest: InkManifest, pretty: Boolean = true): String {
        val root = JSONObject().apply {
            put("format", manifest.format)
            put("formatVersion", manifest.formatVersion)
            put("minorVersion", manifest.minorVersion)
            put("capabilities", JSONArray(manifest.capabilities))
            put("document", JSONObject().apply {
                put("id", manifest.document.id)
                put("name", manifest.document.name)
                put("width", manifest.document.width)
                put("height", manifest.document.height)
                put("unit", manifest.document.unit)
                put("dpi", manifest.document.dpi)
                put("colorSpace", manifest.document.colorSpace)
                put("background", manifest.document.background)
            })
            put("rendering", JSONObject().apply {
                put("tileSize", manifest.rendering.tileSize)
                put("tileCodec", manifest.rendering.tileCodec)
            })
            put("layers", JSONArray().apply {
                manifest.layers.forEach { layer ->
                    put(JSONObject().apply {
                        put("id", layer.id)
                        put("type", layer.type)
                        layer.parentId?.let { put("parentId", it) }
                        layer.children?.let { put("children", JSONArray(it)) }
                        put("name", layer.name)
                        put("visible", layer.visible)
                        put("opacity", layer.opacity.toDouble())
                        put("blendMode", layer.blendMode)
                        put("locked", layer.locked)
                        layer.mask?.let { m ->
                            put("mask", JSONObject().apply {
                                put("id", m.id)
                                put("enabled", m.enabled)
                                put("linked", m.linked)
                            })
                        }
                        if (layer.offsetX != 0) put("offsetX", layer.offsetX)
                        if (layer.offsetY != 0) put("offsetY", layer.offsetY)
                    })
                }
            })
            manifest.selectedLayerId?.let { put("selectedLayerId", it) }
            if (manifest.dirtyTiles.isNotEmpty()) {
                put("dirtyTiles", JSONArray(manifest.dirtyTiles))
            }
        }
        return if (pretty) root.toString(2) else root.toString()
    }

    fun parse(json: String): InkManifest {
        val root = JSONObject(json)
        val docObj = root.getJSONObject("document")
        val renderObj = root.optJSONObject("rendering") ?: JSONObject()
        val layersArr = root.getJSONArray("layers")
        val layers = ArrayList<InkLayerMeta>(layersArr.length())
        for (i in 0 until layersArr.length()) {
            val o = layersArr.getJSONObject(i)
            layers.add(InkLayerMeta(
                id = o.getString("id"),
                type = o.optString("type", "raster"),
                parentId = if (o.has("parentId") && !o.isNull("parentId")) o.getString("parentId") else null,
                children = o.optJSONArray("children")?.let { arr ->
                    List(arr.length()) { arr.getString(it) }
                },
                name = o.getString("name"),
                visible = o.optBoolean("visible", true),
                opacity = o.optDouble("opacity", 1.0).toFloat(),
                blendMode = o.optString("blendMode", "normal"),
                locked = o.optBoolean("locked", false),
                mask = o.optJSONObject("mask")?.let { m ->
                    InkLayerMask(
                        id = m.getString("id"),
                        enabled = m.optBoolean("enabled", true),
                        linked = m.optBoolean("linked", true)
                    )
                },
                offsetX = o.optInt("offsetX", 0),
                offsetY = o.optInt("offsetY", 0)
            ))
        }
        val caps = ArrayList<String>()
        root.optJSONArray("capabilities")?.let { arr ->
            for (i in 0 until arr.length()) caps.add(arr.getString(i))
        }
        val dirty = ArrayList<String>()
        root.optJSONArray("dirtyTiles")?.let { arr ->
            for (i in 0 until arr.length()) dirty.add(arr.getString(i))
        }
        return InkManifest(
            format = root.getString("format"),
            formatVersion = root.getInt("formatVersion"),
            minorVersion = root.optInt("minorVersion", 0),
            capabilities = caps,
            document = InkDocumentMeta(
                id = docObj.optString("id", UUID.randomUUID().toString()),
                name = docObj.getString("name"),
                width = docObj.getInt("width"),
                height = docObj.getInt("height"),
                unit = docObj.optString("unit", "px"),
                dpi = docObj.optInt("dpi", 300),
                colorSpace = docObj.optString("colorSpace", "sRGB"),
                background = docObj.optString("background", "white")
            ),
            rendering = InkRenderingMeta(
                tileSize = renderObj.optInt("tileSize", InkFormat.TILE_SIZE),
                tileCodec = renderObj.optString("tileCodec", InkFormat.TILE_CODEC_RAW)
            ),
            layers = layers,
            selectedLayerId = if (root.has("selectedLayerId") && !root.isNull("selectedLayerId"))
                root.getString("selectedLayerId") else null,
            dirtyTiles = dirty
        )
    }
}

// ============================================================================
// TILE STORE — disk-backed, WAL-protected, bounded LRU
// ============================================================================

class InkTileStore(
    val layerId: String,
    private val layerDir: File,
    private val tileCodec: String = InkFormat.TILE_CODEC_RAW,
    private val maxCachedTiles: Int = InkFormat.DEFAULT_MAX_CACHED_TILES,
    private val maxCacheBytes: Long = InkFormat.DEFAULT_MAX_CACHE_BYTES
) {
    private val tilesDir: File = File(layerDir, "tiles").apply { mkdirs() }
    private val walDir: File = File(layerDir, "wal").apply { mkdirs() }

    private val cache = object : LinkedHashMap<String, Bitmap>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Bitmap>?): Boolean {
            val overCount = size > maxCachedTiles
            val overBytes = cacheByteSize > maxCacheBytes
            if ((overCount || overBytes) && eldest != null) {
                // Persist dirty tiles before evicting their only decoded copy.
                if (dirty.contains(eldest.key)) {
                    writeWithWal(eldest.key, eldest.value)
                    dirty.remove(eldest.key)
                }
                // Do not recycle: a renderer may still hold this bitmap.
                cacheByteSize -= estimateBytes(eldest.value)
                return true
            }
            return false
        }
    }

    private var cacheByteSize: Long = 0L
    private val dirty: MutableSet<String> = mutableSetOf()
    private var closed: Boolean = false

    private fun key(x: Int, y: Int): String = "${x}_$y"
    private fun tileFile(key: String): File = File(tilesDir, "$key.tile")
    private fun walFile(key: String): File = File(walDir, "$key.pending")

    @Synchronized
    fun hasTile(x: Int, y: Int): Boolean {
        require(x >= 0 && y >= 0)
        val k = key(x, y)
        return cache.containsKey(k) || dirty.contains(k) || tileFile(k).exists()
    }

    @Synchronized
    fun getTile(x: Int, y: Int): Bitmap? {
        if (closed) return null
        require(x >= 0 && y >= 0)
        val k = key(x, y)
        cache[k]?.let { return it }
        val file = tileFile(k)
        if (!file.exists() || file.length() !in 1..InkFormat.MAX_ENTRY_BYTES) return null
        val bmp = decode(file) ?: return null
        cacheByteSize += estimateBytes(bmp)
        cache[k] = bmp
        return bmp
    }

    @Synchronized
    fun putTile(x: Int, y: Int, bitmap: Bitmap) {
        if (closed) return
        require(x >= 0 && y >= 0)
        require(bitmap.width in 1..InkFormat.TILE_SIZE && bitmap.height in 1..InkFormat.TILE_SIZE)
        val k = key(x, y)
        val copy = bitmap.copy(Bitmap.Config.ARGB_8888, true)
            ?: throw InkFormatException("Could not copy tile into Inkspire storage.")
        cache.remove(k)?.let {
            cacheByteSize -= estimateBytes(it)
            if (!it.isRecycled) it.recycle()
        }
        cacheByteSize += estimateBytes(copy)
        cache[k] = copy
        dirty.add(k)
    }

    @Synchronized
    fun markTileDirty(x: Int, y: Int) {
        require(x >= 0 && y >= 0)
        dirty.add(key(x, y))
    }

    @Synchronized
    fun getDirtyTiles(): Set<String> = dirty.toSet()

    @Synchronized
    fun hasDirtyTiles(): Boolean = dirty.isNotEmpty()

    @Synchronized
    internal fun cachedByteCount(): Long = cacheByteSize

    /** Evict one least-recently-used tile, committing it first if it is dirty. */
    @Synchronized
    internal fun evictLeastRecentlyUsed(protectedKey: String? = null): Boolean {
        val eldest = cache.entries.firstOrNull { it.key != protectedKey } ?: return false
        if (dirty.contains(eldest.key)) {
            writeWithWal(eldest.key, eldest.value)
            dirty.remove(eldest.key)
        }
        cache.remove(eldest.key)
        cacheByteSize -= estimateBytes(eldest.value)
        return true
    }

    /** Flush only dirty tiles to disk. Cheap — no-op when nothing changed. */
    @Synchronized
    fun flushDirty() {
        if (closed) return
        for (k in dirty.toList()) {
            val bmp = cache[k] ?: continue
            writeWithWal(k, bmp)
        }
        dirty.clear()
    }

    /** Flush every cached tile. Used before export. */
    @Synchronized
    fun flushAll() {
        if (closed) return
        for ((k, bmp) in cache.entries.toList()) {
            writeWithWal(k, bmp)
        }
        dirty.clear()
    }

    /**
     * The core crash-safety primitive.
     *   1. Write to wal/<key>.pending
     *   2. fsync — bytes are on stable storage
     *   3. atomic rename over tiles/<key>.tile
     * If we crash between 1 and 3, the pending file is discarded on recovery;
     * the previous tile (if any) remains intact. No corruption is possible.
     */
    @Synchronized
    private fun writeWithWal(k: String, bmp: Bitmap) {
        val wal = walFile(k)
        val target = tileFile(k)
        try {
            val available = wal.parentFile?.usableSpace ?: Long.MAX_VALUE
            val required = estimateBytes(bmp) + 16L * 1024 * 1024
            if (available < required) {
                throw InkFormatException("Not enough free storage to commit this tile safely. Free space and try again.")
            }
            FileOutputStream(wal).use { fos ->
                val out = BufferedOutputStream(fos, 64 * 1024)
                encode(out, bmp)
                out.flush()
                fos.fd.sync()
            }
            atomicReplace(wal, target)
        } catch (e: InkFormatException) {
            throw e
        } catch (e: Exception) {
            // Do not delete a possibly complete pending record. Startup recovery
            // decodes it and either commits it or discards it if it is torn.
            throw InkFormatException("Failed to write tile $k", e)
        }
    }

    @Synchronized
    fun discardTile(x: Int, y: Int) {
        require(x >= 0 && y >= 0)
        val k = key(x, y)
        cache.remove(k)?.let {
            cacheByteSize -= estimateBytes(it)
            if (!it.isRecycled) it.recycle()
        }
        dirty.remove(k)
        val tile = tileFile(k)
        val pending = walFile(k)
        if (tile.exists() && !tile.delete()) throw InkFormatException("Could not remove an erased tile.")
        if (pending.exists() && !pending.delete()) throw InkFormatException("Could not remove an obsolete tile journal record.")
    }

    @Synchronized
    fun allTileKeys(): List<String> {
        val out = mutableSetOf<String>()
        tilesDir.listFiles()?.forEach {
            if (it.isFile && it.name.endsWith(".tile")) out.add(it.name.removeSuffix(".tile"))
        }
        out.addAll(dirty)
        return out.toList()
    }

    @Synchronized
    fun clearCache() {
        if (!closed) flushDirty()
        cache.values.forEach { if (!it.isRecycled) it.recycle() }
        cache.clear()
        cacheByteSize = 0L
    }

    @Synchronized
    fun close() {
        if (closed) return
        flushDirty()
        closed = true
        clearCache()
    }

    /** Replay complete, decodable WAL records; discard only torn records. */
    @Synchronized
    fun recoverFromCrash() {
        walDir.listFiles()?.forEach { pending ->
            val k = pending.name.removeSuffix(".pending")
            if (!pending.isFile || !pending.name.endsWith(".pending") || !k.matches(Regex("-?\\d+_-?\\d+"))) {
                pending.delete()
            } else {
                val decoded = decode(pending)
                if (decoded == null) pending.delete() else {
                    decoded.recycle()
                    atomicReplace(pending, tileFile(k))
                }
            }
        }
        tilesDir.listFiles()?.forEach { if (it.name.endsWith(".tmp")) it.delete() }
    }

    // --- encoding ------------------------------------------------------------

    private fun encode(out: OutputStream, bmp: Bitmap) {
        when (tileCodec) {
            InkFormat.TILE_CODEC_DEFLATE -> encodeDeflate(out, bmp)
            InkFormat.TILE_CODEC_PNG -> bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
            else -> encodeRaw(out, bmp)
        }
    }

    private fun encodeRaw(out: OutputStream, bmp: Bitmap) {
        val w = bmp.width; val h = bmp.height
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)
        out.write((w ushr 24) and 0xFF); out.write((w ushr 16) and 0xFF)
        out.write((w ushr 8) and 0xFF);  out.write(w and 0xFF)
        out.write((h ushr 24) and 0xFF); out.write((h ushr 16) and 0xFF)
        out.write((h ushr 8) and 0xFF);  out.write(h and 0xFF)
        for (p in px) {
            out.write((p shr 16) and 0xFF)   // R
            out.write((p shr 8) and 0xFF)    // G
            out.write(p and 0xFF)            // B
            out.write((p ushr 24) and 0xFF)  // A
        }
    }

    private fun encodeDeflate(out: OutputStream, bmp: Bitmap) {
        val w = bmp.width; val h = bmp.height
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)
        val raw = ByteArray(w * h * 4 + 8)
        raw[0] = (w ushr 24).toByte(); raw[1] = (w ushr 16).toByte()
        raw[2] = (w ushr 8).toByte();  raw[3] = w.toByte()
        raw[4] = (h ushr 24).toByte(); raw[5] = (h ushr 16).toByte()
        raw[6] = (h ushr 8).toByte();  raw[7] = h.toByte()
        var i = 8
        for (p in px) {
            raw[i++] = (p shr 16).toByte()
            raw[i++] = (p shr 8).toByte()
            raw[i++] = p.toByte()
            raw[i++] = (p ushr 24).toByte()
        }
        val d = Deflater(1) // level 1 — 3× faster than default, ~15% larger
        try {
            d.setInput(raw)
            d.finish()
            val buf = ByteArray(64 * 1024)
            while (!d.finished()) {
                val n = d.deflate(buf)
                out.write(buf, 0, n)
            }
        } finally { d.end() }
    }

    private fun decode(file: File): Bitmap? {
        if (!file.isFile || file.length() !in 1..InkFormat.MAX_ENTRY_BYTES) return null
        return try {
            FileInputStream(file).use { fis ->
                when (tileCodec) {
                    InkFormat.TILE_CODEC_DEFLATE -> decodeDeflate(fis)
                    InkFormat.TILE_CODEC_PNG -> {
                        val opts = BitmapFactory.Options().apply {
                            inScaled = false                       // critical: no density scaling
                            inPreferredConfig = Bitmap.Config.ARGB_8888
                        }
                        BitmapFactory.decodeStream(fis, null, opts)
                    }
                    else -> decodeRaw(fis)
                }
            }
        } catch (_: Exception) { null }
    }

    private fun decodeRaw(input: InputStream): Bitmap? {
        val header = ByteArray(8)
        readExactly(input, header) ?: return null
        val w = ((header[0].toInt() and 0xFF) shl 24) or
                ((header[1].toInt() and 0xFF) shl 16) or
                ((header[2].toInt() and 0xFF) shl 8) or
                (header[3].toInt() and 0xFF)
        val h = ((header[4].toInt() and 0xFF) shl 24) or
                ((header[5].toInt() and 0xFF) shl 16) or
                ((header[6].toInt() and 0xFF) shl 8) or
                (header[7].toInt() and 0xFF)
        if (w !in 1..InkFormat.TILE_SIZE || h !in 1..InkFormat.TILE_SIZE ||
            w.toLong() * h.toLong() > InkFormat.TILE_SIZE.toLong() * InkFormat.TILE_SIZE
        ) return null
        val px = IntArray(w * h)
        val buf = ByteArray(4)
        for (i in px.indices) {
            readExactly(input, buf) ?: return null
            val r = buf[0].toInt() and 0xFF
            val g = buf[1].toInt() and 0xFF
            val b = buf[2].toInt() and 0xFF
            val a = buf[3].toInt() and 0xFF
            px[i] = (a shl 24) or (r shl 16) or (g shl 8) or b
        }
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        bmp.setPixels(px, 0, w, 0, 0, w, h)
        return bmp
    }

    private fun decodeDeflate(input: InputStream): Bitmap? {
        val inf = InflaterInputStream(input)
        val header = ByteArray(8)
        readExactly(inf, header) ?: return null
        val w = ((header[0].toInt() and 0xFF) shl 24) or
                ((header[1].toInt() and 0xFF) shl 16) or
                ((header[2].toInt() and 0xFF) shl 8) or
                (header[3].toInt() and 0xFF)
        val h = ((header[4].toInt() and 0xFF) shl 24) or
                ((header[5].toInt() and 0xFF) shl 16) or
                ((header[6].toInt() and 0xFF) shl 8) or
                (header[7].toInt() and 0xFF)
        if (w !in 1..InkFormat.TILE_SIZE || h !in 1..InkFormat.TILE_SIZE ||
            w.toLong() * h.toLong() > InkFormat.TILE_SIZE.toLong() * InkFormat.TILE_SIZE
        ) return null
        val px = IntArray(w * h)
        val buf = ByteArray(4)
        for (i in px.indices) {
            readExactly(inf, buf) ?: return null
            val r = buf[0].toInt() and 0xFF
            val g = buf[1].toInt() and 0xFF
            val b = buf[2].toInt() and 0xFF
            val a = buf[3].toInt() and 0xFF
            px[i] = (a shl 24) or (r shl 16) or (g shl 8) or b
        }
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        bmp.setPixels(px, 0, w, 0, 0, w, h)
        return bmp
    }

    private fun readExactly(input: InputStream, bytes: ByteArray): ByteArray? {
        var offset = 0
        while (offset < bytes.size) {
            val count = input.read(bytes, offset, bytes.size - offset)
            if (count < 0) return null
            offset += count
        }
        return bytes
    }

    private fun estimateBytes(bmp: Bitmap): Long = bmp.allocationByteCount.toLong()
}

// ============================================================================
/**
 * Atomic replacement with rollback fallback when ATOMIC_MOVE is unavailable.
 */
private fun atomicReplace(source: File, target: File) {
    target.parentFile?.let { check(it.exists() || it.mkdirs()) }
    try {
        Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        return
    } catch (_: Exception) { }
    val parent = target.parentFile ?: target.absoluteFile.parentFile
        ?: throw InkFormatException("Target file has no parent directory.")
    val backup = File(parent, target.name + ".previous")
    val hadTarget = target.exists()
    // If a prior process died after moving target to backup, keep that backup
    // until the new source is safely installed or the old target is restored.
    if (hadTarget && backup.exists()) check(backup.delete())
    if (hadTarget) check(target.renameTo(backup))
    try {
        check(source.renameTo(target))
        if (backup.exists()) backup.delete()
    } catch (error: Throwable) {
        if (target.exists()) target.delete()
        if (backup.exists()) backup.renameTo(target)
        throw error
    }
}

/**
 * Append-only manifest journal. Tile payloads are committed separately by
 * each layer's WAL; this journal makes document metadata recoverable if the
 * process dies between recording a new manifest and replacing manifest.json.
 */
private object InkManifestJournal {
    private const val MAGIC = 0x494E4B4A
    private const val VERSION = 1
    private const val HEADER_BYTES = 28L
    private const val MAX_RECORD_BYTES = 4L * 1024L * 1024L
    private const val COMPACT_AT_BYTES = 8L * 1024L * 1024L

    private fun journalFile(workDir: File) = File(workDir, "journal/manifest.wal")

    fun append(workDir: File, json: String) {
        val payload = json.toByteArray(Charsets.UTF_8)
        require(payload.size.toLong() in 1..MAX_RECORD_BYTES) { "Manifest exceeds journal record limit." }
        val file = journalFile(workDir)
        check(file.parentFile?.exists() == true || file.parentFile?.mkdirs() == true) {
            "Cannot create manifest journal directory."
        }
        val sequence = latestSequence(file) + 1L
        val crc = java.util.zip.CRC32().apply { update(payload, 0, payload.size) }.value
        java.io.RandomAccessFile(file, "rw").use { raf ->
            raf.seek(raf.length())
            raf.writeInt(MAGIC)
            raf.writeInt(VERSION)
            raf.writeLong(sequence)
            raf.writeInt(payload.size)
            raf.writeLong(crc)
            raf.write(payload)
            raf.fd.sync()
        }
        if (file.length() > COMPACT_AT_BYTES) compact(file, sequence, payload, crc)
    }

    fun recover(workDir: File) {
        val file = journalFile(workDir)
        if (!file.exists()) return
        var latestSequence = -1L
        var latestPayload: ByteArray? = null
        java.io.RandomAccessFile(file, "rw").use { raf ->
            var validEnd = 0L
            while (raf.filePointer < raf.length()) {
                val start = raf.filePointer
                if (raf.length() - start < HEADER_BYTES) break
                val magic = raf.readInt()
                val version = raf.readInt()
                val sequence = raf.readLong()
                val length = raf.readInt()
                val expectedCrc = raf.readLong()
                if (magic != MAGIC || version != VERSION || length !in 1..MAX_RECORD_BYTES.toInt()) break
                if (raf.length() - raf.filePointer < length) break
                val payload = ByteArray(length)
                raf.readFully(payload)
                val actualCrc = java.util.zip.CRC32().apply { update(payload, 0, payload.size) }.value
                if (actualCrc != expectedCrc) break
                validEnd = raf.filePointer
                if (sequence > latestSequence) {
                    latestSequence = sequence
                    latestPayload = payload
                }
            }
            if (validEnd < raf.length()) {
                raf.setLength(validEnd)
                raf.fd.sync()
            }
        }
        val payload = latestPayload ?: return
        val temp = File(workDir, "manifest.json.recovered")
        FileOutputStream(temp).use { output ->
            output.write(payload)
            output.fd.sync()
        }
        atomicReplace(temp, File(workDir, "manifest.json"))
    }

    private fun latestSequence(file: File): Long {
        if (!file.exists()) return 0L
        var latest = 0L
        java.io.RandomAccessFile(file, "r").use { raf ->
            while (raf.filePointer + HEADER_BYTES <= raf.length()) {
                val magic = raf.readInt()
                val version = raf.readInt()
                val sequence = raf.readLong()
                val length = raf.readInt()
                val crc = raf.readLong()
                if (magic != MAGIC || version != VERSION || length !in 1..MAX_RECORD_BYTES.toInt()) break
                if (raf.length() - raf.filePointer < length) break
                val payload = ByteArray(length)
                raf.readFully(payload)
                val actual = java.util.zip.CRC32().apply { update(payload, 0, payload.size) }.value
                if (actual != crc) break
                latest = maxOf(latest, sequence)
            }
        }
        return latest
    }

    private fun compact(file: File, sequence: Long, payload: ByteArray, crc: Long) {
        val parent = file.parentFile ?: file.absoluteFile.parentFile
            ?: throw InkFormatException("Journal file has no parent directory.")
        val temp = File(parent, file.name + ".compact")
        java.io.RandomAccessFile(temp, "rw").use { raf ->
            raf.setLength(0L)
            raf.writeInt(MAGIC)
            raf.writeInt(VERSION)
            raf.writeLong(sequence)
            raf.writeInt(payload.size)
            raf.writeLong(crc)
            raf.write(payload)
            raf.fd.sync()
        }
        atomicReplace(temp, file)
    }
}

// DOCUMENT — manifest + per-layer tile stores + layer operations
// ============================================================================

class InkDocumentV2(
    initialManifest: InkManifest,
    val workDir: File
) {
    var manifest: InkManifest = initialManifest
        private set

    private val tileStores = mutableMapOf<String, InkTileStore>()
    private val layersById = mutableMapOf<String, InkLayerMeta>()
    private val listeners = mutableListOf<(InkDocumentV2) -> Unit>()

    init {
        initialManifest.validate()
        check(workDir.exists() || workDir.mkdirs()) { "Cannot create document working directory." }
        check(File(workDir, "layers").exists() || File(workDir, "layers").mkdirs()) {
            "Cannot create document layers directory."
        }
        initialManifest.layers.forEach { layer -> layersById[layer.id] = layer }
    }

    /** Lazily open layer stores so large documents do not allocate thousands of caches. */
    private fun storeForLayer(layerId: String): InkTileStore? {
        val layer = layersById[layerId] ?: return null
        if (layer.type == "group") return null
        return tileStores.getOrPut(layerId) {
            val directory = File(workDir, "layers/$layerId")
            check(directory.exists() || directory.mkdirs()) { "Cannot create layer tile directory." }
            InkTileStore(layerId, directory, manifest.rendering.tileCodec).also { it.recoverFromCrash() }
        }
    }

    // --- tiles ---------------------------------------------------------------

    internal fun getTileStore(layerId: String): InkTileStore? = storeForLayer(layerId)

    fun getTile(layerId: String, x: Int, y: Int): Bitmap? {
        val store = storeForLayer(layerId) ?: return null
        val bitmap = store.getTile(x, y)
        trimGlobalTileCache(layerId, "${x}_$y")
        return bitmap
    }

    fun putTile(layerId: String, x: Int, y: Int, bmp: Bitmap) {
        val store = storeForLayer(layerId) ?: return
        store.putTile(x, y, bmp)
        trimGlobalTileCache(layerId, "${x}_$y")
        notifyChange()
    }

    /** Enforce one cache budget across all layer stores, not one budget per layer. */
    private fun trimGlobalTileCache(protectedLayerId: String? = null, protectedKey: String? = null) {
        var total = tileStores.values.sumOf { it.cachedByteCount() }
        while (total > InkFormat.MAX_GLOBAL_CACHED_TILE_BYTES) {
            val candidate = tileStores.entries
                .filter { (id, store) -> store.cachedByteCount() > 0L && id != protectedLayerId }
                .maxByOrNull { it.value.cachedByteCount() }
                ?: tileStores.entries
                    .filter { (_, store) -> store.cachedByteCount() > 0L }
                    .maxByOrNull { it.value.cachedByteCount() }
                ?: return
            val keyToProtect = if (candidate.key == protectedLayerId) protectedKey else null
            if (!candidate.value.evictLeastRecentlyUsed(keyToProtect)) return
            total = tileStores.values.sumOf { it.cachedByteCount() }
        }
    }

    fun hasTile(layerId: String, x: Int, y: Int): Boolean =
        storeForLayer(layerId)?.hasTile(x, y) ?: false

    fun tileCoordinates(layerId: String): List<Pair<Int, Int>> =
        storeForLayer(layerId)?.allTileKeys()?.mapNotNull { key ->
            val parts = key.split('_', limit = 2)
            if (parts.size != 2) null else {
                val x = parts[0].toIntOrNull()
                val y = parts[1].toIntOrNull()
                if (x == null || y == null || x < 0 || y < 0) null else x to y
            }
        } ?: emptyList()

    fun discardTile(layerId: String, x: Int, y: Int) {
        storeForLayer(layerId)?.discardTile(x, y)
    }

    /** Replace only the layer metadata; tile payloads remain untouched. */
    fun syncLayerMetadata(layers: List<InkLayerMeta>, selectedLayerId: String?) {
        val next = layers.toList()
        val nextIds = next.map { it.id }.toSet()
        require(nextIds.size == next.size) { "Duplicate layer IDs" }
        val updated = manifest.copy(layers = next, selectedLayerId = selectedLayerId)
        updated.validate()
        next.filter { it.type != "group" }.forEach { layer ->
            val directory = File(workDir, "layers/${layer.id}")
            check(directory.exists() || directory.mkdirs()) { "Cannot create layer tile directory." }
        }
        val removed = layersById.keys.filterNot { it in nextIds }
        removed.forEach { id ->
            // Keep old layer bytes until the new manifest is durably committed.
            // A crash before the checkpoint must still be able to open the old document.
            tileStores.remove(id)?.close()
        }
        layersById.clear()
        next.forEach { layersById[it.id] = it }
        manifest = updated
        notifyChange()
    }

    /**
     * Enumerate tile coordinates that intersect a viewport rectangle in canvas
     * pixel space. The rendering path should use this — never allocate a
     * full-canvas bitmap to figure out what's visible.
     */
    fun visibleTileCoords(
        viewLeft: Float, viewTop: Float, viewRight: Float, viewBottom: Float
    ): List<Pair<Int, Int>> {
        val tileSize = manifest.rendering.tileSize.toFloat()
        val maxTileX = (manifest.document.width - 1) / manifest.rendering.tileSize
        val maxTileY = (manifest.document.height - 1) / manifest.rendering.tileSize
        val x0 = (viewLeft / tileSize).toInt().coerceIn(0, maxTileX)
        val y0 = (viewTop / tileSize).toInt().coerceIn(0, maxTileY)
        val x1 = (viewRight / tileSize).toInt().coerceIn(0, maxTileX)
        val y1 = (viewBottom / tileSize).toInt().coerceIn(0, maxTileY)
        val out = ArrayList<Pair<Int, Int>>((x1 - x0 + 1) * (y1 - y0 + 1))
        for (ty in y0..y1) for (tx in x0..x1) out.add(tx to ty)
        return out
    }

    // --- layers --------------------------------------------------------------

    fun updateDocumentMeta(meta: InkDocumentMeta) {
        require(meta.id == manifest.document.id) { "Document ID is immutable for a working document." }
        val updated = manifest.copy(document = meta)
        updated.validate()
        manifest = updated
        notifyChange()
    }

    fun layers(): List<InkLayerMeta> = manifest.layers
    fun getLayer(id: String): InkLayerMeta? = layersById[id]
    fun selectedLayerId(): String? = manifest.selectedLayerId

    fun addLayer(
        name: String,
        parentId: String? = null,
        aboveLayerId: String? = null
    ): InkLayerMeta {
        if (manifest.layers.size >= InkFormat.MAX_LAYERS)
            throw InkValidationException("Layer limit reached")
        if (parentId != null && layersById[parentId]?.type != "group")
            throw InkValidationException("New layer parent must be an existing group")
        val meta = InkLayerMeta(name = name, parentId = parentId)
        if (meta.type != "group") {
            val dir = File(workDir, "layers/${meta.id}")
            dir.mkdirs()
            tileStores[meta.id] = InkTileStore(meta.id, dir, manifest.rendering.tileCodec)
        }
        layersById[meta.id] = meta

        val newList = manifest.layers.toMutableList()
        val insertAt = if (aboveLayerId != null) {
            val idx = newList.indexOfFirst { it.id == aboveLayerId }
            if (idx >= 0) idx + 1 else newList.size
        } else newList.size
        newList.add(insertAt, meta)

        val finalList = if (parentId != null) {
            newList.map {
                if (it.id == parentId) it.copy(children = (it.children ?: emptyList()) + meta.id)
                else it
            }
        } else newList

        finalList.forEach { layersById[it.id] = it }
        manifest = manifest.copy(layers = finalList, selectedLayerId = meta.id)
        notifyChange()
        return meta
    }

    fun addGroup(name: String, parentId: String? = null, aboveLayerId: String? = null): InkLayerMeta {
        if (manifest.layers.size >= InkFormat.MAX_LAYERS)
            throw InkValidationException("Layer limit reached")
        if (parentId != null && layersById[parentId]?.type != "group")
            throw InkValidationException("New group parent must be an existing group")
        val group = InkLayerMeta(type = "group", parentId = parentId, children = emptyList(), name = name)
        layersById[group.id] = group
        val list = manifest.layers.toMutableList()
        val index = aboveLayerId?.let { id -> list.indexOfFirst { it.id == id }.takeIf { it >= 0 }?.plus(1) } ?: list.size
        list.add(index.coerceIn(0, list.size), group)
        val finalList = if (parentId == null) list else list.map {
            if (it.id == parentId) it.copy(children = (it.children ?: emptyList()) + group.id) else it
        }
        finalList.forEach { layersById[it.id] = it }
        manifest = manifest.copy(layers = finalList, selectedLayerId = group.id)
        notifyChange()
        return group
    }

    fun deleteLayer(layerId: String) {
        if (manifest.layers.size <= 1)
            throw InkValidationException("Cannot delete the last layer")
        val layer = layersById[layerId] ?: return
        layer.children?.forEach { deleteLayer(it) }

        // The directory is reclaimed only after the manifest checkpoint commits.
        tileStores.remove(layerId)?.close()
        layersById.remove(layerId)

        val newList = manifest.layers.filter { it.id != layerId }.map { l ->
            if (layer.parentId != null && l.id == layer.parentId)
                l.copy(children = l.children?.filter { it != layerId })
            else l
        }
        val newSelected = manifest.selectedLayerId?.takeIf { id -> newList.any { it.id == id } }
            ?: newList.lastOrNull()?.id
        newList.forEach { layersById[it.id] = it }
        manifest = manifest.copy(layers = newList, selectedLayerId = newSelected)
        notifyChange()
    }

    fun duplicateLayer(layerId: String): InkLayerMeta {
        val src = layersById[layerId] ?: throw InkValidationException("Layer not found")
        if (src.type == "group")
            throw InkValidationException("Group duplication is not supported by this engine yet")
        val sourceStore = storeForLayer(layerId) ?: throw InkValidationException("Source layer storage is unavailable")
        sourceStore.flushAll()
        val dup = addLayer("${src.name} copy", src.parentId, aboveLayerId = layerId)
        val emptyStore = tileStores.remove(dup.id) ?: throw InkValidationException("Duplicate layer storage is unavailable")
        emptyStore.close()
        val sourceTiles = File(workDir, "layers/$layerId/tiles")
        val targetDir = File(workDir, "layers/${dup.id}")
        val targetTiles = File(targetDir, "tiles")
        check(targetTiles.exists() || targetTiles.mkdirs()) { "Could not create duplicate layer tile directory" }
        try {
            sourceTiles.listFiles()?.filter { it.isFile && it.name.matches(Regex("-?\\d+_-?\\d+\\.tile")) }?.forEach { tile ->
                tile.copyTo(File(targetTiles, tile.name), overwrite = true)
            }
            tileStores[dup.id] = InkTileStore(dup.id, targetDir, manifest.rendering.tileCodec).also { it.recoverFromCrash() }
            updateLayer(dup.id) { it.copy(visible = src.visible, opacity = src.opacity, blendMode = src.blendMode, locked = src.locked) }
            return layersById[dup.id] ?: dup
        } catch (error: Throwable) {
            tileStores.remove(dup.id)?.close()
            targetDir.deleteRecursively()
            deleteLayer(dup.id)
            throw error
        }
    }

    fun updateLayer(layerId: String, transform: (InkLayerMeta) -> InkLayerMeta) {
        val newList = manifest.layers.map { if (it.id == layerId) transform(it) else it }
        manifest = manifest.copy(layers = newList)
        newList.firstOrNull { it.id == layerId }?.let { layersById[layerId] = it }
        notifyChange()
    }

    fun moveLayer(layerId: String, newParentId: String?, newIndex: Int) {
        require(newParentId != layerId) { "A layer cannot be its own parent" }
        require(newParentId == null || layersById[newParentId]?.type == "group") { "New parent must be a group" }
        var ancestor = newParentId
        while (ancestor != null) {
            require(ancestor != layerId) { "Moving this layer would create a group cycle" }
            ancestor = layersById[ancestor]?.parentId
        }
        val newList = manifest.layers.toMutableList()
        val idx = newList.indexOfFirst { it.id == layerId }
        if (idx < 0) return
        val layer = newList.removeAt(idx)
        val clamped = newIndex.coerceIn(0, newList.size)
        val updated = layer.copy(parentId = newParentId)
        newList.add(clamped, updated)
        val adjusted = if (layer.parentId == newParentId) newList else newList.map { candidate ->
            when (candidate.id) {
                layer.parentId -> if (candidate.children != null) candidate.copy(children = candidate.children.filterNot { it == layerId }) else candidate
                newParentId -> candidate.copy(children = (candidate.children ?: emptyList()).filterNot { it == layerId } + layerId)
                else -> candidate
            }
        }
        adjusted.forEach { layersById[it.id] = it }
        manifest = manifest.copy(layers = adjusted)
        notifyChange()
    }

    fun selectLayer(layerId: String) {
        if (layersById.containsKey(layerId)) {
            manifest = manifest.copy(selectedLayerId = layerId)
            notifyChange()
        }
    }

    // --- save ----------------------------------------------------------------

    /** Flush only dirty tiles, then atomically rewrite the manifest. Cheap. */
    fun saveIncremental() {
        tileStores.values.forEach { it.flushDirty() }
        writeManifest()
        cleanupOrphanLayerDirectories()
    }

    /** Flush every cached tile. Used before export or on explicit Save. */
    fun saveFull() {
        tileStores.values.forEach { it.flushAll() }
        writeManifest()
        cleanupOrphanLayerDirectories()
    }

    private fun writeManifest() {
        val json = InkManifestCodec.toJson(manifest)
        InkManifestJournal.append(workDir, json)
        val target = File(workDir, "manifest.json")
        val temp = File(workDir, "manifest.json.tmp")
        try {
            FileOutputStream(temp).use { stream ->
                stream.write(json.toByteArray(Charsets.UTF_8))
                stream.fd.sync()
            }
            atomicReplace(temp, target)
        } catch (error: Exception) {
            throw InkFormatException("Could not commit document manifest", error)
        }
    }

    /** Reclaim directories only after a committed manifest no longer references them. */
    internal fun cleanupOrphanLayerDirectories() {
        val root = File(workDir, "layers")
        root.listFiles()?.filter { it.isDirectory && it.name !in layersById }?.forEach { it.deleteRecursively() }
    }

    fun close() {
        tileStores.values.forEach { it.close() }
    }

    // --- listeners -----------------------------------------------------------

    private fun notifyChange() = listeners.forEach { it(this) }
    fun addListener(l: (InkDocumentV2) -> Unit) { listeners.add(l) }
    fun removeListener(l: (InkDocumentV2) -> Unit) { listeners.remove(l) }
}

// ============================================================================
// CODEC — create, open, export, import
// ============================================================================

object InkCodecV2 {
    private const val MAX_ARCHIVE_ENTRIES = 2_000_000
    private const val MAX_MANIFEST_BYTES = 4L * 1024L * 1024L
    private const val MAX_THUMBNAIL_BYTES = 16L * 1024L * 1024L


    fun createFromManifest(rootDir: File, manifest: InkManifest): InkDocumentV2 {
        manifest.validate()
        val workDir = File(rootDir, "${manifest.document.id}${InkFormat.WORK_DIR_SUFFIX}")
        check(workDir.exists() || workDir.mkdirs()) { "Cannot create document working directory." }
        return InkDocumentV2(manifest, workDir).also { it.saveFull() }
    }

    fun createNew(
        rootDir: File,
        meta: InkDocumentMeta,
        tileCodec: String = InkFormat.TILE_CODEC_RAW
    ): InkDocumentV2 {
        val workDir = File(rootDir, "${meta.id}${InkFormat.WORK_DIR_SUFFIX}")
        workDir.mkdirs()
        val initialLayer = InkLayerMeta(name = "Layer 1")
        val manifest = InkManifest(
            document = meta,
            rendering = InkRenderingMeta(tileCodec = tileCodec),
            layers = listOf(initialLayer),
            selectedLayerId = initialLayer.id
        )
        return InkDocumentV2(manifest, workDir).also { it.saveFull() }
    }

    fun openWorkDir(workDir: File): InkDocumentV2 {
        InkManifestJournal.recover(workDir)
        val manifestFile = File(workDir, "manifest.json")
        if (!manifestFile.exists())
            throw InkFormatException("Not a valid .inkwork directory: manifest.json missing")
        val manifest = InkManifestCodec.parse(manifestFile.readText())
        manifest.validate()
        InkCrashRecovery.recoverWorkDir(workDir)
        return InkDocumentV2(manifest, workDir).also { it.cleanupOrphanLayerDirectories() }
    }

    /** Pack a working document into a portable .ink ZIP. Crash-safe: temp then atomic move. */
    fun exportToZip(doc: InkDocumentV2, targetFile: File) {
        doc.saveFull() // flush everything before packing
        val outputDir = targetFile.parentFile ?: doc.workDir
        check(outputDir.exists() || outputDir.mkdirs()) { "Cannot create export directory." }
        val manifestBytes = File(doc.workDir, "manifest.json").length()
        val thumbnailBytes = File(doc.workDir, "thumbnail.png").takeIf { it.exists() }?.length() ?: 0L
        val tileBytes = doc.manifest.layers.sumOf { layer ->
            File(doc.workDir, "layers/${layer.id}/tiles").listFiles()
                ?.filter { it.isFile && it.name.endsWith(".tile") }
                ?.sumOf { it.length() } ?: 0L
        }
        val estimatedArchiveBytes = manifestBytes + thumbnailBytes + tileBytes
        if (estimatedArchiveBytes > InkFormat.MAX_TOTAL_BYTES)
            throw InkFormatException("The project exceeds the portable .ink archive size limit.")
        if (outputDir.usableSpace < estimatedArchiveBytes + 16L * 1024 * 1024)
            throw InkFormatException("Not enough free storage to create a safe .ink export copy.")
        val temp = File(outputDir, "${targetFile.name}.tmp")
        try {
            ZipOutputStream(BufferedOutputStream(FileOutputStream(temp))).use { zos ->
                writeFileEntry(zos, "manifest.json", File(doc.workDir, "manifest.json"))
                val thumb = File(doc.workDir, "thumbnail.png")
                if (thumb.exists()) writeFileEntry(zos, "thumbnail.png", thumb)
                doc.manifest.layers.forEach { layer ->
                    val layerTilesDir = File(doc.workDir, "layers/${layer.id}/tiles")
                    if (!layerTilesDir.exists()) return@forEach
                    layerTilesDir.listFiles()?.sortedBy { it.name }?.forEach { file ->
                        if (file.isFile && file.name.endsWith(".tile")) writeFileEntry(zos, "layers/${layer.id}/tiles/${file.name}", file)
                    }
                }
            }
            FileOutputStream(temp, true).use { it.fd.sync() }
            verifyZip(temp)
            atomicReplace(temp, targetFile)
        } catch (e: Exception) {
            temp.delete()
            throw InkFormatException("Export failed", e)
        }
    }

    /** Extract a .ink ZIP into a fresh staging directory with strict bounds. */
    fun importFromZip(sourceZip: File, targetWorkDir: File): InkDocumentV2 {
        if (targetWorkDir.exists() && targetWorkDir.listFiles()?.isNotEmpty() == true)
            throw InkFormatException("Import target must be a new or empty working directory.")
        check(targetWorkDir.exists() || targetWorkDir.mkdirs()) {
            "Cannot create import working directory."
        }
        val staging = File(targetWorkDir.parentFile ?: targetWorkDir, targetWorkDir.name + ".importing")
        if (staging.exists()) staging.deleteRecursively()
        check(staging.mkdirs()) { "Cannot create import staging directory." }

        val buffer = ByteArray(64 * 1024)
        val seen = HashSet<String>()
        var totalBytes = 0L
        var manifestBytes: ByteArray? = null
        val tilePath = Regex("layers/([A-Za-z0-9_-]{1,128})/tiles/(-?\\d+_-?\\d+\\.tile)")

        try {
            ZipInputStream(BufferedInputStream(FileInputStream(sourceZip))).use { zis ->
                var entry: ZipEntry? = zis.nextEntry
                var entryCount = 0
                while (entry != null) {
                    entryCount++
                    if (entryCount > MAX_ARCHIVE_ENTRIES)
                        throw InkFormatException("Archive contains too many entries.")
                    if (entry.isDirectory) {
                        zis.closeEntry()
                        entry = zis.nextEntry
                        continue
                    }
                    if (!seen.add(entry.name))
                        throw InkFormatException("Duplicate archive entry: ${entry.name}")

                    when {
                        entry.name == "manifest.json" -> {
                            manifestBytes = readBounded(zis, buffer, MAX_MANIFEST_BYTES)
                            totalBytes += manifestBytes!!.size
                        }
                        entry.name == "thumbnail.png" -> {
                            totalBytes += copyBounded(
                                zis, File(staging, "thumbnail.png"), buffer, MAX_THUMBNAIL_BYTES
                            )
                        }
                        tilePath.matches(entry.name) -> {
                            val match = tilePath.matchEntire(entry.name)!!
                            val layerId = match.groupValues[1]
                            val tileName = match.groupValues[2]
                            val output = File(staging, "layers/$layerId/tiles/$tileName")
                            totalBytes += copyBounded(zis, output, buffer, InkFormat.MAX_ENTRY_BYTES)
                        }
                        else -> throw InkFormatException("Unsupported or unsafe archive path: ${entry.name}")
                    }
                    if (totalBytes > InkFormat.MAX_TOTAL_BYTES)
                        throw InkFormatException("Archive exceeds the maximum uncompressed size.")
                    zis.closeEntry()
                    entry = zis.nextEntry
                }
            }

            val bytes = manifestBytes ?: throw InkFormatException("manifest.json missing in archive")
            val parsed = InkManifestCodec.parse(String(bytes, Charsets.UTF_8))
            parsed.validate()
            val allowedLayerIds = parsed.layers.map { it.id }.toSet()
            File(staging, "layers").listFiles()?.forEach { directory ->
                if (directory.name !in allowedLayerIds)
                    throw InkFormatException("Archive contains tile data for an unknown layer.")
            }
            File(staging, "manifest.json").writeBytes(bytes)
            if (targetWorkDir.exists()) targetWorkDir.deleteRecursively()
            check(staging.renameTo(targetWorkDir)) { "Could not commit imported working directory." }
            return openWorkDir(targetWorkDir)
        } catch (error: Exception) {
            staging.deleteRecursively()
            throw if (error is InkFormatException) error
            else InkFormatException("Import failed validation.", error)
        }
    }

    // --- helpers -------------------------------------------------------------

    private fun writeFileEntry(zos: ZipOutputStream, name: String, file: File) {
        val entry = ZipEntry(name)
        entry.time = 0L
        zos.putNextEntry(entry)
        FileInputStream(file).use { it.copyTo(zos, 64 * 1024) }
        zos.closeEntry()
    }

    private fun readBounded(input: InputStream, buffer: ByteArray, limit: Long): ByteArray {
        val output = ByteArrayOutputStream()
        var total = 0L
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            total += count
            if (total > limit) throw InkFormatException("Archive entry exceeds its size limit.")
            output.write(buffer, 0, count)
        }
        return output.toByteArray()
    }

    private fun copyBounded(
        input: InputStream,
        target: File,
        buffer: ByteArray,
        limit: Long
    ): Long {
        target.parentFile?.let { check(it.exists() || it.mkdirs()) }
        var total = 0L
        FileOutputStream(target).use { output ->
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                total += count
                if (total > limit) throw InkFormatException("Archive entry exceeds its size limit.")
                output.write(buffer, 0, count)
            }
            output.fd.sync()
        }
        return total
    }

    private fun verifyZip(file: File) {
        ZipInputStream(BufferedInputStream(FileInputStream(file))).use { zis ->
            var entry: ZipEntry? = zis.nextEntry
            val buffer = ByteArray(16 * 1024)
            while (entry != null) {
                // Reading every byte to EOF makes ZipInputStream check the CRC
                while (zis.read(buffer) != -1) { /* drain */ }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
    }
}

// ============================================================================
// CRASH RECOVERY
// ============================================================================

object InkCrashRecovery {
    /**
     * Called before layer stores are opened. Leave WAL records intact: each
     * InkTileStore replays only complete, decodable records using its codec.
     */
    fun recoverWorkDir(workDir: File) {
        val layersDir = File(workDir, "layers")
        if (layersDir.exists()) {
            layersDir.listFiles()?.forEach { layerDir ->
                if (!layerDir.isDirectory) return@forEach
                File(layerDir, "tiles").listFiles()?.forEach {
                    if (it.name.endsWith(".tmp")) it.delete()
                }
            }
        }
        File(workDir, "manifest.json.tmp").takeIf { it.exists() }?.delete()
    }
}
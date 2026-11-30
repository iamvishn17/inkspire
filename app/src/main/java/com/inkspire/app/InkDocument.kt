package com.inkspire.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.RectF
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlin.math.ceil
import kotlin.math.min

/**
 * Inkspire's native document model and .ink archive codec.
 *
 * A .ink file is a ZIP container with a versioned JSON manifest, a preview,
 * and independently encoded 512px tiles for each layer. ZIP's DEFLATE method
 * provides balanced compression while PNG keeps tile pixels lossless.
 *
 * The codec is deliberately separate from the UI and PSD interchange codec.
 */
internal object InkDocumentFormat {
    const val FORMAT_NAME = "Inkspire"
    const val CURRENT_VERSION = 1
    const val TILE_SIZE = 512
    const val MAX_DIMENSION = 100_000
    const val MAX_PIXELS = 40_000_000L
    private const val MAX_TILE_ENTRIES = 8192
    private const val MAX_ARCHIVE_ENTRY_BYTES = 128L * 1024L * 1024L
    private const val MAX_TOTAL_UNCOMPRESSED_BYTES = 1024L * 1024L * 1024L

    data class Metadata(
        val name: String,
        val width: Int,
        val height: Int,
        val dpi: Int = 300,
        val unit: String = "px",
        val colorSpace: String = "sRGB",
        val background: String = "white",
        val tileSize: Int = TILE_SIZE
    )

    data class Layer(
        val id: String = UUID.randomUUID().toString(),
        val name: String,
        val visible: Boolean = true,
        val opacity: Float = 1f,
        val blendMode: String = "normal",
        val locked: Boolean = false,
        val bitmap: Bitmap
    )

    data class Document(val metadata: Metadata, val layers: List<Layer>, val selectedLayerId: String? = null)

    data class TiledLayer(
        val id: String,
        val name: String,
        val visible: Boolean,
        val opacity: Float,
        val blendMode: String = "normal",
        val locked: Boolean = false,
        val tiles: TileBitmapStore
    )

    data class TiledDocument(
        val metadata: Metadata,
        val layers: List<TiledLayer>,
        val selectedLayerId: String? = null
    )

    fun validate(metadata: Metadata, layers: List<Layer>) {
        require(metadata.name.isNotBlank()) { "Document name cannot be empty." }
        require(metadata.width in 1..MAX_DIMENSION && metadata.height in 1..MAX_DIMENSION) {
            "Canvas dimensions must be between 1 and $MAX_DIMENSION pixels."
        }
        require(metadata.width.toLong() * metadata.height.toLong() * layers.size.toLong() <= MAX_PIXELS) {
            "This canvas exceeds Inkspire's current safety limit of $MAX_PIXELS pixels."
        }
        require(metadata.dpi in 1..9600) { "DPI must be between 1 and 9600." }
        require(metadata.unit in setOf("px", "in", "cm", "mm")) { "Unsupported canvas unit." }
        require(metadata.colorSpace == "sRGB") { "Only sRGB documents are currently supported." }
        require(isValidBackground(metadata.background)) { "Unsupported document background." }
        require(metadata.tileSize == TILE_SIZE) { "This Inkspire version supports 512px document tiles." }
        require(layers.isNotEmpty() && layers.size <= 2000) { "A document must contain between 1 and 2000 layers." }
        layers.forEach {
            require(it.name.isNotBlank() && it.name.length <= 256)
            require(it.opacity.isFinite() && it.opacity in 0f..1f)
            require(it.bitmap.width == metadata.width && it.bitmap.height == metadata.height) {
                "Every layer bitmap must match the document dimensions."
            }
        }
    }

    /**
     * Writes the live tile stores directly. No full-canvas layer bitmap or
     * temporary full-resolution composite is created during native saving.
     */
    fun writeTiled(document: TiledDocument, output: OutputStream) {
        val metadata = document.metadata
        require(metadata.name.isNotBlank())
        require(metadata.width in 1..MAX_DIMENSION && metadata.height in 1..MAX_DIMENSION)
        require(metadata.dpi in 1..9600 && metadata.unit in setOf("px", "in", "cm", "mm"))
        require(isValidBackground(metadata.background)) { "Unsupported document background." }
        require(metadata.colorSpace == "sRGB") { "Only sRGB documents are currently supported." }
        require(document.layers.isNotEmpty() && document.layers.size <= 2000)
        require(metadata.width.toLong() * metadata.height.toLong() * document.layers.size.toLong() <= MAX_PIXELS)
        val layerIds = document.layers.map { it.id }
        require(layerIds.all { it.isNotBlank() } && layerIds.toSet().size == layerIds.size) { "Layer IDs must be unique and non-empty." }
        require(document.selectedLayerId == null || document.selectedLayerId in layerIds) { "Selected layer does not exist." }
        require(document.layers.sumOf { it.tiles.allocatedTileCount() } <= MAX_TILE_ENTRIES) { "Document contains too many allocated tiles." }
        val blendModes = setOf("normal", "multiply", "screen", "overlay", "darken", "lighten", "add")
        document.layers.forEach {
            require(it.name.isNotBlank() && it.name.length <= 256)
            require(it.opacity.isFinite() && it.opacity in 0f..1f)
            require(it.blendMode in blendModes) { "Unsupported layer blend mode: ${it.blendMode}" }
            require(it.tiles.width == metadata.width && it.tiles.height == metadata.height)
        }

        val zip = ZipOutputStream(output)
        zip.setLevel(6)
        putBytes(zip, "manifest.json", tiledManifest(document).toByteArray(Charsets.UTF_8))

        val scale = min(256f / metadata.width, 256f / metadata.height)
        val thumbWidth = (metadata.width * scale).toInt().coerceAtLeast(1)
        val thumbHeight = (metadata.height * scale).toInt().coerceAtLeast(1)
        val thumbnail = Bitmap.createBitmap(thumbWidth, thumbHeight, Bitmap.Config.ARGB_8888)
        val thumbCanvas = Canvas(thumbnail)
        if (metadata.background != "transparent") {
            thumbCanvas.drawColor(if (metadata.background == "white") android.graphics.Color.WHITE else android.graphics.Color.parseColor(metadata.background))
        }
        thumbCanvas.scale(scale, scale)
        val thumbPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG or android.graphics.Paint.FILTER_BITMAP_FLAG)
        document.layers.forEach { layer ->
            if (layer.visible && layer.opacity > 0f) {
                thumbPaint.alpha = (layer.opacity * 255f).toInt().coerceIn(0, 255)
                thumbPaint.xfermode = when (layer.blendMode) {
                    "multiply" -> android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.MULTIPLY)
                    "screen" -> android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.SCREEN)
                    "overlay" -> android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.OVERLAY)
                    "darken" -> android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.DARKEN)
                    "lighten" -> android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.LIGHTEN)
                    "add" -> android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.ADD)
                    else -> null
                }
                layer.tiles.drawTo(thumbCanvas, paint = thumbPaint)
            }
        }
        val thumbnailBytes = ByteArrayOutputStream()
        check(thumbnail.compress(Bitmap.CompressFormat.PNG, 100, thumbnailBytes)) { "Could not encode document thumbnail." }
        putBytes(zip, "thumbnail.png", thumbnailBytes.toByteArray())
        thumbnail.recycle()

        document.layers.forEachIndexed { layerIndex, layer ->
            layer.tiles.forEachAllocatedTile { tileX, tileY, tile ->
                if (!isTransparent(tile)) {
                    val bytes = ByteArrayOutputStream()
                    check(tile.compress(Bitmap.CompressFormat.PNG, 100, bytes)) { "Could not encode canvas tile." }
                    putBytes(zip, "layers/$layerIndex/tiles/${tileX}_${tileY}.png", bytes.toByteArray())
                }
            }
        }
        zip.finish()
        zip.flush()
    }

    fun writeAtomically(document: TiledDocument, target: java.io.File) {
        val parent = target.absoluteFile.parentFile ?: error("Document has no parent directory.")
        check(parent.exists() || parent.mkdirs()) { "Could not create document directory." }
        val temporary = java.io.File(parent, target.name + ".saving")
        try {
            temporary.outputStream().buffered().use { writeTiled(document, it) }
            // Read every ZIP entry to verify the completed archive and its CRCs
            // without decoding tiles or allocating full-size layer bitmaps.
            ZipInputStream(temporary.inputStream().buffered()).use { zip ->
                val buffer = ByteArray(32 * 1024)
                while (true) {
                    val entry = zip.nextEntry ?: break
                    while (zip.read(buffer) != -1) { }
                    zip.closeEntry()
                }
            }
            android.system.Os.rename(temporary.absolutePath, target.absolutePath)
        } finally {
            if (temporary.exists()) temporary.delete()
        }
    }

    private fun isValidBackground(value: String): Boolean =
        value == "transparent" || value == "white" ||
            (value.matches(Regex("^#[0-9A-Fa-f]{6}([0-9A-Fa-f]{2})?$")))

    private fun tiledManifest(document: TiledDocument): String {
        val root = JSONObject()
        root.put("format", FORMAT_NAME)
        root.put("formatVersion", CURRENT_VERSION)
        root.put("document", JSONObject().apply {
            put("name", document.metadata.name)
            put("width", document.metadata.width)
            put("height", document.metadata.height)
            put("unit", document.metadata.unit)
            put("dpi", document.metadata.dpi)
            put("colorSpace", document.metadata.colorSpace)
            put("background", document.metadata.background)
        })
        root.put("rendering", JSONObject().put("tileSize", TILE_SIZE))
        root.put("layers", JSONArray().apply {
            document.layers.forEach { layer ->
                put(JSONObject().apply {
                    put("id", layer.id)
                    put("name", layer.name)
                    put("visible", layer.visible)
                    put("opacity", layer.opacity.toDouble())
                    put("blendMode", layer.blendMode)
                    put("locked", layer.locked)
                })
            }
        })
        document.selectedLayerId?.let { root.put("selectedLayerId", it) }
        return root.toString(2)
    }

    fun write(document: Document, output: OutputStream) {
        validate(document.metadata, document.layers)
        val zip = ZipOutputStream(output)
        zip.setLevel(6)
        putBytes(zip, "manifest.json", manifest(document).toByteArray(Charsets.UTF_8))
        makeThumbnail(document)?.let { thumbnail ->
            val bytes = ByteArrayOutputStream()
            thumbnail.compress(Bitmap.CompressFormat.PNG, 100, bytes)
            putBytes(zip, "thumbnail.png", bytes.toByteArray())
            thumbnail.recycle()
        }

        document.layers.forEachIndexed { layerIndex, layer ->
            val columns = ceil(document.metadata.width / TILE_SIZE.toDouble()).toInt()
            val rows = ceil(document.metadata.height / TILE_SIZE.toDouble()).toInt()
            for (tileY in 0 until rows) for (tileX in 0 until columns) {
                val left = tileX * TILE_SIZE
                val top = tileY * TILE_SIZE
                val tileWidth = min(TILE_SIZE, document.metadata.width - left)
                val tileHeight = min(TILE_SIZE, document.metadata.height - top)
                val tile = Bitmap.createBitmap(layer.bitmap, left, top, tileWidth, tileHeight)
                if (!isTransparent(tile)) {
                    val bytes = ByteArrayOutputStream()
                    check(tile.compress(Bitmap.CompressFormat.PNG, 100, bytes)) { "Could not encode canvas tile." }
                    putBytes(zip, "layers/$layerIndex/tiles/${tileX}_${tileY}.png", bytes.toByteArray())
                }
                tile.recycle()
            }
        }
        zip.finish()
        zip.flush()
    }

    /**
     * Opens a native archive into sparse tile stores. Encoded tile entries are
     * decoded one at a time and retained as individual tiles; no full-canvas
     * layer bitmap is allocated.
     */
    fun readTiled(input: InputStream): TiledDocument {
        var metadata: Metadata? = null
        var layers: MutableList<TiledLayer>? = null
        var selectedLayerId: String? = null
        var totalBytes = 0L
        val seenTileEntries = HashSet<String>()
        val seenArchiveEntries = HashSet<String>()
        var tileEntryCount = 0
        try {
        ZipInputStream(input).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                require(!entry.isDirectory) { "Unexpected directory entry in .ink archive." }
                val name = entry.name
                require(seenArchiveEntries.add(name)) { "Duplicate archive entry: $name" }
                require(!name.startsWith("/") && !name.contains("..") && !name.contains('\\')) {
                    "Unsafe path in .ink archive."
                }
                val bytes = zip.readBounded(MAX_ARCHIVE_ENTRY_BYTES)
                totalBytes += bytes.size
                require(totalBytes <= MAX_TOTAL_UNCOMPRESSED_BYTES) { "Inkspire document is too large to open safely." }

                if (name == "manifest.json") {
                    require(metadata == null) { "Duplicate document manifest." }
                    val root = JSONObject(String(bytes, Charsets.UTF_8))
                    require(root.optString("format") == FORMAT_NAME) { "This is not an Inkspire document." }
                    val version = root.optInt("formatVersion", -1)
                    require(version in 1..CURRENT_VERSION) { "This .ink document was created by a newer or unsupported Inkspire version." }
                    val d = root.getJSONObject("document")
                    val rendering = root.getJSONObject("rendering")
                    val parsedMetadata = Metadata(
                        name = d.optString("name", "Untitled"),
                        width = d.getInt("width"),
                        height = d.getInt("height"),
                        dpi = d.optInt("dpi", 300),
                        unit = d.optString("unit", "px"),
                        colorSpace = d.optString("colorSpace", "sRGB"),
                        background = d.optString("background", "white"),
                        tileSize = rendering.optInt("tileSize", TILE_SIZE)
                    )
                    val layerJson = root.getJSONArray("layers")
                    require(parsedMetadata.width in 1..MAX_DIMENSION && parsedMetadata.height in 1..MAX_DIMENSION)
                    require(parsedMetadata.width.toLong() * parsedMetadata.height.toLong() * layerJson.length().toLong() <= MAX_PIXELS)
                    require(parsedMetadata.dpi in 1..9600 && parsedMetadata.unit in setOf("px", "in", "cm", "mm"))
                    require(parsedMetadata.tileSize == TILE_SIZE)
                    require(layerJson.length() in 1..2000)
                    require(parsedMetadata.name.isNotBlank() && parsedMetadata.name.length <= 256)
                    require(parsedMetadata.colorSpace == "sRGB")
                    require(isValidBackground(parsedMetadata.background)) { "Unsupported document background." }
                    val ids = (0 until layerJson.length()).map { layerJson.getJSONObject(it).optString("id") }
                    require(ids.all { it.isNotBlank() } && ids.toSet().size == ids.size) { "Layer IDs must be unique and non-empty." }
                    val supportedBlendModes = setOf("normal", "multiply", "screen", "overlay", "darken", "lighten", "add")
                    for (index in 0 until layerJson.length()) {
                        val item = layerJson.getJSONObject(index)
                        require(item.optString("name").isNotBlank() && item.optString("name").length <= 256)
                        val opacity = item.optDouble("opacity", 1.0)
                        require(opacity.isFinite() && opacity in 0.0..1.0)
                        require(item.optString("blendMode", "normal") in supportedBlendModes)
                    }
                    metadata = parsedMetadata
                    layers = MutableList(layerJson.length()) { index ->
                        val item = layerJson.getJSONObject(index)
                        TiledLayer(
                            id = item.optString("id").ifBlank { UUID.randomUUID().toString() },
                            name = item.optString("name", "Layer ${index + 1}"),
                            visible = item.optBoolean("visible", true),
                            opacity = item.optDouble("opacity", 1.0).toFloat(),
                            blendMode = item.optString("blendMode", "normal"),
                            locked = item.optBoolean("locked", false),
                            tiles = TileBitmapStore(parsedMetadata.width, parsedMetadata.height)
                        )
                    }
                    selectedLayerId = root.optString("selectedLayerId").takeIf { it.isNotBlank() }
                    require(selectedLayerId == null || selectedLayerId in ids) { "Selected layer does not exist." }
                } else if (name.startsWith("layers/")) {
                    val docMetadata = metadata ?: error("The .ink manifest must appear before its tile data.")
                    val match = Regex("^layers/(\\d+)/tiles/(\\d+)_(\\d+)\\.png$").matchEntire(name)
                        ?: error("Invalid tile entry path.")
                    val layerIndex = match.groupValues[1].toInt()
                    val tileX = match.groupValues[2].toInt()
                    val tileY = match.groupValues[3].toInt()
                    val targetLayers = layers ?: error("Missing layer metadata.")
                    require(layerIndex in targetLayers.indices)
                    val tileLeft = tileX.toLong() * TILE_SIZE
                    val tileTop = tileY.toLong() * TILE_SIZE
                    require(tileLeft < docMetadata.width && tileTop < docMetadata.height) { "Tile lies outside the canvas." }
                    val expectedWidth = min(TILE_SIZE.toLong(), docMetadata.width.toLong() - tileLeft).toInt()
                    val expectedHeight = min(TILE_SIZE.toLong(), docMetadata.height.toLong() - tileTop).toInt()
                    require(seenTileEntries.add(name)) { "Duplicate tile entry: $name" }
                    tileEntryCount += 1
                    require(tileEntryCount <= MAX_TILE_ENTRIES) { "Document contains too many allocated tiles." }
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                    require(bounds.outWidth == expectedWidth && bounds.outHeight == expectedHeight) {
                        "Tile dimensions do not match the document manifest."
                    }
                    val tile = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                        ?: error("Invalid tile data: $name")
                    targetLayers[layerIndex].tiles.putTile(tileX, tileY, tile)
                }
                zip.closeEntry()
            }
        }
        val finalMetadata = metadata ?: error("This .ink file has no document manifest.")
        val finalLayers = layers ?: error("This .ink file has no layer data.")
        finalLayers.forEach {
            require(it.name.isNotBlank() && it.name.length <= 256)
            require(it.opacity.isFinite() && it.opacity in 0f..1f)
        }
        return TiledDocument(finalMetadata, finalLayers, selectedLayerId)
        } catch (error: Throwable) {
            layers?.forEach { it.tiles.release() }
            throw error
        }
    }

    fun read(input: InputStream): Document {
        val entries = LinkedHashMap<String, ByteArray>()
        var total = 0L
        ZipInputStream(input).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                require(!entry.isDirectory) { "Unexpected directory entry in .ink archive." }
                val name = entry.name
                require(!name.startsWith("/") && !name.contains("..") && !name.contains('\\')) {
                    "Unsafe path in .ink archive."
                }
                val bytes = zip.readBounded(MAX_ARCHIVE_ENTRY_BYTES)
                total += bytes.size
                require(total <= MAX_TOTAL_UNCOMPRESSED_BYTES) { "Inkspire document is too large to open safely." }
                require(entries.put(name, bytes) == null) { "Duplicate archive entry: $name" }
                zip.closeEntry()
            }
        }
        val manifestBytes = entries["manifest.json"] ?: error("This .ink file has no document manifest.")
        val root = JSONObject(String(manifestBytes, Charsets.UTF_8))
        require(root.optString("format") == FORMAT_NAME) { "This is not an Inkspire document." }
        val version = root.optInt("formatVersion", -1)
        require(version in 1..CURRENT_VERSION) { "This .ink document was created by a newer or unsupported Inkspire version." }
        val d = root.getJSONObject("document")
        val r = root.getJSONObject("rendering")
        val metadata = Metadata(
            name = d.optString("name", "Untitled"),
            width = d.getInt("width"),
            height = d.getInt("height"),
            dpi = d.optInt("dpi", 300),
            unit = d.optString("unit", "px"),
            colorSpace = d.optString("colorSpace", "sRGB"),
            background = d.optString("background", "white"),
            tileSize = r.optInt("tileSize", TILE_SIZE)
        )
        val layerJson = root.getJSONArray("layers")
        require(layerJson.length() in 1..2000)
        require(metadata.width in 1..MAX_DIMENSION && metadata.height in 1..MAX_DIMENSION)
        require(metadata.width.toLong() * metadata.height.toLong() * layerJson.length().toLong() <= MAX_PIXELS)
        require(metadata.tileSize == TILE_SIZE)
        require(metadata.colorSpace == "sRGB")
        require(isValidBackground(metadata.background))
        val layers = ArrayList<Layer>(layerJson.length())
        try {
            for (i in 0 until layerJson.length()) {
                val item = layerJson.getJSONObject(i)
                val bitmap = Bitmap.createBitmap(metadata.width, metadata.height, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bitmap)
                val columns = ceil(metadata.width / TILE_SIZE.toDouble()).toInt()
                val rows = ceil(metadata.height / TILE_SIZE.toDouble()).toInt()
                for (tileY in 0 until rows) for (tileX in 0 until columns) {
                    val key = "layers/$i/tiles/${tileX}_${tileY}.png"
                    val bytes = entries[key] ?: continue // sparse transparent tile
                    val left = tileX * TILE_SIZE
                    val top = tileY * TILE_SIZE
                    val expectedWidth = min(TILE_SIZE, metadata.width - left)
                    val expectedHeight = min(TILE_SIZE, metadata.height - top)
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                    require(bounds.outWidth == expectedWidth && bounds.outHeight == expectedHeight) {
                        "Tile dimensions do not match the document manifest."
                    }
                    val tile = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                        ?: error("Invalid tile data: $key")
                    canvas.drawBitmap(tile, left.toFloat(), top.toFloat(), null)
                    tile.recycle()
                }
                layers += Layer(
                    id = item.optString("id").ifBlank { UUID.randomUUID().toString() },
                    name = item.optString("name", "Layer ${i + 1}"),
                    visible = item.optBoolean("visible", true),
                    opacity = item.optDouble("opacity", 1.0).toFloat(),
                    blendMode = item.optString("blendMode", "normal"),
                    locked = item.optBoolean("locked", false),
                    bitmap = bitmap
                )
            }
            validate(metadata, layers)
        } catch (failure: Throwable) {
            layers.forEach { if (!it.bitmap.isRecycled) it.bitmap.recycle() }
            throw failure
        }
        return Document(metadata, layers, root.optString("selectedLayerId").takeIf { it.isNotBlank() })
    }

    fun writeAtomically(document: Document, target: java.io.File) {
        val parent = target.absoluteFile.parentFile ?: error("Document has no parent directory.")
        check(parent.exists() || parent.mkdirs()) { "Could not create document directory." }
        val temporary = java.io.File(parent, target.name + ".saving")
        try {
            temporary.outputStream().buffered().use { write(document, it) }
            // Re-open and validate the completed archive before replacing the previous save.
            temporary.inputStream().buffered().use { read(it).layers.forEach { layer -> layer.bitmap.recycle() } }
            // Same-directory rename is atomic on Android's filesystem.
            android.system.Os.rename(temporary.absolutePath, target.absolutePath)
        } finally {
            if (temporary.exists()) temporary.delete()
        }
    }

    private fun manifest(document: Document): String {
        val root = JSONObject()
        root.put("format", FORMAT_NAME)
        root.put("formatVersion", CURRENT_VERSION)
        root.put("document", JSONObject().apply {
            put("name", document.metadata.name)
            put("width", document.metadata.width)
            put("height", document.metadata.height)
            put("unit", document.metadata.unit)
            put("dpi", document.metadata.dpi)
            put("colorSpace", document.metadata.colorSpace)
            put("background", document.metadata.background)
        })
        root.put("rendering", JSONObject().put("tileSize", TILE_SIZE))
        root.put("layers", JSONArray().apply {
            document.layers.forEach { layer ->
                put(JSONObject().apply {
                    put("id", layer.id)
                    put("name", layer.name)
                    put("visible", layer.visible)
                    put("opacity", layer.opacity.toDouble())
                    put("blendMode", layer.blendMode)
                    put("locked", layer.locked)
                })
            }
        })
        document.selectedLayerId?.let { root.put("selectedLayerId", it) }
        return root.toString(2)
    }

    private fun makeThumbnail(document: Document): Bitmap? {
        val scale = min(256f / document.metadata.width, 256f / document.metadata.height)
        val w = (document.metadata.width * scale).toInt().coerceAtLeast(1)
        val h = (document.metadata.height * scale).toInt().coerceAtLeast(1)
        val thumbnail = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(thumbnail)
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG or android.graphics.Paint.FILTER_BITMAP_FLAG)
        document.layers.forEach { layer ->
            if (layer.visible && layer.opacity > 0f) {
                paint.alpha = (layer.opacity * 255f).toInt()
                canvas.drawBitmap(layer.bitmap, null, RectF(0f, 0f, w.toFloat(), h.toFloat()), paint)
            }
        }
        paint.alpha = 255
        return thumbnail
    }

    private fun isTransparent(bitmap: Bitmap): Boolean {
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        return pixels.all { (it ushr 24) == 0 }
    }

    private fun putBytes(zip: ZipOutputStream, name: String, bytes: ByteArray) {
        zip.putNextEntry(ZipEntry(name))
        zip.write(bytes)
        zip.closeEntry()
    }

    private fun InputStream.readBounded(limit: Long): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(32 * 1024)
        var count: Int
        var total = 0L
        while (read(buffer).also { count = it } != -1) {
            total += count
            require(total <= limit) { "Archive entry exceeds the allowed size." }
            out.write(buffer, 0, count)
        }
        return out.toByteArray()
    }
}

/** Session-independent crash snapshot stored in app-private storage, never in the user's document. */
internal class InkAutosaveStore(private val directory: java.io.File) {
    fun save(document: InkDocumentFormat.Document) {
        val target = java.io.File(directory, safeName(document.metadata.name) + ".ink-recovery")
        InkDocumentFormat.writeAtomically(document, target)
    }

    fun save(document: InkDocumentFormat.TiledDocument) {
        val target = java.io.File(directory, safeName(document.metadata.name) + ".ink-recovery")
        InkDocumentFormat.writeAtomically(document, target)
    }

    fun recoverableDocuments(): List<java.io.File> =
        directory.listFiles { file -> file.isFile && file.name.endsWith(".ink-recovery") }
            ?.sortedByDescending { it.lastModified() } ?: emptyList()

    fun load(file: java.io.File): InkDocumentFormat.Document =
        file.inputStream().buffered().use { InkDocumentFormat.read(it) }

    fun loadTiled(file: java.io.File): InkDocumentFormat.TiledDocument =
        file.inputStream().buffered().use { InkDocumentFormat.readTiled(it) }

    fun discard(file: java.io.File) { if (file.exists()) file.delete() }

    private fun safeName(name: String) = name.replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { "Artwork" }
}

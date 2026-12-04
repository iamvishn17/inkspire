package com.inkspire.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

internal enum class TileTransform { ROTATE_CW, FLIP_HORIZONTAL, FLIP_VERTICAL }

/** Before/after tile copies for one edit operation. Null means the tile did not exist. */
internal class TileDelta internal constructor(
    internal val before: Map<Long, Bitmap?>,
    internal val after: Map<Long, Bitmap?>,
    internal val truncated: Boolean = false
) {
    val memoryBytes: Long
        get() = (before.values + after.values).sumOf { it?.allocationByteCount?.toLong() ?: 0L }
}

internal class TileEditTransaction internal constructor() {
    internal val before = LinkedHashMap<Long, Bitmap?>()
    internal var completed = false
    internal var historyDisabled = false
    internal var mayErase = false
    internal var snapshotBytes = 0L
}

/**
 * Sparse, in-memory tile storage for a single Inkspire layer.
 *
 * Empty tiles are not allocated. A layer's pixels are split into independent
 * 512px bitmaps, allowing normal pen strokes and viewport rendering to touch
 * only the tiles that are actually needed. Full-size bitmaps are produced
 * only by explicit compatibility operations such as legacy export/filters.
 */
internal class TileBitmapStore(
    val width: Int,
    val height: Int,
    private val tileSize: Int = EngineLimits.TILE_SIZE
) {
    private val tiles = LinkedHashMap<Long, Bitmap>(16, 0.75f, true)
    private val diskBacking = DiskTileBacking(InkspireTileStorage.newStoreFile())
    private val diskTileKeys = LinkedHashSet<Long>()
    /** Tile coordinates modified since the last durable .ink checkpoint. */
    private val changedTileKeys = LinkedHashSet<Long>()
    private val maxResidentTiles = EngineLimits.MAX_RESIDENT_TILES_PER_STORE

    init {
        require(width > 0 && height > 0)
        require(tileSize == EngineLimits.TILE_SIZE)
        require(width <= EngineLimits.MAX_DIMENSION && height <= EngineLimits.MAX_DIMENSION)
    }

    private fun key(x: Int, y: Int): Long = (y.toLong() shl 32) or (x.toLong() and 0xffffffffL)
    private fun markChanged(tileKey: Long) { changedTileKeys.add(tileKey) }
    private fun tileX(key: Long): Int = (key and 0xffffffffL).toInt()
    private fun tileY(key: Long): Int = (key ushr 32).toInt()
    private fun left(x: Int) = x * tileSize
    private fun top(y: Int) = y * tileSize
    private fun tileWidth(x: Int) = min(tileSize, width - left(x))
    private fun tileHeight(y: Int) = min(tileSize, height - top(y))

    private fun hasVisiblePixels(bitmap: Bitmap): Boolean {
        // Scan one row at a time instead of allocating a full tile-sized IntArray
        // (1 MiB for a 512px ARGB tile) during stroke finalization/import.
        val rowsPerChunk = 32
        val pixels = IntArray(bitmap.width * min(rowsPerChunk, bitmap.height))
        var y = 0
        while (y < bitmap.height) {
            val rows = min(rowsPerChunk, bitmap.height - y)
            bitmap.getPixels(pixels, 0, bitmap.width, 0, y, bitmap.width, rows)
            val pixelCount = bitmap.width * rows
            for (index in 0 until pixelCount) {
                if ((pixels[index] ushr 24) != 0) return true
            }
            y += rows
        }
        return false
    }

    private fun isTransparent(bitmap: Bitmap): Boolean = !hasVisiblePixels(bitmap)

    fun allocatedTileCount(): Int = (tiles.keys + diskTileKeys).toSet().size
    fun residentTileCount(): Int = tiles.size
    fun allocatedPixelCount(): Long =
        (tiles.keys + diskTileKeys).distinct().sumOf { key ->
            tileWidth(tileX(key)).toLong() * tileHeight(tileY(key)).toLong()
        }

    /**
     * Contiguous scanline flood fill. It operates directly on sparse tiles,
     * snapshots only tiles actually changed, and uses a compact primitive
     * stack rather than allocating a full-canvas bitmap or visited array.
     */
    fun floodFill(
        startX: Int,
        startY: Int,
        fillColor: Int,
        tolerance: Int,
        edit: TileEditTransaction
    ): Boolean {
        if (startX !in 0 until width || startY !in 0 until height) return false
        val target = pixelAt(startX, startY)
        if (target == fillColor) return false
        if (android.graphics.Color.alpha(fillColor) == 0) edit.mayErase = true

        fun matches(x: Int, y: Int): Boolean {
            if (x !in 0 until width || y !in 0 until height) return false
            val pixel = pixelAt(x, y)
            return kotlin.math.abs(android.graphics.Color.alpha(pixel) - android.graphics.Color.alpha(target)) <= tolerance &&
                kotlin.math.abs(android.graphics.Color.red(pixel) - android.graphics.Color.red(target)) <= tolerance &&
                kotlin.math.abs(android.graphics.Color.green(pixel) - android.graphics.Color.green(target)) <= tolerance &&
                kotlin.math.abs(android.graphics.Color.blue(pixel) - android.graphics.Color.blue(target)) <= tolerance
        }

        var stack = LongArray(1024)
        var stackSize = 0
        fun push(x: Int, y: Int) {
            if (stackSize == stack.size) stack = stack.copyOf(stack.size * 2)
            stack[stackSize++] = (y.toLong() shl 32) or (x.toLong() and 0xffffffffL)
        }
        push(startX, startY)
        var changed = false
        while (stackSize > 0) {
            val packed = stack[--stackSize]
            val seedX = packed.toInt()
            val y = (packed ushr 32).toInt()
            if (!matches(seedX, y)) continue

            var leftX = seedX
            while (leftX > 0 && matches(leftX - 1, y)) leftX--
            var x = leftX
            var scanAbove = false
            var scanBelow = false
            while (x < width && matches(x, y)) {
                val tx = x / tileSize
                val ty = y / tileSize
                val tileKey = key(tx, ty)
                captureBefore(edit, tileKey)
                val tile = obtain(tx, ty, true) ?: break
                tile.setPixel(x - left(tx), y - top(ty), fillColor)
                markChanged(tileKey)
                changed = true

                if (y > 0) {
                    val aboveMatches = matches(x, y - 1)
                    if (aboveMatches && !scanAbove) push(x, y - 1)
                    scanAbove = aboveMatches
                }
                if (y + 1 < height) {
                    val belowMatches = matches(x, y + 1)
                    if (belowMatches && !scanBelow) push(x, y + 1)
                    scanBelow = belowMatches
                }
                x++
            }
        }
        return changed
    }

    private fun pixelAt(x: Int, y: Int): Int {
        val tile = tileAt(key(x / tileSize, y / tileSize)) ?: return android.graphics.Color.TRANSPARENT
        return tile.getPixel(x - left(x / tileSize), y - top(y / tileSize))
    }

    private fun trimResidentTiles(protectedKey: Long? = null) {
        while (tiles.size > maxResidentTiles) {
            val candidate = tiles.entries.firstOrNull { it.key != protectedKey } ?: return
            diskBacking.write(candidate.key, candidate.value)
            diskTileKeys.add(candidate.key)
            candidate.value.recycle()
            tiles.remove(candidate.key)
        }
    }

    private fun tileAt(key: Long): Bitmap? {
        tiles[key]?.let { return it }
        if (key !in diskTileKeys) return null
        val decoded = diskBacking.read(key)
            ?: error("Could not restore a canvas tile from Inkspire's local swap file.")
        tiles[key] = decoded
        trimResidentTiles(key)
        return decoded
    }

    internal fun forEachAllocatedTile(block: (tileX: Int, tileY: Int, bitmap: Bitmap) -> Unit) {
        val keys = (tiles.keys + diskTileKeys).distinct().toList()
        keys.forEach { key -> tileAt(key)?.let { block(tileX(key), tileY(key), it) } }
    }

    internal fun putTile(tileX: Int, tileY: Int, bitmap: Bitmap) {
        require(tileX >= 0 && tileY >= 0)
        val tileLeft = tileX.toLong() * tileSize
        val tileTop = tileY.toLong() * tileSize
        require(tileLeft < width && tileTop < height)
        val expectedWidth = min(tileSize.toLong(), width.toLong() - tileLeft).toInt()
        val expectedHeight = min(tileSize.toLong(), height.toLong() - tileTop).toInt()
        require(bitmap.width == expectedWidth && bitmap.height == expectedHeight)
        val k = key(tileX, tileY)
        markChanged(k)
        tiles.remove(k)?.let { if (!it.isRecycled) it.recycle() }
        diskTileKeys.remove(k); diskBacking.remove(k)
        if (hasVisiblePixels(bitmap)) {
            tiles[k] = bitmap
            trimResidentTiles(k)
        } else if (!bitmap.isRecycled) {
            bitmap.recycle()
        }
    }

    private fun obtain(x: Int, y: Int, create: Boolean): Bitmap? {
        val k = key(x, y)
        tileAt(k)?.let { return it }
        if (!create) return null
        val w = tileWidth(x)
        val h = tileHeight(y)
        if (w <= 0 || h <= 0) return null
        return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { tiles[k] = it; trimResidentTiles(k) }
    }

    fun beginEdit(): TileEditTransaction = TileEditTransaction()

    private fun captureBefore(edit: TileEditTransaction, tileKey: Long) {
        if (edit.historyDisabled || edit.before.containsKey(tileKey)) return
        val copy = tileAt(tileKey)?.copy(Bitmap.Config.ARGB_8888, false)
        edit.snapshotBytes += copy?.allocationByteCount?.toLong() ?: 0L
        if (edit.snapshotBytes > MAX_EDIT_UNDO_BYTES) {
            edit.before.values.forEach { if (it != null && !it.isRecycled) it.recycle() }
            edit.before.clear()
            edit.snapshotBytes = 0L
            edit.historyDisabled = true
            if (copy != null && !copy.isRecycled) copy.recycle()
            return
        }
        edit.before[tileKey] = copy
    }

    fun beginFullEdit(includeEmptyTiles: Boolean = false): TileEditTransaction {
        val edit = beginEdit()
        val keys = (tiles.keys + diskTileKeys).distinct()
        keys.forEach { captureBefore(edit, it) }
        if (includeEmptyTiles) {
            val columns = ceil(width / tileSize.toDouble()).toInt()
            val rows = ceil(height / tileSize.toDouble()).toInt()
            for (y in 0 until rows) for (x in 0 until columns) captureBefore(edit, key(x, y))
        }
        return edit
    }

    fun finishEdit(edit: TileEditTransaction): TileDelta {
        check(!edit.completed)
        edit.completed = true
        if (edit.historyDisabled) return TileDelta(emptyMap(), emptyMap(), truncated = true)
        val after = LinkedHashMap<Long, Bitmap?>()
        var afterBytes = edit.snapshotBytes
        edit.before.keys.forEach { k ->
            val current = tileAt(k)
            if (current != null && edit.mayErase && isTransparent(current)) {
                tiles.remove(k)
                diskTileKeys.remove(k); diskBacking.remove(k)
                markChanged(k)
                current.recycle()
            }
            val afterCopy = tileAt(k)?.copy(Bitmap.Config.ARGB_8888, false)
            afterBytes += afterCopy?.allocationByteCount?.toLong() ?: 0L
            if (afterBytes > MAX_EDIT_UNDO_BYTES) {
                edit.before.values.forEach { if (it != null && !it.isRecycled) it.recycle() }
                after.values.forEach { if (it != null && !it.isRecycled) it.recycle() }
                afterCopy?.recycle()
                return TileDelta(emptyMap(), emptyMap(), truncated = true)
            }
            after[k] = afterCopy
        }
        val changedBefore = LinkedHashMap<Long, Bitmap?>()
        val changedAfter = LinkedHashMap<Long, Bitmap?>()
        edit.before.forEach { (k, beforeBitmap) ->
            val afterBitmap = after[k]
            val sameAbsence = beforeBitmap == null && afterBitmap == null
            if (!sameAbsence) {
                changedBefore[k] = beforeBitmap
                changedAfter[k] = afterBitmap
            } else {
                beforeBitmap?.recycle()
            }
        }
        return TileDelta(changedBefore, changedAfter)
    }

    fun applyDelta(delta: TileDelta, useAfter: Boolean) {
        val values = if (useAfter) delta.after else delta.before
        values.forEach { (k, bitmap) ->
            tiles.remove(k)?.let { if (!it.isRecycled) it.recycle() }
            diskTileKeys.remove(k); diskBacking.remove(k)
            markChanged(k)
            if (bitmap != null && !bitmap.isRecycled) {
                tiles[k] = bitmap.copy(Bitmap.Config.ARGB_8888, false)
                trimResidentTiles(k)
            }
        }
    }

    fun releaseDelta(delta: TileDelta) {
        (delta.before.values + delta.after.values).forEach { if (it != null && !it.isRecycled) it.recycle() }
    }

    /** Draws a document-coordinate path only into the tiles intersecting its stroked bounds. */
    fun drawPath(path: Path, paint: Paint, edit: TileEditTransaction? = null) {
        val bounds = RectF()
        path.computeBounds(bounds, true)
        val padding = max(1f, paint.strokeWidth / 2f + 2f)
        bounds.inset(-padding, -padding)
        val minX = floor(bounds.left / tileSize).toInt().coerceAtLeast(0)
        val minY = floor(bounds.top / tileSize).toInt().coerceAtLeast(0)
        val maxX = floor(bounds.right.coerceAtMost(width - 1f) / tileSize).toInt()
        val maxY = floor(bounds.bottom.coerceAtMost(height - 1f) / tileSize).toInt()
        if (maxX < minX || maxY < minY) return

        if (edit != null && paint.xfermode != null) edit.mayErase = true
        for (ty in minY..maxY) for (tx in minX..maxX) {
            val tileKey = key(tx, ty)
            if (edit != null) captureBefore(edit, tileKey)
            val tile = obtain(tx, ty, true) ?: continue
            if (diskTileKeys.remove(tileKey)) diskBacking.remove(tileKey)
            markChanged(tileKey)
            val canvas = Canvas(tile)
            canvas.save()
            canvas.clipRect(0f, 0f, tile.width.toFloat(), tile.height.toFloat())
            canvas.translate(-left(tx).toFloat(), -top(ty).toFloat())
            canvas.drawPath(path, paint)
            canvas.restore()
        }
    }

    /** Renders only allocated tiles intersecting the requested document-space viewport. */
    fun drawTo(target: Canvas, visibleDocumentRect: RectF? = null, paint: Paint? = null) {
        val viewport = visibleDocumentRect ?: RectF(0f, 0f, width.toFloat(), height.toFloat())
        val minX = floor(viewport.left.coerceAtLeast(0f) / tileSize).toInt().coerceAtLeast(0)
        val minY = floor(viewport.top.coerceAtLeast(0f) / tileSize).toInt().coerceAtLeast(0)
        val maxX = floor(viewport.right.coerceAtMost(width.toFloat() - 1f) / tileSize).toInt()
        val maxY = floor(viewport.bottom.coerceAtMost(height.toFloat() - 1f) / tileSize).toInt()
        if (maxX < minX || maxY < minY) {
            trimResidentTiles()
            return
        }
        // Decoded LRU stays bounded even when the visible viewport is larger.

        for (ty in minY..maxY) for (tx in minX..maxX) {
            val tile = tileAt(key(tx, ty)) ?: continue
            target.drawBitmap(tile, left(tx).toFloat(), top(ty).toFloat(), paint)
        }
    }

    private fun pruneTransparentTiles() {
        val keys = (tiles.keys + diskTileKeys).distinct().toList()
        keys.forEach { key ->
            val tile = tileAt(key) ?: return@forEach
            if (isTransparent(tile)) {
                tiles.remove(key)
                diskTileKeys.remove(key); diskBacking.remove(key)
                markChanged(key)
                if (!tile.isRecycled) tile.recycle()
            }
        }
    }

    fun clear(edit: TileEditTransaction? = null) {
        val existing = (tiles.keys + diskTileKeys).distinct()
        if (edit != null) existing.forEach { captureBefore(edit, it) }
        existing.forEach(::markChanged)
        clearTileContents()
    }

    private fun clearTileContents() {
        tiles.values.forEach { if (!it.isRecycled) it.recycle() }
        tiles.clear()
        diskTileKeys.clear()
        diskBacking.clear()
    }

    fun fill(color: Int, edit: TileEditTransaction? = null) {
        val columns = ceil(width / tileSize.toDouble()).toInt()
        val rows = ceil(height / tileSize.toDouble()).toInt()
        for (y in 0 until rows) for (x in 0 until columns) {
            val k = key(x, y)
            if (edit != null) captureBefore(edit, k)
            obtain(x, y, true)?.eraseColor(color)
            markChanged(k)
        }
    }

    /**
     * Repositions allocated pixels into a new sparse store. No full-canvas
     * bitmap is created; only tiles containing non-transparent pixels exist.
     */
    private fun drawBitmapRegion(source: Bitmap, destinationLeft: Int, destinationTop: Int) {
        val destination = RectF(
            destinationLeft.toFloat(),
            destinationTop.toFloat(),
            (destinationLeft + source.width).toFloat(),
            (destinationTop + source.height).toFloat()
        )
        val minX = floor(destination.left / tileSize).toInt().coerceAtLeast(0)
        val minY = floor(destination.top / tileSize).toInt().coerceAtLeast(0)
        val maxX = floor((destination.right - 0.001f) / tileSize).toInt().coerceAtMost(ceil(width / tileSize.toDouble()).toInt() - 1)
        val maxY = floor((destination.bottom - 0.001f) / tileSize).toInt().coerceAtMost(ceil(height / tileSize.toDouble()).toInt() - 1)
        val paint = Paint()
        for (ty in minY..maxY) for (tx in minX..maxX) {
            val tile = obtain(tx, ty, true) ?: continue
            val canvas = Canvas(tile)
            canvas.save()
            canvas.clipRect(0f, 0f, tile.width.toFloat(), tile.height.toFloat())
            canvas.translate(-left(tx).toFloat(), -top(ty).toFloat())
            canvas.drawBitmap(source, null, destination, paint)
            canvas.restore()
            markChanged(key(tx, ty))
        }
    }

    /**
     * Transforms one source tile at a time and writes it into destination
     * tiles. Peak working memory stays bounded by the tile cache rather than
     * a full-canvas pixel array.
     */
    fun transformed(operation: TileTransform): TileBitmapStore {
        val targetWidth = if (operation == TileTransform.ROTATE_CW) height else width
        val targetHeight = if (operation == TileTransform.ROTATE_CW) width else height
        val result = TileBitmapStore(targetWidth, targetHeight, tileSize)
        try {
            forEachAllocatedTile { tx, ty, bitmap ->
                val sourceLeft = left(tx)
                val sourceTop = top(ty)
                val matrix = android.graphics.Matrix().apply {
                    when (operation) {
                        TileTransform.ROTATE_CW -> setValues(floatArrayOf(
                            0f, -1f, bitmap.height.toFloat(),
                            1f, 0f, 0f,
                            0f, 0f, 1f
                        ))
                        TileTransform.FLIP_HORIZONTAL -> setValues(floatArrayOf(
                            -1f, 0f, bitmap.width.toFloat(),
                            0f, 1f, 0f,
                            0f, 0f, 1f
                        ))
                        TileTransform.FLIP_VERTICAL -> setValues(floatArrayOf(
                            1f, 0f, 0f,
                            0f, -1f, bitmap.height.toFloat(),
                            0f, 0f, 1f
                        ))
                    }
                }
                val transformedTile = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, false)
                val destinationLeft: Int
                val destinationTop: Int
                when (operation) {
                    TileTransform.ROTATE_CW -> {
                        destinationLeft = height - sourceTop - bitmap.height
                        destinationTop = sourceLeft
                    }
                    TileTransform.FLIP_HORIZONTAL -> {
                        destinationLeft = width - sourceLeft - bitmap.width
                        destinationTop = sourceTop
                    }
                    TileTransform.FLIP_VERTICAL -> {
                        destinationLeft = sourceLeft
                        destinationTop = height - sourceTop - bitmap.height
                    }
                }
                try {
                    result.drawBitmapRegion(transformedTile, destinationLeft, destinationTop)
                } finally {
                    if (!transformedTile.isRecycled && transformedTile !== bitmap) transformedTile.recycle()
                }
            }
            result.pruneTransparentTiles()
            return result
        } catch (error: Throwable) {
            result.release()
            throw error
        }
    }

    fun deepCopy(): TileBitmapStore {
        val copy = TileBitmapStore(width, height, tileSize)
        try {
            val keys = (tiles.keys + diskTileKeys).distinct().toList()
            keys.forEach { k ->
                val bitmap = tileAt(k) ?: return@forEach
                copy.putTile(tileX(k), tileY(k), bitmap.copy(Bitmap.Config.ARGB_8888, false))
            }
            return copy
        } catch (error: Throwable) {
            copy.release()
            throw error
        }
    }

    fun replaceWith(other: TileBitmapStore) {
        require(width == other.width && height == other.height)
        if (other === this) return
        (tiles.keys + diskTileKeys).distinct().forEach(::markChanged)
        clearTileContents()
        other.forEachAllocatedTile { tx, ty, bitmap ->
            putTile(tx, ty, bitmap.copy(Bitmap.Config.ARGB_8888, false))
        }
    }

    /** Materializes a full-size bitmap for compatibility APIs only. */
    fun toBitmap(): Bitmap {
        val materializedBytes = width.toLong() * height.toLong() * 4L
        require(materializedBytes <= EngineLimits.MAX_MATERIALIZED_BITMAP_BYTES) {
            "This layer is too large to materialize as one bitmap. Use tiled export."
        }
        val result = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        drawTo(Canvas(result))
        return result
    }

    /** Snapshot changed tiles one at a time; null denotes a tile deletion. */
    internal fun forEachChangedTile(block: (tileX: Int, tileY: Int, bitmapCopy: Bitmap?) -> Unit) {
        val keys = changedTileKeys.toList()
        keys.forEach { k ->
            val tile = tileAt(k)
            val copy = tile?.copy(Bitmap.Config.ARGB_8888, false)
            block(tileX(k), tileY(k), copy)
        }
    }

    /**
     * Copies changed tiles to the durable format store one at a time. The callback
     * must finish accepting a tile before this method continues. Null is a
     * tombstone for a tile that was erased. Dirty markers are cleared only after
     * every callback succeeds; callers can requeue the returned coordinates if
     * the later manifest/flush commit fails.
     */
    internal fun exportChangedTiles(block: (tileX: Int, tileY: Int, bitmapCopy: Bitmap?) -> Unit): List<Pair<Int, Int>> {
        val keys = changedTileKeys.toList()
        keys.forEach { k ->
            val original = tileAt(k)
            val copy = if (original == null) null else
                original.copy(Bitmap.Config.ARGB_8888, false)
                    ?: throw IllegalStateException("Not enough memory to checkpoint a modified canvas tile.")
            try {
                block(tileX(k), tileY(k), copy)
            } finally {
                if (copy != null && !copy.isRecycled) copy.recycle()
            }
        }
        return keys.map { tileX(it) to tileY(it) }
    }

    internal fun clearExportedTiles(coords: Collection<Pair<Int, Int>>) {
        coords.forEach { (x, y) -> changedTileKeys.remove(key(x, y)) }
    }

    internal fun requeueChangedTiles(coords: Collection<Pair<Int, Int>>) {
        coords.forEach { (x, y) -> markChanged(key(x, y)) }
    }

    internal fun clearChangedTiles() { changedTileKeys.clear() }

    fun release() {
        tiles.values.forEach { if (!it.isRecycled) it.recycle() }
        tiles.clear()
        diskTileKeys.clear()
        changedTileKeys.clear()
        diskBacking.closeAndDelete()
    }

    companion object {
        private const val MAX_EDIT_UNDO_BYTES = EngineLimits.MAX_EDIT_UNDO_BYTES

        fun fromBitmapFitted(source: Bitmap, targetWidth: Int, targetHeight: Int, tileSize: Int = EngineLimits.TILE_SIZE): TileBitmapStore {
            require(targetWidth > 0 && targetHeight > 0)
            require(targetWidth.toLong() * targetHeight.toLong() <= EngineLimits.MAX_PIXELS)
            val store = TileBitmapStore(targetWidth, targetHeight, tileSize)
            try {
            val scale = min(targetWidth.toFloat() / source.width, targetHeight.toFloat() / source.height)
            val drawWidth = source.width * scale
            val drawHeight = source.height * scale
            val destination = RectF(
                (targetWidth - drawWidth) / 2f,
                (targetHeight - drawHeight) / 2f,
                (targetWidth + drawWidth) / 2f,
                (targetHeight + drawHeight) / 2f
            )
            val minX = floor(destination.left / tileSize).toInt().coerceAtLeast(0)
            val minY = floor(destination.top / tileSize).toInt().coerceAtLeast(0)
            val maxX = floor((destination.right - 0.001f) / tileSize).toInt().coerceAtMost(ceil(targetWidth / tileSize.toDouble()).toInt() - 1)
            val maxY = floor((destination.bottom - 0.001f) / tileSize).toInt().coerceAtMost(ceil(targetHeight / tileSize.toDouble()).toInt() - 1)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
            for (ty in minY..maxY) for (tx in minX..maxX) {
                val tileWidth = min(tileSize, targetWidth - tx * tileSize)
                val tileHeight = min(tileSize, targetHeight - ty * tileSize)
                val tile = Bitmap.createBitmap(tileWidth, tileHeight, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(tile)
                canvas.translate(-(tx * tileSize).toFloat(), -(ty * tileSize).toFloat())
                canvas.drawBitmap(source, null, destination, paint)
                store.putTile(tx, ty, tile)
            }
            return store
            } catch (error: Throwable) {
                store.release()
                throw error
            }
        }

        fun fromBitmap(source: Bitmap, tileSize: Int = EngineLimits.TILE_SIZE): TileBitmapStore {
            val store = TileBitmapStore(source.width, source.height, tileSize)
            try {
            val columns = ceil(source.width / tileSize.toDouble()).toInt()
            val rows = ceil(source.height / tileSize.toDouble()).toInt()
            for (ty in 0 until rows) for (tx in 0 until columns) {
                val x = tx * tileSize
                val y = ty * tileSize
                val w = min(tileSize, source.width - x)
                val h = min(tileSize, source.height - y)
                val tilePixels = IntArray(w * h)
                source.getPixels(tilePixels, 0, w, x, y, w, h)
                if (tilePixels.none { (it ushr 24) != 0 }) continue
                val tile = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                tile.setPixels(tilePixels, 0, w, 0, 0, w, h)
                store.putTile(tx, ty, tile)
            }
            return store
            } catch (error: Throwable) {
                store.release()
                throw error
            }
        }
    }
}

internal fun TileDelta.release() {
    (before.values + after.values).forEach { if (it != null && !it.isRecycled) it.recycle() }
}

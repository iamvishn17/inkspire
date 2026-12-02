package com.inkspire.app

import android.graphics.Bitmap
import java.io.BufferedOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream

/**
 * Full-resolution PNG writer that composes one 512px tile at a time.
 *
 * The temporary RGBA spool is disk-backed because PNG scanlines must be
 * emitted in row order, while the canvas renderer naturally produces tiles.
 * RAM use is bounded by one rendered tile, one tile-row buffer and one PNG
 * scanline; no full-canvas Bitmap or full-canvas pixel array is allocated.
 */
internal object TiledPngExporter {
    private const val TILE = EngineLimits.TILE_SIZE
    private const val IDAT_BUFFER_SIZE = 64 * 1024
    private const val DISK_RESERVE_BYTES = 16L * 1024 * 1024

    fun write(
        view: InkCanvasView,
        output: OutputStream,
        includeBackground: Boolean,
        tempRoot: File
    ) {
        val (width, height) = view.documentSize()
        require(width > 0 && height > 0)
        val columns = (width + TILE - 1) / TILE
        val rows = (height + TILE - 1) / TILE
        val spoolBytes = width.toLong() * height.toLong() * 4L
        require(tempRoot.usableSpace >= spoolBytes + DISK_RESERVE_BYTES) {
            "Not enough free storage to export this canvas safely. Free up space and try again."
        }
        val spool = File(tempRoot, "inkspire-png-${UUID.randomUUID()}")
        check(spool.mkdirs()) { "Could not create temporary PNG export storage." }
        try {
            // Stage compressed-independent tile pixels. This keeps rendering
            // bounded and avoids retaining a whole row of tile Bitmaps in RAM.
            for (ty in 0 until rows) {
                for (tx in 0 until columns) {
                    val bitmap = view.renderCompositeTile(tx, ty, includeBackground)
                    try {
                        val file = File(spool, "${ty}_${tx}.rgba")
                        BufferedOutputStream(FileOutputStream(file), 64 * 1024).use { tileOut ->
                            val pixels = IntArray(bitmap.width)
                            val rgba = ByteArray(bitmap.width * 4)
                            for (y in 0 until bitmap.height) {
                                bitmap.getPixels(pixels, 0, bitmap.width, 0, y, bitmap.width, 1)
                                var p = 0
                                for (argb in pixels) {
                                    rgba[p++] = (argb ushr 16).toByte()
                                    rgba[p++] = (argb ushr 8).toByte()
                                    rgba[p++] = argb.toByte()
                                    rgba[p++] = (argb ushr 24).toByte()
                                }
                                tileOut.write(rgba)
                            }
                        }
                    } finally {
                        if (!bitmap.isRecycled) bitmap.recycle()
                    }
                }
            }

            val png = DataOutputStream(BufferedOutputStream(output, 64 * 1024))
            png.write(byteArrayOf(137.toByte(), 80, 78, 71, 13, 10, 26, 10))
            val ihdr = ByteBuffer.allocate(13).order(ByteOrder.BIG_ENDIAN)
                .putInt(width).putInt(height)
                .put(8) // bit depth
                .put(6) // RGBA
                .put(0).put(0).put(0) // compression, filter, non-interlaced
                .array()
            writeChunk(png, "IHDR", ihdr)

            val idat = IdatChunkOutputStream(png, IDAT_BUFFER_SIZE)
            val deflater = Deflater(6)
            try {
                val compressed = DeflaterOutputStream(idat, deflater, 64 * 1024)
                val scanline = ByteArray(1 + width * 4)
                val tileRowHeight = minOf(TILE, height)
                for (ty in 0 until rows) {
                    val rowTop = ty * TILE
                    val localHeight = minOf(TILE, height - rowTop)
                    val files = Array(columns) { tx ->
                        RandomAccessFile(File(spool, "${ty}_${tx}.rgba"), "r")
                    }
                    val tileWidths = IntArray(columns) { tx -> minOf(TILE, width - tx * TILE) }
                    try {
                        for (localY in 0 until localHeight) {
                            scanline[0] = 0 // PNG filter: None
                            var xOffset = 0
                            for (tx in 0 until columns) {
                                val segmentBytes = tileWidths[tx] * 4
                                val segment = ByteArray(segmentBytes)
                                files[tx].seek(localY.toLong() * segmentBytes)
                                files[tx].readFully(segment)
                                System.arraycopy(segment, 0, scanline, 1 + xOffset * 4, segmentBytes)
                                xOffset += tileWidths[tx]
                            }
                            compressed.write(scanline)
                        }
                    } finally {
                        files.forEach { runCatching { it.close() } }
                    }
                }
                compressed.finish()
                idat.finish()
            } finally {
                deflater.end()
            }
            writeChunk(png, "IEND", ByteArray(0))
            png.flush()
        } finally {
            spool.deleteRecursively()
        }
    }

    private fun writeChunk(out: DataOutputStream, type: String, data: ByteArray) {
        val typeBytes = type.toByteArray(Charsets.US_ASCII)
        out.writeInt(data.size)
        out.write(typeBytes)
        out.write(data)
        val crc = CRC32()
        crc.update(typeBytes)
        crc.update(data)
        out.writeInt(crc.value.toInt())
    }

    private class IdatChunkOutputStream(
        private val out: DataOutputStream,
        private val capacity: Int
    ) : OutputStream() {
        private val buffer = ByteArray(capacity)
        private var count = 0
        private var finished = false

        override fun write(value: Int) {
            check(!finished)
            if (count == capacity) flushChunk()
            buffer[count++] = value.toByte()
        }

        override fun write(bytes: ByteArray, offset: Int, length: Int) {
            check(!finished)
            var cursor = offset
            var remaining = length
            while (remaining > 0) {
                if (count == capacity) flushChunk()
                val copied = minOf(remaining, capacity - count)
                System.arraycopy(bytes, cursor, buffer, count, copied)
                cursor += copied
                remaining -= copied
                count += copied
            }
        }

        override fun flush() {
            flushChunk()
        }

        fun finish() {
            if (finished) return
            flushChunk()
            finished = true
        }

        private fun flushChunk() {
            if (count == 0) return
            val type = "IDAT".toByteArray(Charsets.US_ASCII)
            out.writeInt(count)
            out.write(type)
            out.write(buffer, 0, count)
            val crc = CRC32()
            crc.update(type)
            crc.update(buffer, 0, count)
            out.writeInt(crc.value.toInt())
            count = 0
        }

        override fun close() = finish()
    }
}

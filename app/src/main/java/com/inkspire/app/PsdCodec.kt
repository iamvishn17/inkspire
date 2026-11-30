package com.inkspire.app

import android.graphics.Bitmap
import java.io.DataOutputStream
import java.io.OutputStream

/**
 * Writes a standards-based, flattened RGB PSD composite.
 *
 * The current drawing engine owns one bitmap, so this deliberately does not
 * fabricate layer records. Once the real layer model lands, this codec can be
 * extended to write the layer/mask section.
 */
internal object PsdCodec {
    fun writeFlattened(bitmap: Bitmap, output: OutputStream) {
        require(bitmap.width in 1..30000 && bitmap.height in 1..30000) {
            "PSD dimensions must be between 1 and 30,000 pixels."
        }
        val out = DataOutputStream(output)
        val width = bitmap.width
        val height = bitmap.height
        out.writeBytes("8BPS")
        out.writeShort(1)
        out.write(ByteArray(6))
        out.writeShort(4) // RGB + transparency
        out.writeInt(height)
        out.writeInt(width)
        out.writeShort(8)
        out.writeShort(3) // RGB
        out.writeInt(0) // color-mode data
        out.writeInt(0) // image resources
        out.writeInt(0) // layer and mask information (no real layers in current engine)
        out.writeShort(0) // raw composite image data

        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
        val plane = ByteArray(width * height)
        for (channel in 0..3) {
            var i = 0
            while (i < pixels.size) {
                val p = pixels[i]
                plane[i] = when (channel) {
                    0 -> ((p ushr 16) and 0xff).toByte()
                    1 -> ((p ushr 8) and 0xff).toByte()
                    2 -> (p and 0xff).toByte()
                    else -> ((p ushr 24) and 0xff).toByte()
                }
                i++
            }
            out.write(plane)
        }
        out.flush()
    }

    /** Reads the raw composite channel data from simple 8-bit RGB PSD files. */
    fun readFlattened(input: java.io.InputStream): Bitmap {
        val data = java.io.DataInputStream(input)
        fun readLengthSection() { val length = data.readInt(); require(length >= 0); var left = length; while (left > 0) { val skipped = data.skipBytes(left); require(skipped > 0); left -= skipped } }
        val signature = ByteArray(4); data.readFully(signature)
        require(String(signature, Charsets.US_ASCII) == "8BPS") { "This is not a PSD file." }
        require(data.readUnsignedShort() == 1) { "Unsupported PSD version." }
        val reserved = ByteArray(6); data.readFully(reserved)
        val channels = data.readUnsignedShort()
        val height = data.readInt()
        val width = data.readInt()
        val depth = data.readUnsignedShort()
        val colorMode = data.readUnsignedShort()
        require(width in 1..30000 && height in 1..30000 && width.toLong() * height.toLong() <= 100_000_000L) { "PSD dimensions are not supported." }
        require(depth == 8 && colorMode == 3 && channels in 3..4) { "Only 8-bit RGB PSD composite images are supported by this reader." }
        readLengthSection()
        readLengthSection()
        readLengthSection()
        val compression = data.readUnsignedShort()
        require(compression == 0) { "This PSD uses compressed channel data that this development reader does not support yet." }
        val count = width * height
        val planes = Array(channels) { ByteArray(count).also { data.readFully(it) } }
        val pixels = IntArray(count)
        for (i in 0 until count) {
            val alpha = if (channels > 3) planes[3][i].toInt() and 0xff else 0xff
            val red = planes[0][i].toInt() and 0xff
            val green = planes[1][i].toInt() and 0xff
            val blue = planes[2][i].toInt() and 0xff
            pixels[i] = (alpha shl 24) or (red shl 16) or (green shl 8) or blue
        }
        return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
    }

    /** Writes a baseline little-endian TIFF with uncompressed RGBA pixels. */
    fun writeTiff(bitmap: Bitmap, output: OutputStream) {
        val width = bitmap.width
        val height = bitmap.height
        require(width > 0 && height > 0)
        val pixelBytes = width.toLong() * height.toLong() * 4L
        require(pixelBytes <= Int.MAX_VALUE) { "Image is too large for this TIFF writer." }
        val ifdOffset = 8
        val entryCount = 11
        val bitsOffset = ifdOffset + 2 + entryCount * 12 + 4
        val pixelOffset = bitsOffset + 8
        val out = java.io.DataOutputStream(output)
        fun s(v: Int) { out.writeByte(v and 0xff); out.writeByte((v ushr 8) and 0xff) }
        fun i(v: Int) { out.writeByte(v and 0xff); out.writeByte((v ushr 8) and 0xff); out.writeByte((v ushr 16) and 0xff); out.writeByte((v ushr 24) and 0xff) }
        out.writeByte('I'.code); out.writeByte('I'.code); s(42); i(ifdOffset)
        s(entryCount)
        fun entry(tag: Int, type: Int, count: Int, value: Int) { s(tag); s(type); i(count); i(value) }
        entry(256, 4, 1, width)
        entry(257, 4, 1, height)
        entry(258, 3, 4, bitsOffset)
        entry(259, 3, 1, 1)
        entry(262, 3, 1, 2)
        entry(273, 4, 1, pixelOffset)
        entry(277, 3, 1, 4)
        entry(278, 4, 1, height)
        entry(279, 4, 1, pixelBytes.toInt())
        entry(284, 3, 1, 1)
        entry(338, 3, 1, 2)
        i(0)
        s(8); s(8); s(8); s(8)
        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
        for (p in pixels) {
            out.writeByte((p ushr 16) and 0xff)
            out.writeByte((p ushr 8) and 0xff)
            out.writeByte(p and 0xff)
            out.writeByte((p ushr 24) and 0xff)
        }
        out.flush()
    }

}

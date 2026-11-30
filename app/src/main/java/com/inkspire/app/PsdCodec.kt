package com.inkspire.app

import android.graphics.Bitmap
import java.io.DataOutputStream
import java.io.OutputStream

/**
 * PSD interchange codec for Inkspire's layered RGBA documents.
 *
 * Layer import intentionally supports the uncompressed, full-canvas 8-bit RGB
 * layer records written by this app. PSD interchange currently preserves
 * layer pixels, names, visibility and opacity; Inkspire-specific lock and
 * blend metadata remain authoritative in the native .ink document. The
 * flattened reader is a separate fallback for simple raw-composite PSD files.
 */
internal data class PsdLayer(val name: String, val bitmap: Bitmap, val visible: Boolean = true, val opacity: Float = 1f)

internal object PsdCodec {
    fun writeFlattened(bitmap: Bitmap, output: OutputStream) {
        require(bitmap.width in 1..30000 && bitmap.height in 1..30000) {
            "PSD dimensions must be between 1 and 30,000 pixels."
        }
        val width = bitmap.width
        val height = bitmap.height
        require(width.toLong() * height.toLong() <= 100_000_000L) { "PSD image is too large for this development build." }
        val count = width * height
        val pixels = IntArray(count)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)

        fun channelBytes(channel: Int): ByteArray = ByteArray(count) { index ->
            val pixel = pixels[index]
            when (channel) {
                0 -> ((pixel ushr 24) and 0xff).toByte() // alpha
                1 -> ((pixel ushr 16) and 0xff).toByte() // red
                2 -> ((pixel ushr 8) and 0xff).toByte()  // green
                else -> (pixel and 0xff).toByte()        // blue
            }
        }
        val layerChannels = listOf(channelBytes(0), channelBytes(1), channelBytes(2), channelBytes(3))
        val layerInfoBytes = java.io.ByteArrayOutputStream()
        val layerInfo = DataOutputStream(layerInfoBytes)
        layerInfo.writeShort(1) // one real editable layer in the current single-layer canvas engine
        layerInfo.writeInt(0) // top
        layerInfo.writeInt(0) // left
        layerInfo.writeInt(height)
        layerInfo.writeInt(width)
        layerInfo.writeShort(4)
        val channelIds = shortArrayOf(-1, 0, 1, 2)
        for (i in channelIds.indices) {
            layerInfo.writeShort(channelIds[i].toInt())
            layerInfo.writeInt(2 + count)
        }
        layerInfo.writeBytes("8BIM")
        layerInfo.writeBytes("norm")
        layerInfo.writeByte(255) // opacity
        layerInfo.writeByte(0)   // clipping
        layerInfo.writeByte(0)   // flags
        layerInfo.writeByte(0)   // filler
        val layerName = "Artwork".toByteArray(Charsets.US_ASCII)
        val extra = java.io.ByteArrayOutputStream()
        val extraOut = DataOutputStream(extra)
        extraOut.writeInt(0) // layer mask data
        extraOut.writeInt(0) // blending ranges
        extraOut.writeByte(layerName.size)
        extraOut.write(layerName)
        while (extra.size() % 4 != 0) extraOut.writeByte(0)
        val extraBytes = extra.toByteArray()
        layerInfo.writeInt(extraBytes.size)
        layerInfo.write(extraBytes)
        for (channel in layerChannels) {
            layerInfo.writeShort(0) // raw channel compression
            layerInfo.write(channel)
        }
        layerInfo.flush()
        val layerInfoData = layerInfoBytes.toByteArray()

        val layerAndMaskBytes = java.io.ByteArrayOutputStream()
        val layerAndMask = DataOutputStream(layerAndMaskBytes)
        layerAndMask.writeInt(layerInfoData.size)
        layerAndMask.write(layerInfoData)
        layerAndMask.writeInt(0) // global layer mask info
        layerAndMask.flush()
        val layerAndMaskData = layerAndMaskBytes.toByteArray()

        val out = DataOutputStream(output)
        out.writeBytes("8BPS")
        out.writeShort(1)
        out.write(ByteArray(6))
        out.writeShort(4)
        out.writeInt(height)
        out.writeInt(width)
        out.writeShort(8)
        out.writeShort(3)
        out.writeInt(0) // color-mode data
        out.writeInt(0) // image resources
        out.writeInt(layerAndMaskData.size)
        out.write(layerAndMaskData)

        out.writeShort(0) // raw merged composite
        val compositeChannels = listOf(channelBytes(1), channelBytes(2), channelBytes(3), channelBytes(0))
        compositeChannels.forEach { out.write(it) }
        out.flush()
    }

    /** Writes real, independently editable PSD layers plus the flattened composite. */
    fun writeLayers(layers: List<PsdLayer>, composite: Bitmap, output: OutputStream) {
        require(layers.isNotEmpty() && layers.size <= 1000)
        val width = composite.width
        val height = composite.height
        val count = width * height
        require(width in 1..30000 && height in 1..30000 && width.toLong() * height.toLong() <= 100_000_000L)
        val layerInfoBytes = java.io.ByteArrayOutputStream()
        val layerInfo = DataOutputStream(layerInfoBytes)
        layerInfo.writeShort(layers.size)
        val prepared = layers.asReversed().map { layer ->
            require(layer.bitmap.width == width && layer.bitmap.height == height)
            val pixels = IntArray(count)
            layer.bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
            val channels = listOf(
                ByteArray(count) { (pixels[it] ushr 24).toByte() },
                ByteArray(count) { (pixels[it] ushr 16).toByte() },
                ByteArray(count) { (pixels[it] ushr 8).toByte() },
                ByteArray(count) { pixels[it].toByte() }
            )
            val name = layer.name.replace(Regex("[^A-Za-z0-9 _-]"), "_").take(240).toByteArray(Charsets.US_ASCII)
            val extraBytes = java.io.ByteArrayOutputStream()
            val extra = DataOutputStream(extraBytes)
            extra.writeInt(0)
            extra.writeInt(0)
            extra.writeByte(name.size)
            extra.write(name)
            while (extraBytes.size() % 4 != 0) extra.writeByte(0)
            Triple(layer, channels, extraBytes.toByteArray())
        }
        for ((layer, _, extra) in prepared) {
            layerInfo.writeInt(0); layerInfo.writeInt(0)
            layerInfo.writeInt(height); layerInfo.writeInt(width)
            layerInfo.writeShort(4)
            for (channelId in shortArrayOf(-1, 0, 1, 2)) {
                layerInfo.writeShort(channelId.toInt())
                layerInfo.writeInt(2 + count)
            }
            layerInfo.writeBytes("8BIM"); layerInfo.writeBytes("norm")
            layerInfo.writeByte((layer.opacity * 255f).toInt().coerceIn(0, 255))
            layerInfo.writeByte(0)
            layerInfo.writeByte(if (layer.visible) 0 else 2)
            layerInfo.writeByte(0)
            layerInfo.writeInt(extra.size); layerInfo.write(extra)
        }
        for ((_, channels, _) in prepared) for (channel in channels) {
            layerInfo.writeShort(0)
            layerInfo.write(channel)
        }
        if (layerInfoBytes.size() % 2 != 0) layerInfo.writeByte(0)
        layerInfo.flush()
        val layerInfoData = layerInfoBytes.toByteArray()
        val maskBytes = java.io.ByteArrayOutputStream()
        val mask = DataOutputStream(maskBytes)
        mask.writeInt(layerInfoData.size); mask.write(layerInfoData); mask.writeInt(0)
        mask.flush()
        val out = DataOutputStream(output)
        out.writeBytes("8BPS"); out.writeShort(1); out.write(ByteArray(6))
        out.writeShort(4); out.writeInt(height); out.writeInt(width); out.writeShort(8); out.writeShort(3)
        out.writeInt(0); out.writeInt(0)
        out.writeInt(maskBytes.size()); out.write(maskBytes.toByteArray())
        out.writeShort(0)
        val pixels = IntArray(count)
        composite.getPixels(pixels, 0, width, 0, 0, width, height)
        for (shift in intArrayOf(16, 8, 0, 24)) for (pixel in pixels) out.writeByte((pixel ushr shift) and 0xff)
        out.flush()
    }

    /** Reads the uncompressed, full-canvas layer records written by Inkspire's PSD writer. */
    fun readLayers(input: java.io.InputStream): List<PsdLayer> {
        val bytes = input.readBytes()
        val data = java.io.DataInputStream(java.io.ByteArrayInputStream(bytes))
        fun skipFully(stream: java.io.DataInputStream, amount: Int) {
            require(amount >= 0)
            var remaining = amount
            while (remaining > 0) {
                val skipped = stream.skipBytes(remaining)
                require(skipped > 0) { "Unexpected end of PSD data." }
                remaining -= skipped
            }
        }
        val signature = ByteArray(4); data.readFully(signature)
        require(String(signature, Charsets.US_ASCII) == "8BPS" && data.readUnsignedShort() == 1)
        skipFully(data, 6)
        val channels = data.readUnsignedShort()
        val height = data.readInt()
        val width = data.readInt()
        require(width in 1..30000 && height in 1..30000 && width.toLong() * height.toLong() <= 100_000_000L)
        require(data.readUnsignedShort() == 8 && data.readUnsignedShort() == 3 && channels in 3..4)
        val colorModeLength = data.readInt(); skipFully(data, colorModeLength)
        val resourcesLength = data.readInt(); skipFully(data, resourcesLength)
        val layerMaskLength = data.readInt()
        require(layerMaskLength in 4..bytes.size)
        val layerMaskBytes = ByteArray(layerMaskLength); data.readFully(layerMaskBytes)
        val section = java.io.DataInputStream(java.io.ByteArrayInputStream(layerMaskBytes))
        val layerInfoLength = section.readInt()
        if (layerInfoLength <= 2) return emptyList()
        val layerInfoBytes = ByteArray(layerInfoLength); section.readFully(layerInfoBytes)
        val info = java.io.DataInputStream(java.io.ByteArrayInputStream(layerInfoBytes))
        val signedCount = info.readShort().toInt()
        val count = kotlin.math.abs(signedCount)
        if (count == 0 || count > 1000) return emptyList()
        data class Record(val name: String, val top: Int, val left: Int, val bottom: Int, val right: Int,
                          val opacity: Float, val visible: Boolean, val channelInfo: List<Pair<Int, Int>>)
        val records = ArrayList<Record>(count)
        repeat(count) {
            val top = info.readInt(); val left = info.readInt()
            val bottom = info.readInt(); val right = info.readInt()
            val channelCount = info.readUnsignedShort()
            val channelInfo = ArrayList<Pair<Int, Int>>(channelCount)
            repeat(channelCount) { channelInfo.add(info.readShort().toInt() to info.readInt()) }
            val blendSignature = ByteArray(4); info.readFully(blendSignature)
            val blendKey = ByteArray(4); info.readFully(blendKey)
            val opacity = info.readUnsignedByte() / 255f
            info.readUnsignedByte()
            val flags = info.readUnsignedByte()
            info.readUnsignedByte()
            val extraLength = info.readInt()
            require(extraLength >= 8)
            val extra = ByteArray(extraLength); info.readFully(extra)
            val extraIn = java.io.DataInputStream(java.io.ByteArrayInputStream(extra))
            val maskLength = extraIn.readInt(); skipFully(extraIn, maskLength)
            val blendRangesLength = extraIn.readInt(); skipFully(extraIn, blendRangesLength)
            val nameLength = extraIn.readUnsignedByte()
            val nameBytes = ByteArray(nameLength); extraIn.readFully(nameBytes)
            val name = String(nameBytes, Charsets.US_ASCII).ifBlank { "Layer ${it + 1}" }
            records.add(Record(name, top, left, bottom, right, opacity, flags and 0x02 == 0, channelInfo))
        }
        val decoded = ArrayList<PsdLayer>(count)
        for (record in records) {
            val layerWidth = record.right - record.left
            val layerHeight = record.bottom - record.top
            require(layerWidth == width && layerHeight == height && record.left == 0 && record.top == 0) {
                "PSD contains positioned or cropped layers not supported by this reader."
            }
            val pixelCount = width * height
            val planes = HashMap<Int, ByteArray>()
            for ((channelId, channelLength) in record.channelInfo) {
                require(channelLength >= 2 && channelLength <= pixelCount + 2)
                val compression = info.readUnsignedShort()
                require(compression == 0) { "Compressed PSD layer channels are not supported by this reader." }
                val plane = ByteArray(channelLength - 2)
                info.readFully(plane)
                if (channelId in -1..2) planes[channelId] = plane
            }
            val alpha = planes[-1]
            val red = planes[0] ?: ByteArray(pixelCount)
            val green = planes[1] ?: ByteArray(pixelCount)
            val blue = planes[2] ?: ByteArray(pixelCount)
            val pixels = IntArray(pixelCount) { i ->
                val a = alpha?.getOrNull(i)?.toInt()?.and(0xff) ?: 255
                (a shl 24) or ((red[i].toInt() and 0xff) shl 16) or
                    ((green[i].toInt() and 0xff) shl 8) or (blue[i].toInt() and 0xff)
            }
            decoded.add(PsdLayer(record.name, Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888), record.visible, record.opacity))
        }
        return decoded.asReversed()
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

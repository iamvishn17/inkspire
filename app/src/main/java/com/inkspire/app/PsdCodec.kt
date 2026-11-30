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
}

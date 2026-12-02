package com.inkspire.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import kotlin.math.ceil

/**
 * Bounds source-image decode before allocating its pixel buffer. Decoding an
 * oversized source and scaling it afterwards is too late to prevent OOM.
 */
internal object BoundedBitmapDecoder {
    fun decode(context: Context, uri: Uri): Bitmap {
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri).use { stream ->
            requireNotNull(stream) { "Could not open the selected image." }
            BitmapFactory.decodeStream(stream, null, bounds)
        }
        require(bounds.outWidth > 0 && bounds.outHeight > 0) {
            "The selected file is not a supported image."
        }

        var sample = 1
        while (true) {
            val decodedWidth = ceil(bounds.outWidth.toDouble() / sample).toLong()
            val decodedHeight = ceil(bounds.outHeight.toDouble() / sample).toLong()
            val pixels = decodedWidth * decodedHeight
            if (pixels <= EngineLimits.MAX_IMPORT_PIXELS &&
                decodedWidth <= EngineLimits.MAX_DIMENSION &&
                decodedHeight <= EngineLimits.MAX_DIMENSION
            ) break
            sample *= 2
            require(sample > 0) { "The selected image dimensions are too large." }
        }

        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return resolver.openInputStream(uri).use { stream ->
            requireNotNull(stream) { "Could not reopen the selected image." }
            requireNotNull(BitmapFactory.decodeStream(stream, null, options)) {
                "Could not decode the selected image."
            }
        }
    }
}

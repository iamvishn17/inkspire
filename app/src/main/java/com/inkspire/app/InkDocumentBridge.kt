package com.inkspire.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import java.io.OutputStream

/** Adapts the current canvas layer model to the native .ink document container. */
internal object InkDocumentBridge {
    fun write(layers: List<PsdLayer>, composite: Bitmap, name: String, output: OutputStream, dpi: Int = 300, unit: String = "px") {
        val metadata = InkDocumentFormat.Metadata(
            name = name.substringBeforeLast('.', name).ifBlank { "Untitled" },
            width = composite.width,
            height = composite.height,
            dpi = dpi.coerceIn(1, 9600),
            unit = unit
        )
        val nativeLayers = layers.mapIndexed { index, layer ->
            InkDocumentFormat.Layer(
                id = "layer-${index + 1}",
                name = layer.name,
                visible = layer.visible,
                opacity = layer.opacity,
                bitmap = layer.bitmap
            )
        }
        InkDocumentFormat.write(InkDocumentFormat.Document(metadata, nativeLayers))
    }

    fun writeToUri(context: Context, uri: Uri, layers: List<PsdLayer>, composite: Bitmap, name: String, dpi: Int = 300, unit: String = "px") {
        val extension = uri.lastPathSegment?.substringAfterLast('.', "")?.lowercase()
        context.contentResolver.openOutputStream(uri)?.use { output ->
            if (extension == "ink") write(layers, composite, name, output, dpi, unit)
            else PsdCodec.writeLayers(layers, composite, output)
        } ?: error("Could not open the selected document destination.")
    }

    fun read(input: java.io.InputStream): InkDocumentFormat.Document = InkDocumentFormat.read(input)

    fun toPsdLayers(document: InkDocumentFormat.Document): List<PsdLayer> =
        document.layers.map { PsdLayer(it.name, it.bitmap, it.visible, it.opacity) }
}

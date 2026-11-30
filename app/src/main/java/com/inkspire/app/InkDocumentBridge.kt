package com.inkspire.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import java.io.OutputStream

/** Adapts the current canvas layer model to the native .ink document container. */
internal object InkDocumentBridge {
    fun writeAtomically(document: InkDocumentFormat.TiledDocument, target: java.io.File) {
        InkDocumentFormat.writeAtomically(document, target)
    }

    fun writeTiledToUri(context: Context, uri: Uri, document: InkDocumentFormat.TiledDocument) {
        val temporary = java.io.File.createTempFile("inkspire-save-", ".ink", context.cacheDir)
        try {
            InkDocumentFormat.writeAtomically(document, temporary)
            context.contentResolver.openOutputStream(uri, "w")?.use { output ->
                temporary.inputStream().buffered().use { it.copyTo(output) }
            } ?: error("Could not open the selected document destination.")
        } finally {
            temporary.delete()
        }
    }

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
        InkDocumentFormat.write(InkDocumentFormat.Document(metadata, nativeLayers), output)
    }

    fun writeAtomically(layers: List<PsdLayer>, composite: Bitmap, name: String, target: java.io.File, dpi: Int = 300, unit: String = "px") {
        val document = InkDocumentFormat.Document(
            InkDocumentFormat.Metadata(
                name = name.substringBeforeLast('.', name).ifBlank { "Untitled" },
                width = composite.width,
                height = composite.height,
                dpi = dpi.coerceIn(1, 9600),
                unit = unit
            ),
            layers.mapIndexed { index, layer ->
                InkDocumentFormat.Layer("layer-${index + 1}", layer.name, layer.visible, layer.opacity, bitmap = layer.bitmap)
            }
        )
        InkDocumentFormat.writeAtomically(document, target)
    }

    fun writeToUri(context: Context, uri: Uri, layers: List<PsdLayer>, composite: Bitmap, name: String, dpi: Int = 300, unit: String = "px") {
        val extension = uri.lastPathSegment?.substringAfterLast('.', "")?.lowercase()
        if (extension == "ink") {
            val temporary = java.io.File.createTempFile("inkspire-save-", ".ink", context.cacheDir)
            try {
                InkDocumentFormat.writeAtomically(
                    InkDocumentFormat.Document(
                        InkDocumentFormat.Metadata(
                            name = name.substringBeforeLast('.', name).ifBlank { "Untitled" },
                            width = composite.width,
                            height = composite.height,
                            dpi = dpi.coerceIn(1, 9600),
                            unit = unit
                        ),
                        layers.mapIndexed { index, layer ->
                            InkDocumentFormat.Layer("layer-${index + 1}", layer.name, layer.visible, layer.opacity, bitmap = layer.bitmap)
                        }
                    ),
                    temporary
                )
                context.contentResolver.openOutputStream(uri, "w")?.use { output ->
                    temporary.inputStream().buffered().use { it.copyTo(output) }
                } ?: error("Could not open the selected document destination.")
            } finally { temporary.delete() }
        } else {
            context.contentResolver.openOutputStream(uri, "w")?.use { PsdCodec.writeLayers(layers, composite, it) }
                ?: error("Could not open the selected document destination.")
        }
    }

    fun read(input: java.io.InputStream): InkDocumentFormat.Document = InkDocumentFormat.read(input)
    fun readTiled(input: java.io.InputStream): InkDocumentFormat.TiledDocument = InkDocumentFormat.readTiled(input)

    fun toPsdLayers(document: InkDocumentFormat.Document): List<PsdLayer> =
        document.layers.map { PsdLayer(it.name, it.bitmap, it.visible, it.opacity) }
}

package com.inkspire.studio

import android.graphics.Bitmap

/** Thin binding to the C++ engine in src/main/cpp. Heavy calls belong on [Studio]'s engine thread. */
object NativeEngine {
    init { System.loadLibrary("inkengine") }

    external fun configure(swapDir: ByteArray, rawBudget: Long, packedBudget: Long)
    external fun newDoc(w: Int, h: Int, dpi: Int, paper: Int, paperOn: Boolean)
    external fun state(): ByteArray
    external fun stats(): ByteArray
    external fun blockReason(): ByteArray
    external fun setHistoryLimit(n: Int)
    external fun trimMemory(hard: Boolean)
    external fun undo(): Boolean
    external fun redo(): Boolean
    external fun endGesture()
    external fun addLayer(type: Int, name: ByteArray, adjust: Int): Int
    external fun layerOp(op: Int, id: Int, a: Int, b: Int): Int
    external fun setLayerProp(id: Int, prop: Int, v: Float)
    external fun setLayerName(id: Int, name: ByteArray)
    external fun setAdjust(id: Int, type: Int, p: FloatArray)
    external fun setBrush(p: FloatArray, color: Int, sub: Int)
    external fun setCustomTip(id: Int, alpha: ByteArray)
    external fun setSymmetry(mode: Int, count: Int, x: Float, y: Float, angle: Float)
    external fun input(events: FloatArray, count: Int)
    external fun strokePath(xyp: FloatArray)
    external fun floodFill(x: Int, y: Int, color: Int, options: FloatArray): Boolean
    external fun gradient(line: FloatArray, kind: Int, colors: IntArray, stops: FloatArray, live: Boolean, blend: Int, opacity: Float)
    external fun fillPolygon(xy: FloatArray, color: Int, aa: Boolean, opacity: Float)
    external fun selectPolygon(xy: FloatArray, op: Int, aa: Boolean, feather: Float)
    external fun selectWand(x: Int, y: Int, op: Int, options: FloatArray)
    external fun selectOp(op: Int, v: Float, a: Int)
    external fun transformBegin(): IntArray?
    external fun transformUpdate(bounds: IntArray, corners: DoubleArray, preview: Boolean): Boolean
    external fun transformEnd(commit: Boolean)
    external fun canvasOp(op: Int, a: Int, b: Int, c: Int, d: Int)
    external fun filterBegin()
    external fun filterPreview(kind: Int, p: FloatArray)
    external fun filterEnd(commit: Boolean)
    external fun pickColor(x: Int, y: Int, source: Int, radius: Int): Int
    external fun pasteBitmap(b: Bitmap, x: Int, y: Int, name: ByteArray): Int
    external fun layerThumb(id: Int, mask: Boolean, b: Bitmap): Int
    external fun navigator(b: Bitmap): Int
    external fun renderTo(b: Bitmap, transparent: Boolean): Boolean
    external fun brushPreview(p: FloatArray, color: Int, b: Bitmap)
    external fun saveInk(path: ByteArray): ByteArray
    external fun verifyInk(path: ByteArray): ByteArray
    external fun loadInk(path: ByteArray): ByteArray
    external fun exportPng(path: ByteArray, transparent: Boolean, layer: Int): ByteArray
    external fun exportPsd(path: ByteArray): ByteArray
    external fun importPsd(path: ByteArray): ByteArray
    external fun glCreated()
    external fun glResize(w: Int, h: Int)
    external fun glFrame(w: Int, h: Int, p: FloatArray): Int

    const val MORE = 1
    const val STROKE_DONE = 2
    const val BUSY = 4
    const val BLOCKED = 8
}

internal val String.u8: ByteArray get() = toByteArray(Charsets.UTF_8)

/** Layer operations, numbered as in jni.cpp. */
object Op {
    const val DUPLICATE = 0; const val DELETE = 1; const val SELECT = 2; const val MOVE = 3; const val GROUP = 4; const val UNGROUP = 5
    const val MERGE_DOWN = 6; const val MERGE_VISIBLE = 7; const val FLATTEN = 8; const val CLEAR = 9; const val FILL = 10; const val MASK = 11
    const val FROM_SELECTION = 12; const val COPY = 13; const val PASTE = 14; const val PAPER = 15; const val TINT = 16
}
object Prop {
    const val VISIBLE = 0; const val OPACITY = 1; const val BLEND = 2; const val LOCK = 3; const val ALPHA_LOCK = 4; const val CLIP = 5
    const val REFERENCE = 6; const val DRAFT = 7; const val EXPANDED = 8; const val LABEL = 9
}
object MaskOp { const val ADD = 0; const val REMOVE = 1; const val APPLY = 2; const val INVERT = 3; const val FROM_SELECTION = 4; const val TOGGLE = 5; const val EDIT = 6; const val EDIT_PIXELS = 7 }
object Sel { const val ALL = 0; const val NONE = 1; const val INVERT = 2; const val GROW = 3; const val FEATHER = 4; const val FROM_LAYER = 5; const val COLOR = 6 }

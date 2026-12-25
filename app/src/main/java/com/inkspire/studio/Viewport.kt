package com.inkspire.studio

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.round
import kotlin.math.sin

/** Where the canvas sits on screen: the canvas point at the view centre, zoom, rotation and mirror. */
class Viewport {
    var width by mutableIntStateOf(1)
    var height by mutableIntStateOf(1)
    var cx by mutableFloatStateOf(0f)
    var cy by mutableFloatStateOf(0f)
    var scale by mutableFloatStateOf(1f)
    var rotation by mutableFloatStateOf(0f)       // radians
    var flipped by mutableStateOf(false)
    var docW = 1
    var docH = 1
    private var fitted = false

    fun setDoc(w: Int, h: Int) { docW = w; docH = h; fit() }
    fun setSize(w: Int, h: Int) { width = w; height = h; if (!fitted) fit() }

    fun fitScale(): Float {
        val c = abs(cos(rotation)); val s = abs(sin(rotation))
        return min(width / (docW * c + docH * s), height / (docW * s + docH * c)) * 0.94f
    }
    fun fit() { rotation = 0f; cx = docW / 2f; cy = docH / 2f; if (width > 1) { scale = fitScale(); fitted = true } else fitted = false }

    /** Canvas to screen: m0 x + m1 y + m2, m3 x + m4 y + m5. */
    fun matrix(): FloatArray {
        val c = cos(rotation) * scale; val s = sin(rotation) * scale; val f = if (flipped) -1f else 1f
        val a = c * f; val b = -s; val d = s * f; val e = c
        return floatArrayOf(a, b, width / 2f - a * cx - b * cy, d, e, height / 2f - d * cx - e * cy)
    }
    fun toScreen(x: Float, y: Float): Pair<Float, Float> { val m = matrix(); return (m[0] * x + m[1] * y + m[2]) to (m[3] * x + m[4] * y + m[5]) }
    fun toCanvas(sx: Float, sy: Float): Pair<Float, Float> {
        val m = matrix(); val det = m[0] * m[4] - m[1] * m[3]; val x = sx - m[2]; val y = sy - m[5]
        return ((m[4] * x - m[1] * y) / det) to ((-m[3] * x + m[0] * y) / det)
    }
    /** Keep the canvas point (px, py) under the screen point (sx, sy). */
    fun anchor(px: Float, py: Float, sx: Float, sy: Float) {
        val (qx, qy) = toCanvas(sx, sy)
        cx = (cx + px - qx).coerceIn(-docW * 0.5f, docW * 1.5f); cy = (cy + py - qy).coerceIn(-docH * 0.5f, docH * 1.5f)
    }
    fun zoomAt(sx: Float, sy: Float, factor: Float) { val (px, py) = toCanvas(sx, sy); scale = clampScale(scale * factor); anchor(px, py, sx, sy) }
    fun setZoom(s: Float) { scale = clampScale(s) }
    fun clampScale(s: Float) = s.coerceIn(min(0.02f, fitScale() * 0.5f), 64f)
    fun rotateBy(rad: Float) { rotation += rad; normalize() }
    fun normalize() { while (rotation > PI) rotation -= (2 * PI).toFloat(); while (rotation < -PI) rotation += (2 * PI).toFloat() }
    /** Rotation settles on right angles when it ends close to one. */
    fun snapRotation() { val q = (PI / 2).toFloat(); val n = round(rotation / q) * q; if (abs(rotation - n) < 0.07f) rotation = n; normalize() }
}

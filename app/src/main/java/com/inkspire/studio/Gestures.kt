package com.inkspire.studio

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round
import kotlin.math.sin
import kotlin.math.sqrt

typealias Pt = Pair<Float, Float>

/** Live transform: four canvas-space corners (tl, tr, br, bl) of the original bounds. */
class TransformState(val bounds: IntArray) {
    var corners by mutableStateOf(rect())
    var distort by mutableStateOf(false)
    var keepRatio by mutableStateOf(true)
    fun rect(): List<Pt> = listOf(bounds[0].toFloat() to bounds[1].toFloat(), bounds[2].toFloat() to bounds[1].toFloat(), bounds[2].toFloat() to bounds[3].toFloat(), bounds[0].toFloat() to bounds[3].toFloat())
    val center: Pt get() = corners.map { it.first }.average().toFloat() to corners.map { it.second }.average().toFloat()
    fun array() = DoubleArray(8) { i -> corners[i / 2].let { if (i % 2 == 0) it.first else it.second }.toDouble() }
}

/** Tools that drag something out on the canvas instead of painting: selections, shapes, fills, gradients, transform. */
class Gestures {
    /** Canvas-space outline shown while dragging. */
    val path = mutableStateListOf<Pt>()
    var from by mutableStateOf<Pt?>(null)
    var to by mutableStateOf<Pt?>(null)
    var closed by mutableStateOf(false)
    private var handle = -1
    private var startCorners: List<Pt> = emptyList()
    private var sx = 0f
    private var sy = 0f

    fun reset() { path.clear(); from = null; to = null; handle = -1 }

    /** Lets a finger grab transform handles even when fingers normally pan. */
    fun wantsFinger(s: Studio, x: Float, y: Float) = s.transform != null && hit(s, x, y) != -1

    /** 0..3 corners, 4..7 edges, 8 rotate, 9 inside, -1 nothing. */
    private fun hit(s: Studio, x: Float, y: Float): Int {
        val t = s.transform ?: return -1
        val c = t.corners.map { s.view.toScreen(it.first, it.second) }
        val r = 30f * s.density
        var best = -1
        var bd = r
        c.forEachIndexed { i, p -> val d = hypot(p.first - x, p.second - y); if (d < bd) { bd = d; best = i } }
        for (i in 0..3) { val a = c[i]; val b = c[(i + 1) % 4]; val d = hypot((a.first + b.first) / 2 - x, (a.second + b.second) / 2 - y); if (d < bd * 0.8f) { bd = d; best = 4 + i } }
        val rp = rotateHandle(s, c)
        if (hypot(rp.first - x, rp.second - y) < r) return 8
        if (best >= 0) return best
        return if (inside(c, x, y)) 9 else 8
    }
    fun rotateHandle(s: Studio, c: List<Pt>): Pt {
        val mx = (c[0].first + c[1].first) / 2; val my = (c[0].second + c[1].second) / 2
        val ox = c.map { it.first }.average().toFloat(); val oy = c.map { it.second }.average().toFloat()
        val d = max(1f, hypot(mx - ox, my - oy))
        return mx + (mx - ox) / d * 34 * s.density to my + (my - oy) / d * 34 * s.density
    }
    private fun inside(c: List<Pt>, x: Float, y: Float): Boolean {
        var r = false
        for (i in c.indices) { val a = c[i]; val b = c[(i + 3) % 4]; if ((a.second > y) != (b.second > y) && x < (b.first - a.first) * (y - a.second) / (b.second - a.second) + a.first) r = !r }
        return r
    }

    fun down(x: Float, y: Float, s: Studio) {
        val p = s.view.toCanvas(x, y)
        sx = x; sy = y
        if (s.transform != null) { handle = hit(s, x, y); startCorners = s.transform!!.corners; from = p; return }
        when (s.tool) {
            Tool.MOVE -> { from = p; s.beginTransform(); }
            Tool.SELECT -> when (s.selectMode) {
                SelectMode.LASSO -> { path.clear(); path += p; closed = true }
                SelectMode.POLYGON -> addPolygonPoint(p, s)
                else -> { from = p; to = p }
            }
            Tool.FILL -> if (s.fillKind == FillKind.LASSO) { path.clear(); path += p; closed = true }
            Tool.SHAPE, Tool.GRADIENT -> { from = p; to = p }
            else -> {}
        }
    }

    private fun addPolygonPoint(p: Pt, s: Studio) {
        if (path.size >= 3) {
            val a = s.view.toScreen(path[0].first, path[0].second); val b = s.view.toScreen(p.first, p.second)
            if (hypot(a.first - b.first, a.second - b.second) < 24 * s.density) { s.commitSelection(path.toList()); path.clear(); return }
        }
        closed = false
        path += p
    }

    fun move(x: Float, y: Float, s: Studio) {
        val p = s.view.toCanvas(x, y)
        s.transform?.let { if (startCorners.isEmpty()) { startCorners = it.corners; handle = 9 }; drag(p, s, it); return }
        when (s.tool) {
            Tool.SELECT -> when (s.selectMode) {
                SelectMode.LASSO -> addLasso(p, s)
                SelectMode.POLYGON -> if (path.isNotEmpty()) path[path.size - 1] = p
                else -> to = p
            }
            Tool.FILL -> if (s.fillKind == FillKind.LASSO) addLasso(p, s)
            Tool.SHAPE -> to = p
            Tool.GRADIENT -> { to = p; from?.let { s.applyGradient(it, p, true) } }
            Tool.PICKER -> s.pickAt(x, y, true)
            else -> {}
        }
    }
    private fun addLasso(p: Pt, s: Studio) { val l = path.lastOrNull(); if (l == null || hypot(p.first - l.first, p.second - l.second) * s.view.scale > 2.5f) path += p }

    private fun drag(p: Pt, s: Studio, t: TransformState) {
        val f = from ?: return
        val dx = p.first - f.first; val dy = p.second - f.second
        val c = startCorners
        val ox = c.map { it.first }.average().toFloat(); val oy = c.map { it.second }.average().toFloat()
        t.corners = when {
            handle == 9 -> c.map { it.first + dx to it.second + dy }
            handle == 8 -> {
                var a = atan2(p.second - oy, p.first - ox) - atan2(f.second - oy, f.first - ox)
                val base = atan2(c[1].second - c[0].second, c[1].first - c[0].first)
                val snap = (PI / 12).toFloat(); val n = round((base + a) / snap) * snap - base
                if (abs(n - a) < 0.035f) a = n
                c.map { val x = it.first - ox; val y = it.second - oy; ox + x * cos(a) - y * sin(a) to oy + x * sin(a) + y * cos(a) }
            }
            t.distort && handle in 0..3 -> c.mapIndexed { i, q -> if (i == handle) q.first + dx to q.second + dy else q }
            t.distort && handle in 4..7 -> c.mapIndexed { i, q -> if (i == handle - 4 || i == (handle - 3) % 4) q.first + dx to q.second + dy else q }
            handle in 0..7 -> scale(c, dx, dy, t.keepRatio && handle < 4)
            else -> return
        }
        s.updateTransform(true)
    }

    /** Scales along the box's own axes with the opposite corner or edge fixed. */
    private fun scale(c: List<Pt>, dx: Float, dy: Float, ratio: Boolean): List<Pt> {
        val ux = c[1].first - c[0].first; val uy = c[1].second - c[0].second; val vx = c[3].first - c[0].first; val vy = c[3].second - c[0].second
        val det = ux * vy - uy * vx
        if (abs(det) < 1e-3f) return c
        val du = (dx * vy - dy * vx) / det; val dv = (ux * dy - uy * dx) / det
        var u0 = 0f; var v0 = 0f; var u1 = 1f; var v1 = 1f
        when (handle) {
            0 -> { u0 = du; v0 = dv }; 1 -> { u1 = 1 + du; v0 = dv }; 2 -> { u1 = 1 + du; v1 = 1 + dv }; 3 -> { u0 = du; v1 = 1 + dv }
            4 -> v0 = dv; 5 -> u1 = 1 + du; 6 -> v1 = 1 + dv; 7 -> u0 = du
        }
        if (ratio) { val k = ((u1 - u0) + (v1 - v0)) / 2; if (handle == 0 || handle == 3) u0 = u1 - k else u1 = u0 + k; if (handle == 0 || handle == 1) v0 = v1 - k else v1 = v0 + k }
        val m = 0.004f
        if (abs(u1 - u0) < m || abs(v1 - v0) < m) return c
        fun at(u: Float, v: Float) = c[0].first + ux * u + vx * v to c[0].second + uy * u + vy * v
        return listOf(at(u0, v0), at(u1, v0), at(u1, v1), at(u0, v1))
    }

    fun up(x: Float, y: Float, s: Studio) {
        val p = s.view.toCanvas(x, y)
        val tap = hypot(x - sx, y - sy) < 6 * s.density
        if (s.transform != null) { if (startCorners.isNotEmpty()) s.updateTransform(false); startCorners = emptyList(); handle = -1; from = null; return }
        when (s.tool) {
            Tool.PICKER -> { s.pickAt(x, y, true); s.pickDone() }
            Tool.WAND -> s.wand(p)
            Tool.TEXT -> s.askText(p)
            Tool.FILL -> if (s.fillKind == FillKind.BUCKET) s.bucket(p) else { if (path.size > 2) s.lassoFill(path.toList()); path.clear() }
            Tool.SELECT -> when (s.selectMode) {
                SelectMode.LASSO -> { if (path.size > 2 && !tap) s.commitSelection(path.toList()) else if (tap) s.deselect(); path.clear() }
                SelectMode.POLYGON -> {}
                SelectMode.RECT, SelectMode.ELLIPSE -> { val f = from; if (f != null && !tap) s.commitSelection(if (s.selectMode == SelectMode.RECT) rectPath(f, p) else ellipsePath(f, p)) else if (tap) s.deselect(); from = null; to = null }
                else -> {}
            }
            Tool.SHAPE -> { val f = from; if (f != null && !tap) s.commitShape(shapePath(f, p, s)); from = null; to = null }
            Tool.GRADIENT -> { val f = from; if (f != null && !tap) s.applyGradient(f, p, false); from = null; to = null }
            else -> {}
        }
    }
    fun cancel(s: Studio) { if (s.tool == Tool.GRADIENT && from != null && to != from) s.applyGradient(from!!, to!!, false); if (s.tool == Tool.SELECT && s.selectMode == SelectMode.POLYGON) return; reset(); startCorners = emptyList() }

    // ------------------------------------------------------------------ outlines
    private fun rectPath(a: Pt, b: Pt): List<Pt> {
        val x0 = round(min(a.first, b.first)); val x1 = round(max(a.first, b.first)); val y0 = round(min(a.second, b.second)); val y1 = round(max(a.second, b.second))
        return listOf(x0 to y0, x1 to y0, x1 to y1, x0 to y1)
    }
    private fun ellipsePath(a: Pt, b: Pt): List<Pt> {
        val cx = (a.first + b.first) / 2; val cy = (a.second + b.second) / 2; val rx = abs(b.first - a.first) / 2; val ry = abs(b.second - a.second) / 2
        val n = (sqrt(max(rx, ry)) * 9).toInt().coerceIn(32, 720)
        return List(n) { val t = it * 2 * PI.toFloat() / n; cx + rx * cos(t) to cy + ry * sin(t) }
    }
    fun previewPath(s: Studio): List<Pt> {
        val f = from ?: return path; val t = to ?: return path
        return when (s.tool) {
            Tool.SELECT -> if (s.selectMode == SelectMode.ELLIPSE) ellipsePath(f, t) else rectPath(f, t)
            Tool.SHAPE -> shapePath(f, t, s)
            Tool.GRADIENT -> listOf(f, t)
            else -> path
        }
    }
    private fun shapePath(a: Pt, b0: Pt, s: Studio): List<Pt> {
        var b = b0
        if (s.shapeRegular && s.shapeKind != ShapeKind.LINE) { val d = max(abs(b.first - a.first), abs(b.second - a.second)); b = a.first + (if (b.first < a.first) -d else d) to a.second + (if (b.second < a.second) -d else d) }
        if (s.shapeRegular && s.shapeKind == ShapeKind.LINE) {       // lines settle on 15° steps
            val q = (PI / 12).toFloat(); val ang = round(atan2(b.second - a.second, b.first - a.first) / q) * q; val d = hypot(b.first - a.first, b.second - a.second)
            b = a.first + cos(ang) * d to a.second + sin(ang) * d
        }
        return when (s.shapeKind) {
            ShapeKind.LINE -> listOf(a, b)
            ShapeKind.RECT -> listOf(a, b.first to a.second, b, a.first to b.second)
            ShapeKind.ELLIPSE -> ellipsePath(a, b)
            else -> {
                val cx = (a.first + b.first) / 2; val cy = (a.second + b.second) / 2; val rx = (b.first - a.first) / 2; val ry = (b.second - a.second) / 2
                val star = s.shapeKind == ShapeKind.STAR; val n = if (star) s.shapeSides * 2 else s.shapeSides
                List(n) { val t = it * 2 * PI.toFloat() / n - PI.toFloat() / 2; val k = if (star && it % 2 == 1) 0.42f else 1f; cx + rx * cos(t) * k to cy + ry * sin(t) * k }
            }
        }
    }
}

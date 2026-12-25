package com.inkspire.studio

import android.annotation.SuppressLint
import android.content.Context
import android.opengl.GLSurfaceView
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.ViewConfiguration
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.pow

/** The drawing surface: shows the engine's output and sorts touches into drawing, navigation and tool gestures. */
@SuppressLint("ViewConstructor")
class CanvasView(context: Context, private val s: Studio) : GLSurfaceView(context) {
    private val main = Handler(Looper.getMainLooper())
    private val params = FloatArray(13)
    private var frameW = 1
    private var frameH = 1
    private val start = SystemClock.uptimeMillis()

    init {
        setEGLContextClientVersion(3)
        setEGLConfigChooser(8, 8, 8, 0, 0, 0)
        preserveEGLContextOnPause = true
        setRenderer(object : Renderer {
            override fun onSurfaceCreated(gl: GL10?, c: EGLConfig?) = NativeEngine.glCreated()
            override fun onSurfaceChanged(gl: GL10?, w: Int, h: Int) { frameW = w; frameH = h; NativeEngine.glResize(w, h) }
            override fun onDrawFrame(gl: GL10?) = drawFrame()
        })
        renderMode = RENDERMODE_WHEN_DIRTY
        isFocusable = true
        isFocusableInTouchMode = true
        s.canvas = this
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { super.onSizeChanged(w, h, ow, oh); s.view.setSize(w, h); requestRender() }

    private fun drawFrame() {
        val m = s.view.matrix()
        m.copyInto(params)
        params[6] = s.view.scale
        val bg = s.canvasBackdrop
        params[7] = (bg shr 16 and 255) / 255f; params[8] = (bg shr 8 and 255) / 255f; params[9] = (bg and 255) / 255f
        params[10] = s.prefs.gridSize.toFloat(); params[11] = if (s.prefs.pixelGrid) 1f else 0f
        params[12] = (SystemClock.uptimeMillis() - start) / 1000f
        val f = NativeEngine.glFrame(frameW, frameH, params)
        s.meter.frame()
        if (f and NativeEngine.MORE != 0) requestRender()
        else if (f and NativeEngine.BUSY != 0 && s.activeBrush[BP.AIRBRUSH] > 0.5f) requestRender()
        if (f and NativeEngine.STROKE_DONE != 0) main.post { s.onStrokeDone() }
        if (f and NativeEngine.BLOCKED != 0) main.post { s.showBlockReason() }
        if (s.doc.hasSelection && f == 0) main.removeCallbacks(ants).also { main.postDelayed(ants, 90) }
    }
    private val ants = Runnable { if (s.doc.hasSelection && isShown) requestRender() }

    // ------------------------------------------------------------------ input
    private enum class Mode { NONE, DRAW, TOOL, NAV, WAIT, PICK, IGNORE }
    private var mode = Mode.NONE
    private var pointer = -1
    private var penActiveAt = 0L
    private var downAt = 0L
    private var downX = 0f
    private var downY = 0f
    private var moved = false
    private var maxFingers = 0
    private var navX = 0f
    private var navY = 0f
    private var navDist = 0f
    private var navAngle = 0f
    private var ax = 0f
    private var ay = 0f
    private var turned = false
    private var turnStart = 0f
    private val slop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val buf = FloatArray(7 * 256)
    private var held: MotionEvent? = null

    private val hold = Runnable {
        if (mode == Mode.WAIT && !moved && s.prefs.holdPicks) { held?.recycle(); held = null; mode = Mode.PICK; performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS); s.pickAt(downX, downY, true) }
    }

    private fun isPen(e: MotionEvent, i: Int) = e.getToolType(i) == MotionEvent.TOOL_TYPE_STYLUS || e.getToolType(i) == MotionEvent.TOOL_TYPE_ERASER

    private fun send(type: Int, e: MotionEvent, i: Int) {
        var n = 0
        val pen = isPen(e, i)
        val gamma = s.prefs.pressureCurve
        val rot = s.view.rotation
        fun put(t: Int, x: Float, y: Float, p: Float, tilt: Float, az: Float, time: Long) {
            val (cx, cy) = s.view.toCanvas(x, y)
            val o = n * 7
            buf[o] = t.toFloat(); buf[o + 1] = cx; buf[o + 2] = cy
            buf[o + 3] = if (pen) p.coerceIn(0f, 1f).pow(gamma) else s.touchPressure(x, y, time, t)
            buf[o + 4] = if (pen) (tilt / (PI / 2)).toFloat().coerceIn(0f, 1f) else 0f
            buf[o + 5] = az + (PI / 2).toFloat() - rot
            buf[o + 6] = (time - start).toFloat()
            n++
        }
        if (type == 1) for (h in maxOf(0, e.historySize - 250) until e.historySize)
            put(1, e.getHistoricalX(i, h), e.getHistoricalY(i, h), e.getHistoricalPressure(i, h), e.getHistoricalAxisValue(MotionEvent.AXIS_TILT, i, h), e.getHistoricalOrientation(i, h), e.getHistoricalEventTime(h))
        put(type, e.getX(i), e.getY(i), e.getPressure(i), e.getAxisValue(MotionEvent.AXIS_TILT, i), e.getOrientation(i), e.eventTime)
        NativeEngine.input(buf, n)
        requestRender()
    }

    private fun begin(e: MotionEvent, i: Int, forceEraser: Boolean) {
        if (s.tool.isBrush || s.selectionPen || forceEraser) {
            mode = Mode.DRAW
            s.beforeStroke(forceEraser)
            requestUnbufferedDispatch(e)
            send(0, e, i)
        } else { mode = Mode.TOOL; s.gesture.down(e.getX(i), e.getY(i), s) }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        val i = e.actionIndex
        for (k in 0 until e.pointerCount) if (isPen(e, k)) {          // a touching pen sends no hover events, so follow it here
            main.removeCallbacks(hideOutline)
            s.hover = e.getX(k) to e.getY(k)
            if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL || e.actionMasked == MotionEvent.ACTION_POINTER_UP && k == i) main.postDelayed(hideOutline, 250)
        }
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                requestFocus()
                s.closePopups()
                pointer = e.getPointerId(0)
                downX = e.x; downY = e.y; downAt = e.eventTime; moved = false; maxFingers = 1
                navX = e.x; navY = e.y
                if (isPen(e, 0)) {
                    if (!s.prefs.stylusSeen) { s.prefs.stylusSeen = true; s.prefs.fingerDraws = false }
                    penActiveAt = e.eventTime
                    startPen(e, 0)
                } else if (e.isFromSource(InputDevice.SOURCE_MOUSE)) {
                    if (e.buttonState and (MotionEvent.BUTTON_SECONDARY or MotionEvent.BUTTON_TERTIARY) != 0 || s.spaceDown) startNav(e) else begin(e, 0, false)
                } else if (e.eventTime - penActiveAt < 400) mode = Mode.IGNORE                       // palm next to the pen
                else if (s.spaceDown || s.tool == Tool.HAND || !s.prefs.fingerDraws && !s.gesture.wantsFinger(s, e.x, e.y)) startNav(e)
                else { mode = Mode.WAIT; held?.recycle(); held = MotionEvent.obtain(e); main.postDelayed(hold, 450) }
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (isPen(e, i)) {                                                                   // pen lands after the palm
                    penActiveAt = e.eventTime
                    if (mode != Mode.DRAW && mode != Mode.TOOL) { main.removeCallbacks(hold); pointer = e.getPointerId(i); startPen(e, i) }
                } else if (mode == Mode.WAIT || mode == Mode.NAV || (mode == Mode.DRAW || mode == Mode.TOOL) && !isPen(e, e.findPointerIndex(pointer).coerceAtLeast(0)) && e.eventTime - downAt < 220) {
                    main.removeCallbacks(hold)
                    if (mode == Mode.DRAW) send(3, e, 0)
                    if (mode == Mode.TOOL) s.gesture.cancel(s)
                    startNav(e)
                    maxFingers = maxOf(maxFingers, e.pointerCount)
                }
            }
            MotionEvent.ACTION_MOVE -> move(e)
            MotionEvent.ACTION_POINTER_UP -> {
                if (e.getPointerId(i) == pointer && (mode == Mode.DRAW || mode == Mode.TOOL)) finish(e, i)
                else if (mode == Mode.NAV) reanchor(e, i)
            }
            MotionEvent.ACTION_UP -> finish(e, 0)
            MotionEvent.ACTION_CANCEL -> {
                main.removeCallbacks(hold)
                if (mode == Mode.DRAW) send(3, e, 0)
                if (mode == Mode.TOOL) s.gesture.cancel(s)
                mode = Mode.NONE
            }
        }
        return true
    }

    private fun startPen(e: MotionEvent, i: Int) {
        val button = e.buttonState and (MotionEvent.BUTTON_STYLUS_PRIMARY or MotionEvent.BUTTON_SECONDARY) != 0
        when {
            e.getToolType(i) == MotionEvent.TOOL_TYPE_ERASER -> begin(e, i, true)
            s.spaceDown || button && s.prefs.stylusButton == 2 -> { navX = e.getX(i); navY = e.getY(i); startNav(e) }
            button && s.prefs.stylusButton == 0 -> { mode = Mode.PICK; s.pickAt(e.getX(i), e.getY(i), true) }
            button -> begin(e, i, true)
            s.tool == Tool.HAND -> startNav(e)
            else -> begin(e, i, false)
        }
    }

    private fun move(e: MotionEvent) {
        val i = e.findPointerIndex(pointer)
        when (mode) {
            Mode.WAIT -> {
                if (hypot(e.x - downX, e.y - downY) > slop * 0.6f) {
                    moved = true
                    main.removeCallbacks(hold)
                    held?.let { begin(it, 0, false); it.recycle() }
                    held = null
                    if (mode == Mode.DRAW) send(1, e, 0) else if (mode == Mode.TOOL) s.gesture.move(e.x, e.y, s)
                }
            }
            Mode.DRAW -> if (i >= 0) { if (isPen(e, i)) penActiveAt = e.eventTime; send(1, e, i) }
            Mode.TOOL -> if (i >= 0) { if (isPen(e, i)) penActiveAt = e.eventTime; s.gesture.move(e.getX(i), e.getY(i), s); requestRender() }
            Mode.PICK -> if (i >= 0) s.pickAt(e.getX(i), e.getY(i), true)
            Mode.NAV -> nav(e)
            else -> {}
        }
    }

    private fun finish(e: MotionEvent, i: Int) {
        main.removeCallbacks(hold)
        if (isPen(e, i)) penActiveAt = e.eventTime
        when (mode) {
            Mode.WAIT -> { held?.let { begin(it, 0, false); it.recycle() }; held = null; if (mode == Mode.DRAW) send(2, e, i) else if (mode == Mode.TOOL) s.gesture.up(e.getX(i), e.getY(i), s) }
            Mode.DRAW -> send(2, e, i)
            Mode.TOOL -> { s.gesture.up(e.getX(i), e.getY(i), s); requestRender() }
            Mode.PICK -> s.pickDone()
            Mode.NAV -> {
                if (!moved && e.eventTime - downAt < 320 && s.prefs.tapUndo) { if (maxFingers == 2) s.undo() else if (maxFingers == 3) s.redo() }
                s.view.snapRotation()
                requestRender()
            }
            else -> {}
        }
        mode = Mode.NONE
        pointer = -1
    }

    private fun startNav(e: MotionEvent) { mode = Mode.NAV; turned = false; measure(e, -1); val (x, y) = s.view.toCanvas(navX, navY); ax = x; ay = y; turnStart = navAngle }
    private fun reanchor(e: MotionEvent, gone: Int) { measure(e, gone); val (x, y) = s.view.toCanvas(navX, navY); ax = x; ay = y; turned = false; turnStart = navAngle }

    private fun measure(e: MotionEvent, skip: Int) {
        var n = 0; var sx = 0f; var sy = 0f; var a = -1; var b = -1
        for (k in 0 until e.pointerCount) if (k != skip) { sx += e.getX(k); sy += e.getY(k); n++; if (a < 0) a = k else if (b < 0) b = k }
        if (n == 0) return
        navX = sx / n; navY = sy / n
        if (b >= 0) { navDist = hypot(e.getX(b) - e.getX(a), e.getY(b) - e.getY(a)); navAngle = atan2(e.getY(b) - e.getY(a), e.getX(b) - e.getX(a)) } else navDist = 0f
    }

    private fun nav(e: MotionEvent) {
        val v = s.view
        val px = navX; val py = navY; val pd = navDist; val pa = navAngle
        measure(e, -1)
        if (hypot(navX - downX, navY - downY) > slop && maxFingers < 2 || pd > 0 && kotlin.math.abs(navDist - pd) > 4 || hypot(navX - px, navY - py) > 5) moved = true
        if (e.pointerCount == 1 && s.tool == Tool.HAND && s.handMode != HandMode.PAN && !s.spaceDown) {
            if (s.handMode == HandMode.ZOOM) v.zoomAt(downX, downY, 1.008f.pow(py - navY))
            else v.rotateBy(atan2(navY - v.height / 2f, navX - v.width / 2f) - atan2(py - v.height / 2f, px - v.width / 2f))
            requestRender()
            return
        }
        if (pd > 0 && navDist > 0) {
            v.setZoom(v.scale * navDist / pd)
            var d = navAngle - pa
            while (d > PI) d -= (2 * PI).toFloat()
            while (d < -PI) d += (2 * PI).toFloat()
            // small wobble while pinching should not tilt the page
            var total = navAngle - turnStart
            while (total > PI) total -= (2 * PI).toFloat()
            while (total < -PI) total += (2 * PI).toFloat()
            if (turned) v.rotateBy(d) else if (kotlin.math.abs(total) > 0.14f) turned = true
        }
        v.anchor(ax, ay, navX, navY)
        requestRender()
    }

    private val hideOutline = Runnable { s.hover = null }
    override fun onHoverEvent(e: MotionEvent): Boolean {
        main.removeCallbacks(hideOutline)
        s.hover = if (e.actionMasked == MotionEvent.ACTION_HOVER_EXIT) null else e.x to e.y
        if (isPen(e, 0)) penActiveAt = e.eventTime
        return true
    }
    override fun onGenericMotionEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_SCROLL) { s.view.zoomAt(e.x, e.y, 1.15f.pow(e.getAxisValue(MotionEvent.AXIS_VSCROLL))); requestRender(); return true }
        return super.onGenericMotionEvent(e)
    }
}

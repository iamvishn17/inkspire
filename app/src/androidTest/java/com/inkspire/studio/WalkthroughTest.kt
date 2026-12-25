package com.inkspire.studio

import android.content.Intent
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import java.io.File
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Uses the real app the way an artist would, and keeps screenshots of each step. */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class WalkthroughTest {
    private val ins = InstrumentationRegistry.getInstrumentation()
    private val d = UiDevice.getInstance(ins)
    private val pkg = "com.inkspire.studio"
    private val shots = File(ins.targetContext.getExternalFilesDir(null), "shots").apply { mkdirs() }

    private fun shot(n: String) { SystemClock.sleep(900); d.takeScreenshot(File(shots, "$n.png")) }
    private fun desc(t: String, wait: Long = 8000) = (d.wait(Until.findObject(By.desc(t)), wait) ?: throw AssertionError("No control: $t; ${visible()}")).let { d.findObject(By.desc(t)).click(); SystemClock.sleep(250) }
    private fun visible() = "front ${d.currentPackageName}; " + d.findObjects(By.clickable(true)).take(200).joinToString { it.contentDescription ?: it.text ?: it.children.firstOrNull()?.text ?: "?" }
    /** Polls with a fresh accessibility tree each time; UiAutomator otherwise caches old labels. */
    private fun find(by: androidx.test.uiautomator.BySelector, what: String, wait: Long = 10000): androidx.test.uiautomator.UiObject2 {
        val end = SystemClock.uptimeMillis() + wait
        var n = 0
        while (true) {
            d.findObject(by)?.let { if (n > 8) log("slow to appear: $what, $n polls"); return it }
            if (SystemClock.uptimeMillis() > end) throw AssertionError("Missing $what; mask=${state().layers.map { it.hasMask }} ${visible()}")
            n++
            SystemClock.sleep(250)
            if (android.os.Build.VERSION.SDK_INT >= 34) ins.uiAutomation.clearCache()
        }
    }
    private fun desc(t: String) { find(By.desc(t), "control $t").click(); SystemClock.sleep(250) }
    private fun text(t: String) { find(By.text(t), "text $t").click(); SystemClock.sleep(250) }
    private fun state() = DocState.parse(String(NativeEngine.state(), Charsets.UTF_8))
    private fun log(m: String) = android.util.Log.i("InkTest", m)
    /** The emulator draws in software, so give strokes time to land before counting them. */
    private fun expectUndo(n: Int) { val end = SystemClock.uptimeMillis() + 15000; while (state().undo.size != n && SystemClock.uptimeMillis() < end) SystemClock.sleep(150); assertEquals("undo steps ${state().undo}", n, state().undo.size) }
    private val phone get() = d.displayWidth / ins.targetContext.resources.displayMetrics.density < 840
    /** Every named control must be on screen, and nothing docked may sit on the canvas. */
    private fun checkLayout(where: String) {
        val r = canvas(); val w = d.displayWidth; val h = d.displayHeight
        log("$where screen ${w}x$h canvas $r")
        val bad = ArrayList<String>()
        val must = if (phone) listOf("Quick wheel", "Undo", "Redo", "Save", "Menu", "Tools", "Tool settings", "Eraser", "Drawing colour", "Layers")
            else Tool.entries.map { it.label } + listOf("Quick wheel", "Undo", "Redo", "Save", "Settings", "Swap colours", "Drawing colour", "New layer", "Delete layer", "Add mask", "Fit to screen", "Symmetry")
        val min = (24 * ins.targetContext.resources.displayMetrics.density).toInt() - 2
        for (n in must) {
            val b = d.findObjects(By.desc(n)).map { it.visibleBounds }.maxByOrNull { it.width() * it.height() }
            log("$where control '$n' $b")
            if (b == null || b.width() < min || b.height() < min || b.right > w || b.bottom > h) bad += "$n $b"
        }
        assertTrue("clipped or tiny controls: $bad", bad.isEmpty())
        if (!phone) for (n in listOf("Colour wheel", "Pen", "New layer")) {
            val b = d.findObject(By.desc(n))?.visibleBounds; assertNotNull("$n missing", b); b!!.inset(12, 12)   // reported bounds include Android's invisible touch padding
            assertTrue("$n overlaps the canvas", !android.graphics.Rect.intersects(b, r)) }
    }
    private fun settle(ms: Long = 700) { SystemClock.sleep(ms); d.waitForIdle() }

    @Before fun launch() {
        val c = ins.targetContext
        c.startActivity(c.packageManager.getLaunchIntentForPackage(pkg)!!.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        d.wait(Until.hasObject(By.pkg(pkg)), 30000)
        d.wait(Until.hasObject(By.text("New canvas")), 30000)
    }

    private fun event(action: Int, t0: Long, x: Float, y: Float, pr: Float, tool: Int) {
        val p = MotionEvent.PointerProperties().apply { id = 0; toolType = tool }
        val q = MotionEvent.PointerCoords().apply { this.x = x; this.y = y; pressure = pr; size = 1f }
        val e = MotionEvent.obtain(t0, SystemClock.uptimeMillis(), action, 1, arrayOf(p), arrayOf(q), 0, 0, 1f, 1f, 0, 0, if (tool == MotionEvent.TOOL_TYPE_STYLUS) InputDevice.SOURCE_STYLUS or InputDevice.SOURCE_TOUCHSCREEN else InputDevice.SOURCE_TOUCHSCREEN, 0)
        ins.uiAutomation.injectInputEvent(e, true)
        e.recycle()
    }
    private fun stroke(n: Int = 40, tool: Int = MotionEvent.TOOL_TYPE_STYLUS, f: (Float) -> Triple<Float, Float, Float>) {
        val t = SystemClock.uptimeMillis()
        f(0f).let { event(MotionEvent.ACTION_DOWN, t, it.first, it.second, it.third, tool) }
        for (i in 1..n) { SystemClock.sleep(5); f(i.toFloat() / n).let { event(MotionEvent.ACTION_MOVE, t, it.first, it.second, it.third, tool) } }
        f(1f).let { event(MotionEvent.ACTION_UP, t, it.first, it.second, 0f, tool) }
        settle(300)
    }
    private fun canvas(): android.graphics.Rect = d.wait(Until.findObject(By.desc("Canvas")), 5000).visibleBounds
    private fun wave(y: Float) = canvas().let { r -> stroke { t -> Triple(r.left + r.width() * (0.2f + 0.6f * t), r.top + r.height() * (y + 0.06f * sin(t * 9)), 0.1f + 0.85f * sin(t * PI.toFloat())) } }


    @Test fun a_wholeSession() { if (phone) return; drawAndEdit(); menusAndPanels(); quickWheel(); scaling(); undoLimit(); keepAndReopen() }

    private fun drawAndEdit() {
        shot("01-home-empty")
        text("New canvas"); shot("02-new-canvas"); text("Illustration"); text("Create")
        assertNotNull(d.wait(Until.findObject(By.desc("Canvas")), 8000)); settle(1500)
        assertEquals(3508, state().w)
        shot("03-workspace")
        wave(0.25f)
        expectUndo(1); checkLayout("workspace")
        desc("Paint"); text("Oil paint"); wave(0.4f)
        desc("Watercolour"); wave(0.55f)
        desc("Airbrush"); wave(0.7f)
        desc("Pencil"); wave(0.82f)
        expectUndo(5)
        shot("04-strokes")
        // the old app crashed when drawing on a tile that undo had just restored
        repeat(5) { desc("Undo") }; assertTrue(!state().canUndo); repeat(5) { desc("Redo") }; wave(0.4f); repeat(2) { desc("Undo") }; wave(0.4f)
        desc("New layer"); assertEquals(2, state().layers.size)
        desc("Shapes"); desc("Ellipse"); val r = canvas()
        stroke { t -> Triple(r.left + r.width() * (0.35f + 0.25f * t), r.top + r.height() * (0.3f + 0.35f * t), 0.7f) }
        desc("Fill"); stroke(1) { Triple(r.left + r.width() * 0.47f, r.top + r.height() * 0.47f, 0.5f) }; settle(1500)
        shot("05-layer-shape-fill")
        desc("Transform"); settle(1200); shot("06-transform")
        stroke { t -> Triple(r.left + r.width() * (0.47f + 0.12f * t), r.top + r.height() * (0.47f + 0.05f * t), 0.7f) }
        desc("Apply transform"); settle(1200)
        desc("Selection"); desc("Lasso")
        stroke { t -> val a = t * 6.1f; Triple(r.exactCenterX() + cos(a) * r.width() * 0.2f, r.exactCenterY() + sin(a) * r.height() * 0.25f, 0.6f) }
        assertTrue(state().hasSelection); shot("07-selection")
        desc("Deselect")
    }

    private fun goHome() { desc("Quick wheel"); text("Home") }

    /** Holds the corner button and flicks towards a slice, without a pause. */
    private fun flick(degrees: Float, reach: Float, lift: Boolean = true) {
        val b = d.findObject(By.desc("Quick wheel")).visibleBounds; val dp = ins.targetContext.resources.displayMetrics.density; val a = degrees * PI.toFloat() / 180
        stroke(12, MotionEvent.TOOL_TYPE_FINGER) { t -> Triple(b.exactCenterX() + cos(a) * reach * dp * t, b.exactCenterY() + sin(a) * reach * dp * t, 0.5f) }
        settle(400)
    }
    private fun quickWheel() {
        val group = { ins.targetContext.getSharedPreferences("studio", 0).getString("wheel", null) }
        // six slices of about 16 degrees: 2nd is Pencil, 4th is Eraser
        flick(20f, 160f); find(By.text("HB pencil"), "pencil brushes after a short flick")
        flick(53f, 260f); find(By.text("Hard eraser"), "eraser brushes after a flick past the rim")
        flick(4f, 200f); find(By.text("G-pen"), "pen brushes")
        flick(45f, 15f); assertTrue("a hold without a direction changes nothing", d.findObject(By.text("G-pen")) != null)
        d.pressBack(); settle(300)
        desc("Quick wheel"); shot("22-wheel"); text("Customise"); shot("23-wheel-editor"); text("Commands"); text("Swap colours"); text("Done")
        assertTrue("custom slice was stored", group()!!.startsWith("swap"))
        desc("Quick wheel"); text("Customise"); text("Reset"); text("Done")
    }
    private fun undoLimit() { repeat(9) { wave(0.3f + it * 0.04f) }; val end = SystemClock.uptimeMillis() + 15000; SystemClock.sleep(1500); while (state().undo.size > 7 && SystemClock.uptimeMillis() < end) SystemClock.sleep(200); assertEquals(7, state().undo.size) }
    private fun scaling() { desc("Settings"); text("80%"); settle(800); text("Done"); checkLayout("80 percent"); shot("24-scale-80"); desc("Settings"); text("115%"); settle(800); shot("25-scale-115"); text("100%"); text("Done"); settle(500) }

    private fun menusAndPanels() {
        assertNotNull(d.wait(Until.findObject(By.desc("Canvas")), 8000))
        listOf("File", "Layer", "Filter").forEach { text(it); shot("08-menu-$it"); d.pressBack(); settle(300) }
        text("Filter"); text("Gaussian blur…"); settle(1500); shot("09-filter"); text("Apply"); settle()
        desc("Pen"); text("Edit brush"); settle(1200); shot("10-brush-editor"); text("Done")
        text("Sliders"); shot("11-colour-sliders"); text("Wheel")
        text("Navigator"); shot("12-navigator"); text("History"); shot("13-history"); text("Colour")
        desc("Add mask"); settle(); assertTrue(state().layers.any { it.hasMask }); desc("Edit mask")
        desc("New correction layer"); text("Hue / saturation / luminosity"); settle(900); shot("14-correction")
        desc("Symmetry"); text("Kaleidoscope"); desc("New layer"); desc("Pen"); wave(0.3f); shot("15-symmetry")
        desc("Symmetry"); text("Symmetry off")
        desc("Settings"); shot("16-settings"); text("Light"); settle(); text("Done"); shot("17-light"); desc("Settings"); text("Dark"); text("Done")
    }

    private fun keepAndReopen() {
        val before = state()
        goHome(); shot("18-leave"); text("Keep in library"); settle(4000); shot("19-home")
        d.wait(Until.findObject(By.desc("Open Untitled")), 8000).click()
        assertNotNull(d.wait(Until.findObject(By.desc("Canvas")), 15000)); settle(2500)
        val after = state()
        assertEquals(before.layers.map { it.name }, after.layers.map { it.name })
        assertEquals(before.w, after.w)
        shot("20-reopened")
        goHome(); settle(3000)
    }

    @Test fun d_hugeCanvas() {
        if (phone) return
        text("New canvas"); text("Poster"); text("Create"); assertNotNull(d.wait(Until.findObject(By.desc("Canvas")), 8000)); settle(2000)
        assertEquals(8000, state().w)
        repeat(6) { i -> desc("New layer"); desc("Watercolour"); wave(0.2f + i * 0.1f); desc("Paint"); wave(0.25f + i * 0.1f) }
        assertEquals("every layer was created", 7, state().layers.size)
        repeat(4) { desc("Undo") }; repeat(4) { desc("Redo") }
        val t = SystemClock.uptimeMillis(); wave(0.5f); log("stroke on 64 MP: ${SystemClock.uptimeMillis() - t} ms, stats ${String(NativeEngine.stats())}")
        shot("21-huge")
        File(shots, "stats.txt").writeText(String(NativeEngine.stats()))
        goHome(); text("Discard drawing"); settle(2000)
    }

    @Test fun e_phone() {
        if (!phone) return
        text("New canvas"); text("Square"); text("Create"); assertNotNull(d.wait(Until.findObject(By.desc("Canvas")), 8000)); settle(2000)
        wave(0.5f); expectUndo(1); checkLayout("phone")
        desc("Tools"); desc("Paint"); desc("Tool settings"); text("Oil paint"); desc("Tool settings"); wave(0.55f); expectUndo(2)
        desc("Layers"); desc("New layer"); settle(); assertEquals(2, state().layers.size); checkLayout("phone layers"); desc("Layers")
        desc("Menu"); text("Edit"); assertNotNull(d.wait(Until.findObject(By.text("Copy merged")), 3000)); d.pressBack()
        shot("30-phone")
    }
}

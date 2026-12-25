package com.inkspire.studio

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Same order as BrushParam in brush.h. */
enum class BP {
    KIND, SIZE, OPACITY, FLOW, HARDNESS, SPACING, ROUNDNESS, ANGLE, ANGLE_MODE, TIP, GRAIN, GRAIN_STRENGTH, GRAIN_SCALE, GRAIN_MODE,
    SIZE_MIN, SIZE_CURVE, OPACITY_MIN, FLOW_MIN, TILT_SIZE, TILT_OPACITY, VELOCITY_SIZE, JITTER_SIZE, JITTER_ANGLE, JITTER_FLOW,
    SCATTER, COUNT, JITTER_HUE, JITTER_SAT, JITTER_VAL, JITTER_SUB, MIX, STRETCH, WET_EDGE, BLEND, STABILIZER, TAPER_IN, TAPER_OUT,
    MAX_MODE, AA, STRENGTH, AIRBRUSH, TARGET, FRAY, STREAK, POOL, UNEVEN
}

class Brush(val id: String, val name: String, val group: String, val p: FloatArray, val custom: Boolean = false) {
    operator fun get(k: BP) = p[k.ordinal]
    fun with(k: BP, v: Float) = Brush(id, name, group, p.copyOf().also { it[k.ordinal] = v }, custom)
    fun renamed(newId: String, n: String, g: String = group) = Brush(newId, n, g, p.copyOf(), true)
    /** Smudge, blur and liquify move pixels around, so colour and opacity do not apply. */
    val movesPixels get() = this[BP.KIND] >= 2f
}

class BrushGroup(val name: String, val icon: String)

val TIP_NAMES = listOf("Round", "Flat", "Bristle", "Charcoal", "Splatter", "Chalk", "Dry streaks", "Leaf", "Sparkle", "Cloud", "Grass", "Spray", "Blot", "Sponge")
val GRAIN_NAMES = listOf("None", "Drawing paper", "Canvas", "Watercolour paper", "Rough paper", "Noise", "Laid paper", "Dots", "Pencil tooth")

/** Built-in brushes, the changes made to them, and brushes the artist created. */
class BrushLibrary(private val context: Context) {
    val groups = mutableListOf<BrushGroup>()
    private val factory = LinkedHashMap<String, Brush>()
    private val live = mutableStateMapOf<String, Brush>()
    private val order = mutableStateListOf<String>()
    var version by mutableIntStateOf(0); private set
    private val file = File(context.filesDir, "brushes.json")
    private val tipDir = File(context.filesDir, "tips").apply { mkdirs() }

    init {
        val root = JSONObject(context.assets.open("brushes.json").bufferedReader().readText())
        val keys = root.getJSONArray("keys").let { a -> List(a.length()) { a.getString(it) } }
        check(keys.size == BP.entries.size) { "brushes.json does not match BP" }
        val defaults = root.getJSONObject("defaults")
        val gs = root.getJSONArray("groups")
        for (i in 0 until gs.length()) {
            val g = gs.getJSONObject(i)
            val name = g.getString("name")
            groups += BrushGroup(name, g.getString("icon"))
            val bs = g.getJSONArray("brushes")
            for (j in 0 until bs.length()) {
                val b = bs.getJSONObject(j)
                val p = b.getJSONObject("p")
                val v = FloatArray(keys.size) { k -> (if (p.has(keys[k])) p.getDouble(keys[k]) else defaults.getDouble(keys[k])).toFloat() }
                val n = b.getString("name")
                factory["$name/$n"] = Brush("$name/$n", n, name, v)
            }
        }
        live.putAll(factory)
        order.addAll(factory.keys)
        runCatching { load() }
    }

    private fun load() {
        tipDir.listFiles()?.forEach { f -> f.nameWithoutExtension.toIntOrNull()?.let { NativeEngine.setCustomTip(it, f.readBytes()) } }
        if (!file.exists()) return
        val o = JSONObject(file.readText())
        val a = o.getJSONArray("brushes")
        for (i in 0 until a.length()) {
            val b = a.getJSONObject(i)
            val v = b.getJSONArray("p")
            val p = FloatArray(BP.entries.size) { if (it < v.length()) v.getDouble(it).toFloat() else 0f }
            val id = b.getString("id")
            val saved = Brush(id, b.getString("name"), b.getString("group"), p, b.optBoolean("custom"))
            // Tweaks made to the first alpha's brushes would hide the rebuilt ones: keep only the size.
            val old = o.optInt("v", 1) < 2 && !saved.custom
            if (old && factory[id] == null) continue
            live[id] = if (old) factory.getValue(id).with(BP.SIZE, saved[BP.SIZE]) else saved
            if (id !in order) order.add(id)
        }
    }

    fun save() {
        val a = JSONArray()
        for (id in order) {
            val b = live[id] ?: continue
            if (!b.custom && factory[id]?.p?.contentEquals(b.p) == true) continue
            a.put(JSONObject().put("id", b.id).put("name", b.name).put("group", b.group).put("custom", b.custom)
                .put("p", JSONArray().also { p -> b.p.forEach { p.put(it.toDouble()) } }))
        }
        val tmp = File(file.path + ".tmp")
        tmp.writeText(JSONObject().put("v", 2).put("brushes", a).toString())
        tmp.renameTo(file)
    }

    fun list(group: String) = order.mapNotNull { live[it] }.filter { it.group == group }
    operator fun get(id: String) = live[id]
    fun first(group: String) = list(group).first()
    fun update(b: Brush) { live[b.id] = b; version++ }
    fun reset(id: String) { factory[id]?.let { live[id] = it; version++ } }
    fun isChanged(id: String) = factory[id]?.let { !it.p.contentEquals(live[id]?.p) } ?: false
    fun duplicate(b: Brush, name: String): Brush {
        val c = b.renamed("user/${System.currentTimeMillis()}", name)
        live[c.id] = c
        order.add(order.indexOf(b.id) + 1, c.id)
        version++
        save()
        return c
    }
    fun delete(id: String) { if (live[id]?.custom == true) { live.remove(id); order.remove(id); version++; save() } }

    /** Turns an image into a brush tip: dark areas paint, light areas do not. */
    fun addTip(src: Bitmap): Int {
        val n = 256
        val s = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888)
        val k = minOf(n.toFloat() / src.width, n.toFloat() / src.height)
        val m = android.graphics.Matrix().apply { setScale(k, k); postTranslate((n - src.width * k) / 2, (n - src.height * k) / 2) }
        android.graphics.Canvas(s).drawBitmap(src, m, android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG))
        val px = IntArray(n * n)
        s.getPixels(px, 0, n, 0, 0, n, n)
        val out = ByteArray(n * n) { i ->
            val c = px[i]
            val y = ((c shr 16 and 255) * 77 + (c shr 8 and 255) * 151 + (c and 255) * 28) shr 8
            ((c ushr 24) * (255 - y) / 255).toByte()
        }
        val id = (tipDir.listFiles()?.mapNotNull { it.nameWithoutExtension.toIntOrNull() }?.maxOrNull() ?: 99) + 1
        File(tipDir, "$id.tip").writeBytes(out)
        NativeEngine.setCustomTip(id, out)
        return id
    }
    fun customTips(): List<Int> = tipDir.listFiles()?.mapNotNull { it.nameWithoutExtension.toIntOrNull() }?.sorted() ?: emptyList()
}

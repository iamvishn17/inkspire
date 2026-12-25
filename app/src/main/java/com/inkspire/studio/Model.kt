package com.inkspire.studio

import org.json.JSONObject

data class LayerInfo(
    val id: Int, val parent: Int, val type: Int, val name: String, val visible: Boolean, val locked: Boolean, val alphaLock: Boolean,
    val clip: Boolean, val reference: Boolean, val draft: Boolean, val expanded: Boolean, val opacity: Float, val blend: Int,
    val tintOn: Boolean, val tint: Int, val label: Int, val hasMask: Boolean, val maskOn: Boolean, val adjust: Int,
    val adjustParams: List<Float>, val signature: Long, val depth: Int
) {
    val isGroup get() = type == 1
    val isAdjust get() = type == 2
}

data class DocState(
    val w: Int = 0, val h: Int = 0, val dpi: Int = 300, val paper: Int = -1, val paperOn: Boolean = true, val active: Int = 0,
    val editMask: Boolean = false, val hasSelection: Boolean = false, val canUndo: Boolean = false, val canRedo: Boolean = false,
    val revision: Long = 0, val undo: List<String> = emptyList(), val redo: List<String> = emptyList(),
    val layers: List<LayerInfo> = emptyList()          // bottom to top
) {
    val activeLayer get() = layers.firstOrNull { it.id == active }

    companion object {
        fun parse(json: String): DocState {
            val o = JSONObject(json)
            fun names(k: String) = o.getJSONArray(k).let { a -> List(a.length()) { a.getString(it) } }
            val a = o.getJSONArray("layers")
            val parents = HashMap<Int, Int>()
            for (i in 0 until a.length()) a.getJSONObject(i).let { parents[it.getInt("id")] = it.getInt("parent") }
            fun depth(id: Int): Int { var d = 0; var p = parents[id] ?: 0; while (p != 0 && d < 32) { d++; p = parents[p] ?: 0 }; return d }
            val layers = List(a.length()) { i ->
                val l = a.getJSONObject(i)
                val p = l.getJSONArray("adjP")
                LayerInfo(l.getInt("id"), l.getInt("parent"), l.getInt("type"), l.getString("name"), l.getBoolean("visible"), l.getBoolean("locked"),
                    l.getBoolean("alphaLock"), l.getBoolean("clip"), l.getBoolean("reference"), l.getBoolean("draft"), l.getBoolean("expanded"),
                    l.getDouble("opacity").toFloat(), l.getInt("blend"), l.getBoolean("tintOn"), l.getLong("tint").toInt(), l.getInt("label"),
                    l.getBoolean("hasMask"), l.getBoolean("maskOn"), l.getInt("adj"), List(8) { p.getDouble(it).toFloat() }, l.getLong("sig"), depth(l.getInt("id")))
            }
            return DocState(o.getInt("w"), o.getInt("h"), o.getInt("dpi"), o.getLong("paper").toInt(), o.getBoolean("paperOn"), o.getInt("active"),
                o.getBoolean("editMask"), o.getBoolean("hasSel"), o.getBoolean("canUndo"), o.getBoolean("canRedo"), o.getLong("rev"),
                names("undo"), names("redo"), layers)
        }
    }
}

val BLEND_NAMES = listOf(
    "Normal", "Darken", "Multiply", "Colour burn", "Linear burn", "Subtract", "Darker colour", "Lighten", "Screen", "Colour dodge",
    "Glow dodge", "Add", "Add (glow)", "Lighter colour", "Overlay", "Soft light", "Hard light", "Vivid light", "Linear light",
    "Pin light", "Hard mix", "Difference", "Exclusion", "Divide", "Hue", "Saturation", "Colour", "Brightness", "Pass through"
)
/** Positions after which the blend list shows a divider. */
val BLEND_BREAKS = setOf(0, 6, 13, 20, 23, 27)
const val PASS_THROUGH = 28

val ADJUST_NAMES = listOf("None", "Brightness / contrast", "Hue / saturation / luminosity", "Levels", "Tone curve", "Colour balance",
    "Posterise", "Invert", "Threshold", "Gradient map")

/** One slider of a filter or correction. */
class Knob(val name: String, val min: Float, val max: Float, val default: Float, val unit: String = "", val percent: Boolean = false)

fun adjustKnobs(type: Int): List<Knob> = when (type) {
    1 -> listOf(Knob("Brightness", -1f, 1f, 0f, percent = true), Knob("Contrast", -1f, 1f, 0f, percent = true))
    2 -> listOf(Knob("Hue", -0.5f, 0.5f, 0f, "°"), Knob("Saturation", -1f, 1f, 0f, percent = true), Knob("Luminosity", -1f, 1f, 0f, percent = true))
    3 -> listOf(Knob("Black point", 0f, 1f, 0f, percent = true), Knob("Midtones", 0.1f, 4f, 1f), Knob("White point", 0f, 1f, 1f, percent = true),
        Knob("Output black", 0f, 1f, 0f, percent = true), Knob("Output white", 0f, 1f, 1f, percent = true))
    4 -> listOf("Shadows", "Dark tones", "Midtones", "Light tones", "Highlights").mapIndexed { i, n -> Knob(n, 0f, 1f, i / 4f, percent = true) }
    5 -> listOf(Knob("Cyan – red", -1f, 1f, 0f, percent = true), Knob("Magenta – green", -1f, 1f, 0f, percent = true), Knob("Yellow – blue", -1f, 1f, 0f, percent = true))
    6 -> listOf(Knob("Levels", 2f, 20f, 4f))
    8 -> listOf(Knob("Threshold", 0f, 1f, 0.5f, percent = true))
    else -> emptyList()
}

/** Engine filter number, plus fixed leading parameters for the colour corrections. */
class Filter(val name: String, val kind: Int, val knobs: List<Knob>, val adjust: Int = 0)

val BLUR_FILTERS = listOf(
    Filter("Gaussian blur", 0, listOf(Knob("Radius", 0f, 250f, 12f, "px"))),
    Filter("Motion blur", 1, listOf(Knob("Distance", 1f, 300f, 40f, "px"), Knob("Angle", -180f, 180f, 0f, "°"))),
    Filter("Sharpen", 2, listOf(Knob("Amount", 0f, 4f, 1f), Knob("Radius", 0.8f, 20f, 2f, "px")))
)
val EFFECT_FILTERS = listOf(
    Filter("Glow", 8, listOf(Knob("Radius", 1f, 250f, 40f, "px"), Knob("Strength", 0f, 1f, 0.6f, percent = true))),
    Filter("Outline", 9, listOf(Knob("Width", 1f, 80f, 6f, "px"))),
    Filter("Chromatic aberration", 7, listOf(Knob("Shift", 0f, 60f, 4f, "px"), Knob("Angle", -180f, 180f, 0f, "°"))),
    Filter("Noise", 3, listOf(Knob("Amount", 0f, 1f, 0.15f, percent = true), Knob("One colour", 0f, 1f, 1f))),
    Filter("Mosaic", 4, listOf(Knob("Block size", 2f, 200f, 16f, "px"))),
    Filter("Extract line art", 5, listOf(Knob("Remove paper", 0f, 0.6f, 0.08f, percent = true), Knob("Strengthen lines", 0f, 0.6f, 0.1f, percent = true)))
)
val COLOR_FILTERS = listOf(1, 2, 3, 4, 5, 6, 7, 8).map { Filter(ADJUST_NAMES[it], 6, adjustKnobs(it), it) }

enum class Tool(val label: String, val icon: String, val group: String? = null, val key: Char? = null) {
    HAND("Hand", "hand", key = 'H'),
    MOVE("Transform", "move", key = 'V'),
    SELECT("Selection", "select", key = 'M'),
    WAND("Auto select", "wand", key = 'W'),
    PICKER("Eyedropper", "picker", key = 'I'),
    PEN("Pen", "pen", "Pen", 'P'),
    PENCIL("Pencil", "pencil", "Pencil", 'N'),
    PAINT("Paint", "brush", "Paint", 'B'),
    WATER("Watercolour", "drop", "Watercolour"),
    AIR("Airbrush", "spray", "Airbrush", 'A'),
    MARKER("Marker", "marker", "Marker"),
    EFFECT("Effects", "sparkle", "Effects"),
    BLEND("Blend", "blend", "Blend", 'J'),
    LIQUIFY("Liquify", "liquify", "Liquify", 'L'),
    ERASER("Eraser", "eraser", "Eraser", 'E'),
    FILL("Fill", "bucket", key = 'G'),
    GRADIENT("Gradient", "gradient", key = 'D'),
    SHAPE("Shapes", "shape", key = 'U'),
    TEXT("Text", "text", key = 'T');
    val isBrush get() = group != null
}

enum class SelectMode(val label: String, val icon: String) { RECT("Rectangle", "select"), ELLIPSE("Ellipse", "ellipse"), LASSO("Lasso", "lasso"), POLYGON("Polygon", "polygon"), PEN("Selection pen", "pen"), ERASE("Selection eraser", "eraser") }
enum class ShapeKind(val label: String, val icon: String) { LINE("Line", "line"), RECT("Rectangle", "rect"), ELLIPSE("Ellipse", "ellipse"), POLYGON("Polygon", "polygon"), STAR("Star", "star") }
enum class ShapeFill(val label: String) { STROKE("Outline"), FILL("Filled"), BOTH("Both") }
enum class FillKind(val label: String, val icon: String) { BUCKET("Bucket", "bucket"), LASSO("Lasso fill", "lasso") }
enum class HandMode(val label: String, val icon: String) { PAN("Pan", "hand"), ROTATE("Rotate view", "rotate"), ZOOM("Zoom", "zoom") }

package com.inkspire.studio

import android.content.Context
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import kotlin.reflect.KProperty

const val DEFAULT_WHEEL = "tool:PEN\ntool:PENCIL\ntool:PAINT\ntool:ERASER\ntool:PICKER\ntool:MOVE"

/** Settings that survive restarts. Each one is Compose state backed by SharedPreferences. */
class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("studio", Context.MODE_PRIVATE)

    inner class Pref<T>(private val key: String, private val default: T) {
        @Suppress("UNCHECKED_CAST")
        private val state: MutableState<T> = mutableStateOf((sp.all[key] ?: default) as T)
        operator fun getValue(o: Any?, p: KProperty<*>): T = state.value
        operator fun setValue(o: Any?, p: KProperty<*>, v: T) {
            state.value = v
            sp.edit().apply {
                when (v) { is Boolean -> putBoolean(key, v); is Int -> putInt(key, v); is Float -> putFloat(key, v); else -> putString(key, v.toString()) }
            }.apply()
        }
    }

    var theme by Pref("theme", 0)                         // 0 dark, 1 grey, 2 light
    var fingerDraws by Pref("fingerDraws", true)          // until a stylus is seen
    var stylusSeen by Pref("stylusSeen", false)
    var tapUndo by Pref("tapUndo", true)
    var holdPicks by Pref("holdPicks", true)
    var leftHanded by Pref("leftHanded", false)
    var pressureCurve by Pref("pressureCurve", 1f)        // below 1 is softer, above 1 firmer
    var stylusButton by Pref("stylusButton", 0)           // 0 eyedropper, 1 eraser, 2 pan
    var autosaveDelay by Pref("autosaveDelay", 5)         // minutes a new drawing stays unsaved
    var showCursor by Pref("showCursor", true)
    var pixelGrid by Pref("pixelGrid", true)
    var gridSize by Pref("gridSize", 0)
    var leftDock by Pref("leftDock", true)
    var rightDock by Pref("rightDock", true)
    var recentColors by Pref("recentColors", "")
    var swatches by Pref("swatches", "")
    var color1 by Pref("color1", 0xFF1B1B1F.toInt())
    var color2 by Pref("color2", -1)
    var toolBrushes by Pref("toolBrushes", "")
    var uiScale by Pref("uiScale", 1f)
    var undoSteps by Pref("undoSteps", 7)
    var wheel by Pref("wheel", DEFAULT_WHEEL)
    var cleanExit by Pref("cleanExit", true)
}

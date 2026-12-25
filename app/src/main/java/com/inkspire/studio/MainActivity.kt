package com.inkspire.studio

import android.app.Application
import android.content.ComponentCallbacks2
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.SystemBarStyle
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import com.inkspire.studio.ui.Home
import com.inkspire.studio.ui.Ink
import com.inkspire.studio.ui.InkTheme
import com.inkspire.studio.ui.Label
import com.inkspire.studio.ui.Workspace
import kotlinx.coroutines.delay

class App : Application() {
    override fun onCreate() { super.onCreate(); Diagnostics.install(this) }
}

class MainActivity : ComponentActivity() {
    private val s: Studio by viewModels()

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        enableEdgeToEdge(SystemBarStyle.dark(0), SystemBarStyle.dark(0))
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (state == null) fromIntent(intent)
        setContent {
            val base = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(base.density * s.prefs.uiScale, base.fontScale)) { InkTheme(s.prefs.theme) {
                Box(Modifier.fillMaxSize().background(Ink.c.shell)) {
                    if (s.isOpen) Workspace(s) else Home(s)
                    s.busy?.let { b ->
                        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.35f)).pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent().changes.forEach { it.consume() } } }, contentAlignment = Alignment.Center) {
                            Row(Modifier.shadow(16.dp, RoundedCornerShape(12.dp)).clip(RoundedCornerShape(12.dp)).background(Ink.c.panel).padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
                                CircularProgressIndicator(Modifier.size(22.dp), color = Ink.c.accent, strokeWidth = 2.5.dp); Spacer(Modifier.width(14.dp)); Label(b)
                            }
                        }
                    }
                    s.message?.let { m ->
                        LaunchedEffect(m) { delay(3200); if (s.message == m) s.message = null }
                        Label(m, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 84.dp, start = 20.dp, end = 20.dp).shadow(12.dp, RoundedCornerShape(10.dp)).clip(RoundedCornerShape(10.dp)).background(Ink.c.raised).padding(horizontal = 18.dp, vertical = 12.dp), lines = 4)
                    }
                }
            } }
        }
    }

    override fun onNewIntent(i: Intent) { super.onNewIntent(i); fromIntent(i) }
    private fun fromIntent(i: Intent?) {
        val u: Uri = i?.takeIf { it.action == Intent.ACTION_VIEW }?.data ?: return
        if (s.hasUnsaved) s.message = "Close the current drawing first" else s.openUri(u)
    }
    override fun onStop() { super.onStop(); s.onBackground() }
    override fun onTrimMemory(level: Int) { super.onTrimMemory(level); if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) s.onLowMemory() }

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        if (s.isOpen && currentFocus is CanvasView && shortcut(e)) return true
        return super.dispatchKeyEvent(e)
    }
    private fun shortcut(e: KeyEvent): Boolean {
        val k = e.keyCode
        if (k == KeyEvent.KEYCODE_SPACE) { s.spaceDown = e.action == KeyEvent.ACTION_DOWN; return true }
        if (e.action != KeyEvent.ACTION_DOWN) return false
        val sh = e.isShiftPressed
        if (e.isCtrlPressed) {
            when (k) {
                KeyEvent.KEYCODE_Z -> if (sh) s.redo() else s.undo()
                KeyEvent.KEYCODE_Y -> s.redo()
                KeyEvent.KEYCODE_S -> if (s.entry?.external == true) s.save() else s.message = "Use File, Save as to pick a place first"
                KeyEvent.KEYCODE_X -> s.layer(Op.COPY, a = 1)
                KeyEvent.KEYCODE_C -> s.layer(Op.COPY, b = if (sh) 1 else 0)
                KeyEvent.KEYCODE_V -> s.layer(Op.PASTE)
                KeyEvent.KEYCODE_A -> s.select(Sel.ALL)
                KeyEvent.KEYCODE_D -> s.deselect()
                KeyEvent.KEYCODE_I -> if (sh) s.select(Sel.INVERT)
                KeyEvent.KEYCODE_T -> s.pickTool(Tool.MOVE)
                KeyEvent.KEYCODE_E -> s.layer(Op.MERGE_DOWN)
                KeyEvent.KEYCODE_J -> s.layer(Op.DUPLICATE)
                KeyEvent.KEYCODE_N -> if (sh) s.addLayer(0)
                KeyEvent.KEYCODE_0 -> { s.view.fit(); s.canvas?.requestRender() }
                KeyEvent.KEYCODE_1 -> { s.view.setZoom(1f); s.canvas?.requestRender() }
                else -> return false
            }
            return true
        }
        when (k) {
            KeyEvent.KEYCODE_LEFT_BRACKET -> s.stepSize(false)
            KeyEvent.KEYCODE_RIGHT_BRACKET -> s.stepSize(true)
            KeyEvent.KEYCODE_X -> s.swapColors()
            KeyEvent.KEYCODE_DEL, KeyEvent.KEYCODE_FORWARD_DEL -> if (e.isAltPressed) s.layer(Op.FILL, s.doc.active, s.color) else s.layer(Op.CLEAR)
            KeyEvent.KEYCODE_TAB -> s.togglePanels()
            KeyEvent.KEYCODE_ENTER -> if (s.transform != null) s.endTransform(true) else return false
            KeyEvent.KEYCODE_ESCAPE -> if (s.transform != null) s.endTransform(false) else s.deselect()
            else -> { val ch = e.unicodeChar.toChar().uppercaseChar(); Tool.entries.firstOrNull { it.key == ch }?.let { s.pickTool(it) } ?: return false }
        }
        return true
    }
}

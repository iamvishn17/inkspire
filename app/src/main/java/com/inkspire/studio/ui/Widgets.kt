package com.inkspire.studio.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import com.inkspire.studio.BLEND_BREAKS
import com.inkspire.studio.BLEND_NAMES
import com.inkspire.studio.Knob
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt

@Composable
fun Label(t: String, modifier: Modifier = Modifier, color: Color = Ink.c.text, style: TextStyle = Ink.body, align: TextAlign? = null, lines: Int = 1) =
    Text(t, modifier, color = color, style = style, maxLines = lines, overflow = TextOverflow.Ellipsis, textAlign = align)

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun IconBtn(icon: String, label: String, modifier: Modifier = Modifier, on: Boolean = false, enabled: Boolean = true, size: Dp = 36.dp, glyph: Dp = 20.dp, onLong: (() -> Unit)? = null, onClick: () -> Unit) {
    val c = Ink.c
    Box(
        modifier.size(size).clip(RoundedCornerShape(7.dp)).background(if (on) c.accent else Color.Transparent)
            .combinedClickable(enabled = enabled, role = Role.Button, onLongClick = onLong, onClick = onClick).semantics { contentDescription = label }.alpha(if (enabled) 1f else 0.32f),
        contentAlignment = Alignment.Center
    ) { Ico(icon, if (on) c.onAccent else c.text, glyph) }
}

@Composable
fun TextBtn(t: String, modifier: Modifier = Modifier, primary: Boolean = false, enabled: Boolean = true, icon: String? = null, onClick: () -> Unit) {
    val c = Ink.c
    Row(
        modifier.heightIn(min = 40.dp).clip(RoundedCornerShape(8.dp)).background(if (primary) c.accent else c.raised).clickable(enabled = enabled, role = Role.Button, onClick = onClick).alpha(if (enabled) 1f else 0.4f).padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically
    ) {
        if (icon != null) { Ico(icon, if (primary) c.onAccent else c.text, 18.dp); Spacer(Modifier.width(8.dp)) }
        Label(t, color = if (primary) c.onAccent else c.text, style = Ink.strong)
    }
}

/** A filled track that responds anywhere, with the value readable on it. Tap the number to type one. */
@Composable
fun InkSlider(label: String, value: Float, min: Float, max: Float, modifier: Modifier = Modifier, unit: String = "", percent: Boolean = false, log: Boolean = false, decimals: Int = 0, onDone: (() -> Unit)? = null, onChange: (Float) -> Unit) {
    val c = Ink.c
    val change by rememberUpdatedState(onChange)
    val done by rememberUpdatedState(onDone)
    var typing by remember { mutableStateOf(false) }
    fun toT(v: Float) = if (log) (ln(v.coerceAtLeast(min) / min) / ln(max / min)) else (v - min) / (max - min)
    fun fromT(t: Float) = if (log) min * exp(t * ln(max / min)) else min + (max - min) * t
    val shown = when { percent -> "${(value * 100).roundToInt()}%"; unit == "°" && max <= 1f -> "${(value * 360).roundToInt()}°"; decimals > 0 || log && value < 10 -> "%.1f".format(value) + unit; else -> "${value.roundToInt()}$unit" }
    val zero = if (min < 0 && max > 0) toT(0f) else 0f
    Box(modifier.fillMaxWidth().height(30.dp).clip(RoundedCornerShape(6.dp)).background(c.field).semantics { contentDescription = "$label $shown" }) {
        Canvas(Modifier.matchParentSize().pointerInput(min, max, log) {
            awaitEachGesture {
                val d = awaitFirstDown()
                d.consume()
                change(fromT((d.position.x / size.width).coerceIn(0f, 1f)))
                drag(d.id) { it.consume(); change(fromT((it.position.x / size.width).coerceIn(0f, 1f))) }
                done?.invoke()
            }
        }) {
            val t = toT(value).coerceIn(0f, 1f)
            val a = minOf(t, zero) * size.width; val b = maxOf(t, zero) * size.width
            drawRect(c.raised, Offset(a, 0f), androidx.compose.ui.geometry.Size(b - a, size.height))
            drawRect(c.accent, Offset((t * size.width - 1.dp.toPx()).coerceIn(0f, size.width - 2.dp.toPx()), 0f), androidx.compose.ui.geometry.Size(2.dp.toPx(), size.height))
        }
        Row(Modifier.matchParentSize().padding(start = 9.dp), verticalAlignment = Alignment.CenterVertically) {
            Label(label, Modifier.weight(1f), c.dim, Ink.small)
            Box(Modifier.fillMaxHeight().clickable { typing = true }.padding(horizontal = 9.dp), contentAlignment = Alignment.CenterEnd) { Label(shown, style = Ink.number) }
        }
    }
    if (typing) NumberDialog(label, if (percent) value * 100 else if (unit == "°" && max <= 1f) value * 360 else value, { typing = false }) { v ->
        change((if (percent) v / 100 else if (unit == "°" && max <= 1f) v / 360 else v).coerceIn(min, max)); done?.invoke()
    }
}

@Composable
fun KnobSlider(k: Knob, v: Float, onDone: (() -> Unit)? = null, onChange: (Float) -> Unit) =
    InkSlider(k.name, v, k.min, k.max, unit = k.unit, percent = k.percent, decimals = if (!k.percent && k.max - k.min < 8) 1 else 0, onDone = onDone, onChange = onChange)

@Composable
fun NumberDialog(title: String, value: Float, onClose: () -> Unit, onSet: (Float) -> Unit) {
    var t by remember { mutableStateOf(if (value == value.roundToInt().toFloat()) value.roundToInt().toString() else "%.1f".format(value)) }
    InkDialog(title, onClose, width = 280.dp, confirm = "Set", onConfirm = { t.replace(',', '.').toFloatOrNull()?.let(onSet); onClose() }) { Field(t, { t = it }, number = true, focus = true) }
}

@Composable
fun Field(value: String, onChange: (String) -> Unit, modifier: Modifier = Modifier, hint: String = "", number: Boolean = false, focus: Boolean = false, singleLine: Boolean = true, onDone: (() -> Unit)? = null) {
    val c = Ink.c
    val fr = remember { FocusRequester() }
    val fm = LocalFocusManager.current
    if (focus) LaunchedEffect(Unit) { runCatching { fr.requestFocus() } }
    BasicTextField(
        value, onChange, modifier.fillMaxWidth().focusRequester(fr), singleLine = singleLine, textStyle = Ink.body.copy(color = c.text), cursorBrush = SolidColor(c.accent),
        keyboardOptions = KeyboardOptions(keyboardType = if (number) KeyboardType.Decimal else KeyboardType.Text, imeAction = if (singleLine) ImeAction.Done else ImeAction.Default),
        keyboardActions = KeyboardActions(onDone = { fm.clearFocus(); onDone?.invoke() }),
        decorationBox = { inner ->
            Box(Modifier.heightIn(min = 40.dp).clip(RoundedCornerShape(7.dp)).background(c.field).border(1.dp, c.line, RoundedCornerShape(7.dp)).padding(horizontal = 11.dp, vertical = 10.dp), contentAlignment = Alignment.CenterStart) {
                if (value.isEmpty() && hint.isNotEmpty()) Label(hint, color = c.faint)
                inner()
            }
        }
    )
}
@Composable
fun Toggle(label: String, on: Boolean, modifier: Modifier = Modifier, detail: String? = null, onChange: (Boolean) -> Unit) {
    val c = Ink.c
    Row(modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp)).clickable(role = Role.Switch) { onChange(!on) }.heightIn(min = 34.dp).padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) { Label(label, lines = 2); if (detail != null) Label(detail, color = c.dim, style = Ink.small, lines = 3) }
        Spacer(Modifier.width(10.dp))
        Box(Modifier.size(34.dp, 20.dp).clip(CircleShape).background(if (on) c.accent else c.line).padding(2.dp), contentAlignment = if (on) Alignment.CenterEnd else Alignment.CenterStart) { Box(Modifier.size(16.dp).clip(CircleShape).background(Color.White)) }
    }
}

@Composable
fun <T> Segments(items: List<T>, selected: T, modifier: Modifier = Modifier, label: (T) -> String, icon: ((T) -> String)? = null, onPick: (T) -> Unit) {
    val c = Ink.c
    Row(modifier.fillMaxWidth().clip(RoundedCornerShape(7.dp)).background(c.field).padding(2.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        items.forEach { i ->
            val on = i == selected
            Box(Modifier.weight(1f).height(32.dp).clip(RoundedCornerShape(5.dp)).background(if (on) c.accent else Color.Transparent).clickable(role = Role.Tab) { onPick(i) }.semantics { contentDescription = label(i) }, contentAlignment = Alignment.Center) {
                if (icon != null) Ico(icon(i), if (on) c.onAccent else c.dim, 18.dp) else Label(label(i), color = if (on) c.onAccent else c.dim, style = Ink.small)
            }
        }
    }
}

@Composable
fun Section(t: String, modifier: Modifier = Modifier) = Label(t, modifier.padding(top = 8.dp, bottom = 2.dp), Ink.c.dim, Ink.small)

/** Popup menu used by the menu bar and every "more" button. */
class MenuScope(val close: () -> Unit)

@Composable
fun InkMenu(open: Boolean, onClose: () -> Unit, offset: IntOffset = IntOffset(0, 0), width: Dp = 250.dp, align: Alignment = Alignment.TopStart, content: @Composable MenuScope.() -> Unit) {
    if (!open) return
    val c = Ink.c
    val scaled = LocalDensity.current
    Popup(align, offset, onClose, PopupProperties(focusable = true)) { CompositionLocalProvider(LocalDensity provides scaled) {
        Column(Modifier.padding(6.dp).shadow(14.dp, RoundedCornerShape(10.dp)).clip(RoundedCornerShape(10.dp)).background(c.raised).border(1.dp, c.line, RoundedCornerShape(10.dp)).width(width).heightIn(max = 620.dp).verticalScroll(rememberScrollState()).padding(vertical = 5.dp)) {
            MenuScope(onClose).content()
        }
    } }
}

@Composable
fun MenuScope.Item(t: String, key: String = "", icon: String? = null, enabled: Boolean = true, checked: Boolean? = null, onClick: () -> Unit) {
    val c = Ink.c
    Row(Modifier.fillMaxWidth().clickable(enabled = enabled, role = Role.Button) { close(); onClick() }.heightIn(min = 38.dp).padding(horizontal = 14.dp).alpha(if (enabled) 1f else 0.38f), verticalAlignment = Alignment.CenterVertically) {
        if (checked != null) Box(Modifier.width(24.dp)) { if (checked) Ico("check", c.accent, 16.dp) }
        if (icon != null) { Ico(icon, c.dim, 18.dp); Spacer(Modifier.width(12.dp)) }
        Label(t, Modifier.weight(1f))
        if (key.isNotEmpty()) Label(key, color = c.faint, style = Ink.small)
    }
}
@Composable fun MenuLine() = Box(Modifier.padding(vertical = 4.dp).fillMaxWidth().height(1.dp).background(Ink.c.line))

@Composable
fun <T> Dropdown(value: String, items: List<Pair<T, String>>, selected: T, modifier: Modifier = Modifier, breaks: Set<Int> = emptySet(), onPick: (T) -> Unit) {
    val c = Ink.c
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        Row(Modifier.fillMaxWidth().height(32.dp).clip(RoundedCornerShape(6.dp)).background(c.field).clickable(role = Role.DropdownList) { open = true }.padding(start = 10.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Label(value, Modifier.weight(1f)); Ico("down", c.dim, 16.dp)
        }
        InkMenu(open, { open = false }, width = 220.dp) { items.forEachIndexed { i, it -> Item(it.second, checked = it.first == selected) { onPick(it.first) }; if (i in breaks && i < items.size - 1) MenuLine() } }
    }
}

@Composable
fun BlendPicker(mode: Int, group: Boolean, modifier: Modifier = Modifier, onPick: (Int) -> Unit) =
    Dropdown(BLEND_NAMES[mode.coerceIn(0, BLEND_NAMES.size - 1)], BLEND_NAMES.indices.filter { group || it < BLEND_NAMES.size - 1 }.map { it to BLEND_NAMES[it] }, mode, modifier, BLEND_BREAKS, onPick)

@Composable
fun InkDialog(title: String, onClose: () -> Unit, width: Dp = 420.dp, confirm: String? = null, enabled: Boolean = true, cancel: String? = "Cancel", onConfirm: () -> Unit = {}, extra: (@Composable RowScope.() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    val c = Ink.c
    val scaled = LocalDensity.current
    Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false)) { CompositionLocalProvider(LocalDensity provides scaled) {
        Column(Modifier.padding(16.dp).widthIn(max = width).fillMaxWidth().shadow(20.dp, RoundedCornerShape(14.dp)).clip(RoundedCornerShape(14.dp)).background(c.panel).border(1.dp, c.line, RoundedCornerShape(14.dp)).padding(20.dp)) {
            Label(title, style = Ink.title, lines = 2)
            Spacer(Modifier.height(14.dp))
            Column(Modifier.weight(1f, false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
            if (confirm != null || cancel != null) Row(Modifier.fillMaxWidth().padding(top = 18.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                extra?.invoke(this)
                Spacer(Modifier.weight(1f))
                if (cancel != null) TextBtn(cancel, onClick = onClose)
                if (confirm != null) TextBtn(confirm, primary = true, enabled = enabled, onClick = onConfirm)
            }
        }
    } }
}

/** Dock panel with a slim header. */
@Composable
fun Panel(title: String, modifier: Modifier = Modifier, actions: @Composable RowScope.() -> Unit = {}, content: @Composable ColumnScope.() -> Unit) {
    val c = Ink.c
    Column(modifier.background(c.panel)) {
        Row(Modifier.fillMaxWidth().height(32.dp).padding(start = 10.dp, end = 2.dp), verticalAlignment = Alignment.CenterVertically) { Label(title, Modifier.weight(1f), style = Ink.strong); actions() }
        content()
    }
}

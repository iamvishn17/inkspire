package com.inkspire.studio.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Inkspire's own line icons on a 24-unit grid. Segments after '|' are filled instead of stroked. */
private val SHAPES = mapOf(
    // tools
    "hand" to "M8 13V5.5a1.5 1.5 0 0 1 3 0V11M11 10.5V4a1.5 1.5 0 0 1 3 0v6.5M14 11V5.5a1.5 1.5 0 0 1 3 0V13M17 9.5a1.5 1.5 0 0 1 3 0V14c0 4-2.5 7-6.5 7-3 0-4.6-1.2-6-3.5L4.3 13a1.5 1.5 0 0 1 2.5-1.6L8 13",
    "move" to "M5 5h14v14H5z|M3 3h4v4H3zM17 3h4v4h-4zM3 17h4v4H3zM17 17h4v4h-4z",
    "select" to "M4 8V5a1 1 0 0 1 1-1h3M11 4h2M16 4h3a1 1 0 0 1 1 1v3M20 11v2M20 16v3a1 1 0 0 1-1 1h-3M13 20h-2M8 20H5a1 1 0 0 1-1-1v-3M4 13v-2",
    "wand" to "M4 20 14 10M12 8l4 4M17 3v4M15 5h4M20 11v3M18.5 12.5h3M8 4v3M6.5 5.5h3",
    "picker" to "M4 20l1-4 8.5-8.5 3 3L8 19l-4 1M12 6l6 6M15 9l3.2-3.2a1.8 1.8 0 0 0-2.6-2.6L12.5 6.4",
    "pen" to "M12 3c2.5 4 5 6 5 10l-3 5h-4l-3-5c0-4 2.5-6 5-10M12 3v8M9 21h6|M12 10.5a1.6 1.6 0 1 0 .01 0z",
    "pencil" to "M4 20l1.2-4.8L16.5 3.9a1.6 1.6 0 0 1 2.3 0l1.3 1.3a1.6 1.6 0 0 1 0 2.3L8.8 18.8 4 20M14.5 6l3.5 3.5",
    "brush" to "M20 4c-5 2.5-8.5 6-10.5 9.5l2 2C15 13.500 18 9.500 20 4M8.500 14.500c-2.500 0-3 2-3.200 3.300C5 19.300 4 20 3 20c3 1.300 8 .8 8-3 0-1.500-1-2.500-2.500-2.500",
    "drop" to "M12 3c3.500 4.500 6 7.500 6 11a6 6 0 0 1-12 0c0-3.500 2.500-6.500 6-11M9 14.500a3 3 0 0 0 3 3",
    "spray" to "M8 9h7v11a1 1 0 0 1-1 1H9a1 1 0 0 1-1-1V9M9.500 9V6h4v3M8 13h7|M4 3.500h1.500V5H4zM4 7h1.500v1.500H4zM6.500 5.200H8v1.500H6.500zM2 5.200h1.500v1.500H2z",
    "marker" to "M8 14l6.500-10 5 3L14 17.500l-4 1.500-3 0 1-5M7 19l-2 2h6M10.500 12l4.500 2.800",
    "sparkle" to "M11 4l1.800 5.200L18 11l-5.200 1.800L11 18l-1.800-5.200L4 11l5.200-1.800L11 4M18.500 15.500v5M16 18h5",
    "blend" to "M9 14a5 5 0 1 1 5-5M15 10a5 5 0 1 1-5 5M8 16l8-8",
    "liquify" to "M4 7c3-3 5-3 8 0s5 3 8 0M4 17c3-3 5-3 8 0s5 3 8 0M4 12h4c3 0 2 -2 4-2s1 4 4 4h4",
    "eraser" to "M9 19l-5-5a1.500 1.500 0 0 1 0-2.100l7.900-7.900a1.500 1.500 0 0 1 2.100 0l5.500 5.500a1.500 1.500 0 0 1 0 2.100L12 19H9M8.500 8l7.500 7.500M9 20h11",
    "bucket" to "M11 4l8 8-7 7a1.500 1.500 0 0 1-2.100 0L4.500 13.600a1.500 1.500 0 0 1 0-2.100L11 5M8.500 2.500 13 7M4.500 12.500h14|M20.500 15c1 1.600 1.700 2.600 1.700 3.600a1.700 1.700 0 0 1-3.400 0c0-1 .7-2 1.700-3.600z",
    "gradient" to "M4 5h16v14H4z|M4 5h5v14H4zM10.500 5H12v14h-1.500zM14 5h.8v14H14z",
    "shape" to "M4 12h9v8H4zM20 8.500a4.500 4.500 0 1 1-9 0 4.500 4.500 0 0 1 9 0",
    "text" to "M5 7V5h14v2M12 5v14M9 19h6",
    "ellipse" to "M20 12a8 6.500 0 1 1-16 0 8 6.500 0 0 1 16 0",
    "lasso" to "M7 15.500C4.500 14.500 3 12.800 3 10.500 3 7 7 4.500 12 4.500s9 2.500 9 6-4 6-9 6c-1 0-2-.1-3-.3M7 14.500a1.800 1.800 0 1 1 0 3.600 1.800 1.800 0 0 1 0-3.600M7 18c0 1.500-1 2.500-2.500 3",
    "polygon" to "M12 4l8 6-3 9.500H7L4 10z",
    "line" to "M5 19 19 5|M3.500 17.500h3v3h-3zM17.500 3.500h3v3h-3z",
    "rect" to "M4 6h16v12H4z",
    "star" to "M12 4l2.400 5.200 5.600.700-4.100 3.900 1 5.700L12 16.800 7.100 19.500l1-5.700L4 9.900l5.600-.7z",
    "rotate" to "M19 12a7 7 0 1 1-2.200-5.100L19 9M19 4.500V9h-4.500",
    "rotateLeft" to "M5 12a7 7 0 1 0 2.200-5.100L5 9M5 4.500V9h4.500",
    "zoom" to "M16.500 10.500a6 6 0 1 1-12 0 6 6 0 0 1 12 0M15 15l5.500 5.500M8 10.500h5M10.500 8v5",
    // commands
    "wheel" to "M4 4h16A16 16 0 0 1 4 20zM4 4l14.800 6.100M4 4l11.300 11.300M4 4l6.100 14.800",
    "undo" to "M8 5 4 9l4 4M4 9h10a5.500 5.500 0 0 1 0 11H9", "redo" to "M16 5l4 4-4 4M20 9H10a5.500 5.500 0 0 0 0 11h5",
    "home" to "M4 11l8-7 8 7v8a1 1 0 0 1-1 1h-4v-6H9v6H5a1 1 0 0 1-1-1z", "save" to "M5 4h11l4 4v11a1 1 0 0 1-1 1H5a1 1 0 0 1-1-1V5a1 1 0 0 1 1-1M8 4v5h7V4M7 20v-6h10v6",
    "export" to "M12 15V4M8 8l4-4 4 4M5 13v6a1 1 0 0 0 1 1h12a1 1 0 0 0 1-1v-6", "import" to "M12 4v11M8 11l4 4 4-4M5 13v6a1 1 0 0 0 1 1h12a1 1 0 0 0 1-1v-6",
    "fit" to "M4 9V5a1 1 0 0 1 1-1h4M15 4h4a1 1 0 0 1 1 1v4M20 15v4a1 1 0 0 1-1 1h-4M9 20H5a1 1 0 0 1-1-1v-4M9 9h6v6H9z",
    "flipH" to "M12 3v18M9 7l-5 10h5zM15 7l5 10h-5z", "flipV" to "M3 12h18M7 9l10-5v5zM7 15l10 5v-5z",
    "trash" to "M4 7h16M9 7V4.500h6V7M6.500 7l.8 12.500h9.400L17.500 7M10 10.500v6M14 10.500v6", "deselect" to "M4 8V5a1 1 0 0 1 1-1h3M16 4h3a1 1 0 0 1 1 1v3M20 16v3a1 1 0 0 1-1 1h-3M8 20H5a1 1 0 0 1-1-1v-3M9 9l6 6M15 9l-6 6",
    "invert" to "M20 12a8 8 0 1 1-16 0 8 8 0 0 1 16 0|M12 4a8 8 0 0 1 0 16z", "symmetry" to "M12 3v18M9 8 4 6v12l5-2zM15 8l5-2v12l-5-2z", "grid" to "M4 4h16v16H4zM9.300 4v16M14.700 4v16M4 9.300h16M4 14.700h16",
    "settings" to "M4 7h9M17 7h3M4 17h3M11 17h9M17 7a2 2 0 1 1-4 0 2 2 0 0 1 4 0M11 17a2 2 0 1 1-4 0 2 2 0 0 1 4 0", "more" to "|M10.500 5h3v3h-3zM10.500 10.500h3v3h-3zM10.500 16h3v3h-3z", "menu" to "M4 7h16M4 12h16M4 17h16",
    "plus" to "M12 5v14M5 12h14", "minus" to "M5 12h14", "close" to "M6 6l12 12M18 6 6 18", "check" to "M5 12.500l4.500 4.500L19 7.500", "down" to "M6 9.500l6 6 6-6", "right" to "M9.500 6l6 6-6 6", "left" to "M14.500 6l-6 6 6 6", "up" to "M6 14.500l6-6 6 6",
    "swap" to "M7 4 4 7l3 3M4 7h12M17 14l3 3-3 3M20 17H8", "search" to "M16.500 10.500a6 6 0 1 1-12 0 6 6 0 0 1 12 0M15 15l5.500 5.500", "share" to "M8.500 10.700l7-3.700M8.500 13.300l7 3.700M8.700 12a2.700 2.700 0 1 1-5.400 0 2.700 2.700 0 0 1 5.400 0M20.700 6a2.700 2.700 0 1 1-5.400 0 2.700 2.700 0 0 1 5.400 0M20.700 18a2.700 2.700 0 1 1-5.400 0 2.700 2.700 0 0 1 5.400 0",
    "copy" to "M9 9h10v11H9zM15 9V4H5v11h4", "cut" to "M8.500 8.500 19 19M8.500 15.500 19 5M9 6.500a2.500 2.500 0 1 1-5 0 2.500 2.500 0 0 1 5 0M9 17.500a2.500 2.500 0 1 1-5 0 2.500 2.500 0 0 1 5 0", "paste" to "M8 5H5v15h14V5h-3M9 3.500h6V7H9zM9 12h6M9 15.500h4",
    "grow" to "M8 8h8v8H8zM12 5V2.500M12 21.500V19M5 12H2.500M21.500 12H19", "shrink" to "M4 4h16v16H4zM12 4v4M12 20v-4M4 12h4M20 12h-4", "feather" to "M20 12a8 8 0 1 1-16 0 8 8 0 0 1 16 0M16 12a4 4 0 1 1-8 0 4 4 0 0 1 8 0",
    "panelL" to "M4 5h16v14H4zM10 5v14|M4 5h6v14H4z", "panelR" to "M4 5h16v14H4zM14 5v14|M14 5h6v14h-6z", "heart" to "M12 20C6 16 4 12.500 4 9.500A4.300 4.300 0 0 1 12 7a4.300 4.300 0 0 1 8 2.500c0 3-2 6.500-8 10.500",
    "heartOn" to "|M12 20C6 16 4 12.500 4 9.500A4.300 4.300 0 0 1 12 7a4.300 4.300 0 0 1 8 2.500c0 3-2 6.500-8 10.500z", "reset" to "M5 12a7 7 0 1 0 2.200-5.100L5 9M5 4.500V9h4.500", "duplicate" to "M8 8h12v12H8zM16 8V4H4v12h4M14 11v6M11 14h6", "file" to "M6 3h8l4 4v14H6zM14 3v4h4", "folderOpen" to "M3 18V6a1 1 0 0 1 1-1h5l2 2h7a1 1 0 0 1 1 1v2M3 18l2.500-8H22l-2.500 8a1 1 0 0 1-1 .8H4a1 1 0 0 1-1-.8",
    "bell" to "M12 8v5M12 16v.5M12 3l9.500 17h-19z", "image" to "M4 5h16v14H4zM4 16l5-5 4 4 2.500-2.500L20 17M15.500 9.500h.01",
    // layers
    "eye" to "M2.500 12S6 5.500 12 5.500 21.500 12 21.500 12 18 18.500 12 18.500 2.500 12 2.500 12M15 12a3 3 0 1 1-6 0 3 3 0 0 1 6 0", "eyeOff" to "M4 4l16 16M9.500 6c.8-.3 1.600-.5 2.500-.5 6 0 9.500 6.500 9.500 6.500a17 17 0 0 1-3 3.700M6 8a17 17 0 0 0-3.500 4S6 18.500 12 18.500c1.300 0 2.500-.3 3.500-.8",
    "lock" to "M6 11h12v9H6zM8.500 11V8a3.500 3.500 0 0 1 7 0v3", "alpha" to "M4 4h16v16H4z|M4 4h5.300v5.300H4zM14.700 4H20v5.300h-5.300zM9.300 9.300h5.400v5.400H9.300zM4 14.700h5.300V20H4zM14.700 14.700H20V20h-5.300z", "clip" to "M7 4v11h11M13 10l5 5-5 5|M4 4h3v3H4z",
    "mask" to "M4 5h16v14H4zM16 12a4 4 0 1 1-8 0 4 4 0 0 1 8 0|M12 8a4 4 0 0 1 0 8z", "folder" to "M3 18.500V6a1 1 0 0 1 1-1h5l2 2h9a1 1 0 0 1 1 1v10.500a1 1 0 0 1-1 1H4a1 1 0 0 1-1-1", "adjust" to "M20 12a8 8 0 1 1-16 0 8 8 0 0 1 16 0|M12 4a8 8 0 0 0 0 16z", "layers" to "M12 4l9 5-9 5-9-5zM3 14l9 5 9-5",
    "mergeDown" to "M12 3v9M8.500 9l3.500 3.500L15.500 9M4 15l8 4.500L20 15", "reference" to "M9 3v18M9 4h10l-3 4 3 4H9", "draft" to "M5 4h14v16H5zM8 8h8M8 12h8M8 16h4", "color" to "M12 3.500a8.500 8.500 0 1 0 0 17c1.500 0 2-1 1.500-2.200-.6-1.500.300-2.800 2-2.800h2A3 3 0 0 0 20.500 12.500c0-5-3.800-9-8.500-9|M7 10.500h2v2H7zM10 6.500h2v2h-2zM14.500 7.500h2v2h-2z", "sliders" to "M6 4v7M6 15v5M12 4v3M12 11v9M18 4v9M18 17v3M4 13h4M10 9h4M16 15h4", "nav" to "M4 5h16v14H4zM8 9h7v6H8z", "history" to "M4.500 12a7.500 7.500 0 1 0 2.300-5.400L4.500 9M4.500 4.500V9H9M12 8v4.500l3 2"
)

private val cache = HashMap<String, ImageVector>()

fun inkIcon(name: String): ImageVector = cache.getOrPut(name) {
    val d = SHAPES[name] ?: SHAPES.getValue("rect")
    val b = ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f)
    val parts = d.split('|')
    val solid = SolidColor(Color.Black)
    if (parts[0].isNotEmpty()) b.addPath(addPathNodes(parts[0]), stroke = solid, strokeLineWidth = 1.6f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round)
    if (parts.size > 1) b.addPath(addPathNodes(parts[1]), fill = solid)
    b.build()
}

@Composable
fun Ico(name: String, tint: Color = Ink.c.text, size: Dp = 20.dp, modifier: Modifier = Modifier, label: String? = null) {
    Image(rememberVectorPainter(inkIcon(name)), label, modifier.size(size), colorFilter = ColorFilter.tint(tint))
}

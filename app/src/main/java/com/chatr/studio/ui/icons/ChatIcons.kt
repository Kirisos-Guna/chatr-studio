package com.chatr.studio.ui.icons

import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/**
 * Crisp 24x24 stroke-based vector icons matching ChatGPT's clean iconography.
 * Zero icon-library dependency.
 */
object ChatIcons {

    private fun strokeIcon(name: String, paths: List<String>, strokeWidth: Float = 1.85f): ImageVector {
        val builder = ImageVector.Builder(
            name = name,
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f
        )
        for (p in paths) {
            builder.addPath(
                pathData = addPathNodes(p),
                fill = null,
                stroke = SolidColor(Color.Black),
                strokeLineWidth = strokeWidth,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            )
        }
        return builder.build()
    }

    private fun fillIcon(name: String, path: String): ImageVector =
        ImageVector.Builder(
            name = name,
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f
        ).addPath(
            pathData = addPathNodes(path),
            fill = SolidColor(Color.Black)
        ).build()

    val Sidebar = strokeIcon("Sidebar", listOf(
        "M5 3.5h14A2.5 2.5 0 0 1 21.5 6v12A2.5 2.5 0 0 1 19 20.5H5A2.5 2.5 0 0 1 2.5 18V6A2.5 2.5 0 0 1 5 3.5Z",
        "M9 3.5v17"
    ))

    val NewChat = strokeIcon("NewChat", listOf(
        "M12 20h8.5a1.5 1.5 0 0 0 0-3H19",
        "M18.4 2.9a2.2 2.2 0 0 1 3.1 3.1L9.8 17.7 5.5 18.5l0.8-4.3Z"
    ))

    val ComposeSquare = strokeIcon("ComposeSquare", listOf(
        "M11 4.5H5.5A2.5 2.5 0 0 0 3 7v11.5A2.5 2.5 0 0 0 5.5 21H17a2.5 2.5 0 0 0 2.5-2.5V13",
        "M17.8 2.8a2.15 2.15 0 0 1 3 3L12 14.6l-4 1 1-4Z"
    ))

    val Search = strokeIcon("Search", listOf(
        "M11 19a8 8 0 1 0 0-16 8 8 0 0 0 0 16Z",
        "M21 21l-4.35-4.35"
    ))

    val Plus = strokeIcon("Plus", listOf("M12 5v14M5 12h14"))

    val ArrowUp = strokeIcon("ArrowUp", listOf("M12 19V5M5 12l7-7 7 7"), strokeWidth = 2.2f)

    val Stop = fillIcon("Stop", "M6.5 5.5h11a1.5 1.5 0 0 1 1.5 1.5v10a1.5 1.5 0 0 1-1.5 1.5h-11A1.5 1.5 0 0 1 5 17V7a1.5 1.5 0 0 1 1.5-1.5Z")

    val Globe = strokeIcon("Globe", listOf(
        "M12 21a9 9 0 1 0 0-18 9 9 0 0 0 0 18Z",
        "M3 12h18",
        "M12 3a14 14 0 0 1 0 18",
        "M12 3a14 14 0 0 0 0 18"
    ))

    val Sliders = strokeIcon("Sliders", listOf(
        "M4 21v-7M4 10V3M12 21v-9M12 8V3M20 21v-5M20 12V3",
        "M1.5 14h5M9.5 8h5M17.5 16h5"
    ))

    val Sparkles = strokeIcon("Sparkles", listOf(
        "M11 4l1.8 4.7L17.5 10.5l-4.7 1.8L11 17l-1.8-4.7L4.5 10.5l4.7-1.8Z",
        "M18.5 14.5l.9 2.3 2.3.9-2.3.9-.9 2.4-.9-2.4-2.3-.9 2.3-.9Z"
    ))

    val Download = strokeIcon("Download", listOf("M12 3.5v12M6.5 10.5L12 16l5.5-5.5M4.5 20h15"))

    val Export = strokeIcon("Export", listOf(
        "M12 15V3.5M8 7l4-4 4 4",
        "M5 12.5V18a2 2 0 0 0 2 2h10a2 2 0 0 0 2-2v-5.5"
    ))

    val Copy = strokeIcon("Copy", listOf(
        "M9 9.5A1.5 1.5 0 0 1 10.5 8h9A1.5 1.5 0 0 1 21 9.5v10a1.5 1.5 0 0 1-1.5 1.5h-9A1.5 1.5 0 0 1 9 19.5Z",
        "M15 8V4.5A1.5 1.5 0 0 0 13.5 3h-9A1.5 1.5 0 0 0 3 4.5v10A1.5 1.5 0 0 0 4.5 16H9"
    ))

    val Info = strokeIcon("Info", listOf(
        "M12 21a9 9 0 1 0 0-18 9 9 0 0 0 0 18Z",
        "M12 11v5M12 7.5h.01"
    ))

    val Close = strokeIcon("Close", listOf("M18 6L6 18M6 6l12 12"))

    val ChevronDown = strokeIcon("ChevronDown", listOf("M6 9l6 6 6-6"))
    val ChevronLeft = strokeIcon("ChevronLeft", listOf("M15 18l-6-6 6-6"))
    val ChevronRight = strokeIcon("ChevronRight", listOf("M9 18l6-6-6-6"))

    val Refresh = strokeIcon("Refresh", listOf(
        "M20.5 11a8.5 8.5 0 1 0-.4 4.5",
        "M20.5 4v5h-5"
    ))

    val Trash = strokeIcon("Trash", listOf(
        "M3.5 6.5h17",
        "M8.5 6.5V4a1.5 1.5 0 0 1 1.5-1.5h4A1.5 1.5 0 0 1 15.5 4v2.5",
        "M19 6.5l-1 13A2 2 0 0 1 16 21.5H8A2 2 0 0 1 6 19.5l-1-13",
        "M10 11v6M14 11v6"
    ))

    val Check = strokeIcon("Check", listOf("M20 6.5L9 17.5l-5-5"), strokeWidth = 2.2f)

    val Alert = strokeIcon("Alert", listOf(
        "M12 21a9 9 0 1 0 0-18 9 9 0 0 0 0 18Z",
        "M12 7.5v5.5M12 16.5h.01"
    ))

    val Edit = strokeIcon("Edit", listOf(
        "M12 20h9",
        "M16.5 3.5a2.12 2.12 0 0 1 3 3L7 19l-4 1 1-4Z"
    ))

    val Clock = strokeIcon("Clock", listOf(
        "M12 21a9 9 0 1 0 0-18 9 9 0 0 0 0 18Z",
        "M12 7v5l3 2"
    ))

    val Bolt = strokeIcon("Bolt", listOf("M13 2L4 14h7l-1 8 10-12h-7l0-8Z"))

    val Shield = strokeIcon("Shield", listOf("M12 21.5s7.5-3.8 7.5-9.5V5.2L12 2.5 4.5 5.2V12c0 5.7 7.5 9.5 7.5 9.5Z"))

    val MoreVertical = strokeIcon("MoreVertical", listOf("M12 5.5h.01M12 12h.01M12 18.5h.01"), strokeWidth = 3f)

    val Expand = strokeIcon("Expand", listOf(
        "M8 3.5H5A1.5 1.5 0 0 0 3.5 5v3M20.5 8V5A1.5 1.5 0 0 0 19 3.5h-3M16 20.5h3a1.5 1.5 0 0 0 1.5-1.5v-3M3.5 16v3A1.5 1.5 0 0 0 5 20.5h3"
    ))

    val Layers = strokeIcon("Layers", listOf(
        "M12 3l9 5-9 5-9-5 9-5Z",
        "M3 12.5l9 5 9-5",
        "M3 17l9 5 9-5"
    ))

    val Doc = strokeIcon("Doc", listOf(
        "M14 2.5H7A1.5 1.5 0 0 0 5.5 4v16A1.5 1.5 0 0 0 7 21.5h10a1.5 1.5 0 0 0 1.5-1.5V7Z",
        "M14 2.5V7h4.5",
        "M9 12h6M9 15.5h6"
    ))
}

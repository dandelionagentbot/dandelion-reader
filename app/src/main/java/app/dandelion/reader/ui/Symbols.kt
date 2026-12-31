package app.dandelion.reader.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/** A small original outline set. Keeping only used symbols avoids shipping a whole icon font/catalog. */
object Symbols {
    private fun outline(name: String, geometry: String, mirror: Boolean = false) = ImageVector.Builder(
        name = name, defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f, autoMirror = mirror,
    ).addPath(pathData = addPathNodes(geometry), stroke = SolidColor(Color.White), strokeLineWidth = 1.7f,
        strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round).build()

    val Back by lazy { outline("Back", "M14 5 L7 12 L14 19 M7 12 H21", true) }
    val Forward by lazy { outline("Forward", "M10 5 L17 12 L10 19 M17 12 H3", true) }
    val Lock by lazy { outline("Lock", "M8 10 V7 A4 4 0 0 1 16 7 V10 M7 10 H17 Q19 10 19 12 V19 Q19 21 17 21 H7 Q5 21 5 19 V12 Q5 10 7 10 Z M12 14 V17") }
    val Search by lazy { outline("Search", "M17 10 A7 7 0 1 1 3 10 A7 7 0 1 1 17 10 M15 15 L21 21") }
    val Close by lazy { outline("Close", "M6 6 L18 18 M18 6 L6 18") }
    val Cancel by lazy { outline("Clear", "M21 12 A9 9 0 1 1 3 12 A9 9 0 1 1 21 12 M9 9 L15 15 M15 9 L9 15") }
    val Filter by lazy { outline("Filter", "M4 6 H20 M7 12 H17 M10 18 H14") }
    val Settings by lazy { outline("Settings", "M6 3 V7 M6 13 V21 M12 3 V13 M12 19 V21 M18 3 V5 M18 11 V21 M9 10 A3 3 0 1 1 3 10 A3 3 0 1 1 9 10 M15 16 A3 3 0 1 1 9 16 A3 3 0 1 1 15 16 M21 8 A3 3 0 1 1 15 8 A3 3 0 1 1 21 8") }
    val Refresh by lazy { outline("Refresh", "M20 9 A8 8 0 1 0 20 15 M20 3 V9 H14") }
    val CloudOff by lazy { outline("Offline", "M5 8 A5 5 0 0 0 7 19 H17 M10 5 A6 6 0 0 1 18 10 A4 4 0 0 1 21 16 M3 3 L21 21") }
    val Download by lazy { outline("Download", "M12 3 V16 M7 11 L12 16 L17 11 M4 17 V21 H20 V17") }
    val CloudUpdate by lazy { outline("Update", "M7.8 15.8 H6.4 C4.3 15.8 2.6 14.2 2.6 12.1 C2.6 10.2 4.0 8.6 5.9 8.4 C6.6 5.7 9.0 4.0 11.8 4.0 C14.9 4.0 17.5 6.2 18.0 9.1 C19.9 9.4 21.4 10.9 21.4 12.6 C21.4 14.4 19.9 15.8 18.0 15.8 H16.2 M12 11.0 V19.6 M9.0 16.8 L12 19.8 L15.0 16.8") }
    val Downloaded by lazy { outline("Downloaded", "M6 8 L10 12 L18 4 M4 17 V21 H20 V17") }
    val Library by lazy { outline("Library", "M4 4 H8 V21 H4 Z M10 4 H14 V21 H10 Z M16 5 L19 4 L23 20 L20 21 Z M4 8 H8 M10 8 H14") }
    val Book by lazy { outline("Book", "M12 6 C9 4 5 3 2 4 V19 C6 18 9 19 12 21 C15 19 18 18 22 19 V4 C18 3 15 4 12 6 Z M12 6 V21", true) }
    val Continuous by lazy { outline("Continuous", "M5 2 H19 Q20 2 20 3 V9 H4 V3 Q4 2 5 2 Z M4 13 H20 V21 Q20 22 19 22 H5 Q4 22 4 21 Z") }
    val Check by lazy { outline("Check", "M4 12 L9 17 L20 6") }
    val Delete by lazy { outline("Remove", "M4 6 H20 M9 6 V3 H15 V6 M6 6 L7 21 H17 L18 6 M10 10 V17 M14 10 V17") }
    val Server by lazy { outline("Server", "M5 3 H19 Q21 3 21 5 V8 Q21 10 19 10 H5 Q3 10 3 8 V5 Q3 3 5 3 Z M5 14 H19 Q21 14 21 16 V19 Q21 21 19 21 H5 Q3 21 3 19 V16 Q3 14 5 14 Z M7 6.5 H8 M7 17.5 H8 M13 6.5 H17 M13 17.5 H17") }
    val Unread by lazy { outline("Unread", "M21 12 A9 9 0 1 1 3 12 A9 9 0 1 1 21 12") }
    val Restart by lazy { outline("Restart", "M4 9 A8 8 0 1 1 4 15 M4 3 V9 H10 M12 8 V13 L15 15") }
    val All by lazy { outline("All books", "M8 6 H21 M8 12 H21 M8 18 H21 M3 6 H3.1 M3 12 H3.1 M3 18 H3.1") }
    val Toc by lazy { outline("Table of contents", "M4 6 H16 M4 12 H20 M8 18 H20 M4 18 H4.1") }
    val Up by lazy { outline("Previous", "M6 15 L12 9 L18 15") }
    val Down by lazy { outline("Next", "M6 9 L12 15 L18 9") }
    val Copy by lazy { outline("Copy", "M9 9 H19 Q20 9 20 10 V20 Q20 21 19 21 H9 Q8 21 8 20 V10 Q8 9 9 9 Z M15 9 V5 Q15 4 14 4 H5 Q4 4 4 5 V15 Q4 16 5 16 H8") }
    val Add by lazy { outline("Add", "M12 5 V19 M5 12 H19") }
    val Minus by lazy { outline("Zoom out", "M5 12 H19") }
    val File by lazy { outline("Local PDF", "M7 3 H14 L19 8 V19 Q19 21 17 21 H7 Q5 21 5 19 V5 Q5 3 7 3 Z M14 3 V8 H19") }
    val History by lazy { outline("Reading history", "M12 7 V12 L15 14 M21 12 A9 9 0 1 1 3 12 A9 9 0 1 1 21 12") }
    val Contrast by lazy { outline("Page theme", "M21 12 A9 9 0 1 1 3 12 A9 9 0 1 1 21 12 M12 3 V21 M12 7 L16 11 M12 12 L17 17") }
    val Crop by lazy { outline("Crop margins", "M6 3 V16 Q6 18 8 18 H21 M3 6 H16 Q18 6 18 8 V21") }
    val Manga by lazy { outline("Manga", "M4 4 H13 V11 H4 Z M16 4 H20 V11 H16 Z M4 14 H9 V20 H4 Z M12 14 H20 V20 H12 Z") }
    val Updates by lazy { outline("Updates", "M12 4 V6 M12 18 V20 M4 12 H6 M18 12 H20 M6.3 6.3 L7.8 7.8 M16.2 16.2 L17.7 17.7 M17.7 6.3 L16.2 7.8 M7.8 16.2 L6.3 17.7 M15 12 A3 3 0 1 1 9 12 A3 3 0 1 1 15 12") }
    val Browse by lazy { outline("Browse", "M21 12 A9 9 0 1 1 3 12 A9 9 0 1 1 21 12 M15.5 8.5 L13.5 13.5 L8.5 15.5 L10.5 10.5 Z") }
    val Bookmark by lazy { outline("Bookmark", "M6 4 H18 V20 L12 16 L6 20 Z") }
    val Incognito by lazy { outline("Incognito", "M3 11 H21 M5 11 L7 5 H17 L19 11 M10 16 A2.5 2.5 0 1 1 5 16 A2.5 2.5 0 1 1 10 16 M19 16 A2.5 2.5 0 1 1 14 16 A2.5 2.5 0 1 1 19 16 M10 16 H14") }
    val Grid by lazy { outline("Grid view", "M4 4 H10 V10 H4 Z M14 4 H20 V10 H14 Z M4 14 H10 V20 H4 Z M14 14 H20 V20 H14 Z") }
    val Sort by lazy { outline("Sort", "M4 7 H15 M4 12 H12 M4 17 H9 M17 6 V18 M14 15 L17 18 L20 15") }
    val Shelf by lazy { outline("Shelves", "M4 6 H20 M4 12 H20 M4 18 H20 M7 3 V6 M14 9 V12 M10 15 V18") }
    val Pin by lazy { outline("Pin", "M12 17 V22 M7 4 H17 L15 10 L18 14 H6 L9 10 Z") }
    val More by lazy { outline("More", "M12 6 H12.1 M12 12 H12.1 M12 18 H12.1") }
    val DoublePage by lazy { outline("Double page", "M3 5 H11 V19 H3 Z M13 5 H21 V19 H13 Z") }
    val Paper by lazy { outline("Paper mode", "M5 3 H19 Q20 3 20 4 V20 Q20 21 19 21 H5 Q4 21 4 20 V4 Q4 3 5 3 Z M12 3 V21 M4 12 H20") }
    // Broad chisel-tip highlighter marker + stepped flat nib + horizontal highlight stroke
    val Highlighter by lazy {
        outline(
            "Highlighter",
            "M14.2 3.4 L20.2 9.4 L13.8 15.8 L7.8 9.8 Z " +
                "M8.8 10.8 L4.4 15.2 V18.8 H8.0 L12.4 14.4 " +
                "M3.5 21 H20.5",
        )
    }
    // Vertical margin bar beside passage lines (dedicated Highlights list icon)
    val HighlightsList by lazy { outline("Highlights list", "M4.5 5 V19 M9 6.5 H20 M9 12 H18 M9 17.5 H15.5") }
    val Comment by lazy { outline("Comment", "M5 5 H19 Q21 5 21 7 V15 Q21 17 19 17 H10 L6 20.5 V17 H5 Q3 17 3 15 V7 Q3 5 5 5 Z M8 9.5 H16 M8 13 H13") }
    val Webtoon by lazy { outline("Webtoon", "M6 2 H18 V8 H6 Z M6 10 H18 V16 H6 Z M6 18 H18 V22 H6 Z") }
    val Bell by lazy { outline("Notifications", "M18 8 A6 6 0 0 0 6 8 C6 15 3 17 3 17 H21 C21 17 18 15 18 8 M10 20 A2 2 0 0 0 14 20") }
    val Extensions by lazy { outline("Extensions", "M4 6 H11 V13 H4 Z M13 6 H20 V13 H13 Z M4 15 H11 V20 H4 Z M16.5 14.5 V20.5 M13.5 17.5 H19.5") }
    val Migrate by lazy { outline("Migrate", "M7 7 H19 M15 3 L19 7 L15 11 M17 17 H5 M9 13 L5 17 L9 21") }
    val Share by lazy { outline("Share", "M20.5 5 A2.5 2.5 0 1 1 15.5 5 A2.5 2.5 0 1 1 20.5 5 M8.5 12 A2.5 2.5 0 1 1 3.5 12 A2.5 2.5 0 1 1 8.5 12 M20.5 19 A2.5 2.5 0 1 1 15.5 19 A2.5 2.5 0 1 1 20.5 19 M8.2 10.7 L15.8 6.3 M8.2 13.3 L15.8 17.7") }
    val Export by lazy { outline("Export", "M3 7 Q3 5 5 5 H9.5 L11.5 7.5 H19 Q21 7.5 21 9.5 V18 Q21 20 19 20 H5 Q3 20 3 18 Z M12 10.5 V16.5 M9.5 14 L12 16.5 L14.5 14") }
    val Folder by lazy { outline("Folder", "M3 7 Q3 5 5 5 H9.5 L11.5 7.5 H19 Q21 7.5 21 9.5 V18 Q21 20 19 20 H5 Q3 20 3 18 Z") }
    val FolderAdd by lazy { outline("Add folder", "M3 7 Q3 5 5 5 H9.5 L11.5 7.5 H19 Q21 7.5 21 9.5 V18 Q21 20 19 20 H5 Q3 20 3 18 Z M12 10.75 V16.75 M9 13.75 H15") }
    val Eye by lazy { outline("Show", "M2 12 C5 7 9 5 12 5 C15 5 19 7 22 12 C19 17 15 19 12 19 C9 19 5 17 2 12 Z M15 12 A3 3 0 1 1 9 12 A3 3 0 1 1 15 12") }
    val EyeOff by lazy { outline("Hide", "M3 3 L21 21 M10.6 10.6 A2 2 0 0 0 13.4 13.4 M6.5 6.5 C4.5 8 3 10 2 12 C5 17 9 19 12 19 C14 19 16 18.2 17.7 17 M9.9 5.2 C10.6 5.1 11.3 5 12 5 C15 5 19 7 22 12 C21.2 13.4 20.1 14.7 18.8 15.8") }
    val Edit by lazy { outline("Edit", "M4 20 H8 L19 9 L15 5 L4 16 Z M13 7 L17 11") }
    val Play by lazy { outline("Resume", "M7 5 L19 12 L7 19 Z") }
    val Pause by lazy { outline("Pause", "M7 5 H10 V19 H7 Z M14 5 H17 V19 H14 Z") }
    val Drag by lazy { outline("Drag", "M9 6 H9.1 M15 6 H15.1 M9 12 H9.1 M15 12 H15.1 M9 18 H9.1 M15 18 H15.1") }
    // Luminous Page: minimalist open book horizon with rising insight rays and center point
    val Sparkle by lazy {
        ImageVector.Builder(
            name = "AI assistant",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).addPath(
            pathData = addPathNodes(
                "M3.5 18.6 Q7.8 16.0 12 18.6 Q16.2 16.0 20.5 18.6 " +
                    "M12 4.2 V9.2 " +
                    "M6.4 7.0 L9.2 10.2 " +
                    "M17.6 7.0 L14.8 10.2 " +
                    "M4.2 12.6 L7.6 13.2 " +
                    "M19.8 12.6 L16.4 13.2",
            ),
            stroke = SolidColor(Color.White),
            strokeLineWidth = 1.7f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        ).addPath(
            pathData = addPathNodes("M13.45 13.2 A1.45 1.45 0 1 1 10.55 13.2 A1.45 1.45 0 1 1 13.45 13.2 Z"),
            fill = SolidColor(Color.White),
        ).build()
    }
    val Dandelion by lazy {
        ImageVector.Builder(
            name = "Dandelion",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).addPath(
            // Curved stem + 6 crisp radial seed spokes + 1 drifting pappus seed
            pathData = addPathNodes(
                "M11.6 21.2 C11.4 17.6 10.9 14.6 10.3 12.1 " +
                    "M10.2 8.2 L10.2 3.8 " +
                    "M8.6 9.0 L5.4 6.2 " +
                    "M7.9 10.9 L3.8 11.4 " +
                    "M8.9 12.6 L6.3 15.8 " +
                    "M12.0 12.2 L15.1 15.0 " +
                    "M12.5 10.3 L16.5 9.8 " +
                    "M16.6 7.0 L19.5 4.4 " +
                    "M17.8 3.6 Q19.5 4.4 20.3 6.0",
            ),
            stroke = SolidColor(Color.White),
            strokeLineWidth = 1.55f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        ).addPath(
            // Center seedhead dot + drifting seed tip
            pathData = addPathNodes(
                "M11.6 10.5 A1.4 1.4 0 1 1 8.8 10.5 A1.4 1.4 0 1 1 11.6 10.5 Z " +
                    "M17.1 7.2 A0.75 0.75 0 1 1 15.6 7.2 A0.75 0.75 0 1 1 17.1 7.2 Z",
            ),
            fill = SolidColor(Color.White),
        ).build()
    }
    val Send by lazy { outline("Send", "M12 19 V5 M6 11 L12 5 L18 11") }
    val Attach by lazy { outline("Attach pages", "M20 11.2 L11.5 19.7 A4.6 4.6 0 0 1 5 13.2 L13.6 4.6 A3 3 0 0 1 17.8 8.8 L9.5 17.1 A1.4 1.4 0 0 1 7.5 15.1 L15 7.6") }
    val Terminal by lazy { outline("Python code", "M4 6 Q4 4 6 4 H18 Q20 4 20 6 V18 Q20 20 18 20 H6 Q4 20 4 18 Z M8 10 L11 12.5 L8 15 M13 15 H16.5") }
    val Translate by lazy { outline("Translate", "M4 6 H14 M9 4 V6 M12 6 C11 10 8.5 13.5 5 15.5 M6.5 9.5 C8 11.5 10.2 13.5 13 15 M13.5 20 L17 11 L20.5 20 M14.8 17 H19.2") }
    val Swap by lazy { outline("Swap languages", "M5 8 H19 M15.5 4.5 L19 8 L15.5 11.5 M19 16 H5 M8.5 12.5 L5 16 L8.5 19.5") }
    // Upright symmetrical fountain-pen nib with ink slit, breather hole, and base collar
    val Draw by lazy {
        outline(
            "Draw",
            "M8.5 17.5 L5.5 11.2 L12 2.8 L18.5 11.2 L15.5 17.5 " +
                "M7.5 17.5 H16.5 V21 H7.5 Z " +
                "M12 2.8 V11.2 " +
                "M13.6 12.8 A1.6 1.6 0 1 1 10.4 12.8 A1.6 1.6 0 1 1 13.6 12.8",
        )
    }
    val Eraser by lazy { outline("Eraser", "M15.2 4.8 L20.2 9.8 Q21 10.6 20.2 11.4 L12.4 19.2 Q11.6 20 10.5 20 H6.5 L3.8 17.3 Q3 16.5 3.8 15.7 L13.6 4.8 Q14.4 4 15.2 4.8 Z M9 10.5 L14.5 16 M12.5 20 H20.5") }
    val Undo by lazy { outline("Undo", "M7 7 H14.5 A5.5 5.5 0 1 1 14.5 18 H9 M7 7 L10.5 3.5 M7 7 L10.5 10.5") }
    val ReadAloud by lazy { outline("Read aloud", "M4 9.5 H8 L13.5 5 V19 L8 14.5 H4 Q3 14.5 3 13.5 V10.5 Q3 9.5 4 9.5 Z M16.8 8.8 A4.8 4.8 0 0 1 16.8 15.2 M19.4 6.2 A8.4 8.4 0 0 1 19.4 17.8") }
    val Stop by lazy { outline("Stop", "M6.5 6.5 H17.5 Q18.5 6.5 18.5 7.5 V16.5 Q18.5 17.5 17.5 17.5 H6.5 Q5.5 17.5 5.5 16.5 V7.5 Q5.5 6.5 6.5 6.5 Z") }
    val SkipPrevious by lazy { outline("Previous sentence", "M6 6 V18 M18 6 L9.5 12 L18 18 Z") }
    val SkipNext by lazy { outline("Next sentence", "M6 6 L14.5 12 L6 18 Z M18 6 V18") }
}

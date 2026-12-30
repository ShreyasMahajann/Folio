package com.shreyas.pdfreader.ui.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/** Original icons. The core Material icon set has none of these. */
object ReaderIcons {

    val Bookmark: ImageVector by lazy { ribbon("Bookmark", filled = true) }
    val BookmarkOutline: ImageVector by lazy { ribbon("BookmarkOutline", filled = false) }

    /** A marker pen over a line. */
    val Highlighter: ImageVector by lazy {
        ImageVector.Builder("Highlighter", defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f)
            .path(stroke = SolidColor(Color.Black), strokeLineWidth = 1.8f, strokeLineJoin = StrokeJoin.Round) {
                moveTo(15f, 3.5f)
                lineTo(20.5f, 9f)
                lineTo(12f, 17.5f)
                lineTo(6.5f, 17.5f)
                lineTo(6.5f, 12f)
                close()
            }
            .path(stroke = SolidColor(Color.Black), strokeLineWidth = 1.8f, strokeLineCap = StrokeCap.Round) {
                moveTo(4f, 21f)
                horizontalLineToRelative(16f)
            }
            .build()
    }

    /** A sheet of paper with a folded corner and two lines of text. */
    val Note: ImageVector by lazy {
        ImageVector.Builder("Note", defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f)
            .path(stroke = SolidColor(Color.Black), strokeLineWidth = 1.8f, strokeLineJoin = StrokeJoin.Round) {
                moveTo(5f, 4f)
                horizontalLineToRelative(14f)
                verticalLineToRelative(10f)
                lineToRelative(-6f, 6f)
                horizontalLineToRelative(-8f)
                close()
                moveTo(19f, 14f)
                horizontalLineToRelative(-6f)
                verticalLineToRelative(6f)
            }
            .path(stroke = SolidColor(Color.Black), strokeLineWidth = 1.8f, strokeLineCap = StrokeCap.Round) {
                moveTo(8.5f, 8.5f)
                horizontalLineToRelative(7f)
                moveTo(8.5f, 12f)
                horizontalLineToRelative(4f)
            }
            .build()
    }

    /** Two bars. */
    val Pause: ImageVector by lazy {
        ImageVector.Builder("Pause", defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f)
            .path(fill = SolidColor(Color.Black)) {
                moveTo(7f, 5f)
                horizontalLineToRelative(3.5f)
                verticalLineToRelative(14f)
                horizontalLineToRelative(-3.5f)
                close()
                moveTo(13.5f, 5f)
                horizontalLineToRelative(3.5f)
                verticalLineToRelative(14f)
                horizontalLineToRelative(-3.5f)
                close()
            }
            .build()
    }

    val Headphones: ImageVector by lazy {
        ImageVector.Builder("Headphones", defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f)
            .path(stroke = SolidColor(Color.Black), strokeLineWidth = 1.8f, strokeLineJoin = StrokeJoin.Round) {
                moveTo(4f, 15f)
                verticalLineToRelative(-3f)
                arcToRelative(8f, 8f, 0f, isMoreThanHalf = false, isPositiveArc = true, dx1 = 16f, dy1 = 0f)
                verticalLineToRelative(3f)
                moveTo(4f, 14f)
                horizontalLineToRelative(3.5f)
                verticalLineToRelative(6f)
                horizontalLineToRelative(-3.5f)
                close()
                moveTo(16.5f, 14f)
                horizontalLineToRelative(3.5f)
                verticalLineToRelative(6f)
                horizontalLineToRelative(-3.5f)
                close()
            }
            .build()
    }

    /** An open circle with an arrow, clockwise. The number of seconds goes inside. */
    val Turn: ImageVector by lazy {
        ImageVector.Builder("Turn", defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f)
            .path(stroke = SolidColor(Color.Black), strokeLineWidth = 1.5f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(12f, 3.5f)
                arcToRelative(9f, 9f, 0f, isMoreThanHalf = true, isPositiveArc = false, dx1 = 9f, dy1 = 9f)
                moveTo(12f, 1f)
                lineToRelative(3f, 2.5f)
                lineToRelative(-3f, 2.5f)
            }
            .build()
    }

    private fun ribbon(name: String, filled: Boolean): ImageVector =
        ImageVector.Builder(name, defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f)
            .path(
                fill = if (filled) SolidColor(Color.Black) else null,
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.8f,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(7f, 4f)
                horizontalLineToRelative(10f)
                verticalLineToRelative(16f)
                lineToRelative(-5f, -3.5f)
                lineToRelative(-5f, 3.5f)
                close()
            }
            .build()
}

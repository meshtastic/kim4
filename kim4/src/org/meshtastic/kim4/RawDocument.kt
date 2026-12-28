/*
 * Copyright (c) 2026 Meshtastic LLC
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 *
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package org.meshtastic.kim4

/**
 * A decoded im4 image.
 *
 * Coordinates are cells from the top left. A point may lie outside the image by up to an eighth of its size, at least 1
 * and at most 16 cells, so a renderer clips to the canvas.
 */
internal class RawDocument(
    /** Width in cells, 1 to 256. */
    val width: Int,
    /** Height in cells, 1 to 256. */
    val height: Int,
    /** Where the document's colors come from. */
    val profile: Profile,
    /** The colors of the figures' styles, as entries for [Profile.argb]. */
    val palette: List<Int>,
    /** An index into [palette], or null when the image is transparent. */
    val background: Int?,
    /** The style a figure has until the document changes it. */
    val initialStyle: RawStyle,
    /** What to draw, bottom to top. */
    val figures: List<RawFigure>,
    /** Bits the document takes without its END, which is optional when it needs a byte of its own. */
    val contentBits: Int,
)

/** The center of cell ([x], [y]). */
internal data class RawPoint(val x: Int, val y: Int) {
    fun moved(dx: Int, dy: Int) = RawPoint(x + dx, y + dy)
}

/**
 * How to paint a figure. [fill] and [stroke] index [RawDocument.palette], and null paints none. The fill goes under the
 * stroke, which is [strokeWidth] cells wide.
 */
internal data class RawStyle(val fill: Int?, val stroke: Int?, val strokeWidth: Int)

/** One thing to draw. */
internal sealed interface RawFigure {
    /** A bitmap with its top left cell at ([x], [y]). */
    class Raster(
        val x: Int,
        val y: Int,
        val width: Int,
        val height: Int,
        /** Entries for [Profile.argb], row by row. These are not indexes into [RawDocument.palette]. */
        val pixels: IntArray,
        /** The entry in [pixels] that is not painted, or null when all are. */
        val transparent: Int?,
    ) : RawFigure

    /** A figure painted with a [style]. */
    sealed interface Styled : RawFigure {
        val style: RawStyle
    }

    /** A disc in the stroke color, as many cells across as the stroke is wide. */
    data class Dot(override val style: RawStyle, val point: RawPoint) : Styled

    /** A straight line. */
    data class Line(override val style: RawStyle, val start: RawPoint, val end: RawPoint) : Styled

    /**
     * A parallelogram or an [ellipse].
     *
     * The parallelogram's corners are [first], [third], [second], and first + second - third. The ellipse has its axis
     * from [first] to [second], and its other semi-axis is the distance of [third] from that axis.
     */
    data class Area(
        override val style: RawStyle,
        val ellipse: Boolean,
        val first: RawPoint,
        val second: RawPoint,
        val third: RawPoint,
    ) : Styled

    /** Straight lines through [points], back to the first when [closed]. */
    data class Path(override val style: RawStyle, val points: List<RawPoint>, val closed: Boolean) : Styled

    /**
     * A quadratic curve from [start] to [end] whose midpoint lies [depth] cells from the chord, to the right of the
     * direction of travel on screen. [closed] adds the chord.
     */
    data class Wave(
        override val style: RawStyle,
        val start: RawPoint,
        val end: RawPoint,
        val depth: Int,
        val closed: Boolean,
    ) : Styled

    /**
     * Text in a box from [origin] that is [width] cells wide, or runs to the right edge when null. The stroke color
     * paints the glyphs and the fill color the area behind the lines.
     */
    data class Text(
        override val style: RawStyle,
        val origin: RawPoint,
        val width: Int?,
        val fontSize: Int,
        val align: Im4Align,
        val text: String,
        val font: RawFont,
    ) : Styled

    /** Figures that were sent as one. Each carries the style to paint it with. */
    data class Group(override val style: RawStyle, val figures: List<Styled>) : Styled
}

/** Which edge of its box text sits against, in the order the format numbers them. */
internal enum class Im4Align {
    Left,
    Center,
    Right,
}

/** The typeface of a [RawFigure.Text]. */
internal data class RawFont(
    val family: Im4FontFamily = Im4FontFamily.Sans,
    val bold: Boolean = false,
    val italic: Boolean = false,
)

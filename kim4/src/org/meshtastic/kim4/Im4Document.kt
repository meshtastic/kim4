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
public class Im4Document internal constructor(
    /** Width in cells, 1 to 256. */
    public val width: Int,
    /** Height in cells, 1 to 256. */
    public val height: Int,
    /** Where the document's colors come from. */
    public val profile: Im4Profile,
    /** The colors of the figures' styles, as entries for [Im4Profile.argb]. */
    public val palette: List<Int>,
    /** An index into [palette], or null when the image is transparent. */
    public val background: Int?,
    /** The style a figure has until the document changes it. */
    public val initialStyle: Im4Style,
    /** What to draw, bottom to top. */
    public val figures: List<Im4Figure>,
)

/** The center of cell ([x], [y]). */
public data class Im4Point(public val x: Int, public val y: Int) {
    internal fun moved(dx: Int, dy: Int) = Im4Point(x + dx, y + dy)
}

/**
 * How to paint a figure. [fill] and [stroke] index [Im4Document.palette], and null paints none. The fill goes under the
 * stroke, which is [strokeWidth] cells wide.
 */
public data class Im4Style(public val fill: Int?, public val stroke: Int?, public val strokeWidth: Int)

/** One thing to draw. */
public sealed interface Im4Figure {
    /** A bitmap with its top left cell at ([x], [y]). */
    public class Raster internal constructor(
        public val x: Int,
        public val y: Int,
        public val width: Int,
        public val height: Int,
        /** Entries for [Im4Profile.argb], row by row. These are not indexes into [Im4Document.palette]. */
        public val pixels: IntArray,
        /** The entry in [pixels] that is not painted, or null when all are. */
        public val transparent: Int?,
    ) : Im4Figure

    /** A figure painted with a [style]. */
    public sealed interface Styled : Im4Figure {
        public val style: Im4Style
    }

    /** A disc in the stroke color, as many cells across as the stroke is wide. */
    public data class Dot(override val style: Im4Style, public val point: Im4Point) : Styled

    /** A straight line. */
    public data class Line(override val style: Im4Style, public val start: Im4Point, public val end: Im4Point) : Styled

    /**
     * A parallelogram or an [ellipse].
     *
     * The parallelogram's corners are [first], [third], [second], and first + second - third. The ellipse has its axis
     * from [first] to [second], and its other semi-axis is the distance of [third] from that axis.
     */
    public data class Area(
        override val style: Im4Style,
        public val ellipse: Boolean,
        public val first: Im4Point,
        public val second: Im4Point,
        public val third: Im4Point,
    ) : Styled

    /** Straight lines through [points], back to the first when [closed]. */
    public data class Path(
        override val style: Im4Style,
        public val points: List<Im4Point>,
        public val closed: Boolean,
    ) : Styled

    /**
     * A quadratic curve from [start] to [end] whose midpoint lies [depth] cells from the chord, to the right of the
     * direction of travel on screen. [closed] adds the chord.
     */
    public data class Wave(
        override val style: Im4Style,
        public val start: Im4Point,
        public val end: Im4Point,
        public val depth: Int,
        public val closed: Boolean,
    ) : Styled

    /**
     * Text in a box from [origin] that is [width] cells wide, or runs to the right edge when null. The stroke color
     * paints the glyphs and the fill color the area behind the lines.
     */
    public data class Text(
        override val style: Im4Style,
        public val origin: Im4Point,
        public val width: Int?,
        public val fontSize: Int,
        public val align: Im4Align,
        public val text: String,
        public val font: Im4Font,
    ) : Styled

    /** Figures that were sent as one. Each carries the style to paint it with. */
    public data class Group(override val style: Im4Style, public val figures: List<Styled>) : Styled
}

/** Which edge of its box text sits against. */
public enum class Im4Align {
    Left,
    Center,
    Right,
}

/** The kind of typeface to draw text in. The renderer picks the typeface. */
public enum class Im4FontFamily {
    Sans,
    Serif,
    Monospace,
}

/** The typeface of a [Im4Figure.Text]. */
public data class Im4Font(
    public val family: Im4FontFamily = Im4FontFamily.Sans,
    public val bold: Boolean = false,
    public val italic: Boolean = false,
)

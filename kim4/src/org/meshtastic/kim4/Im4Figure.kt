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

import kotlin.math.ceil

/** One thing to draw: an [Im4Shape], an [Im4Text] or an [Im4Raster]. */
public sealed interface Im4Figure

/**
 * An outline to fill with [fillArgb], then stroke with [strokeArgb]. Either is 0 when it paints nothing.
 *
 * Fill with the non-zero rule. Stroke with square caps, and mitered joins with a miter limit of 4.
 */
public class Im4Shape internal constructor(
    public val fillArgb: Int,
    public val strokeArgb: Int,
    /** In cells. */
    public val strokeWidth: Float,
    private val outline: Outline,
) : Im4Figure {
    /** Sends the outline to [sink], as one contour that starts with a move. */
    public fun trace(sink: Im4PathSink) {
        outline.trace(sink)
    }

    override fun toString(): String =
        "Im4Shape(fill=${fillArgb.toHexString()}, stroke=${strokeArgb.toHexString()}, strokeWidth=$strokeWidth)"
}

/** Receives an outline. Its functions match those of the path types in Compose, Android, Core Graphics and Skia. */
public interface Im4PathSink {
    public fun moveTo(x: Float, y: Float)

    public fun lineTo(x: Float, y: Float)

    /** A quadratic curve to ([x], [y]) with one control point. */
    public fun quadTo(controlX: Float, controlY: Float, x: Float, y: Float)

    /** A cubic curve to ([x], [y]) with two control points. */
    public fun cubicTo(control1X: Float, control1Y: Float, control2X: Float, control2Y: Float, x: Float, y: Float)

    /** Closes the contour with a straight line to where it started. */
    public fun close()
}

/** A bitmap whose top left cell is at column [x], row [y]. Each pixel covers one cell; draw them unsmoothed. */
public class Im4Raster internal constructor(
    public val x: Int,
    public val y: Int,
    public val width: Int,
    public val height: Int,
    internal val pixels: IntArray,
) : Im4Figure {
    /** The color at [column] and [row] of this bitmap, or 0 when that cell is not painted. */
    public fun argb(column: Int, row: Int): Int {
        if (column !in 0 until width || row !in 0 until height) return 0
        return pixels[row * width + column]
    }

    /** A copy of the colors, row by row. */
    public fun toArgbArray(): IntArray = pixels.copyOf()

    override fun toString(): String = "Im4Raster(${width}x$height at $x,$y)"
}

/**
 * Text in a box whose top left corner is ([x], [y]) and that is [boxWidth] wide.
 *
 * [layout] breaks it into lines and places them. [boxArgb] fills the box behind the lines and [glyphArgb] paints the
 * glyphs. Either is 0 when it paints nothing.
 */
public class Im4Text internal constructor(
    public val text: String,
    public val x: Float,
    public val y: Float,
    public val boxWidth: Float,
    public val fontSize: Float,
    public val fontFamily: Im4FontFamily,
    public val bold: Boolean,
    public val italic: Boolean,
    public val glyphArgb: Int,
    public val boxArgb: Int,
    private val align: Im4Align,
    private val imageHeight: Int,
) : Im4Figure {
    /**
     * Breaks the text into lines that fit the box, at line feeds, at spaces, and inside a word that is wider than the
     * box, and places each one.
     *
     * [measureWidth] gives the width in cells of a piece of text on one line, trailing spaces included, in the font the
     * figure is drawn with.
     */
    public fun layout(measureWidth: (String) -> Float): Im4TextLayout {
        val lineHeight = ceil(fontSize * LINE_HEIGHT)
        // This centers capitals of the usual height in the line.
        val baseline = (lineHeight + CAP_HEIGHT * fontSize) / 2
        val lines = wrapText(text, boxWidth, measureWidth)
        val placed = lines.mapIndexedNotNull { index, line ->
            val top = y + index * lineHeight
            if (line.isEmpty() || top >= imageHeight) return@mapIndexedNotNull null
            val indent =
                when (align) {
                    Im4Align.Left -> 0f
                    Im4Align.Center -> (boxWidth - measureWidth(line)) / 2
                    Im4Align.Right -> boxWidth - measureWidth(line)
                }
            Im4TextLine(line, x + indent, top + baseline)
        }
        return Im4TextLayout(lines.size * lineHeight, placed)
    }

    override fun toString(): String = "Im4Text($text)"

    internal companion object {
        /** Those of Inter, the font the format is designed around: cap height, plus its descent above and below. */
        const val CAP_HEIGHT = 0.727f
        const val LINE_HEIGHT = 1.209f
    }
}

/** An [Im4Text] broken into lines for one font. */
public class Im4TextLayout internal constructor(
    /** The height of the box to fill with [Im4Text.boxArgb]. */
    public val boxHeight: Float,
    /** The lines to draw, top to bottom. Blank lines and those below the image are left out. */
    public val lines: List<Im4TextLine>,
) {
    override fun toString(): String = "Im4TextLayout($lines)"
}

/** A line of text to draw from the left end of its baseline, which is at ([x], [baseline]). */
public class Im4TextLine internal constructor(
    public val text: String,
    public val x: Float,
    public val baseline: Float,
) {
    override fun toString(): String = "Im4TextLine($text at $x,$baseline)"
}

/** Which edge of its box each line of text sits against. */
public enum class Im4Align {
    // The order the format numbers them in.
    Left,
    Center,
    Right,
}

/** The kind of typeface to draw text in. */
public enum class Im4FontFamily {
    Sans,
    Serif,
    Monospace,
}

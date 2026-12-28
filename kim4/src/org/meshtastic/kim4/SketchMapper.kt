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

import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt

private const val MAX_SIDE = 256

/** The grid a sketch is mapped to, and how far in cells a thinned stroke may stray from the one drawn. */
internal class Grid(val width: Int, val height: Int, val epsilon: Double)

/** The grid with [longSide] cells along the longer side of a [width] x [height] sketch. */
internal fun gridFor(longSide: Int, width: Float, height: Float, epsilon: Double): Grid {
    val long = longSide.coerceIn(1, MAX_SIDE)
    val short = max(1, (long * minOf(width, height) / max(width, height)).roundToInt())
    return if (width >= height) Grid(long, short, epsilon) else Grid(short, long, epsilon)
}

/**
 * The sketch as a document on [grid]. [photo] is the sketch's photo at the grid's size, drawn under everything, and
 * [overBase] leaves the background unpainted. [RawDocument.contentBits] is 0, as nothing is encoded yet.
 */
internal fun Im4Sketch.toDocument(grid: Grid, photo: PhotoRaster?, overBase: Boolean): RawDocument =
    SketchMapper(this, grid).document(photo, overBase)

private class SketchMapper(private val sketch: Im4Sketch, private val grid: Grid) {
    private val profile = Profile.Rgb4096
    private val palette = mutableListOf(profile.whiteEntry)
    private val scaleX = grid.width / sketch.width
    private val scaleY = grid.height / sketch.height
    private val scale = max(grid.width, grid.height) / max(sketch.width, sketch.height)

    fun document(photo: PhotoRaster?, overBase: Boolean): RawDocument {
        val background = if (overBase) null else color(sketch.backgroundArgb)
        val initialStyle = RawStyle(fill = null, stroke = paletteIndex(profile.blackEntry), strokeWidth = 1)
        val figures = mutableListOf<RawFigure>()
        if (photo != null) {
            require(photo.width == grid.width && photo.height == grid.height) { "The photo is not the grid's size" }
            figures += RawFigure.Raster(0, 0, photo.width, photo.height, photo.entries, transparent = null)
        }
        sketch.elements.mapNotNullTo(figures, ::figure)
        return RawDocument(
            grid.width,
            grid.height,
            profile,
            palette,
            background,
            initialStyle,
            figures,
            contentBits = 0,
        )
    }

    /** The figure for [element], or null when it paints nothing. */
    private fun figure(element: SketchElement): RawFigure.Styled? = when (element) {
        is SketchElement.Stroke -> stroke(element)
        is SketchElement.Line -> line(element)
        is SketchElement.Box -> box(element)
        is SketchElement.Dot -> dot(point(element.center), color(element.argb), length(element.diameter))
        is SketchElement.Label -> label(element)
    }

    private fun stroke(stroke: SketchElement.Stroke): RawFigure.Styled? {
        val line = color(stroke.strokeArgb)
        val fill = if (stroke.closed) color(stroke.fillArgb) else null
        val width = length(stroke.strokeWidth)
        val points = mutableListOf<RawPoint>()
        for (at in stroke.points) {
            val point = point(at)
            if (points.lastOrNull() != point) points += point
        }
        if (stroke.closed && points.size > 1 && points.last() == points.first()) points.removeAt(points.lastIndex)
        if (points.size < 3) return segment(points.first(), points.last(), line ?: fill, width)
        if (line == null && fill == null) return null
        return RawFigure.Path(RawStyle(fill, line, width), points, stroke.closed)
    }

    private fun line(line: SketchElement.Line): RawFigure.Styled? {
        val start = point(line.start)
        val end = point(line.end)
        val color = color(line.argb)
        val width = length(line.strokeWidth)
        val shaft = segment(start, end, color, width)
        if (!line.arrow || shaft !is RawFigure.Line) return shaft
        // The head is measured in cells, so that it stays 3 times as long as the stroke is drawn wide.
        val head =
            arrowHead(start.middle(), end.middle(), (ARROW_HEAD * width).toFloat()).map {
                RawFigure.Line(shaft.style, end, cell(it.x, it.y))
            }
        return RawFigure.Group(shaft.style, listOf(shaft) + head)
    }

    private fun box(box: SketchElement.Box): RawFigure.Styled? {
        val line = color(box.strokeArgb)
        val fill = color(box.fillArgb)
        val width = length(box.strokeWidth)
        val (left, top) = point(box.topLeft)
        var (right, bottom) = point(box.bottomRight)
        if (left == right || top == bottom) {
            return segment(RawPoint(left, top), RawPoint(right, bottom), line ?: fill, width)
        }
        if (line == null && fill == null) return null
        val style = RawStyle(fill, line, width)
        if (!box.ellipse) {
            return RawFigure.Area(
                style,
                ellipse = false,
                RawPoint(left, top),
                RawPoint(right, bottom),
                RawPoint(left, bottom),
            )
        }
        // The axis needs a row of cells midway between the top and the bottom.
        if ((top + bottom) % 2 != 0) bottom += if (bottom < last(grid.height)) 1 else -1
        if (top == bottom) return segment(RawPoint(left, top), RawPoint(right, top), line ?: fill, width)
        val middle = (top + bottom) / 2
        return RawFigure.Area(
            style,
            ellipse = true,
            RawPoint(left, middle),
            RawPoint(right, middle),
            RawPoint(left, top),
        )
    }

    private fun label(label: SketchElement.Label): RawFigure.Text? {
        val glyphs = color(label.argb)
        val box = color(label.boxArgb)
        if (glyphs == null && box == null) return null
        val width = label.boxWidth?.let { length(it).coerceAtMost(grid.width) }
        return RawFigure.Text(
            RawStyle(box, glyphs, 1),
            point(label.origin),
            width,
            length(label.fontSize),
            label.align,
            label.text,
            RawFont(),
        )
    }

    /** A line, or a dot when both ends are one cell. */
    private fun segment(start: RawPoint, end: RawPoint, color: Int?, width: Int): RawFigure.Styled? {
        if (start == end) return dot(start, color, width)
        return if (color == null) null else RawFigure.Line(RawStyle(null, color, width), start, end)
    }

    private fun dot(point: RawPoint, color: Int?, width: Int): RawFigure.Dot? =
        if (color == null) null else RawFigure.Dot(RawStyle(null, color, width), point)

    private fun point(at: SketchPoint): RawPoint = cell(at.x * scaleX, at.y * scaleY)

    /** A point names the center of a cell, so a position falls in the cell at its floor. */
    private fun cell(x: Float, y: Float) = RawPoint(
        floor(x).toInt().coerceIn(-margin(grid.width), last(grid.width)),
        floor(y).toInt().coerceIn(-margin(grid.height), last(grid.height)),
    )

    private fun RawPoint.middle() = SketchPoint(x + 0.5f, y + 0.5f)

    /** How far outside the image the format lets a point lie. */
    private fun margin(size: Int) = ((size + 7) / 8).coerceIn(1, 16)

    private fun last(size: Int) = size + margin(size) - 1

    private fun length(value: Float): Int = (value * scale).roundToInt().coerceIn(1, max(grid.width, grid.height))

    /** The palette index of [argb] at 4 bits a channel, or null when it paints nothing. */
    private fun color(argb: Int): Int? {
        if (!paints(argb)) return null
        fun level(shift: Int) = ((argb ushr shift and 0xff) + 8) / 17
        return paletteIndex(level(16) shl 8 or (level(8) shl 4) or level(0))
    }

    private fun paletteIndex(entry: Int): Int {
        val known = palette.indexOf(entry)
        if (known >= 0) return known
        palette += entry
        return palette.lastIndex
    }
}

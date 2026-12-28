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

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt

private const val MAX_SIDE = 256

/** How many straight pieces stand for a curve when its distance from a stroke is measured. */
private const val CURVE_STEPS = 64

/** The fewest points of a thinned stroke that a wave may replace. */
private const val WAVE_POINTS = 4

/** Keeps a box that ends at the edge of the sketch from counting as past it on a rounding error. */
private const val INSIDE_SLACK = 1e-2f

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
 *
 * The profile is `mono` when every color is black or white, `grayscale16` when every color is one of its grays, and
 * rgb4096 otherwise.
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
        return inSmallestProfile(background, initialStyle, figures)
    }

    /** Figures are built with rgb4096 entries, and moved to a smaller profile when it has all their colors. */
    private fun inSmallestProfile(background: Int?, initialStyle: RawStyle, figures: List<RawFigure>): RawDocument {
        val pixels = figures.filterIsInstance<RawFigure.Raster>().flatMapTo(mutableSetOf()) { it.pixels.asList() }
        val used = palette + pixels
        val smaller =
            listOf(Profile.Mono, Profile.Grayscale16).firstOrNull { candidate ->
                used.all { entryIn(candidate, it) >= 0 }
            }
        val chosen = smaller ?: profile
        fun entry(rgb: Int) = if (smaller == null) rgb else entryIn(smaller, rgb)
        val moved =
            figures.map { figure ->
                if (figure is RawFigure.Raster) {
                    val cells = IntArray(figure.pixels.size) { entry(figure.pixels[it]) }
                    RawFigure.Raster(figure.x, figure.y, figure.width, figure.height, cells, figure.transparent)
                } else {
                    figure
                }
            }
        return RawDocument(
            grid.width,
            grid.height,
            chosen,
            palette.map(::entry),
            background,
            initialStyle,
            moved,
            contentBits = 0,
        )
    }

    /** The entry of [target] that is exactly the color of the rgb4096 entry [rgb], or -1. */
    private fun entryIn(target: Profile, rgb: Int): Int {
        val color = profile.argb(rgb) and 0xffffff
        return checkNotNull(target.colors) { "A fixed profile has a table" }.indexOf(color)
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
        val drawn = stroke.points.map { SketchPoint(it.x * scaleX, it.y * scaleY) }
        val points = mutableListOf<RawPoint>()
        for (at in thin(drawn, grid.epsilon)) {
            val point = cell(at.x, at.y)
            if (points.lastOrNull() != point) points += point
        }
        if (stroke.closed && points.size > 1 && points.last() == points.first()) points.removeAt(points.lastIndex)
        if (points.size < 3) return segment(points.first(), points.last(), line ?: fill, width)
        if (line == null && fill == null) return null
        val path = RawFigure.Path(RawStyle(fill, line, width), points, stroke.closed)
        if (stroke.closed || points.size < WAVE_POINTS) return path
        val wave = wave(path, drawn) ?: return path
        return if (bitsOf(path, grid.width, grid.height) < bitsOf(wave, grid.width, grid.height)) path else wave
    }

    /** The curve from the first point of [path] to its last that stays by every point [drawn], or null. */
    private fun wave(path: RawFigure.Path, drawn: List<SketchPoint>): RawFigure.Wave? {
        val start = path.points.first()
        val end = path.points.last()
        val from = start.middle()
        val dx = (end.x - start.x).toFloat()
        val dy = (end.y - start.y).toFloat()
        val length = hypot(dx, dy)
        if (length == 0f) return null

        // Depth is to the right of the direction of travel, which on screen is (-dy, dx).
        fun offChord(at: SketchPoint) = ((at.x - from.x) * -dy + (at.y - from.y) * dx) / length
        val deepest = drawn.maxBy { abs(offChord(it)) }
        val depth = offChord(deepest).roundToInt().coerceIn(-max(grid.width, grid.height), max(grid.width, grid.height))
        if (depth == 0) return null
        val control =
            SketchPoint(from.x + dx / 2 - dy * 2 * depth / length, from.y + dy / 2 + dx * 2 * depth / length)
        val to = end.middle()
        val curve =
            List(CURVE_STEPS + 1) {
                val t = it.toFloat() / CURVE_STEPS
                val a = (1 - t) * (1 - t)
                val b = 2 * t * (1 - t)
                val c = t * t
                SketchPoint(a * from.x + b * control.x + c * to.x, a * from.y + b * control.y + c * to.y)
            }
        val reach = grid.epsilon + 0.5
        val follows = drawn.all { at -> curve.zipWithNext().any { distance(at, it.first, it.second) <= reach } }
        return if (follows) RawFigure.Wave(path.style, start, end, depth, closed = false) else null
    }

    private fun line(line: SketchElement.Line): RawFigure.Styled? {
        val start = point(line.start)
        val end = point(line.end)
        val color = color(line.argb)
        val width = length(line.strokeWidth)
        val shaft = segment(start, end, color, width)
        if (!line.arrow || shaft !is RawFigure.Line) return shaft
        // The head is measured in cells, so that it stays 3 times as long as the stroke is drawn wide.
        val (left, right) =
            arrowHead(start.middle(), end.middle(), (ARROW_HEAD * width).toFloat()).map { cell(it.x, it.y) }
        // One path, so that the two strokes meet in a mitered point and not in two square ends.
        val points = listOf(left, end, right).let { all -> all.filterIndexed { i, p -> i == 0 || p != all[i - 1] } }
        val head =
            if (points.size < 3) {
                RawFigure.Line(shaft.style, points.first(), points.last())
            } else {
                RawFigure.Path(shaft.style, points, closed = false)
            }
        return RawFigure.Group(shaft.style, listOf(RawFigure.Line(shaft.style, start, neck(start, end, width)), head))
    }

    /**
     * Where the shaft of an arrow stops. Its square end at [end] would show on both sides of the point, so it stops
     * [width] cells short, which the head still covers. A shaft no longer than that keeps its end.
     */
    private fun neck(start: RawPoint, end: RawPoint, width: Int): RawPoint {
        val dx = (end.x - start.x).toFloat()
        val dy = (end.y - start.y).toFloat()
        val length = hypot(dx, dy)
        val tip = end.middle()
        val neck = cell(tip.x - dx / length * width, tip.y - dy / length * width)
        val forward = (neck.x - start.x) * dx + (neck.y - start.y) * dy
        return if (forward > 0) neck else end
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
        val wide = label.boxWidth ?: max(sketch.width - label.origin.x, 0f)
        // How far across its box the edge that the lines sit against is.
        val share =
            when (label.align) {
                Im4Align.Left -> 0f
                Im4Align.Center -> 0.5f
                Im4Align.Right -> 1f
            }
        val anchor = (label.origin.x + share * wide) * scaleX
        val inside = label.origin.x >= 0 && label.origin.x + wide <= sketch.width + INSIDE_SLACK
        // A font measures no line wider than its size for each UTF-16 unit.
        val longest = label.text.split('\n').maxOf { it.length }
        var size = length(label.fontSize)
        while (true) {
            // As many cells for each cell of font as in the sketch, or more, so that no font breaks a line sooner.
            val needed = ceil(wide * size / label.fontSize).toInt()
            // Cut to the image before the box is placed, so that it stays around its anchor.
            val width = if (label.boxWidth == null) needed else needed.coerceIn(1, grid.width)
            val left = if (share == 0f) label.origin.x * scaleX else anchor - share * width + 0.5f
            val origin = cell(left, label.origin.y * scaleY)
            val room = if (label.boxWidth == null) grid.width - origin.x else grid.width
            val inGrid = origin.x >= 0 && origin.x + width <= grid.width
            val whole = needed <= room && (inGrid || (!inside && size <= label.fontSize * scale))
            // Without a box from the caller, text that surely stays on its line needs no more room than that.
            val short = label.boxWidth == null && longest * size <= minOf(needed, room)
            if (whole || short || size == 1) {
                // At the smallest font the box moves in from the edge instead.
                val x =
                    if (whole || short || !inside) origin.x else minOf(origin.x, grid.width - width).coerceAtLeast(0)
                val boxed = label.boxWidth?.let { width }
                return RawFigure.Text(
                    RawStyle(box, glyphs, 1),
                    RawPoint(x, raised(label, wide, size, boxed ?: (grid.width - x), origin.y)),
                    boxed,
                    size,
                    label.align,
                    label.text,
                    RawFont(),
                )
            }
            size--
        }
    }

    /** [y], or higher when a line that the sketch shows might end below the grid. */
    private fun raised(label: SketchElement.Label, wide: Float, size: Int, width: Int, y: Int): Int {
        if (label.origin.y < 0) return y
        fun atMost(box: Float, font: Float) = wrapText(label.text, box) { it.length * font }.size
        val under = (sketch.height + INSIDE_SLACK - label.origin.y) / (label.fontSize * Im4Text.LINE_HEIGHT)
        val lines =
            minOf(floor(under).toInt(), atMost(wide, label.fontSize), atMost(width.toFloat(), size.toFloat()))
        if (lines <= 0) return y
        return minOf(y, max(0, grid.height - lines * ceil(size * Im4Text.LINE_HEIGHT).toInt()))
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

/** Ramer-Douglas-Peucker: the fewest of [points] whose lines pass within [tolerance] of all the others. */
private fun thin(points: List<SketchPoint>, tolerance: Double): List<SketchPoint> {
    if (points.size < 3) return points
    val kept = BooleanArray(points.size)
    kept[0] = true
    kept[points.lastIndex] = true
    // A stack of spans, so that a long stroke does not overflow the call stack.
    val spans = mutableListOf(0 to points.lastIndex)
    while (spans.isNotEmpty()) {
        val (first, last) = spans.removeAt(spans.lastIndex)
        var farthest = -1
        var most = tolerance.toFloat()
        for (i in first + 1 until last) {
            val away = distance(points[i], points[first], points[last])
            if (away > most) {
                most = away
                farthest = i
            }
        }
        if (farthest >= 0) {
            kept[farthest] = true
            spans += first to farthest
            spans += farthest to last
        }
    }
    return points.filterIndexed { i, _ -> kept[i] }
}

/** From [at] to the nearest point of the segment from [a] to [b]. */
private fun distance(at: SketchPoint, a: SketchPoint, b: SketchPoint): Float {
    val dx = b.x - a.x
    val dy = b.y - a.y
    val squared = dx * dx + dy * dy
    val along = if (squared == 0f) 0f else (((at.x - a.x) * dx + (at.y - a.y) * dy) / squared).coerceIn(0f, 1f)
    return hypot(at.x - a.x - along * dx, at.y - a.y - along * dy)
}

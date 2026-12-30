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

// Ported from jp-bennett/im4: Copyright (c) 2025 zjs81, Copyright (c) 2026 Jonathan Bennett. MIT, see LICENSE-im4.

package org.meshtastic.kim4

import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

private const val OP_SET_FILL = 1
private const val OP_SET_STROKE = 2
private const val OP_SET_STROKE_WIDTH = 3
private const val OP_DOT = 4
private const val OP_LINE = 5
private const val OP_RECT = 6
private const val OP_ELLIPSE = 7
private const val OP_RECT_AXIS_ALIGNED = 8
private const val OP_PATH_ABSOLUTE = 9
private const val OP_PATH_DELTA = 10
private const val OP_WAVE = 11
private const val OP_REPEAT_LAST = 12
private const val OP_ELLIPSE_AXIS_ALIGNED = 13
private const val OP_REPEAT_SHORT = 14
private const val OP_EXTENDED = 15

private const val EXT_LINE_DELTA = 0
private const val EXT_LINE_AXIS_DELTA = 1
private const val EXT_AREA_DELTA = 2
private const val EXT_WAVE_DELTA = 3
private const val EXT_PATH_ORTHOGONAL = 4
private const val EXT_PATH_BOUNDS = 5
private const val EXT_PATH_BOUNDS_DELTA = 6
private const val EXT_LINE_AXIS_ABSOLUTE = 7
private const val EXT_ELLIPSE_DEPTH = 8
private const val EXT_REPEAT_BACK = 9
private const val EXT_DOT_RUN = 10
private const val EXT_SET_STYLE = 11
private const val EXT_REPEAT_COLOR_RUN = 12
private const val EXT_GROUP = 13
private const val EXT_RASTER_LAYER = 14
private const val EXT_ESCAPE = 15

private const val ESCAPE_TEXT = 0
private const val ESCAPE_SET_FONT = 1

private const val OP_BITS = 4
private const val MODE_EXTENDED = 3
private const val FIRST_EXTENDED_PROFILE = 16
private const val REPEAT_WINDOW = 8
private val DELTA_WIDTHS = 3..6

/**
 * The bytes of the document. [raster] encodes the body of each raster layer. [texts] keeps the Im4Txt bits of each
 * string, so pass one map to every encode of the same texts. [figureBits], one for each figure, takes the bits each
 * styled figure was written in; figures that share a command split its bits.
 */
internal fun RawDocument.encode(
    texts: MutableMap<String, BooleanArray> = mutableMapOf(),
    figureBits: IntArray? = null,
    raster: (RawFigure.Raster) -> RasterBody,
): ByteArray = Encoder(this, texts, raster).encode(figureBits)

/** How many bits [figure] takes written in full, without its style. Text is not measured. */
internal fun bitsOf(figure: RawFigure.Styled, width: Int, height: Int): Int {
    val empty =
        RawDocument(width, height, Profile.Rgb4096, emptyList(), null, figure.style, emptyList(), contentBits = 0)
    return Encoder(empty, mutableMapOf()) { error("A figure has no raster") }.fullBits(figure)
}

/** The text settings that stay until a text changes them. */
private data class StickyText(val align: Im4Align, val fontSize: Int, val font: RawFont)

/** What a run of commands has drawn and set so far. */
private class Pen(var style: RawStyle, var text: StickyText, val history: MutableList<RawFigure.Styled>) {
    fun drew(figure: RawFigure.Styled) {
        if (figure is RawFigure.Text) text = StickyText(figure.align, figure.fontSize, figure.font)
        history += figure
    }
}

private class ColorRun(val figures: List<RawFigure.Styled>, val bits: BitWriter)

/**
 * Writes every form the format allows for each figure and keeps the shortest, the first of equals. The forms are
 * tried in the reference encoder's order, so the bytes are its bytes.
 */
private class Encoder(
    private val document: RawDocument,
    private val texts: MutableMap<String, BooleanArray>,
    private val raster: (RawFigure.Raster) -> RasterBody,
) {
    private val width = document.width
    private val height = document.height
    private val profile = document.profile
    private val xBits = bitLength(width + margin(width) * 2 - 1)
    private val yBits = bitLength(height + margin(height) * 2 - 1)
    private val scalarBits = maxOf(1, bitLength(maxOf(width, height) - 1))

    fun encode(figureBits: IntArray?): ByteArray {
        val out = BitWriter()
        header(out)
        val black = document.palette.indexOf(profile.blackEntry)
        val pen =
            Pen(
                RawStyle(fill = null, stroke = black, strokeWidth = 1),
                StickyText(Im4Align.Left, maxOf(1, width * 12 / 100), RawFont()),
                mutableListOf(),
            )
        val figures = document.figures
        var index = 0
        while (index < figures.size) {
            when (val figure = figures[index]) {
                is RawFigure.Raster -> {
                    rasterLayer(out, figure)
                    index++
                }

                is RawFigure.Styled -> {
                    val start = out.length
                    val covered = styled(out, pen, figure, index)
                    if (figureBits != null) share(out.length - start, figureBits, index, covered)
                    index += covered
                }
            }
        }
        // END is four zero bits, so the padding of the last byte writes it wherever it fits in that byte.
        return out.toByteArray()
    }

    private fun share(bits: Int, into: IntArray, from: Int, count: Int) {
        for (i in 0 until count) into[from + i] = bits / count + if (i < bits % count) 1 else 0
    }

    fun fullBits(figure: RawFigure.Styled): Int =
        drawnCommand(figure, figure.style, StickyText(Im4Align.Left, 1, RawFont())).length

    /** Writes the command for [figure], at [index], and returns how many figures it covered. */
    private fun styled(out: BitWriter, pen: Pen, figure: RawFigure.Styled, index: Int): Int {
        pen.style = styleChanges(out, pen.style, figure.style)
        val run = bestColorRun(index, pen)
        if (run != null) {
            out.append(run.bits)
            pen.history += run.figures
            pen.style = run.figures.last().style
            return run.figures.size
        }
        if (figure is RawFigure.Dot) {
            val dots = dotRun(index)
            if (dots.size >= 2) {
                val together = dotRunCommand(dots.map { it.point })
                val apart = dotsApart(dots, pen)
                out.append(if (together.length < apart.length) together else apart)
                pen.history += dots
                return dots.size
            }
        }
        out.append(figureCommand(figure, pen.history, pen.style, pen.text))
        pen.drew(figure)
        return 1
    }

    private fun header(out: BitWriter) {
        val mode = if (document.figures.any { it is RawFigure.Raster }) 1 else 0
        if (profile.ordinal < FIRST_EXTENDED_PROFILE) {
            out.bits(mode, 2)
            out.bits(profile.ordinal, 4)
        } else {
            out.bits(MODE_EXTENDED, 2)
            out.bits(mode, 2)
            out.compactUint(profile.ordinal - FIRST_EXTENDED_PROFILE)
        }
        dimensions(out)
        val white = document.palette.indexOf(profile.whiteEntry)
        val overridden = white < 0 || document.background != white
        out.bit(overridden)
        if (overridden) optionalColor(out, document.background)
    }

    private fun dimensions(out: BitWriter) {
        when {
            width == height && width <= 64 -> {
                out.bits(0, 2)
                out.bits(width - 1, 6)
            }

            width <= 32 && height <= 32 -> {
                out.bits(1, 2)
                out.bits(width - 1, 5)
                out.bits(height - 1, 5)
            }

            width <= 64 && height <= 64 -> {
                out.bits(2, 2)
                out.bits(width - 1, 6)
                out.bits(height - 1, 6)
            }

            else -> {
                out.bits(3, 2)
                out.bit(width != height)
                out.bits(width - 1, 8)
                if (width != height) out.bits(height - 1, 8)
            }
        }
    }

    private fun optionalColor(out: BitWriter, color: Int?) {
        out.bit(color != null)
        if (color == null) return
        val entry = document.palette[color]
        out.bits(profile.indices?.indexOf(entry) ?: entry, profile.colorBits)
    }

    private fun styleChanges(out: BitWriter, current: RawStyle, next: RawStyle): RawStyle {
        if (current == next) return current
        val separate = BitWriter()
        if (current.fill != next.fill) {
            separate.bits(OP_SET_FILL, OP_BITS)
            optionalColor(separate, next.fill)
        }
        if (current.stroke != next.stroke) {
            separate.bits(OP_SET_STROKE, OP_BITS)
            optionalColor(separate, next.stroke)
        }
        if (current.strokeWidth != next.strokeWidth) {
            separate.bits(OP_SET_STROKE_WIDTH, OP_BITS)
            separate.bits(next.strokeWidth - 1, scalarBits)
        }
        val combined = extended(EXT_SET_STYLE)
        combined.bit(current.fill != next.fill)
        combined.bit(current.stroke != next.stroke)
        combined.bit(current.strokeWidth != next.strokeWidth)
        if (current.fill != next.fill) optionalColor(combined, next.fill)
        if (current.stroke != next.stroke) optionalColor(combined, next.stroke)
        if (current.strokeWidth != next.strokeWidth) combined.bits(next.strokeWidth - 1, scalarBits)
        out.append(shortest(listOf(separate, combined)))
        return next
    }

    /** The figure drawn in full, or as a repeat of one of the last few. */
    private fun figureCommand(
        figure: RawFigure.Styled,
        history: List<RawFigure.Styled>,
        style: RawStyle,
        text: StickyText,
    ): BitWriter {
        val candidates = mutableListOf(drawnCommand(figure, style, text))
        for (distance in 1..minOf(history.size, REPEAT_WINDOW)) {
            val delta = translation(history[history.size - distance], figure) ?: continue
            repeatCommand(distance, delta)?.let { candidates += it }
        }
        return shortest(candidates)
    }

    private fun drawnCommand(figure: RawFigure.Styled, style: RawStyle, text: StickyText): BitWriter = when (figure) {
        is RawFigure.Text -> textCommand(figure, text)

        is RawFigure.Path -> pathCommand(figure)

        is RawFigure.Group -> groupCommand(figure, style, text)

        is RawFigure.Dot -> {
            val out = command(OP_DOT)
            point(out, figure.point)
            out
        }

        is RawFigure.Line -> shortest(lineCommands(figure))

        is RawFigure.Area -> shortest(areaCommands(figure))

        is RawFigure.Wave -> shortest(waveCommands(figure))
    }

    private fun lineCommands(line: RawFigure.Line): List<BitWriter> {
        val start = line.start
        val end = line.end
        val full = command(OP_LINE)
        point(full, start)
        point(full, end)
        val candidates = mutableListOf(full)
        if (start.x == end.x || start.y == end.y) axisLineCommands(start, end, candidates)
        candidates += deltaCommands(EXT_LINE_DELTA, listOf(start, end), 0, 0)
        return candidates
    }

    private fun axisLineCommands(start: RawPoint, end: RawPoint, into: MutableList<BitWriter>) {
        val vertical = start.x == end.x
        val absolute = extended(EXT_LINE_AXIS_ABSOLUTE)
        absolute.bit(vertical)
        if (vertical) {
            x(absolute, start.x)
            y(absolute, start.y)
            y(absolute, end.y)
        } else {
            y(absolute, start.y)
            x(absolute, start.x)
            x(absolute, end.x)
        }
        into += absolute
        val delta = if (vertical) end.y - start.y else end.x - start.x
        for (bits in DELTA_WIDTHS) {
            if (!fits(delta, bits)) continue
            val out = extended(EXT_LINE_AXIS_DELTA)
            out.bit(vertical)
            out.bits(bits - DELTA_WIDTHS.first, 2)
            point(out, start)
            out.bits(zigZag(delta), bits)
            into += out
        }
    }

    private fun areaCommands(area: RawFigure.Area): List<BitWriter> {
        val first = area.first
        val second = area.second
        val third = area.third
        val straight = third == RawPoint(first.x, second.y)
        val swapped = !straight && third == RawPoint(second.x, first.y)
        val full: BitWriter
        if (straight || swapped) {
            full = command(if (area.ellipse) OP_ELLIPSE_AXIS_ALIGNED else OP_RECT_AXIS_ALIGNED)
            full.bit(swapped)
            point(full, first)
            point(full, second)
        } else {
            full = command(if (area.ellipse) OP_ELLIPSE else OP_RECT)
            point(full, first)
            point(full, second)
            point(full, third)
        }
        val candidates = mutableListOf(full)
        val ellipse = if (area.ellipse) 1 else 0
        candidates += deltaCommands(EXT_AREA_DELTA, listOf(first, second, third), ellipse, 1)
        if (area.ellipse) {
            val depth = ellipseDepth(area)
            if (depth != null) {
                val out = extended(EXT_ELLIPSE_DEPTH)
                point(out, first)
                point(out, second)
                signedScalar(out, depth)
                candidates += out
            }
        }
        return candidates
    }

    private fun waveCommands(wave: RawFigure.Wave): List<BitWriter> {
        val full = command(OP_WAVE)
        full.bit(wave.closed)
        point(full, wave.start)
        point(full, wave.end)
        signedScalar(full, wave.depth)
        val header =
            (if (wave.closed) 1 else 0) or (if (wave.depth < 0) 2 else 0) or ((abs(wave.depth) - 1) shl 2)
        return listOf(full) + deltaCommands(EXT_WAVE_DELTA, listOf(wave.start, wave.end), header, 2 + scalarBits)
    }

    /** One command for each delta width that holds every step from point to point. */
    private fun deltaCommands(op: Int, points: List<RawPoint>, header: Int, headerBits: Int): List<BitWriter> =
        DELTA_WIDTHS.filter { fitsSteps(points, it) }.map { bits ->
            val out = extended(op)
            out.bits(header, headerBits)
            out.bits(bits - DELTA_WIDTHS.first, 2)
            point(out, points.first())
            steps(out, points, bits)
            out
        }

    private fun pathCommand(path: RawFigure.Path): BitWriter {
        val candidates = mutableListOf(absolutePath(path))
        candidates += orthogonalPaths(path)
        val minX = path.points.minOf { it.x }
        val minY = path.points.minOf { it.y }
        val origin = RawPoint(minX, minY)
        val spanX = path.points.maxOf { it.x } - minX + 1
        val spanY = path.points.maxOf { it.y } - minY + 1
        candidates += boundsPath(path, origin, spanX, spanY)
        candidates += boundsDeltaPaths(path, origin, spanX, spanY)
        for (bits in DELTA_WIDTHS) candidates += deltaPath(path, bits)
        return shortest(candidates)
    }

    private fun pathHead(out: BitWriter, path: RawFigure.Path, bits: Int?) {
        out.bit(path.closed)
        if (bits != null) out.bits(bits - DELTA_WIDTHS.first, 2)
        out.compactUint(path.points.size - if (path.closed) 3 else 2)
    }

    private fun absolutePath(path: RawFigure.Path): BitWriter {
        val out = command(OP_PATH_ABSOLUTE)
        pathHead(out, path, null)
        path.points.forEach { point(out, it) }
        return out
    }

    private fun deltaPath(path: RawFigure.Path, bits: Int): BitWriter {
        val out = command(OP_PATH_DELTA)
        pathHead(out, path, bits)
        point(out, path.points.first())
        for (i in 1 until path.points.size) {
            val previous = path.points[i - 1]
            val next = path.points[i]
            if (fits(next.x - previous.x, bits)) {
                out.bit(false)
                out.bits(zigZag(next.x - previous.x), bits)
            } else {
                out.bit(true)
                x(out, next.x)
            }
            if (fits(next.y - previous.y, bits)) {
                out.bit(false)
                out.bits(zigZag(next.y - previous.y), bits)
            } else {
                out.bit(true)
                y(out, next.y)
            }
        }
        return out
    }

    /** For a path whose every step runs along an axis. */
    private fun orthogonalPaths(path: RawFigure.Path): List<BitWriter> {
        val steps = path.points.zipWithNext { a, b -> RawPoint(b.x - a.x, b.y - a.y) }
        if (steps.any { it.x != 0 && it.y != 0 }) return emptyList()
        // One of the two is zero, so the sum is the other.
        return DELTA_WIDTHS.filter { bits -> steps.all { fits(it.x + it.y, bits) } }.map { bits ->
            val out = extended(EXT_PATH_ORTHOGONAL)
            pathHead(out, path, bits)
            point(out, path.points.first())
            for (step in steps) {
                out.bit(step.x == 0)
                out.bits(zigZag(step.x + step.y), bits)
            }
            out
        }
    }

    private fun boundsPath(path: RawFigure.Path, origin: RawPoint, spanX: Int, spanY: Int): BitWriter {
        val out = extended(EXT_PATH_BOUNDS)
        pathHead(out, path, null)
        point(out, origin)
        out.bits(spanX - 1, xBits)
        out.bits(spanY - 1, yBits)
        for (at in path.points) {
            out.bits(at.x - origin.x, maxOf(1, bitLength(spanX - 1)))
            out.bits(at.y - origin.y, maxOf(1, bitLength(spanY - 1)))
        }
        return out
    }

    private fun boundsDeltaPaths(path: RawFigure.Path, origin: RawPoint, spanX: Int, spanY: Int): List<BitWriter> =
        DELTA_WIDTHS.filter { fitsSteps(path.points, it) }.map { bits ->
            val out = extended(EXT_PATH_BOUNDS_DELTA)
            pathHead(out, path, bits)
            point(out, origin)
            out.bits(spanX - 1, xBits)
            out.bits(spanY - 1, yBits)
            out.bits(path.points.first().x - origin.x, maxOf(1, bitLength(spanX - 1)))
            out.bits(path.points.first().y - origin.y, maxOf(1, bitLength(spanY - 1)))
            steps(out, path.points, bits)
            out
        }

    private fun groupCommand(group: RawFigure.Group, style: RawStyle, text: StickyText): BitWriter {
        val out = extended(EXT_GROUP)
        out.compactUint(group.figures.size - 1)
        out.append(sequence(group.figures, Pen(style, text, mutableListOf())))
        return out
    }

    /** The figures one command each, with their style changes. */
    private fun sequence(figures: List<RawFigure.Styled>, pen: Pen): BitWriter {
        val out = BitWriter()
        for (figure in figures) {
            pen.style = styleChanges(out, pen.style, figure.style)
            out.append(figureCommand(figure, pen.history, pen.style, pen.text))
            pen.drew(figure)
        }
        return out
    }

    private fun textCommand(text: RawFigure.Text, sticky: StickyText): BitWriter {
        val out = BitWriter()
        if (text.font != sticky.font) {
            out.append(escape(ESCAPE_SET_FONT))
            out.bits(text.font.family.ordinal, 2)
            out.bit(text.font.bold)
            out.bit(text.font.italic)
        }
        out.append(escape(ESCAPE_TEXT))
        point(out, text.origin)
        val aligned = text.align != sticky.align
        val sized = text.fontSize != sticky.fontSize
        out.bit(text.width != null)
        out.bit(aligned)
        out.bit(sized)
        text.width?.let { out.bits(it - 1, xBits) }
        if (aligned) out.bits(text.align.ordinal, 2)
        if (sized) out.bits(text.fontSize - 1, scalarBits)
        val encoded = texts.getOrPut(text.text) { encodeText(text.text) }
        out.compactUint(encoded.size)
        encoded.forEach(out::bit)
        return out
    }

    private fun rasterLayer(out: BitWriter, layer: RawFigure.Raster) {
        val body = raster(layer)
        out.append(extended(EXT_RASTER_LAYER))
        point(out, RawPoint(layer.x, layer.y))
        out.bits(body.flags, 4)
        out.compactUint(body.payload.size)
        body.payload.forEach { out.bits(it.toInt() and 0xff, 8) }
    }

    /** The dots from [index] that share one style. */
    private fun dotRun(index: Int): List<RawFigure.Dot> {
        val first = document.figures[index] as RawFigure.Dot
        val dots = mutableListOf(first)
        for (i in index + 1 until document.figures.size) {
            val next = document.figures[i]
            if (next !is RawFigure.Dot || next.style != first.style) break
            dots += next
        }
        return dots
    }

    private fun dotRunCommand(points: List<RawPoint>): BitWriter {
        val absolute = extended(EXT_DOT_RUN)
        absolute.bit(false)
        absolute.compactUint(points.size - 2)
        points.forEach { point(absolute, it) }
        val deltas =
            DELTA_WIDTHS.filter { fitsSteps(points, it) }.map { bits ->
                val out = extended(EXT_DOT_RUN)
                out.bit(true)
                out.bits(bits - DELTA_WIDTHS.first, 2)
                out.compactUint(points.size - 2)
                point(out, points.first())
                steps(out, points, bits)
                out
            }
        return shortest(listOf(absolute) + deltas)
    }

    private fun dotsApart(dots: List<RawFigure.Dot>, pen: Pen): BitWriter {
        val history = pen.history.toMutableList()
        val out = BitWriter()
        for (dot in dots) {
            out.append(figureCommand(dot, history, pen.style, pen.text))
            history += dot
        }
        return out
    }

    /** The shorter of a fill color run and a stroke color run from [index], if either beats its figures apart. */
    private fun bestColorRun(index: Int, pen: Pen): ColorRun? {
        val previous = pen.history.lastOrNull() ?: return null
        return listOf(false, true)
            .mapNotNull { strokes -> shorterColorRun(index, previous, pen, strokes) }
            .minByOrNull { it.bits.length }
    }

    private fun shorterColorRun(index: Int, previous: RawFigure.Styled, pen: Pen, strokes: Boolean): ColorRun? {
        val run = colorRun(index, previous, pen.style, strokes)
        if (run.size < 2) return null
        val delta = checkNotNull(translation(previous, run.first())) { "A run starts with a repeat" }
        val together = colorRunCommand(run, delta, pen.style, strokes)
        val apart = sequence(run, Pen(pen.style, pen.text, pen.history.toMutableList()))
        return if (together.length < apart.length) ColorRun(run, together) else null
    }

    /** The figures from [index] that each repeat the one before by one delta, differing in one color at most. */
    private fun colorRun(
        index: Int,
        previous: RawFigure.Styled,
        base: RawStyle,
        strokes: Boolean,
    ): List<RawFigure.Styled> {
        fun allows(style: RawStyle) = style.strokeWidth == base.strokeWidth &&
            if (strokes) style.fill == base.fill else style.stroke == base.stroke

        val first = document.figures[index] as RawFigure.Styled
        if (!allows(first.style)) return emptyList()
        val delta = translation(previous, first) ?: return emptyList()
        val run = mutableListOf(first)
        val rest = document.figures.asSequence().drop(index + 1)
        for (next in rest) {
            if (next !is RawFigure.Styled || !allows(next.style) || translation(run.last(), next) != delta) break
            run += next
        }
        return run
    }

    private fun colorRunCommand(
        run: List<RawFigure.Styled>,
        delta: RawPoint,
        base: RawStyle,
        strokes: Boolean,
    ): BitWriter {
        fun color(style: RawStyle) = if (strokes) style.stroke else style.fill
        val rest = run.drop(1)
        val recolored = rest.any { color(it.style) != color(base) }
        val candidates =
            (listOf(null) + DELTA_WIDTHS.filter { fits(delta.x, it) && fits(delta.y, it) }).map { bits ->
                val out = extended(EXT_REPEAT_COLOR_RUN)
                out.bit(strokes)
                out.bit(bits != null)
                delta(out, delta, bits)
                out.compactUint(run.size - 2)
                out.bit(recolored)
                if (recolored) rest.forEach { optionalColor(out, color(it.style)) }
                out
            }
        return shortest(candidates)
    }

    /** A repeat of the figure [distance] back, moved by [delta], or null when the move is too far to write. */
    private fun repeatCommand(distance: Int, delta: RawPoint): BitWriter? {
        if (abs(delta.x) > width + margin(width) * 2 - 1 || abs(delta.y) > height + margin(height) * 2 - 1) return null
        val candidates =
            (listOf(null) + DELTA_WIDTHS.filter { fits(delta.x, it) && fits(delta.y, it) }).map { bits ->
                if (distance == 1) {
                    val out = command(if (bits == null) OP_REPEAT_LAST else OP_REPEAT_SHORT)
                    if (bits != null) out.bits(bits - DELTA_WIDTHS.first, 2)
                    out.bits(zigZag(delta.x), bits ?: (xBits + 1))
                    out.bits(zigZag(delta.y), bits ?: (yBits + 1))
                    out
                } else {
                    val out = extended(EXT_REPEAT_BACK)
                    out.bits(distance - 1, 3)
                    out.bit(bits != null)
                    delta(out, delta, bits)
                    out
                }
            }
        return shortest(candidates)
    }

    /** A delta at full width, or with the width [bits] named before it. */
    private fun delta(out: BitWriter, delta: RawPoint, bits: Int?) {
        if (bits != null) out.bits(bits - DELTA_WIDTHS.first, 2)
        out.bits(zigZag(delta.x), bits ?: (xBits + 1))
        out.bits(zigZag(delta.y), bits ?: (yBits + 1))
    }

    private fun command(op: Int): BitWriter = BitWriter().also { it.bits(op, OP_BITS) }

    private fun extended(op: Int): BitWriter = command(OP_EXTENDED).also { it.bits(op, OP_BITS) }

    private fun escape(op: Int): BitWriter = extended(EXT_ESCAPE).also { it.bits(op, OP_BITS) }

    private fun x(out: BitWriter, value: Int) = out.bits(value + margin(width), xBits)

    private fun y(out: BitWriter, value: Int) = out.bits(value + margin(height), yBits)

    private fun point(out: BitWriter, at: RawPoint) {
        x(out, at.x)
        y(out, at.y)
    }

    private fun steps(out: BitWriter, points: List<RawPoint>, bits: Int) {
        for (i in 1 until points.size) {
            out.bits(zigZag(points[i].x - points[i - 1].x), bits)
            out.bits(zigZag(points[i].y - points[i - 1].y), bits)
        }
    }

    private fun signedScalar(out: BitWriter, value: Int) {
        out.bit(value < 0)
        out.bits(abs(value) - 1, scalarBits)
    }
}

private fun shortest(candidates: List<BitWriter>): BitWriter = candidates.minBy { it.length }

private fun margin(size: Int) = ((size + 7) / 8).coerceIn(1, 16)

private fun zigZag(value: Int) = if (value >= 0) value shl 1 else (-value shl 1) - 1

private fun fits(value: Int, bits: Int) = zigZag(value) < (1 shl bits)

private fun fitsSteps(points: List<RawPoint>, bits: Int): Boolean = (1 until points.size).all {
    fits(points[it].x - points[it - 1].x, bits) && fits(points[it].y - points[it - 1].y, bits)
}

/** The move that turns [previous] into [current], or null when they differ in more than position. */
private fun translation(previous: RawFigure.Styled, current: RawFigure.Styled): RawPoint? {
    if (previous is RawFigure.Group) {
        return if (current is RawFigure.Group) groupTranslation(previous, current) else null
    }
    val from = anchors(previous)
    val to = anchors(current)
    if (from == null || to == null || !sameShape(previous, current)) return null
    val delta = RawPoint(to[0].x - from[0].x, to[0].y - from[0].y)
    return delta.takeIf { from.indices.all { from[it].moved(delta.x, delta.y) == to[it] } }
}

private fun groupTranslation(previous: RawFigure.Group, current: RawFigure.Group): RawPoint? {
    if (previous.figures.size != current.figures.size) return null
    var common: RawPoint? = null
    for ((from, to) in previous.figures.zip(current.figures)) {
        if (from.style != to.style) return null
        val delta = translation(from, to) ?: return null
        if (common != null && common != delta) return null
        common = delta
    }
    return common
}

/** The points that move with a figure, or null when it cannot be sent as a repeat. */
private fun anchors(figure: RawFigure.Styled): List<RawPoint>? = when (figure) {
    is RawFigure.Dot -> listOf(figure.point)
    is RawFigure.Line -> listOf(figure.start, figure.end)
    is RawFigure.Area -> listOf(figure.first, figure.second, figure.third)
    is RawFigure.Path -> figure.points
    is RawFigure.Wave -> listOf(figure.start, figure.end)
    is RawFigure.Text, is RawFigure.Group -> null
}

/** Whether two figures of the same number of points agree on everything that a move leaves alone. */
private fun sameShape(a: RawFigure.Styled, b: RawFigure.Styled): Boolean = when (a) {
    is RawFigure.Dot -> b is RawFigure.Dot
    is RawFigure.Line -> b is RawFigure.Line
    is RawFigure.Area -> b is RawFigure.Area && a.ellipse == b.ellipse
    is RawFigure.Path -> b is RawFigure.Path && a.closed == b.closed && a.points.size == b.points.size
    is RawFigure.Wave -> b is RawFigure.Wave && a.depth == b.depth && a.closed == b.closed
    is RawFigure.Text, is RawFigure.Group -> false
}

/** The signed depth that names the ellipse's third point, or null when that point is not square to its axis. */
private fun ellipseDepth(area: RawFigure.Area): Int? {
    val first = area.first
    val second = area.second
    val dx = (second.x - first.x).toDouble()
    val dy = (second.y - first.y).toDouble()
    val length = sqrt(dx * dx + dy * dy)
    if (length == 0.0) return null
    val centerX = (first.x + second.x) / 2.0
    val centerY = (first.y + second.y) / 2.0
    val projection = ((area.third.x - centerX) * -dy + (area.third.y - centerY) * dx) / length
    val magnitude = abs(projection).roundToInt()
    if (magnitude <= 0 || abs(abs(projection) - magnitude) > 1e-9) return null
    val depth = if (projection < 0) -magnitude else magnitude
    val x = centerX + -dy / length * depth
    val y = centerY + dx / length * depth
    val rebuilt = RawPoint(x.roundToInt(), y.roundToInt())
    val exact = abs(x - rebuilt.x) <= 1e-9 && abs(y - rebuilt.y) <= 1e-9
    return depth.takeIf { exact && rebuilt == area.third }
}

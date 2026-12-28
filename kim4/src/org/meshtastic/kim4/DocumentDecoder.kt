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
import kotlin.math.round
import kotlin.math.sqrt

private const val OP_END = 0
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

// The limits of the im4 format, counted with repeats expanded. A repeat copies figures without reading more bits, so
// without these a 20-byte document can ask for more memory than any device has.
private const val MAX_FIGURES = 4096
private const val MAX_PATH_POINTS = 16384
private const val MAX_TEXT_BYTES = 16384
private const val MAX_RASTER_PIXELS = 262144
private const val MAX_GROUP_DEPTH = 8

private fun margin(size: Int) = ((size + 7) / 8).coerceIn(1, 16)

private fun inRange(value: Int, size: Int) = value >= -margin(size) && value < size + margin(size)

private fun coordinateBits(size: Int) = bitLength(size + margin(size) * 2 - 1)

private fun unZigZag(value: Int) = if (value and 1 == 0) value shr 1 else -((value + 1) shr 1)

private data class TextState(val align: Im4Align, val fontSize: Int, val font: RawFont)

/** The drawing state a run of commands reads and changes. */
private class State(var style: RawStyle, var text: TextState, val history: MutableList<RawFigure.Styled>)

internal class DocumentDecoder(private val r: DocumentBits) {
    private lateinit var profile: Profile
    private var width = 0
    private var height = 0
    private var xBits = 0
    private var yBits = 0
    private var scalarBits = 0
    private var figureCount = 0
    private var pathPoints = 0
    private var textBytes = 0
    private var rasterPixels = 0
    private var groupDepth = 0
    private val palette = mutableListOf<Int>()

    fun decode(): RawDocument {
        var mode = r.bits(2)
        val extendedHeader = mode == 3
        if (extendedHeader) mode = r.bits(2)
        if (mode > 1) unsupported("Unsupported mode")
        val mixed = mode == 1
        val profileIndex = if (extendedHeader) 16 + r.compactUint() else r.bits(4).toLong()
        if (profileIndex >= Profile.entries.size) unsupported("Unsupported palette profile")
        profile = Profile.entries[profileIndex.toInt()]
        r.dimensions().let { (w, h) ->
            width = w
            height = h
        }
        xBits = coordinateBits(width)
        yBits = coordinateBits(height)
        scalarBits = maxOf(1, bitLength(maxOf(width, height) - 1))

        val white = paletteIndex(profile.whiteEntry)
        val background = if (r.bit()) optionalColor() else white
        val initialStyle = RawStyle(fill = null, stroke = paletteIndex(profile.blackEntry), strokeWidth = 1)
        val text = TextState(Im4Align.Left, maxOf(1, width * 12 / 100), RawFont())
        val state = State(initialStyle, text, mutableListOf())
        val figures = mutableListOf<RawFigure>()
        // Fewer bits than an opcode is an implied end.
        var contentBits = r.position
        while (r.remaining >= OP_BITS) {
            val op = r.bits(OP_BITS)
            if (op == OP_END) break
            for (figure in command(op, state, allowRaster = mixed)) {
                validate(figure)
                if (figure is RawFigure.Styled) state.history += figure
                figures += figure
            }
            contentBits = r.position
        }
        if (mixed && figures.none { it is RawFigure.Raster }) invalid("Mixed document has no raster layers")
        r.finish()
        return RawDocument(width, height, profile, palette, background, initialStyle, figures, contentBits)
    }

    /** Runs one command, updating [state] except its history, and returns the figures it draws. */
    private fun command(op: Int, state: State, allowRaster: Boolean): List<RawFigure> = when (op) {
        OP_SET_FILL -> noFigures { state.style = state.style.copy(fill = optionalColor()) }

        OP_SET_STROKE -> noFigures { state.style = state.style.copy(stroke = optionalColor()) }

        OP_SET_STROKE_WIDTH -> noFigures { state.style = state.style.copy(strokeWidth = scalar()) }

        OP_REPEAT_LAST,
        OP_REPEAT_SHORT,
        -> {
            val last = state.history.lastOrNull() ?: invalid("Repeat has no previous figure")
            repeat(last, repeatDelta(short = op == OP_REPEAT_SHORT), state.style)
        }

        OP_EXTENDED -> extended(state, allowRaster)

        else -> listOf(counted(figure(op, state.style)))
    }

    private inline fun noFigures(change: () -> Unit): List<RawFigure> {
        change()
        return emptyList()
    }

    private fun figure(op: Int, style: RawStyle): RawFigure.Styled = when (op) {
        OP_DOT -> RawFigure.Dot(style, point())

        OP_LINE -> RawFigure.Line(style, point(), point())

        OP_RECT,
        OP_ELLIPSE,
        -> RawFigure.Area(style, op == OP_ELLIPSE, point(), point(), point())

        OP_RECT_AXIS_ALIGNED,
        OP_ELLIPSE_AXIS_ALIGNED,
        -> {
            val swapped = r.bit()
            val first = point()
            val second = point()
            val third = if (swapped) RawPoint(second.x, first.y) else RawPoint(first.x, second.y)
            RawFigure.Area(style, op == OP_ELLIPSE_AXIS_ALIGNED, first, second, third)
        }

        OP_PATH_ABSOLUTE,
        OP_PATH_DELTA,
        -> path(style, delta = op == OP_PATH_DELTA)

        OP_WAVE -> {
            val closed = r.bit()
            RawFigure.Wave(style, point(), point(), signedScalar(), closed)
        }

        else -> invalid("Unknown opcode")
    }

    @Suppress("CyclomaticComplexMethod")
    private fun extended(state: State, allowRaster: Boolean): List<RawFigure> {
        val style = state.style
        return when (r.bits(OP_BITS)) {
            EXT_SET_STYLE -> {
                setStyle(state)
                emptyList()
            }

            EXT_LINE_DELTA -> deltaPoints(2).let { (a, b) -> listOf(counted(RawFigure.Line(style, a, b))) }

            EXT_LINE_AXIS_DELTA -> {
                val vertical = r.bit()
                val bits = deltaBits()
                val start = point()
                val delta = unZigZag(r.bits(bits))
                val end = checked(if (vertical) start.moved(0, delta) else start.moved(delta, 0))
                listOf(counted(RawFigure.Line(style, start, end)))
            }

            EXT_LINE_AXIS_ABSOLUTE -> {
                if (r.bit()) {
                    val x = coordinate(xBits, width)
                    val start = RawPoint(x, coordinate(yBits, height))
                    listOf(counted(RawFigure.Line(style, start, RawPoint(x, coordinate(yBits, height)))))
                } else {
                    val y = coordinate(yBits, height)
                    val start = RawPoint(coordinate(xBits, width), y)
                    listOf(counted(RawFigure.Line(style, start, RawPoint(coordinate(xBits, width), y))))
                }
            }

            EXT_AREA_DELTA -> {
                val ellipse = r.bit()
                deltaPoints(3).let { (a, b, c) -> listOf(counted(RawFigure.Area(style, ellipse, a, b, c))) }
            }

            EXT_WAVE_DELTA -> {
                val closed = r.bit()
                val depth = signedScalar()
                deltaPoints(2).let { (a, b) -> listOf(counted(RawFigure.Wave(style, a, b, depth, closed))) }
            }

            EXT_ELLIPSE_DEPTH -> listOf(counted(ellipseByDepth(style)))

            EXT_REPEAT_BACK -> {
                val distance = r.bits(3) + 1
                if (distance < 2 || distance > state.history.size) invalid("Repeat back has no matching figure")
                val source = state.history[state.history.size - distance]
                repeat(source, repeatDelta(short = r.bit()), style)
            }

            EXT_REPEAT_COLOR_RUN -> colorRun(state)

            EXT_DOT_RUN -> dotRun(style)

            EXT_PATH_ORTHOGONAL -> listOf(counted(orthogonalPath(style)))

            EXT_PATH_BOUNDS -> listOf(counted(boundsPath(style, delta = false)))

            EXT_PATH_BOUNDS_DELTA -> listOf(counted(boundsPath(style, delta = true)))

            EXT_ESCAPE ->
                when (r.bits(4)) {
                    ESCAPE_TEXT -> listOf(counted(text(state)))

                    ESCAPE_SET_FONT -> {
                        val family = r.bits(2)
                        if (family > 2) unsupported("Unknown font family")
                        state.text = state.text.copy(font = RawFont(Im4FontFamily.entries[family], r.bit(), r.bit()))
                        emptyList()
                    }

                    else -> unsupported("Unknown extended command")
                }

            EXT_RASTER_LAYER -> {
                if (!allowRaster) invalid("Raster layer outside a mixed document")
                listOf(counted(rasterLayer()))
            }

            EXT_GROUP -> listOf(group(state))

            else -> error("Four bits name every extended opcode")
        }
    }

    private fun setStyle(state: State) {
        val mask = r.bits(3)
        if (mask == 0) invalid("Empty style change")
        if (mask and 1 != 0) state.style = state.style.copy(fill = optionalColor())
        if (mask and 2 != 0) state.style = state.style.copy(stroke = optionalColor())
        if (mask and 4 != 0) state.style = state.style.copy(strokeWidth = scalar())
    }

    private fun group(outer: State): RawFigure.Group {
        enterGroup()
        val count = r.compactUint() + 1
        val state = State(outer.style, outer.text, mutableListOf())
        while (state.history.size < count) {
            val op = r.bits(OP_BITS)
            if (op == OP_END) invalid("End inside a group")
            val drawn = command(op, state, allowRaster = false).map { it as RawFigure.Styled }
            if (state.history.size + drawn.size > count) invalid("Group contains too many figures")
            state.history += drawn
        }
        groupDepth--
        return RawFigure.Group(outer.style, state.history)
    }

    private fun colorRun(state: State): List<RawFigure.Styled> {
        var previous = state.history.lastOrNull() ?: invalid("Color run has no previous figure")
        val strokes = r.bit()
        val delta = repeatDelta(short = r.bit())
        val count = r.compactUint() + 2
        val changesColor = r.bit()
        val base = state.style
        val run = mutableListOf<RawFigure.Styled>()
        for (i in 0 until count) {
            if (i > 0 && changesColor) {
                val color = optionalColor()
                state.style = if (strokes) base.copy(stroke = color) else base.copy(fill = color)
            }
            previous = counted(previous).moved(delta, state.style)
            run += previous
        }
        return run
    }

    private fun repeat(source: RawFigure.Styled, delta: RawPoint, style: RawStyle): List<RawFigure.Styled> =
        listOf(counted(source).moved(delta, style))

    private fun RawFigure.Styled.moved(delta: RawPoint, style: RawStyle): RawFigure.Styled {
        val (dx, dy) = delta
        return when (this) {
            is RawFigure.Dot -> copy(style, point.moved(dx, dy))

            is RawFigure.Line -> copy(style, start.moved(dx, dy), end.moved(dx, dy))

            is RawFigure.Area ->
                copy(style, ellipse, first.moved(dx, dy), second.moved(dx, dy), third.moved(dx, dy))

            is RawFigure.Path -> copy(style, points.map { it.moved(dx, dy) })

            is RawFigure.Wave -> copy(style, start.moved(dx, dy), end.moved(dx, dy))

            is RawFigure.Text -> copy(style, origin.moved(dx, dy))

            is RawFigure.Group -> {
                // A group keeps its figures' own styles unless its style changes.
                val restyled = style != this.style
                copy(style, figures.map { it.moved(delta, if (restyled) style else it.style) })
            }
        }
    }

    /** Counts [figure] against the format's limits. A repeat calls this before it copies anything. */
    private fun <T : RawFigure> counted(figure: T): T {
        if (figure is RawFigure.Group) {
            enterGroup()
            figure.figures.forEach(::counted)
            groupDepth--
            return figure
        }
        countFigure()
        when (figure) {
            is RawFigure.Path -> {
                pathPoints += figure.points.size
                if (pathPoints > MAX_PATH_POINTS) invalid("Document has too many path points")
            }

            is RawFigure.Text -> {
                textBytes += figure.text.encodeToByteArray().size
                if (textBytes > MAX_TEXT_BYTES) invalid("Document has too much text")
            }

            is RawFigure.Raster -> {
                rasterPixels += figure.pixels.size
                if (rasterPixels > MAX_RASTER_PIXELS) invalid("Document has too many raster pixels")
            }

            else -> Unit
        }
        return figure
    }

    private fun countFigure() {
        if (++figureCount > MAX_FIGURES) invalid("Document has too many figures")
    }

    private fun enterGroup() {
        if (++groupDepth > MAX_GROUP_DEPTH) invalid("Groups are nested too deeply")
        countFigure()
    }

    private fun repeatDelta(short: Boolean): RawPoint = if (short) {
        val bits = deltaBits()
        RawPoint(unZigZag(r.bits(bits)), unZigZag(r.bits(bits)))
    } else {
        RawPoint(unZigZag(r.bits(xBits + 1)), unZigZag(r.bits(yBits + 1)))
    }

    private fun path(style: RawStyle, delta: Boolean): RawFigure.Path {
        val closed = r.bit()
        val bits = if (delta) deltaBits() else 0
        val count = pathCount(closed)
        val points = mutableListOf(point())
        while (points.size < count) {
            val previous = points.last()
            points +=
                if (delta) {
                    val x = pathComponent(previous.x, bits, xBits, width)
                    RawPoint(x, pathComponent(previous.y, bits, yBits, height))
                } else {
                    point()
                }
        }
        return RawFigure.Path(style, points, closed)
    }

    private fun pathComponent(previous: Int, shortBits: Int, absoluteBits: Int, size: Int): Int {
        if (r.bit()) return coordinate(absoluteBits, size)
        val value = previous + unZigZag(r.bits(shortBits))
        if (!inRange(value, size)) invalid("Path coordinate is out of range")
        return value
    }

    private fun orthogonalPath(style: RawStyle): RawFigure.Path {
        val closed = r.bit()
        val bits = deltaBits()
        val count = pathCount(closed)
        val points = mutableListOf(point())
        while (points.size < count) {
            val vertical = r.bit()
            val delta = unZigZag(r.bits(bits))
            points += checked(if (vertical) points.last().moved(0, delta) else points.last().moved(delta, 0))
        }
        return RawFigure.Path(style, points, closed)
    }

    private fun boundsPath(style: RawStyle, delta: Boolean): RawFigure.Path {
        val closed = r.bit()
        val bits = if (delta) deltaBits() else 0
        val count = pathCount(closed)
        val origin = point()
        val boundsWidth = r.bits(xBits) + 1
        val boundsHeight = r.bits(yBits) + 1
        checked(origin.moved(boundsWidth - 1, boundsHeight - 1))
        val localX = maxOf(1, bitLength(boundsWidth - 1))
        val localY = maxOf(1, bitLength(boundsHeight - 1))
        var local = RawPoint(0, 0)
        val points = mutableListOf<RawPoint>()
        while (points.size < count) {
            local =
                if (delta && points.isNotEmpty()) {
                    local.moved(unZigZag(r.bits(bits)), unZigZag(r.bits(bits)))
                } else {
                    RawPoint(r.bits(localX), r.bits(localY))
                }
            if (local.x !in 0 until boundsWidth || local.y !in 0 until boundsHeight) invalid("Path leaves its bounds")
            points += origin.moved(local.x, local.y)
        }
        return RawFigure.Path(style, points, closed)
    }

    private fun pathCount(closed: Boolean): Long = r.compactUint() + if (closed) 3 else 2

    private fun dotRun(style: RawStyle): List<RawFigure.Dot> {
        val delta = r.bit()
        val bits = if (delta) deltaBits() else 0
        val count = r.compactUint() + 2
        val points = mutableListOf(point())
        while (points.size < count) {
            points +=
                if (delta) {
                    checked(points.last().moved(unZigZag(r.bits(bits)), unZigZag(r.bits(bits))))
                } else {
                    point()
                }
        }
        return points.map { counted(RawFigure.Dot(style, it)) }
    }

    /** The third point sits [signedScalar] cells off the middle of the first two, and must land on a cell. */
    private fun ellipseByDepth(style: RawStyle): RawFigure.Area {
        val first = point()
        val second = point()
        val depth = signedScalar()
        val dx = (second.x - first.x).toDouble()
        val dy = (second.y - first.y).toDouble()
        val length = sqrt(dx * dx + dy * dy)
        if (length == 0.0) invalid("Invalid ellipse depth")
        val x = (first.x + second.x) / 2.0 - dy / length * depth
        val y = (first.y + second.y) / 2.0 + dx / length * depth
        if (abs(x - round(x)) > 1e-9 || abs(y - round(y)) > 1e-9) invalid("Invalid ellipse depth")
        return RawFigure.Area(style, ellipse = true, first, second, RawPoint(round(x).toInt(), round(y).toInt()))
    }

    private fun text(state: State): RawFigure.Text {
        val origin = point()
        val mask = r.bits(3)
        val areaWidth = if (mask and 1 != 0) r.bits(xBits) + 1 else null
        var next = state.text
        if (mask and 2 != 0) {
            val align = r.bits(2)
            if (align > 2) invalid("Invalid text alignment")
            next = next.copy(align = Im4Align.entries[align])
        }
        if (mask and 4 != 0) next = next.copy(fontSize = scalar())
        val length = r.compactUint()
        if (length > r.remaining) invalid("Text runs past the document")
        val text = TextDecoder(BooleanArray(length.toInt()) { r.bit() }).decode()
        state.text = next
        return RawFigure.Text(state.style, origin, areaWidth, next.fontSize, next.align, text, next.font)
    }

    private fun rasterLayer(): RawFigure.Raster {
        val origin = point()
        val flags = r.bits(4)
        val length = r.compactUint()
        if (length < 2) invalid("Raster layer is too short")
        if (length > r.remaining / 8) invalid("Raster layer runs past the document")
        val body = ByteArray(length.toInt() + 1)
        body[0] = (flags shl 4).toByte()
        for (i in 1 until body.size) body[i] = r.bits(8).toByte()
        val image = RasterDecoder(RasterBits(body), profile).decode(flags)
        return RawFigure.Raster(origin.x, origin.y, image.width, image.height, image.pixels, image.transparent)
    }

    private fun deltaBits(): Int = 3 + r.bits(2)

    private fun scalar(): Int = r.bits(scalarBits) + 1

    private fun signedScalar(): Int {
        val negative = r.bit()
        return if (negative) -scalar() else scalar()
    }

    private fun optionalColor(): Int? {
        if (!r.bit()) return null
        return paletteIndex(profile.entryOfRef(r.bits(profile.colorBits)) ?: invalid("Color is outside the profile"))
    }

    private fun paletteIndex(entry: Int): Int {
        val known = palette.indexOf(entry)
        if (known >= 0) return known
        palette += entry
        return palette.lastIndex
    }

    private fun coordinate(bits: Int, size: Int): Int {
        val value = r.bits(bits) - margin(size)
        if (!inRange(value, size)) invalid("Coordinate is out of range")
        return value
    }

    private fun point() = RawPoint(coordinate(xBits, width), coordinate(yBits, height))

    private fun deltaPoints(count: Int): List<RawPoint> {
        val bits = deltaBits()
        val points = mutableListOf(point())
        while (points.size < count) {
            points += checked(points.last().moved(unZigZag(r.bits(bits)), unZigZag(r.bits(bits))))
        }
        return points
    }

    private fun checked(point: RawPoint): RawPoint {
        if (!inRange(point.x, width) || !inRange(point.y, height)) invalid("Coordinate is out of range")
        return point
    }

    /** Checks what a repeat can break: positions, and styles its figure never had when first drawn. */
    private fun validate(figure: RawFigure) {
        if (figure is RawFigure.Styled && figure.style.strokeWidth > maxOf(width, height)) {
            invalid("Invalid stroke width")
        }
        when (figure) {
            is RawFigure.Dot -> {
                checked(figure.point)
                if (figure.style.stroke == null) invalid("Dot has no stroke color")
            }

            is RawFigure.Line -> listOf(figure.start, figure.end).forEach(::checked)

            is RawFigure.Area -> {
                val corners = listOf(figure.first, figure.second, figure.third)
                corners.forEach(::checked)
                if (corners.toSet().size < 3) invalid("Area has duplicate points")
            }

            is RawFigure.Path -> figure.points.forEach(::checked)

            is RawFigure.Wave -> {
                listOf(figure.start, figure.end).forEach(::checked)
                if (abs(figure.depth) > maxOf(width, height)) invalid("Invalid wave depth")
            }

            is RawFigure.Text -> {
                checked(figure.origin)
                if ((figure.width ?: 0) > width) invalid("Invalid text width")
                if (figure.fontSize > maxOf(width, height)) invalid("Invalid font size")
            }

            is RawFigure.Raster -> {
                checked(RawPoint(figure.x, figure.y))
                if (figure.pixels.size != figure.width * figure.height) invalid("Invalid raster layer pixels")
            }

            is RawFigure.Group -> figure.figures.forEach(::validate)
        }
    }
}

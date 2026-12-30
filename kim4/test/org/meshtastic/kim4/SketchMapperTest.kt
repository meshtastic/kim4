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

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private const val BLACK = 0xff000000.toInt()

/** Captions that a sketch shows whole are whole on grids of [sides] too, whatever the font. */
internal fun checkCaptions(sides: IntProgression) {
    for ((width, height) in listOf(320f to 320f, 320f to 240f)) {
        for (text in listOf("On my way", "WOW MOM", "Meet at the north trailhead camp")) {
            for (fontSize in floatArrayOf(14f, 21.7f, 36f)) {
                for (advance in floatArrayOf(0.3f, 0.5f, 0.7f, 0.9f, 1f, 1.2f)) {
                    checkCaption(sides, width, height, text, fontSize, advance)
                }
            }
        }
    }
}

/** Boxed and unboxed, at each side of the sketch and between, on grids of [sides]. */
private fun checkCaption(
    sides: IntProgression,
    width: Float,
    height: Float,
    text: String,
    fontSize: Float,
    advance: Float,
) {
    fun measure(size: Float) = { line: String -> line.length * size * advance }
    val own = measure(fontSize)(text) * 1.01f
    // Without a box, no font is taken to be wider than its size for a character.
    for (boxWidth in if (advance > 1) listOf(own, width) else listOf(null, own, width)) {
        for (align in if (boxWidth == null) listOf(Im4Align.Left) else Im4Align.entries) {
            val share = align.ordinal / 2f
            for (across in floatArrayOf(0f, 0.5f, 1f)) {
                val x = across * (width - (boxWidth ?: own))
                val wide = boxWidth ?: (width - x)
                val lines = wrapText(text, wide, measure(fontSize))
                val tall = lines.size * fontSize * 1.209f
                for (down in floatArrayOf(0f, 0.5f, 1f)) {
                    val y = down * (height - tall)
                    // Only captions that the sketch shows whole.
                    val shown =
                        x >= 0 && y >= 0 && lines.all {
                            val start = x + share * (wide - measure(fontSize)(it))
                            start >= 0 && start + measure(fontSize)(it) <= width + 0.01f
                        }
                    if (!shown) continue
                    val sketch =
                        Im4SketchBuilder(width, height).apply {
                            if (boxWidth == null) {
                                text(text, x, y, fontSize, BLACK)
                            } else {
                                text(text, x, y, fontSize, BLACK, 0, boxWidth, align)
                            }
                        }.build()
                    for (side in sides) {
                        val grid = gridFor(side, width, height, 0.75)
                        val label = sketch.toDocument(grid, null, false).figures.single() as RawFigure.Text
                        val box = (label.width ?: (grid.width - label.origin.x)).toFloat()
                        val drawn = wrapText(text, box, measure(label.fontSize.toFloat()))
                        val at = {
                            "$text $fontSize x $advance, $align $boxWidth at $x,$y on ${grid.width}: " +
                                "${label.origin} ${label.width} ${label.fontSize}"
                        }
                        // A box of a font of one cell may be wider than the grid.
                        if (wide / fontSize <= grid.width) assertTrue(drawn.size <= lines.size, at())
                        // Nor can a font be smaller than that.
                        if (fontSize * side / width < 1) continue
                        val bottom = label.origin.y + drawn.size * ceil(label.fontSize * 1.209f)
                        // Lines are counted at no more than a size for a character, to know how high they reach.
                        assertTrue(label.origin.y >= 0 && (advance > 1 || bottom <= grid.height), at())
                        for (line in drawn) {
                            val length = measure(label.fontSize.toFloat())(line)
                            val start = label.origin.x + share * (box - length)
                            assertTrue(start >= -0.01f && start + length <= grid.width + 0.01f, at())
                        }
                    }
                }
            }
        }
    }
}

class SketchMapperTest {
    @Test
    fun aPointNamesTheCellItFallsIn() {
        val line = mapped { line(0.2f, 0.9f, 63.7f, 10.5f, BLACK, 1f) }.figures.single() as RawFigure.Line
        assertEquals(RawPoint(0, 0), line.start)
        assertEquals(RawPoint(63, 10), line.end)
    }

    @Test
    fun anArrowHeadIsOneJoinedStrokeWithTheShaftBehindItsPoint() {
        val arrow =
            mapped { arrow(10.5f, 30.5f, 50.5f, 30.5f, BLACK, 4f) }.figures.single() as RawFigure.Group
        val (shaft, head) = arrow.figures
        // Head strokes of 3 widths at 150 degrees: 10.4 cells back and 6 to either side of the point.
        val points = (head as RawFigure.Path).points
        assertContentEquals(listOf(40, 36, 50, 30, 40, 24), points.flatMap { listOf(it.x, it.y) })
        // Its square end is 2 cells long, and the point extends from 4 cells back.
        assertEquals(RawPoint(46, 30), (shaft as RawFigure.Line).end)
    }

    @Test
    fun anEllipseFillsItsRectangle() {
        val area = mapped { ellipse(10f, 20f, 50f, 40f, BLACK, 0, 1f) }.figures.single() as RawFigure.Area
        assertTrue(area.ellipse)
        // The axis runs from first to second, and the other semi-axis is how far third lies from it.
        assertEquals(area.first.y, area.second.y)
        val other = abs(area.third.y - area.first.y)
        assertClose(10, area.first.x)
        assertClose(50, area.second.x)
        assertClose(20, area.first.y - other)
        assertClose(40, area.first.y + other)
    }

    @Test
    fun aStrokeKeepsItsCorners() {
        // An L of 200 points, each up to 0.2 cells off it, down the middle of a column and along the middle of a row.
        val path =
            mapped {
                beginStroke(BLACK, 1f)
                for (i in 0 until 100) strokeTo(10.5f + if (i % 2 == 0) 0.2f else -0.2f, 10.5f + i * 0.4f)
                for (i in 0 until 100) strokeTo(10.5f + i * 0.4f, 50.5f + if (i % 2 == 0) 0.2f else -0.2f)
                endStroke()
            }.figures.single() as RawFigure.Path
        assertEquals(3, path.points.size, path.points.toString())
        assertContentEquals(
            listOf(10, 10, 10, 50, 50, 50),
            path.points.flatMap { listOf(it.x, it.y) },
        )
    }

    @Test
    fun anArcBecomesAWave() {
        val arc = List(60) { PI + it * PI / 2 / 59 }.map { 40 + 20 * cos(it) to 40 + 20 * sin(it) }
        val wave = stroke(arc) as RawFigure.Wave
        // The format's curve: a quadratic whose midpoint is depth cells to the right of the chord's.
        val dx = (wave.end.x - wave.start.x).toDouble()
        val dy = (wave.end.y - wave.start.y).toDouble()
        val length = hypot(dx, dy)
        val controlX = wave.start.x + 0.5 + dx / 2 - dy / length * 2 * wave.depth
        val controlY = wave.start.y + 0.5 + dy / 2 + dx / length * 2 * wave.depth
        val curve =
            List(1001) {
                val t = it / 1000.0
                val x = (1 - t) * (1 - t) * (wave.start.x + 0.5) + 2 * t * (1 - t) * controlX +
                    t * t * (wave.end.x + 0.5)
                val y = (1 - t) * (1 - t) * (wave.start.y + 0.5) + 2 * t * (1 - t) * controlY +
                    t * t * (wave.end.y + 0.5)
                x to y
            }
        for ((x, y) in arc) assertTrue(curve.minOf { hypot(it.first - x, it.second - y) } <= 1.0, "$x, $y")
    }

    @Test
    fun anSCurveBecomesWavesThatMeetWithoutAKink() {
        val bend = List(60) { 4 + it.toDouble() to 32 + 12 * sin(it * 2 * PI / 59) }
        val waves = (stroke(bend) as RawFigure.Group).figures.map { it as RawFigure.Wave }

        assertTrue(waves.size in 2..3, waves.toString())
        for ((first, second) in waves.zipWithNext()) {
            assertEquals(first.end, second.start)
            val turn = heading(second, atStart = true) - heading(first, atStart = false)
            assertTrue(abs(atan2(sin(turn), cos(turn))) <= PI / 5, waves.toString())
        }
    }

    @Test
    fun curvesMeetAtACornerOfTheStroke() {
        val arches = List(61) { 4 + it * 56.0 / 60 to 40 - 14 * abs(sin(it * PI / 30)) }
        val waves = (stroke(arches) as RawFigure.Group).figures.map { it as RawFigure.Wave }

        assertEquals(2, waves.size, waves.toString())
        assertClose(32, waves[0].end.x)
        assertClose(40, waves[0].end.y)
    }

    @Test
    fun aThickStrokeIsOnePieceWhereItTurnsSharply() {
        val zigzag = List(61) { 4 + it * 56.0 / 60 to 20 + 20 * abs((it / 15.0) % 2 - 1) + 0.6 * sin(it * 2.0) }
        val arches = List(61) { 4 + it * 56.0 / 60 to 40 - 14 * abs(sin(it * PI / 30)) }

        val lines = stroke(zigzag, width = 6f) as RawFigure.Path
        assertTrue(lines.points.size in 5..6, lines.toString())
        assertTrue(stroke(arches, width = 6f) is RawFigure.Path)
    }

    /** The direction a wave leaves its start or reaches its end in, in radians. */
    private fun heading(wave: RawFigure.Wave, atStart: Boolean): Double {
        val dx = (wave.end.x - wave.start.x).toDouble()
        val dy = (wave.end.y - wave.start.y).toDouble()
        val off = 2 * wave.depth / hypot(dx, dy) * if (atStart) 1 else -1
        return atan2(dy / 2 + dx * off, dx / 2 - dy * off)
    }

    @Test
    fun blackOnWhiteIsMono() {
        val document = mapped { line(1f, 1f, 9f, 9f, BLACK, 1f) }
        assertEquals(Profile.Mono, document.profile)
        assertEquals(listOf(BLACK), strokes(document))
    }

    @Test
    fun grayIsGrayscale16() {
        val gray = 0xff888888.toInt()
        val document = mapped { line(1f, 1f, 9f, 9f, gray, 1f) }
        assertEquals(Profile.Grayscale16, document.profile)
        assertEquals(listOf(gray), strokes(document))
    }

    @Test
    fun aCaptionKeepsItsLinesInsideTheImageInAnyFont() {
        // The Toolchain gives a browser 30 seconds for every test together. test@jvm takes every size.
        checkCaptions(12..256 step 13)
    }

    @Test
    fun aShortCaptionWithoutABoxKeepsItsSize() {
        val text = "Checkpoint 10"
        for (fontSize in floatArrayOf(10f, 16f)) {
            for (x in floatArrayOf(0f, 5f)) {
                val sketch = Im4SketchBuilder(320f, 320f).apply { text(text, x, 100f, fontSize, BLACK) }.build()
                for (side in 12..256) {
                    val figure = sketch.toDocument(gridFor(side, 320f, 320f, 0.75), null, false).figures.single()
                    val nearest = (fontSize * side / 320).roundToInt().coerceAtLeast(1)

                    assertEquals(nearest, (figure as RawFigure.Text).fontSize, "$fontSize at $x, $side cells")
                }
            }
        }
    }

    @Test
    fun aCaptionPlacedPartlyBelowTheImageStaysThere() {
        val sketch = Im4SketchBuilder(320f, 320f).apply { text("On my way", 10f, 300f, 36f, BLACK) }.build()

        val figure = sketch.toDocument(gridFor(40, 320f, 320f, 0.75), null, false).figures.single()

        assertEquals(37, (figure as RawFigure.Text).origin.y)
    }

    /** The colors a receiver strokes with. */
    private fun strokes(document: RawDocument) =
        document.resolve(ByteArray(0)).figures.filterIsInstance<Im4Shape>().map { it.strokeArgb }

    private fun stroke(points: List<Pair<Double, Double>>, width: Float = 1f): RawFigure = mapped {
        beginStroke(BLACK, width)
        for ((x, y) in points) strokeTo(x.toFloat(), y.toFloat())
        endStroke()
    }.figures.single()

    /** The sketch on a grid with one cell for each of its units. */
    private fun mapped(draw: Im4SketchBuilder.() -> Unit): RawDocument =
        im4Sketch(64f, 64f, draw).toDocument(Grid(64, 64, 0.5), photo = null, overBase = false)

    private fun assertClose(expected: Int, actual: Int) = assertTrue(abs(expected - actual) <= 1, "$actual")
}

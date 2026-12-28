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

        val bend = List(60) { 4 + it.toDouble() to 32 + 12 * sin(it * 2 * PI / 59) }
        assertTrue(stroke(bend) is RawFigure.Path)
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

    /** The colors a receiver strokes with. */
    @Test
    fun aCaptionThatFitsItsBoxStaysOnOneLineInsideTheImage() {
        val text = "On my way"

        // Any font measures text in proportion to its size.
        fun measure(size: Float) = { line: String -> line.length * size * 0.55f }
        for (fontSize in floatArrayOf(20f, 32f, 36f, 44f)) {
            val box = measure(fontSize)(text) * 1.01f
            // Where the box starts, ending at the right edge of the sketch in the last case of each.
            for ((align, share) in listOf(Im4Align.Left to 0f, Im4Align.Center to 0.5f, Im4Align.Right to 1f)) {
                for (x in floatArrayOf(10f, (320f - box) / 2, 320f - box)) {
                    // One line whose foot is on the bottom edge of the sketch.
                    val y = 320f - fontSize * 1.21f
                    val sketch =
                        Im4SketchBuilder(320f, 320f).apply {
                            text(text, x, y, fontSize, BLACK, 0, box, align)
                        }.build()
                    for (side in 12..256) {
                        val figure = sketch.toDocument(gridFor(side, 320f, 320f, 0.75), null, false).figures.single()
                        val label = figure as RawFigure.Text
                        val width = checkNotNull(label.width)
                        val at = "font $fontSize, $align at $x, $side cells"

                        assertEquals(1, wrapText(text, width.toFloat(), measure(label.fontSize.toFloat())).size, at)
                        // A font of one cell cannot shrink.
                        if (label.fontSize > 1) assertTrue(label.origin.x >= 0 && label.origin.x + width <= side, at)
                        assertTrue(label.origin.y >= 0, at)
                        assertTrue(label.origin.y + ceil(label.fontSize * 1.209f) <= side, "$at: ${label.origin.y}")
                        // The edge the lines sit against stays where it was put.
                        val anchor = (x + share * box) * side / 320
                        assertTrue(abs(label.origin.x + share * width - anchor) <= 1, "$at: ${label.origin.x}, $width")
                    }
                }
            }
        }
    }

    @Test
    fun aCaptionInABoxWiderThanTheSketchKeepsItsPlace() {
        val text = "On my way"
        fun measure(size: Float) = { line: String -> line.length * size * 0.55f }
        // The line is wider than the 320 sketch, and fits the box.
        val fontSize = 75f
        val box = 400f
        for ((align, share) in listOf(Im4Align.Left to 0f, Im4Align.Center to 0.5f, Im4Align.Right to 1f)) {
            val anchor = 320 * share
            val sketch =
                Im4SketchBuilder(320f, 320f).apply {
                    text(text, anchor - share * box, 100f, fontSize, BLACK, 0, box, align)
                }.build()
            for (side in 12..256) {
                val figure = sketch.toDocument(gridFor(side, 320f, 320f, 0.75), null, false).figures.single()
                val label = figure as RawFigure.Text
                val width = checkNotNull(label.width)
                val at = "$align, $side cells: ${label.origin.x}, $width, ${label.fontSize}"

                assertEquals(1, wrapText(text, width.toFloat(), measure(label.fontSize.toFloat())).size, at)
                assertTrue(abs(label.origin.x + share * width - anchor * side / 320) <= 1, at)
            }
        }
    }

    @Test
    fun aShortCaptionKeepsItsSize() {
        val text = "Checkpoint 10"
        for (fontSize in floatArrayOf(10f, 16f, 20f)) {
            for (x in floatArrayOf(0f, 5f, 160f)) {
                // Short even where the font rounds up by half.
                if (x + text.length * fontSize * 0.7f * 1.5f > 320) continue
                // Unboxed, and in a box as wide as the sketch.
                val sketches =
                    listOf(
                        Im4SketchBuilder(320f, 320f).apply { text(text, x, 100f, fontSize, BLACK) },
                        Im4SketchBuilder(320f, 320f).apply {
                            text(text, 0f, 100f, fontSize, BLACK, 0, 320f, Im4Align.Left)
                        },
                    ).map { it.build() }
                for (side in 12..256) {
                    for (sketch in sketches) {
                        val figure = sketch.toDocument(gridFor(side, 320f, 320f, 0.75), null, false).figures.single()
                        val nearest = (fontSize * side / 320).roundToInt().coerceAtLeast(1)

                        assertEquals(nearest, (figure as RawFigure.Text).fontSize, "$fontSize at $x, $side cells")
                    }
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

    @Test
    fun aCaptionWithoutABoxStaysOnOneLine() {
        val text = "On my way"
        fun measure(size: Float) = { line: String -> line.length * size * 0.55f }
        for (fontSize in floatArrayOf(20f, 32f, 36f, 44f)) {
            // Just room for the text between its start and the right edge.
            val x = 320f - measure(fontSize)(text) * 1.01f
            val sketch = Im4SketchBuilder(320f, 320f).apply { text(text, x, 280f, fontSize, BLACK) }.build()
            for (side in 12..256) {
                val figure = sketch.toDocument(gridFor(side, 320f, 320f, 0.75), null, false).figures.single()
                val label = figure as RawFigure.Text
                val width = (side - label.origin.x).toFloat()

                if (label.fontSize > 1) {
                    val lines = wrapText(text, width, measure(label.fontSize.toFloat()))
                    assertEquals(1, lines.size, "font $fontSize, $side cells")
                }
            }
        }
    }

    private fun strokes(document: RawDocument) =
        document.resolve(ByteArray(0)).figures.filterIsInstance<Im4Shape>().map { it.strokeArgb }

    private fun stroke(points: List<Pair<Double, Double>>): RawFigure = mapped {
        beginStroke(BLACK, 1f)
        for ((x, y) in points) strokeTo(x.toFloat(), y.toFloat())
        endStroke()
    }.figures.single()

    /** The sketch on a grid with one cell for each of its units. */
    private fun mapped(draw: Im4SketchBuilder.() -> Unit): RawDocument =
        im4Sketch(64f, 64f, draw).toDocument(Grid(64, 64, 0.5), photo = null, overBase = false)

    private fun assertClose(expected: Int, actual: Int) = assertTrue(abs(expected - actual) <= 1, "$actual")
}

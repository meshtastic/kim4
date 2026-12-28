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

import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

private const val RED = 0xffff0000.toInt()
private const val BLUE = 0xff0000ff.toInt()

/** Palette indexes. */
private const val R = 0
private const val B = 1

class DocumentResolverTest {
    @Test
    fun cornersOfAParallelogramGoAroundIt() {
        val area = RawFigure.Area(style(), ellipse = false, RawPoint(0, 0), RawPoint(10, 6), RawPoint(8, 0))

        assertEquals("M0.5,0.5 L8.5,0.5 L10.5,6.5 L2.5,6.5 Z", shape(area).commands())
    }

    /** Every point of the curve must be on the ellipse, so this catches a wrong axis, radius, angle or control point. */
    @Test
    fun ellipseFollowsItsAxes() {
        // Axis from (0, 0) to (30, 40), so half of 50, and the third point 10 off it.
        val area = RawFigure.Area(style(), ellipse = true, RawPoint(0, 0), RawPoint(30, 40), RawPoint(7, 26))
        val points = mutableListOf<Pair<Double, Double>>()
        shape(area).trace(
            object : Im4PathSink {
                private var last = 0f to 0f

                override fun moveTo(x: Float, y: Float) {
                    last = x to y
                }

                override fun lineTo(x: Float, y: Float) = error("Not a line")

                override fun quadTo(controlX: Float, controlY: Float, x: Float, y: Float) = error("Not quadratic")

                override fun cubicTo(
                    control1X: Float,
                    control1Y: Float,
                    control2X: Float,
                    control2Y: Float,
                    x: Float,
                    y: Float,
                ) {
                    for (step in 0..8) {
                        val t = step / 8.0
                        val u = 1 - t
                        fun at(a: Float, b: Float, c: Float, d: Float) =
                            u * u * u * a + 3 * u * u * t * b + 3 * u * t * t * c + t * t * t * d
                        points += at(last.first, control1X, control2X, x) to at(last.second, control1Y, control2Y, y)
                    }
                    last = x to y
                }

                override fun close() = Unit
            },
        )

        for ((x, y) in points) {
            val dx = x - 15.5
            val dy = y - 20.5
            val along = (dx * 0.6 + dy * 0.8) / 25
            val across = (-dx * 0.8 + dy * 0.6) / 10
            assertEquals(1.0, hypot(along, across), absoluteTolerance = 1e-3)
        }
        assertTrue(points.any { it.first < 1 } && points.any { it.first > 30 })
    }

    @Test
    fun flatEllipseIsALine() {
        val area = RawFigure.Area(style(), ellipse = true, RawPoint(0, 0), RawPoint(10, 0), RawPoint(5, 0))

        assertEquals("M0.5,0.5 L10.5,0.5", shape(area).commands())
    }

    /** A positive depth lies to the right of the way from start to end, which going right on screen is down. */
    @Test
    fun waveBulgesToTheRightOfTravel() {
        val wave = RawFigure.Wave(style(), RawPoint(0, 0), RawPoint(10, 0), depth = 3, closed = true)

        assertEquals("M0.5,0.5 Q5.5,6.5 10.5,0.5 Z", shape(wave).commands())
    }

    /** Graphics libraries disagree on what a stroke without length looks like. */
    @Test
    fun strokeWithoutLengthIsASquare() {
        val path = RawFigure.Path(style(width = 3), listOf(RawPoint(4, 4), RawPoint(4, 4)), closed = false)

        val shape = shape(path)
        assertEquals(listOf(BLUE, 0), listOf(shape.fillArgb, shape.strokeArgb))
        assertEquals("M3.0,3.0 L6.0,3.0 L6.0,6.0 L3.0,6.0 Z", shape.commands())
        assertEquals(emptyList(), resolve(path.copy(closed = true)).figures)
    }

    @Test
    fun dotIsAFilledDiscInTheStrokeColor() {
        val shape = shape(RawFigure.Dot(style(width = 4), RawPoint(9, 9)))

        assertEquals(listOf(BLUE, 0), listOf(shape.fillArgb, shape.strokeArgb))
        assertTrue(shape.commands().startsWith("M11.5,9.5 C"))
    }

    @Test
    fun groupsAreFlattenedInOrderWithTheirOwnStyles() {
        val inner = RawFigure.Line(RawStyle(null, R, 1), RawPoint(0, 0), RawPoint(1, 0))
        val group =
            RawFigure.Group(style(), listOf(RawFigure.Group(style(), listOf(inner)), inner.copy(style = style())))

        assertEquals(listOf(RED, BLUE), resolve(group).figures.map { assertIs<Im4Shape>(it).strokeArgb })
    }

    @Test
    fun textWithoutAWidthRunsToTheEdge() {
        fun boxWidth(x: Int, width: Int? = null) =
            assertIs<Im4Text>(resolve(text("a", x = x, width = width)).figures.single()).boxWidth

        assertEquals(90f, boxWidth(10))
        assertEquals(100f, boxWidth(-3))
        assertEquals(1f, boxWidth(101))
        assertEquals(7f, boxWidth(10, width = 7))
    }

    /** Text with no glyph color is a filled box, and reading it aloud would tell what the image does not show. */
    @Test
    fun textsAreWhatTheImageShows() {
        val hidden = text("hidden").copy(style = RawStyle(R, null, 1))
        val group = RawFigure.Group(style(), listOf(text(" Tornado \n"), text("  ")))

        assertEquals(listOf("Tornado"), resolve(hidden, group).texts)
    }

    @Test
    fun wrapsAtSpacesAndInsideLongWords() {
        fun wrap(text: String) = wrapText(text, width = 5f) { it.length.toFloat() }

        assertEquals(listOf("ab", "cdef"), wrap("ab cdef"))
        assertEquals(listOf("ab cd", "e"), wrap("ab cd   e"))
        assertEquals(listOf("a", "bcdef", "gh"), wrap("a bcdefgh"))
        assertEquals(listOf("   ab", "cd"), wrap("   abcd"))
        assertEquals(listOf("a", "", "b"), wrap("a\r\n\nb"))

        assertEquals(listOf("a", "b"), wrapText("ab", width = 5f) { it.length * 9f })
    }

    /** Expected values are im4's: a 13 cell line for a 10 cell font, with capitals centered in it. */
    @Test
    fun layoutPlacesTheLinesThatShow() {
        fun lines(align: Im4Align) = assertIs<Im4Text>(
            resolve(text("ab\n\nabcd" + "\nx".repeat(20), width = 8).copy(align = align)).figures.single(),
        )
            .layout { it.length.toFloat() }

        val right = lines(Im4Align.Right)
        assertEquals(23 * 13f, right.boxHeight)
        // The third line starts at 26.5, and the eighth of those that show at 91.5.
        assertEquals(7, right.lines.size)
        assertEquals(listOf("ab", "abcd"), right.lines.take(2).map { it.text })
        assertEquals(listOf(6.5f, 4.5f), right.lines.take(2).map { it.x })
        assertEquals(26.5f + 10.135f, right.lines[1].baseline, absoluteTolerance = 1e-3f)
        assertEquals(3.5f, lines(Im4Align.Center).lines[0].x)
        assertEquals(0.5f, lines(Im4Align.Left).lines[0].x)
    }

    /** Zero-width characters never fill a line, so measuring the line again for each word would take seconds. */
    @Test
    fun wrappingMeasuresEachCharacterAFewTimesAtMost() {
        val hostile = "\u0301\u200b".repeat(3000)
        var measured = 0
        assertIs<Im4Text>(resolve(text(hostile, width = 5)).figures.single()).layout {
            measured += it.length
            0f
        }

        assertTrue(measured <= hostile.length * 2, "Measured $measured characters")
    }

    @Test
    fun closedPathDropsACornerThatRepeatsItsFirst() {
        val corners = listOf(RawPoint(0, 0), RawPoint(4, 0), RawPoint(4, 4), RawPoint(0, 0))

        assertEquals("M0.5,0.5 L4.5,0.5 L4.5,4.5 Z", shape(RawFigure.Path(style(), corners, closed = true)).commands())
    }

    private fun style(width: Int = 1) = RawStyle(fill = null, stroke = B, strokeWidth = width)

    private fun text(text: String, x: Int = 0, width: Int? = null) =
        RawFigure.Text(style(), RawPoint(x, 0), width, fontSize = 10, Im4Align.Left, text, RawFont())

    private fun resolve(vararg figures: RawFigure) =
        RawDocument(100, 100, Profile.Rgb4096, listOf(0xf00, 0x00f), null, style(), figures.toList(), contentBits = 0)
            .resolve(ByteArray(0))

    private fun shape(figure: RawFigure) = assertIs<Im4Shape>(resolve(figure).figures.single())
}

/** The outline as SVG path commands. */
internal fun Im4Shape.commands(): String {
    val commands = mutableListOf<String>()
    trace(
        object : Im4PathSink {
            override fun moveTo(x: Float, y: Float) {
                commands += "M${n(x)},${n(y)}"
            }

            override fun lineTo(x: Float, y: Float) {
                commands += "L${n(x)},${n(y)}"
            }

            override fun quadTo(controlX: Float, controlY: Float, x: Float, y: Float) {
                commands += "Q${n(controlX)},${n(controlY)} ${n(x)},${n(y)}"
            }

            override fun cubicTo(
                control1X: Float,
                control1Y: Float,
                control2X: Float,
                control2Y: Float,
                x: Float,
                y: Float,
            ) {
                commands += "C${n(control1X)},${n(control1Y)} ${n(control2X)},${n(control2Y)} ${n(x)},${n(y)}"
            }

            override fun close() {
                commands += "Z"
            }
        },
    )
    return commands.joinToString(" ")
}

/** One decimal, on JavaScript too, which prints 3f as 3. */
private fun n(value: Float): String {
    val tenths = (value * 10).toInt()
    return "${tenths / 10}.${tenths % 10}"
}

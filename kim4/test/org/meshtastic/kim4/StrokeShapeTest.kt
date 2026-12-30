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
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val BLACK = 0xff000000.toInt()

/** The most a hand is taken to shake, in the units of a 320 sketch. */
private const val SHAKE = 2f

class StrokeShapeTest {
    @Test
    fun aShakyStraightStrokeIsALine() {
        val shape = shapeOf(40 to 60, 260 to 200)

        assertShape(Im4StrokeShapeKind.Line, 40f, 60f, 260f, 200f, shape)
    }

    @Test
    fun aShaftWithBothBarbsIsAnArrowThatPointsWhereItWasDrawn() {
        val shape = shapeOf(40 to 160, 260 to 160, 220 to 130, 260 to 160, 220 to 190)

        assertShape(Im4StrokeShapeKind.Arrow, 40f, 160f, 260f, 160f, shape)
    }

    @Test
    fun anArrowDrawnHeadFirstStillPointsToItsHead() {
        val shape = shapeOf(220 to 190, 260 to 160, 220 to 130, 260 to 160, 40 to 160)

        assertShape(Im4StrokeShapeKind.Arrow, 40f, 160f, 260f, 160f, shape)
    }

    @Test
    fun aPenThatRestsOnTheWayStillDrawsARectangle() {
        val before = listOf(60.0 to 60.0, 110.0 to 68.0)
        val after = listOf(160 to 60, 152 to 110, 160 to 160, 110 to 152, 60 to 160, 68 to 110, 60 to 60)
        val points = before + List(200) { before.last() } + after.map { (x, y) -> x.toDouble() to y.toDouble() }

        assertShape(Im4StrokeShapeKind.Rectangle, 60f, 60f, 160f, 160f, shapeOfPoints(points))
    }

    @Test
    fun aNearlyClosedBoxIsARectangle() {
        val shape = shapeOf(60 to 80, 260 to 80, 260 to 220, 60 to 220, 60 to 95)

        assertShape(Im4StrokeShapeKind.Rectangle, 60f, 80f, 260f, 220f, shape)
    }

    @Test
    fun aNearlyClosedLoopIsAnEllipse() {
        val shape = shapeOfPoints(arc(0.95, radiusX = 100.0, radiusY = 70.0))

        assertShape(Im4StrokeShapeKind.Ellipse, 60f, 90f, 260f, 230f, shape)
    }

    @Test
    fun strokesThatAreNoShapeStayAsDrawn() {
        assertNull(shapeOf(60 to 60, 60 to 260, 220 to 260), "L")
        assertNull(shapeOf(60 to 60, 260 to 60, 60 to 260, 260 to 260), "Z")
        assertNull(shapeOf(40 to 200, 80 to 120, 120 to 200, 160 to 120, 200 to 200, 240 to 120), "zigzag")
        assertNull(shapeOf(40 to 160, 260 to 160, 220 to 130, 260 to 160), "one barb")
        assertNull(shapeOf(60 to 260, 160 to 60, 260 to 260, 60 to 260), "triangle")
        assertNull(shapeOfPoints(arc(0.8, radiusX = 90.0, radiusY = 90.0)), "open arc")
        val wave = List(80) { 40 + it * 3.0 to 160 + 60 * sin(it * 2 * PI / 79) }
        assertNull(shapeOfPoints(wave), "S")
        val spiral = List(200) { 160 + (20 + it / 2.0) * cos(it / 16.0) to 160 + (20 + it / 2.0) * sin(it / 16.0) }
        assertNull(shapeOfPoints(spiral), "spiral")
    }

    @Test
    fun onlyAStrokeHasAShape() {
        val sketch = im4Sketch(320f, 320f) { line(10f, 10f, 200f, 10f, BLACK, 4f) }

        assertNull(sketch.strokeShape(0))
    }

    /** An ellipse around (160, 160) drawn as far round as [turns]. */
    private fun arc(turns: Double, radiusX: Double, radiusY: Double) = List(90) {
        val angle = it / 89.0 * turns * 2 * PI
        160 + radiusX * cos(angle) to 160 + radiusY * sin(angle)
    }

    /** The shape of a shaky stroke along the lines through [corners]. */
    private fun shapeOf(vararg corners: Pair<Int, Int>): Im4StrokeShape? {
        val points =
            corners.toList().zipWithNext().flatMap { (a, b) ->
                List(31) {
                    val t = it / 30.0
                    a.first + (b.first - a.first) * t to a.second + (b.second - a.second) * t
                }
            }
        return shapeOfPoints(points)
    }

    private fun shapeOfPoints(points: List<Pair<Double, Double>>): Im4StrokeShape? {
        val random = Random(7)
        fun shake() = (random.nextFloat() - 0.5f) * SHAKE
        val sketch =
            im4Sketch(320f, 320f) {
                beginStroke(BLACK, 4f)
                for ((x, y) in points) strokeTo(x.toFloat() + shake(), y.toFloat() + shake())
                endStroke()
            }
        return sketch.strokeShape(0)
    }

    private fun assertShape(
        kind: Im4StrokeShapeKind,
        startX: Float,
        startY: Float,
        endX: Float,
        endY: Float,
        shape: Im4StrokeShape?,
    ) {
        assertNotNull(shape)
        assertEquals(kind, shape.kind)
        val found = listOf(shape.startX, shape.startY, shape.endX, shape.endY)
        val wanted = listOf(startX, startY, endX, endY)
        assertTrue(found.zip(wanted).all { (a, b) -> abs(a - b) <= 2 * SHAKE }, "$shape")
    }
}

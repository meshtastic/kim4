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
import kotlin.math.hypot

/** A point in cells, measured from the corner of the image rather than the center of a cell. */
internal class Position(val x: Double, val y: Double)

internal val RawPoint.center: Position
    get() = Position(x + 0.5, y + 0.5)

internal sealed interface Outline {
    fun trace(sink: Im4PathSink)

    class Polygon(private val points: List<Position>, private val closed: Boolean) : Outline {
        override fun trace(sink: Im4PathSink) {
            points.forEachIndexed { i, p ->
                if (i == 0) sink.moveTo(p.x.toFloat(), p.y.toFloat()) else sink.lineTo(p.x.toFloat(), p.y.toFloat())
            }
            if (closed) sink.close()
        }
    }

    class Quadratic(
        private val start: Position,
        private val control: Position,
        private val end: Position,
        private val closed: Boolean,
    ) : Outline {
        override fun trace(sink: Im4PathSink) {
            sink.moveTo(start.x.toFloat(), start.y.toFloat())
            sink.quadTo(control.x.toFloat(), control.y.toFloat(), end.x.toFloat(), end.y.toFloat())
            if (closed) sink.close()
        }
    }

    /** An ellipse around [center] whose half axes are the vectors ([ax], [ay]) and ([bx], [by]). */
    class Ellipse(
        private val center: Position,
        private val ax: Double,
        private val ay: Double,
        private val bx: Double,
        private val by: Double,
    ) : Outline {
        override fun trace(sink: Im4PathSink) {
            fun x(a: Double, b: Double) = (center.x + ax * a + bx * b).toFloat()

            fun y(a: Double, b: Double) = (center.y + ay * a + by * b).toFloat()
            sink.moveTo(x(1.0, 0.0), y(1.0, 0.0))
            // The end of each quarter, in units of the half axes.
            var a = 1.0
            var b = 0.0
            repeat(4) {
                val nextA = -b
                val nextB = a
                val a1 = a + nextA * ARC
                val b1 = b + nextB * ARC
                val a2 = nextA + a * ARC
                val b2 = nextB + b * ARC
                sink.cubicTo(x(a1, b1), y(a1, b1), x(a2, b2), y(a2, b2), x(nextA, nextB), y(nextA, nextB))
                a = nextA
                b = nextB
            }
            sink.close()
        }

        private companion object {
            /** How far along the tangent a cubic's control points lie to follow a quarter circle. */
            const val ARC = 0.5522847498307936
        }
    }
}

/** A straight or curved outline, or null when it has no length and shows nothing. */
internal fun RawFigure.Wave.outline(): Outline? {
    val start = start.center
    val end = end.center
    val dx = end.x - start.x
    val dy = end.y - start.y
    val length = hypot(dx, dy)
    if (length == 0.0) return null
    // A quadratic curve's midpoint is halfway to its control point, hence twice the depth.
    val offset = depth * 2 / length
    val control = Position((start.x + end.x) / 2 - dy * offset, (start.y + end.y) / 2 + dx * offset)
    return Outline.Quadratic(start, control, end, closed)
}

/** An ellipse less than half a cell to a side is a line, and one whose axis has no length shows nothing. */
internal fun RawFigure.Area.ellipseOutline(): Outline? {
    val start = first.center
    val end = second.center
    val dx = end.x - start.x
    val dy = end.y - start.y
    val length = hypot(dx, dy)
    if (length == 0.0) return null
    val center = Position((start.x + end.x) / 2, (start.y + end.y) / 2)
    val side = third.center
    val radius = abs((side.x - center.x) * -dy + (side.y - center.y) * dx) / length
    if (radius < 0.5) return Outline.Polygon(listOf(start, end), closed = false)
    return Outline.Ellipse(center, dx / 2, dy / 2, -dy / length * radius, dx / length * radius)
}

internal fun RawFigure.Area.parallelogram(): Outline {
    val a = first.center
    val b = third.center
    val c = second.center
    return Outline.Polygon(listOf(a, b, c, Position(a.x + c.x - b.x, a.y + c.y - b.y)), closed = true)
}

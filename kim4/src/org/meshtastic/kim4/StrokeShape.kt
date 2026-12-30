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
import kotlin.math.hypot

/** The shapes [Im4Sketch.strokeShape] finds. */
public enum class Im4StrokeShapeKind { Line, Arrow, Rectangle, Ellipse }

/**
 * The shape a pen stroke nearly is, in the sketch's units. Start and end are what [Im4SketchBuilder.line],
 * [Im4SketchBuilder.arrow], [Im4SketchBuilder.rectangle] and [Im4SketchBuilder.ellipse] take; an arrow's head is at
 * the end.
 */
public class Im4StrokeShape internal constructor(
    public val kind: Im4StrokeShapeKind,
    public val startX: Float,
    public val startY: Float,
    public val endX: Float,
    public val endY: Float,
) {
    override fun toString(): String = "Im4StrokeShape($kind, $startX, $startY, $endX, $endY)"
}

// Shares of the longer side of the sketch.
private const val SMALLEST = 0.05f
private const val SMALLEST_SIDE = 0.04f

/** How far the hand may shake, as a share of the stroke's extent. */
private const val SHAKE = 0.02f

/** A longer stroke than this many extents is a scribble. */
private const val LONGEST = 4f

/** Samples of an extent, so that the corners of a shape do not stand for its sides. */
private const val SAMPLES = 40

private const val LINE_STRAY = 0.04f
private const val LINE_DETOUR = 1.1f

// An arrow, as shares of its shaft.
private const val TIP_REACH = 0.92f
private const val SHAFT_STRAY = 0.06f
private const val HEAD_REACH = 0.5f
private const val BARB_SPREAD = 0.07f
private const val TIP_RETURN = 0.08f

/** The widest gap between the ends of a closed shape, as a share of its extent. */
private const val GAP = 0.18f

/** The least and most a closed shape goes around its middle. */
private const val LEAST_TURN = (1.7 * PI).toFloat()
private const val MOST_TURN = (2.4 * PI).toFloat()

// How far points may lie from an ellipse, as shares of its radius.
private const val ELLIPSE_STRAY = 0.22f
private const val ELLIPSE_MEAN_STRAY = 0.08f

// How far points may lie from a rectangle, as shares of its shorter side.
private const val SIDE_STRAY = 0.12f
private const val SIDE_MEAN_STRAY = 0.05f
private const val CORNER_MISS = 0.22f

/** A stroke's points, its bounding box, and the diagonal of that box. */
private class Trace(val points: List<SketchPoint>) {
    val left = points.minOf { it.x }
    val top = points.minOf { it.y }
    val right = points.maxOf { it.x }
    val bottom = points.maxOf { it.y }
    val extent = hypot(right - left, bottom - top)
}

/** The shape [stroke] nearly is, on a sketch whose longer side is [side], or null. */
internal fun shapeOf(stroke: SketchElement.Stroke, side: Float): Im4StrokeShape? {
    val drawn = if (stroke.closed) stroke.points + stroke.points.first() else stroke.points
    val raw = Trace(drawn)
    if (raw.extent < SMALLEST * side) return null
    // Length is measured without the shake, which would add to it at every point.
    val thinned = thin(drawn, (SHAKE * raw.extent).toDouble())
    val length = thinned.zipWithNext(::apart).sum()
    if (length > LONGEST * raw.extent) return null
    val gap = raw.extent / SAMPLES
    // The points pile up where the pen rests, which must not count for more than the rest of the stroke.
    val trace = Trace(resample(drawn, gap / 2, gap))
    return lineOf(trace, length) ?: arrowOf(trace) ?: arrowOf(Trace(trace.points.asReversed())) ?: closedOf(trace, side)
}

private fun apart(a: SketchPoint, b: SketchPoint) = hypot(b.x - a.x, b.y - a.y)

private fun shape(kind: Im4StrokeShapeKind, start: SketchPoint, end: SketchPoint) =
    Im4StrokeShape(kind, start.x, start.y, end.x, end.y)

private fun lineOf(trace: Trace, length: Float): Im4StrokeShape? {
    val start = trace.points.first()
    val end = trace.points.last()
    val chord = apart(start, end)
    val straight =
        chord > 0 && length <= LINE_DETOUR * chord &&
            trace.points.all { distance(it, start, end) <= LINE_STRAY * chord }
    return if (straight) shape(Im4StrokeShapeKind.Line, start, end) else null
}

/** A shaft to the tip, the farthest the stroke gets from its start, then a barb on each side of it. */
private fun arrowOf(trace: Trace): Im4StrokeShape? {
    val points = trace.points
    val start = points.first()
    val farthest = points.maxOf { apart(start, it) }
    var tip = points.indexOfFirst { apart(start, it) >= TIP_REACH * farthest }
    var next = tip + 1
    while (next < points.size && apart(start, points[next]) >= TIP_REACH * farthest) {
        if (apart(start, points[next]) > apart(start, points[tip])) tip = next
        next++
    }
    val end = points[tip]
    val shaft = apart(start, end)
    val straight = shaft > 0 && points.subList(0, tip + 1).all { distance(it, start, end) <= SHAFT_STRAY * shaft }
    return if (straight && isHead(points.subList(tip, points.size), start, end)) {
        shape(Im4StrokeShapeKind.Arrow, start, end)
    } else {
        null
    }
}

/** Whether [head], which begins at the tip [end], goes back to both sides of the shaft and returns to the tip. */
private fun isHead(head: List<SketchPoint>, start: SketchPoint, end: SketchPoint): Boolean {
    val shaft = apart(start, end)
    val dx = (end.x - start.x) / shaft
    val dy = (end.y - start.y) / shaft
    fun along(at: SketchPoint) = (at.x - end.x) * dx + (at.y - end.y) * dy
    fun across(at: SketchPoint) = (at.y - end.y) * dx - (at.x - end.x) * dy
    val compact = head.all { apart(end, it) <= HEAD_REACH * shaft && along(it) <= TIP_RETURN * shaft }
    val barbs =
        head.any { across(it) >= BARB_SPREAD * shaft && along(it) <= -BARB_SPREAD * shaft } &&
            head.any { across(it) <= -BARB_SPREAD * shaft && along(it) <= -BARB_SPREAD * shaft }
    val away = head.indexOfFirst { apart(end, it) > 1.5f * TIP_RETURN * shaft }
    return compact && barbs && away >= 0 && head.drop(away).any { apart(end, it) <= TIP_RETURN * shaft }
}

private fun closedOf(trace: Trace, side: Float): Im4StrokeShape? {
    val width = trace.right - trace.left
    val height = trace.bottom - trace.top
    val closed =
        minOf(width, height) >= SMALLEST_SIDE * side &&
            apart(trace.points.first(), trace.points.last()) <= GAP * trace.extent &&
            abs(turnAround(trace)) in LEAST_TURN..MOST_TURN
    val kind =
        when {
            !closed -> null
            isRectangle(trace) -> Im4StrokeShapeKind.Rectangle
            isEllipse(trace) -> Im4StrokeShapeKind.Ellipse
            else -> null
        }
    return kind?.let { Im4StrokeShape(it, trace.left, trace.top, trace.right, trace.bottom) }
}

/** The angle the stroke sweeps around the middle of its box. */
private fun turnAround(trace: Trace): Float {
    val x = (trace.left + trace.right) / 2
    val y = (trace.top + trace.bottom) / 2
    val full = (2 * PI).toFloat()
    var turned = 0f
    var last = atan2(trace.points.first().y - y, trace.points.first().x - x)
    for (at in trace.points) {
        val angle = atan2(at.y - y, at.x - x)
        var step = angle - last
        if (step > full / 2) step -= full
        if (step < -full / 2) step += full
        turned += step
        last = angle
    }
    return turned
}

private fun isEllipse(trace: Trace): Boolean {
    val x = (trace.left + trace.right) / 2
    val y = (trace.top + trace.bottom) / 2
    val rx = (trace.right - trace.left) / 2
    val ry = (trace.bottom - trace.top) / 2
    val strays = trace.points.map { abs(hypot((it.x - x) / rx, (it.y - y) / ry) - 1) }
    return strays.max() <= ELLIPSE_STRAY && strays.average() <= ELLIPSE_MEAN_STRAY
}

private fun isRectangle(trace: Trace): Boolean {
    val short = minOf(trace.right - trace.left, trace.bottom - trace.top)
    val strays =
        trace.points.map {
            minOf(minOf(it.x - trace.left, trace.right - it.x), minOf(it.y - trace.top, trace.bottom - it.y))
        }
    val corners =
        listOf(trace.left, trace.right).all { x ->
            listOf(trace.top, trace.bottom).all { y ->
                val corner = SketchPoint(x, y)
                trace.points.any { apart(corner, it) <= CORNER_MISS * short }
            }
        }
    return corners && strays.max() <= SIDE_STRAY * short && strays.average() <= SIDE_MEAN_STRAY * short
}

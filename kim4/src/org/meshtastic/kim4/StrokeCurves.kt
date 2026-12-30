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
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt

/** How many straight pieces stand for a curve when its distance from a stroke is measured. */
private const val CURVE_STEPS = 64

/** The spacing of the points a stroke is fitted to, in cells. */
private const val MIN_STEP = 0.75f
private const val MAX_GAP = 1.5f

/** Past these, a stroke is a scribble that is not worth fitting. They keep the search fast. */
private const val MAX_SAMPLES = 400
private const val MAX_NODES = 64
private const val MAX_PIECES = 32

/** How far to each side of a point, in cells, its turn is measured. */
private const val TURN_WINDOW = 4f
private const val CORNER_TURN = (60 * PI / 180).toFloat()
private const val BEND_TURN = (10 * PI / 180).toFloat()

/** The most two pieces may turn where they meet, unless the stroke has a corner there. */
private const val MAX_KINK = (35 * PI / 180).toFloat()

/** The widest stroke, in cells, whose separate pieces may meet at a corner. */
private const val MAX_NOTCHED_WIDTH = 3

/** How many evenly spaced points a piece may end at, besides corners, inflections and the thinned stroke's own. */
private const val EVEN_NODES = 16

/** The curves already fitted for one sketch, as the palette their style indexes is the sketch's. */
internal typealias CurveCache = MutableMap<CurveKey, Curves>

internal data class CurveKey(val stroke: SketchElement.Stroke, val width: Int, val height: Int, val epsilon: Double)

/** The curves of a stroke, or null when none stay by it. */
internal class Curves(val figure: RawFigure.Styled?)

/** A line or a wave between two cells, and the directions it leaves and arrives in. */
private class Piece(val figure: RawFigure.Styled, val startAngle: Float, val endAngle: Float)

/** A piece after the best chain that leads to it. */
private class Link(val piece: Piece, val previous: Link?, val count: Int, val kinks: Float)

/**
 * The points along the line through [points], none closer than [minStep] to the one before, the ends aside, and none
 * much farther than [maxGap].
 */
internal fun resample(points: List<SketchPoint>, minStep: Float, maxGap: Float): List<SketchPoint> {
    if (points.size < 2) return points
    val out = mutableListOf(points.first())
    var from = points.first()
    for (to in points.drop(1)) {
        val steps = max(1, ceil(hypot(to.x - from.x, to.y - from.y) / maxGap).toInt())
        for (i in 1..steps) {
            val t = i.toFloat() / steps
            val at = SketchPoint(from.x + (to.x - from.x) * t, from.y + (to.y - from.y) * t)
            if (hypot(at.x - out.last().x, at.y - out.last().y) >= minStep) out += at
        }
        from = to
    }
    if (out.last() != points.last()) out += points.last()
    return out
}

/**
 * The fewest lines and waves that stay by the stroke [drawn] through cells of [grid], as one figure or a group of
 * them, or null. They end at the stroke's corners and meet without a visible kink elsewhere.
 */
internal fun curvesOf(
    style: RawStyle,
    drawn: List<SketchPoint>,
    grid: Grid,
    cell: (SketchPoint) -> RawPoint,
): RawFigure.Styled? {
    // Checked first, as a far point would take a sample for each step of the way there.
    val length = drawn.zipWithNext { a, b -> hypot(b.x - a.x, b.y - a.y) }.sum()
    if (length > MAX_SAMPLES * MAX_GAP) return null
    val samples = resample(drawn, MIN_STEP, MAX_GAP)
    if (samples.size !in 2..MAX_SAMPLES) return null
    val turns = turnsOf(samples)
    val corners = cornersOf(samples, turns)
    val nodes = nodesOf(samples, turns, corners, grid.epsilon)
    if (nodes.size > MAX_NODES) return null
    fun chain(waves: Boolean) = fewest(nodes, corners.toHashSet(), PieceFitter(style, samples, grid, waves, cell))
        ?.takeIf { it.count <= MAX_PIECES }
        ?.let { last -> generateSequence(last) { it.previous }.map { it.piece }.toList().asReversed() }

    fun shows(pieces: List<Piece>) =
        style.strokeWidth > MAX_NOTCHED_WIDTH && pieces.zipWithNext().any { (a, b) -> notches(a, b) }
    val pieces = chain(waves = true)?.let { if (shows(it)) chain(waves = false) else it } ?: return null
    val figures = joinedLines(style, pieces.map { it.figure })
    return figures.singleOrNull() ?: RawFigure.Group(style, figures)
}

/** Whether the square ends of [a] and [b] would show where they meet. Two lines become one path, which has a miter. */
private fun notches(a: Piece, b: Piece): Boolean =
    abs(wrapped(b.startAngle - a.endAngle)) > MAX_KINK && !(a.figure is RawFigure.Line && b.figure is RawFigure.Line)

/** [figures] with each run of lines as one path. */
private fun joinedLines(style: RawStyle, figures: List<RawFigure.Styled>): List<RawFigure.Styled> {
    val out = mutableListOf<RawFigure.Styled>()
    for (figure in figures) {
        val before = out.lastOrNull()
        val points =
            when {
                figure !is RawFigure.Line -> null
                before is RawFigure.Line -> listOf(before.start, before.end, figure.end)
                before is RawFigure.Path -> before.points + figure.end
                else -> null
            }
        if (points == null) {
            out += figure
        } else {
            out[out.lastIndex] = RawFigure.Path(style, points, closed = false)
        }
    }
    return out
}

/** The chain of the fewest pieces from the first of [nodes] to the last, the smoothest of equals. */
private fun fewest(nodes: List<Int>, corners: Set<Int>, fitter: PieceFitter): Link? {
    val ending = List(nodes.size) { mutableListOf<Link>() }
    val order = compareBy<Link> { it.count }.thenBy { it.kinks }
    for (b in 1 until nodes.size) {
        // Going back, a corner passed over ends the search: no piece rounds one off.
        for (a in b - 1 downTo 0) {
            val piece = fitter.fit(nodes[a], nodes[b])
            if (piece != null) {
                if (a == 0) {
                    ending[b] += Link(piece, null, 1, 0f)
                } else {
                    ending[a].mapNotNull { joined(it, piece, nodes[a] in corners) }
                        .minWithOrNull(order)
                        ?.let { ending[b] += it }
                }
            }
            if (nodes[a] in corners) break
        }
    }
    return ending.last().minWithOrNull(order)
}

private fun joined(previous: Link, piece: Piece, corner: Boolean): Link? {
    val kink = if (corner) 0f else abs(wrapped(piece.startAngle - previous.piece.endAngle))
    if (kink > MAX_KINK) return null
    return Link(piece, previous, previous.count + 1, previous.kinks + kink)
}

private class PieceFitter(
    private val style: RawStyle,
    private val samples: List<SketchPoint>,
    private val grid: Grid,
    private val waves: Boolean,
    private val cell: (SketchPoint) -> RawPoint,
) {
    private val reach = grid.epsilon + 0.5
    private val deepest = max(grid.width, grid.height)

    /** A line, or else a wave when there may be [waves], that stays by the samples from [first] to [last], or null. */
    fun fit(first: Int, last: Int): Piece? {
        val start = cell(samples[first])
        val end = cell(samples[last])
        if (start == end) return null
        val from = SketchPoint(start.x + 0.5f, start.y + 0.5f)
        val to = SketchPoint(end.x + 0.5f, end.y + 0.5f)
        val span = samples.subList(first, last + 1)
        val dx = to.x - from.x
        val dy = to.y - from.y
        if (span.all { distance(it, from, to) <= reach }) {
            val angle = atan2(dy, dx)
            return Piece(RawFigure.Line(style, start, end), angle, angle)
        }
        if (!waves) return null
        val best = leastSquaresDepth(span, from, to).roundToInt()
        val depth =
            intArrayOf(best, best - 1, best + 1).firstOrNull {
                it != 0 && abs(it) <= deepest && follows(span, from, to, it)
            } ?: return null
        // The control point lies twice the depth off the middle of the chord.
        val off = 2 * depth / hypot(dx, dy)
        return Piece(
            RawFigure.Wave(style, start, end, depth, closed = false),
            atan2(dy / 2 + dx * off, dx / 2 - dy * off),
            atan2(dy / 2 - dx * off, dx / 2 + dy * off),
        )
    }

    /**
     * The curve is its chord walked evenly, moved 4t(1-t) depths to the right of the direction of travel, which on
     * screen is (-dy, dx).
     */
    private fun leastSquaresDepth(span: List<SketchPoint>, from: SketchPoint, to: SketchPoint): Float {
        val dx = to.x - from.x
        val dy = to.y - from.y
        val length = hypot(dx, dy)
        var sum = 0f
        var squares = 0f
        for (at in span) {
            val t = (((at.x - from.x) * dx + (at.y - from.y) * dy) / (length * length)).coerceIn(0f, 1f)
            val weight = 4 * t * (1 - t)
            sum += weight * ((at.x - from.x) * -dy + (at.y - from.y) * dx) / length
            squares += weight * weight
        }
        return if (squares == 0f) 0f else sum / squares
    }

    private fun follows(span: List<SketchPoint>, from: SketchPoint, to: SketchPoint, depth: Int): Boolean {
        val dx = to.x - from.x
        val dy = to.y - from.y
        val off = depth / hypot(dx, dy)
        val curve =
            List(CURVE_STEPS + 1) {
                val t = it.toFloat() / CURVE_STEPS
                val bulge = 4 * t * (1 - t) * off
                SketchPoint(from.x + dx * t - dy * bulge, from.y + dy * t + dx * bulge)
            }
        val squared = dx * dx + dy * dy
        return span.all { at ->
            // The curve beside the point is nearly always near enough, which spares the walk along all of it.
            val t = (((at.x - from.x) * dx + (at.y - from.y) * dy) / squared).coerceIn(0f, 1f)
            val bulge = 4 * t * (1 - t) * off
            hypot(at.x - from.x - dx * t + dy * bulge, at.y - from.y - dy * t - dx * bulge) <= reach ||
                (1..CURVE_STEPS).any { distance(at, curve[it - 1], curve[it]) <= reach }
        }
    }
}

/** How far the stroke turns at each sample, clockwise on screen, and 0 within a window of an end. */
private fun turnsOf(samples: List<SketchPoint>) = FloatArray(samples.size) { i ->
    val at = samples[i]
    fun far(j: Int) = hypot(samples[j].x - at.x, samples[j].y - at.y) >= TURN_WINDOW
    val before = (i - 1 downTo 0).firstOrNull(::far)
    val after = (i + 1 until samples.size).firstOrNull(::far)
    if (before == null || after == null) {
        0f
    } else {
        val a = samples[before]
        val b = samples[after]
        wrapped(atan2(b.y - at.y, b.x - at.x) - atan2(at.y - a.y, at.x - a.x))
    }
}

private fun wrapped(angle: Float): Float {
    val turn = (2 * PI).toFloat()
    return when {
        angle > PI -> angle - turn
        angle < -PI -> angle + turn
        else -> angle
    }
}

/** The samples that turn sharply, each the sharpest of those around it. */
private fun cornersOf(samples: List<SketchPoint>, turns: FloatArray): List<Int> {
    val corners = mutableListOf<Int>()
    for (i in samples.indices) {
        val sharp = abs(turns[i])
        if (sharp <= CORNER_TURN) continue
        fun near(j: Int) = hypot(samples[j].x - samples[i].x, samples[j].y - samples[i].y) < TURN_WINDOW
        val beaten =
            (i - 1 downTo 0).asSequence().takeWhile(::near).any { abs(turns[it]) >= sharp } ||
                (i + 1 until samples.size).asSequence().takeWhile(::near).any { abs(turns[it]) > sharp }
        if (!beaten) corners += i
    }
    return corners
}

/** The samples a piece may end at, in order. */
private fun nodesOf(samples: List<SketchPoint>, turns: FloatArray, corners: List<Int>, tolerance: Double): List<Int> {
    val nodes = corners.toMutableSet()
    nodes += 0
    nodes += samples.lastIndex
    // Inflections: halfway from the last clear bend one way to the first the other way.
    var bent = -1
    for (i in turns.indices) {
        if (abs(turns[i]) <= BEND_TURN) continue
        if (bent >= 0 && turns[i] > 0 != turns[bent] > 0) nodes += (bent + i) / 2
        bent = i
    }
    val kept = thin(samples, tolerance + 0.5).toHashSet()
    nodes += samples.indices.filter { samples[it] in kept }
    nodes += samples.indices step max(1, samples.size / EVEN_NODES)
    return nodes.sorted()
}

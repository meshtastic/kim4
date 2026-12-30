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
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** The average advance of a character as a share of the font size, for text that no font has measured. */
private const val ADVANCE = 0.55f

/** How far each stroke of an arrow head turns from the direction of travel. */
internal const val ARROW_ANGLE: Double = 150.0 * PI / 180.0

/** The length of an arrow head's strokes, in stroke widths. */
internal const val ARROW_HEAD: Int = 3

/**
 * A drawing to encode: a size, a background, at most one photo, and what is drawn over it, bottom to top.
 *
 * Positions and lengths are in the sketch's own units, with (0, 0) at the top left corner and y growing downward: use
 * the size of the canvas the user drew on. The encoder chooses how many cells the image has, so the same sketch can be
 * encoded finer or coarser.
 *
 * Immutable, so it is safe to share between threads. Make one with [Im4SketchBuilder].
 */
public class Im4Sketch internal constructor(
    /** Width in the sketch's units. */
    public val width: Float,
    /** Height in the sketch's units. */
    public val height: Float,
    internal val backgroundArgb: Int,
    internal val photo: SketchPhoto?,
    internal val elements: List<SketchElement>,
) {
    /** Whether the sketch has a photo. */
    public val hasPhoto: Boolean
        get() = photo != null

    /** How many strokes, lines, shapes, dots and texts the sketch has. */
    public val elementCount: Int
        get() = elements.size

    /** Whether there is nothing to send: no photo and nothing drawn. */
    public val isEmpty: Boolean
        get() = photo == null && elements.isEmpty()

    /**
     * The topmost element within [slop] units of ([x], [y]), as its number in the order added, or -1. A filled shape
     * is hit anywhere inside it, anything else on its line.
     *
     * @throws IllegalArgumentException when a number is not finite.
     */
    public fun elementAt(x: Float, y: Float, slop: Float): Int {
        requireFinite(x, y, slop)
        return elements.indexOfLast { it.isHit(x, y, slop, width) }
    }

    /**
     * The line, arrow, rectangle or ellipse that element [index] nearly is, when it is a pen stroke that is clearly
     * one. Null for any other stroke, and for an element that is no stroke.
     *
     * @throws IndexOutOfBoundsException when the sketch has no element [index].
     */
    public fun strokeShape(index: Int): Im4StrokeShape? =
        (elements[index] as? SketchElement.Stroke)?.let { shapeOf(it, max(width, height)) }

    /**
     * The smallest rectangle around element [index], stroke width included. A text's box is as wide as it may run,
     * and its height is an estimate, since kim4 has no font to measure with.
     *
     * @throws IndexOutOfBoundsException when the sketch has no element [index].
     */
    public fun boundsOf(index: Int): Im4Bounds = elements[index].bounds(width)

    override fun toString(): String = "Im4Sketch(${width}x$height, $elementCount elements, photo=$hasPhoto)"
}

/** A rectangle in a sketch's units. */
public class Im4Bounds internal constructor(
    public val left: Float,
    public val top: Float,
    public val right: Float,
    public val bottom: Float,
) {
    override fun toString(): String = "Im4Bounds($left, $top, $right, $bottom)"
}

/**
 * Builds an [Im4Sketch]. Each call adds one thing above the ones before it.
 *
 * Colors are 0xAARRGGBB. The format has no partial transparency: alpha under 128 means "paint nothing", and any other
 * color is drawn opaque. A color is sent with 4 bits a channel, so it may shift by up to 8 of 255.
 *
 * Not safe to share between threads. The sketch it builds is.
 *
 * @throws IllegalArgumentException from the constructor when [width] or [height] is not a positive finite number, and
 * from any function given a number that is not finite.
 */
public class Im4SketchBuilder(private val width: Float, private val height: Float) {
    private var backgroundArgb = -1
    private var photo: SketchPhoto? = null
    private val elements = mutableListOf<SketchElement>()
    private var stroke: OpenStroke? = null

    init {
        requireFinite(width, height)
        require(width > 0 && height > 0) { "A sketch needs a positive size" }
    }

    /** How many elements have been added. The next one added has this number. */
    public val elementCount: Int
        get() = elements.size

    /** The color behind everything. Opaque white until set; alpha under 128 leaves the image transparent. */
    public fun background(argb: Int) {
        backgroundArgb = argb
    }

    /**
     * The photo under everything drawn, blended with the background where it is translucent. A second call replaces
     * the photo and clears [photoCrop] and [photoAdjust].
     */
    public fun photo(photo: Im4Photo) {
        checkNoStroke()
        this.photo = SketchPhoto(photo, 0f, 0f, photo.width.toFloat(), photo.height.toFloat(), 0f, 0f, 0f)
    }

    /**
     * The part of the photo that fills the sketch, in the pixels of the [Im4Photo] as it was given. It is stretched to the sketch's shape, so
     * give it that shape. The whole photo until set. Parts outside the photo show the background.
     *
     * @throws IllegalStateException without a photo.
     * @throws IllegalArgumentException when the rectangle is empty.
     */
    public fun photoCrop(left: Float, top: Float, right: Float, bottom: Float) {
        val current = checkNotNull(photo) { "There is no photo to crop" }
        requireFinite(left, top, right, bottom)
        require(right > left && bottom > top) { "A crop needs a positive size" }
        photo = current.copy(left = left, top = top, right = right, bottom = bottom)
    }

    /**
     * Brightness, contrast and saturation, each from -1 to 1 with 0 leaving the photo as it is.
     *
     * @throws IllegalStateException without a photo.
     * @throws IllegalArgumentException when a number is outside -1 to 1.
     */
    public fun photoAdjust(brightness: Float, contrast: Float, saturation: Float) {
        val current = checkNotNull(photo) { "There is no photo to adjust" }
        require(listOf(brightness, contrast, saturation).all { it in -1f..1f }) { "Adjustments run from -1 to 1" }
        photo = current.copy(brightness = brightness, contrast = contrast, saturation = saturation)
    }

    /**
     * Starts a freehand stroke, [strokeWidth] wide. Follow it with [strokeTo], then [endStroke] or [closeStroke].
     *
     * @throws IllegalStateException when a stroke is already open.
     */
    public fun beginStroke(argb: Int, strokeWidth: Float) {
        checkNoStroke()
        requireFinite(strokeWidth)
        stroke = OpenStroke(argb, strokeWidth)
    }

    /**
     * Adds a point to the stroke begun with [beginStroke]. Pass every point the pointer gave; the encoder thins them.
     *
     * @throws IllegalStateException when no stroke is open.
     */
    public fun strokeTo(x: Float, y: Float) {
        val open = openStroke()
        requireFinite(x, y)
        open.points += SketchPoint(x, y)
    }

    /**
     * Ends the stroke as an open line. A stroke of one point is a dot `strokeWidth` across.
     *
     * @throws IllegalStateException when no stroke is open.
     */
    public fun endStroke() {
        finishStroke(closed = false, fillArgb = 0)
    }

    /**
     * Ends the stroke as a closed outline filled with [fillArgb].
     *
     * @throws IllegalStateException when no stroke is open.
     */
    public fun closeStroke(fillArgb: Int) {
        finishStroke(closed = true, fillArgb)
    }

    /** A straight line. */
    public fun line(x1: Float, y1: Float, x2: Float, y2: Float, argb: Int, strokeWidth: Float) {
        requireFinite(x1, y1, x2, y2, strokeWidth)
        add(SketchElement.Line(SketchPoint(x1, y1), SketchPoint(x2, y2), argb, strokeWidth, arrow = false))
    }

    /**
     * A straight line with an arrow head at ([x2], [y2]): two strokes 3 stroke widths long, joined in a point
     * there.
     */
    public fun arrow(x1: Float, y1: Float, x2: Float, y2: Float, argb: Int, strokeWidth: Float) {
        requireFinite(x1, y1, x2, y2, strokeWidth)
        add(SketchElement.Line(SketchPoint(x1, y1), SketchPoint(x2, y2), argb, strokeWidth, arrow = true))
    }

    /** A rectangle with its sides along the axes, filled with [fillArgb], then outlined with [strokeArgb]. */
    public fun rectangle(
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        strokeArgb: Int,
        fillArgb: Int,
        strokeWidth: Float,
    ) {
        box(left, top, right, bottom, strokeArgb, fillArgb, strokeWidth, ellipse = false)
    }

    /** The ellipse that fits the rectangle given, filled with [fillArgb], then outlined with [strokeArgb]. */
    public fun ellipse(
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        strokeArgb: Int,
        fillArgb: Int,
        strokeWidth: Float,
    ) {
        box(left, top, right, bottom, strokeArgb, fillArgb, strokeWidth, ellipse = true)
    }

    /** A filled disc [diameter] across, centered on ([x], [y]). */
    public fun dot(x: Float, y: Float, argb: Int, diameter: Float) {
        requireFinite(x, y, diameter)
        add(SketchElement.Dot(SketchPoint(x, y), argb, diameter))
    }

    /**
     * Text with its top left corner at ([x], [y]), [fontSize] tall, running to the right edge before it wraps.
     *
     * @throws IllegalArgumentException when [fontSize] is not over 0.
     */
    public fun text(text: String, x: Float, y: Float, fontSize: Float, argb: Int) {
        requireFinite(x, y, fontSize)
        requireFontSize(fontSize)
        label(SketchElement.Label(text, SketchPoint(x, y), fontSize, argb, 0, null, Im4Align.Left))
    }

    /**
     * Text in a box [boxWidth] wide with its top left corner at ([x], [y]). [boxArgb] fills the box behind the lines.
     * [align] says which edge of the box each line sits against. Give the box about the width of the text: one wider
     * than the sketch makes the text smaller.
     *
     * @throws IllegalArgumentException when [fontSize] is not over 0.
     */
    public fun text(
        text: String,
        x: Float,
        y: Float,
        fontSize: Float,
        argb: Int,
        boxArgb: Int,
        boxWidth: Float,
        align: Im4Align,
    ) {
        requireFinite(x, y, fontSize, boxWidth)
        requireFontSize(fontSize)
        label(SketchElement.Label(text, SketchPoint(x, y), fontSize, argb, boxArgb, boxWidth, align))
    }

    /**
     * The sketch so far. The builder can go on to build another.
     *
     * @throws IllegalStateException when a stroke was begun and not ended.
     */
    public fun build(): Im4Sketch {
        checkNoStroke()
        return Im4Sketch(width, height, backgroundArgb, photo, elements.toList())
    }

    private fun box(
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        strokeArgb: Int,
        fillArgb: Int,
        strokeWidth: Float,
        ellipse: Boolean,
    ) {
        requireFinite(left, top, right, bottom, strokeWidth)
        add(
            SketchElement.Box(
                SketchPoint(min(left, right), min(top, bottom)),
                SketchPoint(max(left, right), max(top, bottom)),
                strokeArgb,
                fillArgb,
                strokeWidth,
                ellipse,
            ),
        )
    }

    private fun label(label: SketchElement.Label) {
        checkNoStroke()
        if (label.text.isNotEmpty()) elements += label
    }

    private fun add(element: SketchElement) {
        checkNoStroke()
        elements += element
    }

    private fun finishStroke(closed: Boolean, fillArgb: Int) {
        val open = openStroke()
        stroke = null
        if (open.points.isEmpty()) return
        elements += SketchElement.Stroke(open.points.toList(), open.argb, fillArgb, open.width, closed)
    }

    private fun openStroke(): OpenStroke = checkNotNull(stroke) { "No stroke is open" }

    private fun checkNoStroke() {
        check(stroke == null) { "A stroke is open" }
    }

    private class OpenStroke(val argb: Int, val width: Float) {
        val points = mutableListOf<SketchPoint>()
    }
}

/**
 * Builds an [Im4Sketch] in a block: `im4Sketch(320f, 320f) { line(...) }`.
 *
 * @throws IllegalArgumentException and [IllegalStateException] as the functions of [Im4SketchBuilder] do.
 */
public inline fun im4Sketch(width: Float, height: Float, block: Im4SketchBuilder.() -> Unit): Im4Sketch =
    Im4SketchBuilder(width, height).apply(block).build()

private fun requireFontSize(fontSize: Float) {
    require(fontSize > 0) { "A font needs a positive size" }
}

private fun requireFinite(vararg numbers: Float) {
    require(numbers.all { it.isFinite() }) { "Numbers must be finite" }
}

/** Alpha under 128 paints nothing. */
internal fun paints(argb: Int): Boolean = argb ushr 24 >= 128

/** A sketch's photo, its crop in the photo's pixels, and its adjustments from -1 to 1. [argb] is never written. */
internal data class SketchPhoto(
    val image: Im4Photo,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val brightness: Float,
    val contrast: Float,
    val saturation: Float,
)

internal data class SketchPoint(val x: Float, val y: Float)

/** One thing drawn, in the sketch's units. */
internal sealed interface SketchElement {
    class Stroke(
        val points: List<SketchPoint>,
        val strokeArgb: Int,
        val fillArgb: Int,
        val strokeWidth: Float,
        val closed: Boolean,
    ) : SketchElement

    class Line(
        val start: SketchPoint,
        val end: SketchPoint,
        val argb: Int,
        val strokeWidth: Float,
        val arrow: Boolean,
    ) : SketchElement

    /** A rectangle or an [ellipse] from its top left to its bottom right corner. */
    class Box(
        val topLeft: SketchPoint,
        val bottomRight: SketchPoint,
        val strokeArgb: Int,
        val fillArgb: Int,
        val strokeWidth: Float,
        val ellipse: Boolean,
    ) : SketchElement

    class Dot(val center: SketchPoint, val argb: Int, val diameter: Float) : SketchElement

    /** Text whose box runs to the right edge when [boxWidth] is null. */
    class Label(
        val text: String,
        val origin: SketchPoint,
        val fontSize: Float,
        val argb: Int,
        val boxArgb: Int,
        val boxWidth: Float?,
        val align: Im4Align,
    ) : SketchElement
}

/** The strokes of an arrow head [length] long at [end], for an arrow that comes from [start]. */
internal fun arrowHead(start: SketchPoint, end: SketchPoint, length: Float): List<SketchPoint> {
    if (start == end) return emptyList()
    val travel = atan2((end.y - start.y).toDouble(), (end.x - start.x).toDouble())
    return listOf(travel + ARROW_ANGLE, travel - ARROW_ANGLE).map {
        SketchPoint(end.x + (length * cos(it)).toFloat(), end.y + (length * sin(it)).toFloat())
    }
}

private fun SketchElement.Line.segments(): List<Pair<SketchPoint, SketchPoint>> {
    val head = if (arrow) arrowHead(start, end, ARROW_HEAD * strokeWidth) else emptyList()
    return listOf(start to end) + head.map { end to it }
}

/** The mitered point of an arrow reaches a stroke width past its end, half of which the margin does not cover. */
private fun SketchElement.Line.point(): List<SketchPoint> {
    if (!arrow || start == end) return emptyList()
    val scale = strokeWidth / 2 / hypot(end.x - start.x, end.y - start.y)
    return listOf(SketchPoint(end.x + (end.x - start.x) * scale, end.y + (end.y - start.y) * scale))
}

private fun SketchElement.bounds(sketchWidth: Float): Im4Bounds = when (this) {
    is SketchElement.Stroke -> around(points, strokeWidth / 2)

    is SketchElement.Line -> around(segments().flatMap { listOf(it.first, it.second) } + point(), strokeWidth / 2)

    is SketchElement.Box -> around(listOf(topLeft, bottomRight), strokeWidth / 2)

    is SketchElement.Dot -> around(listOf(center), diameter / 2)

    is SketchElement.Label -> {
        val width = boxWidth ?: max(sketchWidth - origin.x, 0f)
        val lines = wrapText(text, width) { it.length * fontSize * ADVANCE }.size
        val bottom = origin.y + lines * fontSize * Im4Text.LINE_HEIGHT
        Im4Bounds(origin.x, origin.y, origin.x + width, bottom)
    }
}

private fun around(points: List<SketchPoint>, margin: Float) = Im4Bounds(
    points.minOf { it.x } - margin,
    points.minOf { it.y } - margin,
    points.maxOf { it.x } + margin,
    points.maxOf { it.y } + margin,
)

private fun SketchElement.isHit(x: Float, y: Float, slop: Float, sketchWidth: Float): Boolean = when (this) {
    is SketchElement.Stroke -> {
        val reach = strokeWidth / 2 + slop
        val sides = points.zipWithNext() + if (closed) listOf(points.last() to points.first()) else emptyList()
        distance(x, y, points.first(), points.first()) <= reach ||
            sides.any { distance(x, y, it.first, it.second) <= reach } ||
            (closed && paints(fillArgb) && isInside(x, y, points))
    }

    is SketchElement.Line -> segments().any { distance(x, y, it.first, it.second) <= strokeWidth / 2 + slop }

    is SketchElement.Box -> if (ellipse) isOnEllipse(x, y, slop) else isOnRectangle(x, y, slop)

    is SketchElement.Dot -> distance(x, y, center, center) <= diameter / 2 + slop

    is SketchElement.Label -> {
        val box = bounds(sketchWidth)
        x >= box.left - slop && x <= box.right + slop && y >= box.top - slop && y <= box.bottom + slop
    }
}

private fun SketchElement.Box.isOnRectangle(x: Float, y: Float, slop: Float): Boolean {
    val reach = strokeWidth / 2 + slop
    val inOuter = x >= topLeft.x - reach && x <= bottomRight.x + reach &&
        y >= topLeft.y - reach && y <= bottomRight.y + reach
    val inInner = x > topLeft.x + reach && x < bottomRight.x - reach &&
        y > topLeft.y + reach && y < bottomRight.y - reach
    return inOuter && (paints(fillArgb) || !inInner)
}

private fun SketchElement.Box.isOnEllipse(x: Float, y: Float, slop: Float): Boolean {
    val reach = strokeWidth / 2 + slop
    val dx = x - (topLeft.x + bottomRight.x) / 2
    val dy = y - (topLeft.y + bottomRight.y) / 2
    val rx = (bottomRight.x - topLeft.x) / 2
    val ry = (bottomRight.y - topLeft.y) / 2

    fun within(a: Float, b: Float) = a > 0 && b > 0 && hypot(dx / a, dy / b) <= 1
    return within(rx + reach, ry + reach) && (paints(fillArgb) || !within(rx - reach, ry - reach))
}

/** From ([x], [y]) to the nearest point of the segment from [a] to [b]. */
private fun distance(x: Float, y: Float, a: SketchPoint, b: SketchPoint): Float {
    val dx = b.x - a.x
    val dy = b.y - a.y
    val squared = dx * dx + dy * dy
    val along = if (squared == 0f) 0f else (((x - a.x) * dx + (y - a.y) * dy) / squared).coerceIn(0f, 1f)
    return hypot(x - a.x - along * dx, y - a.y - along * dy)
}

/** The non-zero rule, which the renderers fill with. */
private fun isInside(x: Float, y: Float, corners: List<SketchPoint>): Boolean {
    var winding = 0
    for (i in corners.indices) {
        val a = corners[i]
        val b = corners[(i + 1) % corners.size]
        val side = (b.x - a.x) * (y - a.y) - (x - a.x) * (b.y - a.y)
        if (a.y <= y && b.y > y && side > 0) winding++
        if (a.y > y && b.y <= y && side < 0) winding--
    }
    return winding != 0
}

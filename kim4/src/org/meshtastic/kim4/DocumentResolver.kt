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

/** Turns the document as sent into one that is ready to draw. [bytes] is the packet it came from. */
internal fun RawDocument.resolve(bytes: ByteArray): Im4Document {
    val figures = figures.flatMap(::resolve)
    val texts = figures.mapNotNull { figure ->
        (figure as? Im4Text)?.takeIf { it.glyphArgb != 0 }?.text?.trim()?.ifEmpty { null }
    }
    return Im4Document(width, height, color(background), figures, texts, baseId(bytes, contentBits))
}

private fun RawDocument.color(index: Int?): Int = if (index == null) 0 else profile.argb(palette[index])

private fun RawDocument.resolve(figure: RawFigure): List<Im4Figure> = when (figure) {
    is RawFigure.Group -> figure.figures.flatMap(::resolve)

    is RawFigure.Raster -> listOf(raster(figure))

    is RawFigure.Text -> listOfNotNull(text(figure))

    is RawFigure.Dot -> listOfNotNull(dot(figure))

    is RawFigure.Line -> listOfNotNull(polygon(figure.style, listOf(figure.start, figure.end), closed = false))

    is RawFigure.Path -> listOfNotNull(polygon(figure.style, figure.points, figure.closed))

    is RawFigure.Wave -> listOfNotNull(shape(figure.style, figure.outline()))

    is RawFigure.Area ->
        listOfNotNull(shape(figure.style, if (figure.ellipse) figure.ellipseOutline() else figure.parallelogram()))
}

private fun RawDocument.shape(style: RawStyle, outline: Outline?): Im4Shape? {
    val fill = color(style.fill)
    val stroke = color(style.stroke)
    if (outline == null || (fill == 0 && stroke == 0)) return null
    return Im4Shape(fill, stroke, style.strokeWidth.toFloat(), outline)
}

private fun RawDocument.dot(dot: RawFigure.Dot): Im4Shape? {
    val color = color(dot.style.stroke)
    if (color == 0) return null
    val radius = dot.style.strokeWidth / 2.0
    val disc = Outline.Ellipse(dot.point.center, radius, 0.0, 0.0, radius)
    return Im4Shape(fillArgb = color, strokeArgb = 0, strokeWidth = 0f, disc)
}

private fun RawDocument.polygon(style: RawStyle, points: List<RawPoint>, closed: Boolean): Im4Shape? {
    val distinct = points.filterIndexed { i, point -> i == 0 || point != points[i - 1] }
    // Closing draws the last side, so a corner there would add a side without length.
    val corners = if (closed && distinct.size > 1 &&
        distinct.last() == distinct.first()
    ) {
        distinct.dropLast(1)
    } else {
        distinct
    }
    if (corners.size > 1) return shape(style, Outline.Polygon(corners.map { it.center }, closed))
    // Graphics libraries disagree on an open stroke without length, which shows as its two square caps.
    val stroke = color(style.stroke)
    if (closed || stroke == 0) return null
    val center = corners.single().center
    val half = style.strokeWidth / 2.0
    val square =
        listOf(-half to -half, half to -half, half to half, -half to half).map { (dx, dy) ->
            Position(center.x + dx, center.y + dy)
        }
    return Im4Shape(fillArgb = stroke, strokeArgb = 0, strokeWidth = 0f, Outline.Polygon(square, true))
}

private fun RawDocument.text(text: RawFigure.Text): Im4Text? {
    val glyphs = color(text.style.stroke)
    val box = color(text.style.fill)
    if (glyphs == 0 && box == 0) return null
    val origin = text.origin.center
    return Im4Text(
        text = text.text,
        x = origin.x.toFloat(),
        y = origin.y.toFloat(),
        boxWidth = (text.width ?: (width - text.origin.x).coerceIn(1, width)).toFloat(),
        fontSize = text.fontSize.toFloat(),
        fontFamily = text.font.family,
        bold = text.font.bold,
        italic = text.font.italic,
        glyphArgb = glyphs,
        boxArgb = box,
        align = text.align,
        imageHeight = height,
    )
}

private fun RawDocument.raster(raster: RawFigure.Raster): Im4Raster {
    val colors = IntArray(raster.pixels.size) { i ->
        val entry = raster.pixels[i]
        if (entry == raster.transparent) 0 else profile.argb(entry)
    }
    return Im4Raster(raster.x, raster.y, raster.width, raster.height, colors)
}

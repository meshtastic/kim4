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

package org.meshtastic.kim4.sample

import org.meshtastic.kim4.Im4
import org.meshtastic.kim4.Im4Align
import org.meshtastic.kim4.Im4Document
import org.meshtastic.kim4.Im4FontFamily
import org.meshtastic.kim4.Im4PathSink
import org.meshtastic.kim4.Im4Raster
import org.meshtastic.kim4.Im4Result
import org.meshtastic.kim4.Im4Shape
import org.meshtastic.kim4.Im4Text
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Font
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.geom.Path2D
import java.awt.geom.Rectangle2D
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.system.exitProcess

/** Usage: im4-png <packet in hex, or a file that holds one> <output.png> [pixels per cell] */
fun main(args: Array<String>) {
    if (args.size !in 2..3) fail("Usage: im4-png <hex or file> <output.png> [pixels per cell]")
    val file = File(args[0])
    val packet = if (file.isFile) file.readBytes() else args[0].hexToByteArray()
    val document =
        when (val result = Im4.decode(packet)) {
            is Im4Result.Decoded -> result.document
            is Im4Result.Invalid -> fail("Not a valid im4 document: ${result.reason}")
            is Im4Result.Unsupported -> fail("Needs a newer kim4: ${result.reason}")
        }
    ImageIO.write(render(document, scale = args.getOrNull(2)?.toInt() ?: 4), "png", File(args[1]))
    println("$document ${document.texts}")
}

private fun fail(message: String): Nothing {
    System.err.println(message)
    exitProcess(1)
}

private fun render(document: Im4Document, scale: Int): BufferedImage {
    val image = BufferedImage(document.width * scale, document.height * scale, BufferedImage.TYPE_INT_ARGB)
    val graphics = image.createGraphics()
    graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
    graphics.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
    graphics.scale(scale.toDouble(), scale.toDouble())
    // The background is a color or 0, which paints nothing.
    graphics.color = Color(document.backgroundArgb, true)
    graphics.fillRect(0, 0, document.width, document.height)
    for (figure in document.figures) {
        when (figure) {
            is Im4Shape -> graphics.draw(figure)
            is Im4Raster -> graphics.draw(figure)
            is Im4Text -> graphics.draw(figure)
        }
    }
    graphics.dispose()
    return image
}

private fun Graphics2D.draw(shape: Im4Shape) {
    val path = Path2D.Float(Path2D.WIND_NON_ZERO)
    shape.trace(
        object : Im4PathSink {
            override fun moveTo(x: Float, y: Float) = path.moveTo(x, y)

            override fun lineTo(x: Float, y: Float) = path.lineTo(x, y)

            override fun quadTo(controlX: Float, controlY: Float, x: Float, y: Float) =
                path.quadTo(controlX, controlY, x, y)

            override fun cubicTo(
                control1X: Float,
                control1Y: Float,
                control2X: Float,
                control2Y: Float,
                x: Float,
                y: Float,
            ) = path.curveTo(control1X, control1Y, control2X, control2Y, x, y)

            override fun close() = path.closePath()
        },
    )
    color = Color(shape.fillArgb, true)
    fill(path)
    color = Color(shape.strokeArgb, true)
    stroke = BasicStroke(shape.strokeWidth, BasicStroke.CAP_SQUARE, BasicStroke.JOIN_MITER, 4f)
    draw(path)
}

private fun Graphics2D.draw(raster: Im4Raster) {
    val image = BufferedImage(raster.width, raster.height, BufferedImage.TYPE_INT_ARGB)
    image.setRGB(0, 0, raster.width, raster.height, raster.toArgbArray(), 0, raster.width)
    drawImage(image, raster.x, raster.y, null)
}

private fun Graphics2D.draw(text: Im4Text) {
    val family =
        when (text.fontFamily) {
            Im4FontFamily.Sans -> Font.SANS_SERIF
            Im4FontFamily.Serif -> Font.SERIF
            Im4FontFamily.Monospace -> Font.MONOSPACED
        }
    val style = (if (text.bold) Font.BOLD else 0) or (if (text.italic) Font.ITALIC else 0)
    font = Font(family, style, 1).deriveFont(text.fontSize)

    fun width(string: String) = font.getStringBounds(string, fontRenderContext).width.toFloat()
    val lines = text.wrap(::width)
    color = Color(text.boxArgb, true)
    fill(Rectangle2D.Float(text.x, text.y, text.boxWidth, lines.size * text.lineHeight))
    color = Color(text.glyphArgb, true)
    lines.forEachIndexed { index, line ->
        val free = text.boxWidth - width(line.trimEnd())
        val indent =
            when (text.align) {
                Im4Align.Left -> 0f
                Im4Align.Center -> free / 2
                Im4Align.Right -> free
            }
        drawString(line, text.x + indent, text.y + index * text.lineHeight + text.baseline)
    }
}

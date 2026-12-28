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

import java.awt.Color
import java.awt.Graphics2D
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

private const val TILE = 256
private const val LABEL = 34
private const val PAD = 6

/**
 * Fits every image of a folder at 163 and 217 bytes and draws what comes of it, for a person to look at. Takes the
 * folder, and writes to the folder `IM4_QUALITY_OUT` names: a PNG of each source, quick result and refined result, and
 * `sheet.png` with all of them. See docs/encoder-quality.md.
 */
object Im4QualitySheet {
    private val budgets = intArrayOf(163, 217)

    private class Tile(val image: BufferedImage, val label: List<String>)

    @JvmStatic
    fun main(args: Array<String>) {
        System.setProperty("java.awt.headless", "true")
        val sources =
            File(args.single()).listFiles().orEmpty().filter { ImageIO.getImageReadersBySuffix(it.extension).hasNext() }
        require(sources.isNotEmpty()) { "No image in ${args.single()}" }
        val out = File(checkNotNull(System.getenv("IM4_QUALITY_OUT")) { "IM4_QUALITY_OUT is not set" })
        out.mkdirs()
        val rows = sources.sortedBy { it.name }.map { file -> row(file, out) }
        write(sheet(rows), File(out, "sheet.png"))
    }

    private fun row(file: File, out: File): List<Tile> {
        val name = file.nameWithoutExtension
        val image = checkNotNull(ImageIO.read(file)) { "$file is not an image" }
        val argb = image.getRGB(0, 0, image.width, image.height, null, 0, image.width)
        val sketch =
            Im4SketchBuilder(image.width.toFloat(), image.height.toFloat())
                .apply { photo(Im4Photo(argb, image.width, image.height)) }
                .build()
        val tiles = mutableListOf(Tile(scaled(image), listOf("$name ${image.width}x${image.height}")))
        write(tiles.single().image, File(out, "$name-source.png"))
        for (budget in budgets) {
            val fitter = Fitter(sketch, Im4EncodeOptionsBuilder(budget).build())
            while (!fitter.isSearched) fitter.advance()
            val quick = fitter.result
            while (!fitter.isFinished) fitter.advance()
            for ((stage, result) in listOf("quick" to quick, "refined" to fitter.result)) {
                val encoding = checkNotNull(result.encodingOrNull) { "$name does not fit $budget bytes" }
                val tile = tile(encoding, "$stage $budget")
                println("$name ${tile.label.joinToString(", ")}")
                write(tile.image, File(out, "$name-$stage-$budget.png"))
                tiles += tile
            }
        }
        return tiles
    }

    private fun tile(encoding: Im4Encoding, stage: String): Tile {
        val raster = encoding.document.figures.filterIsInstance<Im4Raster>().single()
        val cells = BufferedImage(raster.width, raster.height, BufferedImage.TYPE_INT_ARGB)
        cells.setRGB(0, 0, raster.width, raster.height, raster.toArgbArray(), 0, raster.width)
        val size = "${raster.width}x${raster.height}, ${encoding.photoColors} colors, ${encoding.look}"
        return Tile(scaled(cells), listOf("$stage: ${encoding.byteCount} B", size))
    }

    /** [image] drawn with its longer side [TILE] pixels, hard edged when that enlarges it. */
    private fun scaled(image: BufferedImage): BufferedImage {
        val long = maxOf(image.width, image.height)
        val result = BufferedImage(TILE * image.width / long, TILE * image.height / long, BufferedImage.TYPE_INT_RGB)
        result.draw {
            val smooth = if (long > TILE) java.awt.Image.SCALE_SMOOTH else java.awt.Image.SCALE_REPLICATE
            drawImage(image.getScaledInstance(result.width, result.height, smooth), 0, 0, null)
        }
        return result
    }

    private fun sheet(rows: List<List<Tile>>): BufferedImage {
        val columns = rows.maxOf { it.size }
        val sheet =
            BufferedImage(
                columns * (TILE + PAD) + PAD,
                rows.size * (TILE + LABEL + PAD) + PAD,
                BufferedImage.TYPE_INT_RGB,
            )
        sheet.draw {
            color = Color.WHITE
            fillRect(0, 0, sheet.width, sheet.height)
            color = Color.BLACK
            for ((y, row) in rows.withIndex()) {
                for ((x, tile) in row.withIndex()) {
                    val left = PAD + x * (TILE + PAD)
                    val top = PAD + y * (TILE + LABEL + PAD)
                    drawImage(tile.image, left, top, null)
                    for ((line, text) in tile.label.withIndex()) drawString(text, left + 2, top + TILE + 14 + 16 * line)
                }
            }
        }
        return sheet
    }

    private fun BufferedImage.draw(action: Graphics2D.() -> Unit) {
        val graphics = createGraphics()
        try {
            graphics.action()
        } finally {
            graphics.dispose()
        }
    }

    private fun write(image: BufferedImage, file: File) {
        check(ImageIO.write(image, "png", file)) { "No PNG writer" }
    }
}

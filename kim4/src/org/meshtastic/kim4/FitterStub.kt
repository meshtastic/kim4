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

import kotlin.concurrent.Volatile

private const val DRAWING_SIDE = 96
private const val PHOTO_SIDE = 32
private const val PHOTO_BYTES = 150
private const val GRAY = 0x888

/** Stands in for the fit: it publishes made-up byte counts with documents a renderer can draw. */
internal class Fitter(private val sketch: Im4Sketch, private val options: Im4EncodeOptions) {
    var result: Im4EncodeResult = Im4EncodeResult.Pending()
        private set

    var isRefined: Boolean = false
        private set

    @Volatile
    private var cancelled = false

    val isFinished: Boolean
        get() = cancelled || isRefined

    fun advance(): Boolean {
        if (isFinished) return false
        if (result !is Im4EncodeResult.Pending) {
            isRefined = true
            return false
        }
        result = attempt()
        return true
    }

    fun cancel() {
        cancelled = true
    }

    private fun attempt(): Im4EncodeResult {
        val bytes = 8 + 6 * sketch.elementCount + if (sketch.hasPhoto) PHOTO_BYTES else 0
        val encoding =
            if (sketch.hasPhoto) encoding(bytes, PHOTO_SIDE, 4) else encoding(bytes, DRAWING_SIDE, 0)
        if (bytes > options.maxBytes) return Im4EncodeResult.TooBig(encoding)
        val alternatives =
            if (sketch.hasPhoto) listOf(encoding(bytes, 24, 8), encoding(bytes, 48, 2)) else emptyList()
        return Im4EncodeResult.Encoded(encoding, alternatives)
    }

    @OptIn(ExperimentalIm4Api::class)
    private fun encoding(size: Int, longSide: Int, colors: Int): Im4Encoding {
        val base = options.base
        val grid =
            if (base == null) {
                gridFor(longSide, sketch.width, sketch.height, 0.5)
            } else {
                Grid(base.width, base.height, 0.5)
            }
        val photoColors = if (colors == 0 || options.photoColors == 0) colors else options.photoColors
        val photo =
            if (sketch.hasPhoto) {
                val cells = IntArray(grid.width * grid.height) { GRAY }
                PhotoRaster(grid.width, grid.height, cells, photoColors, error = 0.0, structure = 1.0)
            } else {
                null
            }
        val bytes = ByteArray(size)
        val document = sketch.toDocument(grid, photo, overBase = base != null).resolve(bytes)
        val look = if (options.look == Im4Look.Auto) Im4Look.Photo else options.look
        return Im4Encoding(bytes, document, photoColors, simplified = false, base?.baseId ?: 0, look)
    }
}

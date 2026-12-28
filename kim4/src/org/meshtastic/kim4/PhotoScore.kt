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

import kotlin.math.exp
import kotlin.math.sqrt

private const val C1 = 0.01 * 0.01
private const val C2 = 0.03 * 0.03
private const val SSIM_RADIUS = 5

/** The sample covariance correction for the 11 x 11 window. */
private const val COVARIANCE = 121.0 / 120.0

/** How far cells are from the photo: [error] on blurred color, [structure] on lightness (mean SSIM, 1 is equal). */
internal class Score(val error: Double, val structure: Double)

/**
 * Scores cells against [reference], a [width] x [height] image in linear light. Both numbers follow the reference
 * pipeline the constants were measured with, which takes its SSIM from scikit-image.
 *
 * Its scratch arrays make it good for one thread at a time.
 */
internal class PhotoScore(reference: DoubleArray, private val width: Int, private val height: Int) {
    private val size = width * height
    private val errorFilter = Filter(gaussian(2.0, 6), mirror = false)
    private val ssimFilter = Filter(gaussian(1.5, SSIM_RADIUS), mirror = true)
    private val across = DoubleArray(size)
    private val plane = DoubleArray(size)
    private val soft = DoubleArray(size * 3)
    private val other = DoubleArray(size)
    private val work = DoubleArray(size)
    private val otherMean = DoubleArray(size)
    private val otherSquare = DoubleArray(size)
    private val product = DoubleArray(size)

    private val blurred = oklab(DoubleArray(size * 3).also { blurColor(reference, null, null, it) })
    private val lightness = oklab(reference).let { lab -> DoubleArray(size) { lab[it * 3] } }
    private val mean = DoubleArray(size).also { ssimFilter.apply(lightness, it) }
    private val square =
        DoubleArray(size).also { ssimFilter.apply(DoubleArray(size) { i -> lightness[i] * lightness[i] }, it) }

    /** Scores [argb], [columns] x [rows] cells drawn at the reference's size with nearest neighbor scaling. */
    fun measure(argb: IntArray, columns: Int, rows: Int): Score {
        val across = IntArray(width) { (2 * it + 1) * columns / (2 * width) }
        val down = IntArray(height) { (2 * it + 1) * rows / (2 * height) }
        val cell = IntArray(size) { down[it / width] * columns + across[it % width] }
        val linear = linearOfArgb(argb)
        return Score(error(linear, cell, down), structure(oklab(linear), cell, down))
    }

    private fun error(cells: DoubleArray, cell: IntArray, down: IntArray): Double {
        blurColor(cells, cell, down, soft)
        val lab = DoubleArray(3)
        val pixel = DoubleArray(3)
        var sum = 0.0
        for (p in 0 until size) {
            val at = p * 3
            // Flat areas blur to runs of one color, whose Oklab is worth keeping.
            if (p == 0 || soft[at] != pixel[0] || soft[at + 1] != pixel[1] || soft[at + 2] != pixel[2]) {
                soft.copyInto(pixel, 0, at, at + 3)
                oklab(pixel, lab)
            }
            for (channel in 0 until 3) {
                val difference = lab[channel] - blurred[at + channel]
                sum += difference * difference
            }
        }
        return 100 * sqrt(sum / size)
    }

    private fun structure(cells: DoubleArray, cell: IntArray, down: IntArray): Double {
        for (i in 0 until size) other[i] = cells[cell[i] * 3]
        ssimFilter.apply(other, otherMean, down)
        for (i in 0 until size) work[i] = other[i] * other[i]
        ssimFilter.apply(work, otherSquare, down)
        for (i in 0 until size) work[i] = other[i] * lightness[i]
        ssimFilter.apply(work, product)
        // A side too short for a whole window keeps its border.
        val border = if (minOf(width, height) > 2 * SSIM_RADIUS) SSIM_RADIUS else 0
        var sum = 0.0
        for (y in border until height - border) {
            for (x in border until width - border) {
                val i = y * width + x
                val x2 = mean[i] * mean[i]
                val y2 = otherMean[i] * otherMean[i]
                val xy = mean[i] * otherMean[i]
                val varianceX = COVARIANCE * (square[i] - x2)
                val varianceY = COVARIANCE * (otherSquare[i] - y2)
                val covariance = COVARIANCE * (product[i] - xy)
                sum += (2 * xy + C1) * (2 * covariance + C2) / ((x2 + y2 + C1) * (varianceX + varianceY + C2))
            }
        }
        return sum / ((width - 2 * border) * (height - 2 * border))
    }

    /**
     * Blurs the three channels of [colors] into [into]. With [cell], [colors] holds cells and [cell] names the one
     * each pixel shows; [down] is then the row of cells of each row of pixels.
     */
    private fun blurColor(colors: DoubleArray, cell: IntArray?, down: IntArray?, into: DoubleArray) {
        val result = DoubleArray(size)
        for (channel in 0 until 3) {
            for (i in 0 until size) plane[i] = colors[(cell?.get(i) ?: i) * 3 + channel]
            errorFilter.apply(plane, result, down)
            for (i in 0 until size) into[i * 3 + channel] = result[i]
        }
    }

    /** A separable filter. Past an edge it reads the edge again, or with [mirror] the image reflected. */
    private inner class Filter(private val kernel: DoubleArray, mirror: Boolean) {
        private val columns = indices(width, kernel.size / 2, mirror)
        private val rows = indices(height, kernel.size / 2, mirror)
        private val padded = DoubleArray(columns.size)

        /** Rows of [from] with the same number in [repeats] are equal, so each is filtered across only once. */
        fun apply(from: DoubleArray, into: DoubleArray, repeats: IntArray? = null) {
            for (y in 0 until height) {
                val start = y * width
                if (repeats != null && y > 0 && repeats[y] == repeats[y - 1]) {
                    across.copyInto(across, start, start - width, start)
                    continue
                }
                for (i in padded.indices) padded[i] = from[start + columns[i]]
                across.fill(0.0, start, start + width)
                for (k in kernel.indices) {
                    val weight = kernel[k]
                    for (x in 0 until width) across[start + x] += weight * padded[x + k]
                }
            }
            for (y in 0 until height) {
                val start = y * width
                into.fill(0.0, start, start + width)
                for (k in kernel.indices) {
                    val weight = kernel[k]
                    val row = rows[y + k] * width
                    for (x in 0 until width) into[start + x] += weight * across[row + x]
                }
            }
        }
    }

    private fun indices(size: Int, radius: Int, mirror: Boolean) = IntArray(size + 2 * radius) {
        var i = it - radius
        if (mirror) {
            while (i < 0 || i >= size) i = if (i < 0) -i - 1 else 2 * size - 1 - i
            i
        } else {
            i.coerceIn(0, size - 1)
        }
    }

    private fun gaussian(sigma: Double, radius: Int): DoubleArray {
        val kernel = DoubleArray(2 * radius + 1) { exp(-(it - radius) * (it - radius) / (2 * sigma * sigma)) }
        val total = kernel.sum()
        return DoubleArray(kernel.size) { kernel[it] / total }
    }
}

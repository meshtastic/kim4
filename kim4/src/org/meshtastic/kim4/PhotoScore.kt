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
 */
internal class PhotoScore(reference: DoubleArray, private val width: Int, private val height: Int) {
    private val errorKernel = gaussian(2.0, 6)
    private val ssimKernel = gaussian(1.5, SSIM_RADIUS)
    private val blurred = oklab(blurColor(reference))
    private val lightness = lightness(reference)
    private val mean = window(lightness)
    private val square = window(DoubleArray(lightness.size) { lightness[it] * lightness[it] })

    /** Scores [argb], [columns] x [rows] cells drawn at the reference's size with nearest neighbor scaling. */
    fun measure(argb: IntArray, columns: Int, rows: Int): Score {
        val drawn =
            IntArray(width * height) {
                val x = (2 * (it % width) + 1) * columns / (2 * width)
                val y = (2 * (it / width) + 1) * rows / (2 * height)
                argb[y * columns + x]
            }
        val linear = linearOfArgb(drawn)
        return Score(error(linear), structure(lightness(linear)))
    }

    private fun error(linear: DoubleArray): Double {
        val lab = oklab(blurColor(linear))
        var sum = 0.0
        for (i in lab.indices) sum += (lab[i] - blurred[i]) * (lab[i] - blurred[i])
        return 100 * sqrt(sum / (width * height))
    }

    private fun structure(other: DoubleArray): Double {
        val otherMean = window(other)
        val otherSquare = window(DoubleArray(other.size) { other[it] * other[it] })
        val product = window(DoubleArray(other.size) { other[it] * lightness[it] })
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

    private fun lightness(linear: DoubleArray): DoubleArray {
        val lab = oklab(linear)
        return DoubleArray(width * height) { lab[it * 3] }
    }

    private fun blurColor(linear: DoubleArray): DoubleArray {
        val result = DoubleArray(linear.size)
        for (channel in 0 until 3) {
            val plane = DoubleArray(width * height) { linear[it * 3 + channel] }
            val soft = blur(plane, errorKernel, mirror = false)
            for (i in soft.indices) result[i * 3 + channel] = soft[i]
        }
        return result
    }

    private fun window(plane: DoubleArray) = blur(plane, ssimKernel, mirror = true)

    /** A separable filter. Past an edge it reads the edge again, or with [mirror] the image reflected. */
    private fun blur(plane: DoubleArray, kernel: DoubleArray, mirror: Boolean): DoubleArray {
        val columns = indices(width, kernel.size / 2, mirror)
        val rows = indices(height, kernel.size / 2, mirror)
        val across = DoubleArray(plane.size)
        for (y in 0 until height) {
            for (x in 0 until width) {
                var sum = 0.0
                for (k in kernel.indices) sum += kernel[k] * plane[y * width + columns[x + k]]
                across[y * width + x] = sum
            }
        }
        val down = DoubleArray(plane.size)
        for (y in 0 until height) {
            for (x in 0 until width) {
                var sum = 0.0
                for (k in kernel.indices) sum += kernel[k] * across[rows[y + k] * width + x]
                down[y * width + x] = sum
            }
        }
        return down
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

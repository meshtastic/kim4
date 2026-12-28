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

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.roundToInt

private const val MAX_PHOTO_SIDE = 4096

/** The long side a photo is reduced to. */
private const val KEPT_SIDE = 1024

/**
 * A photo to put in sketches. Build it once when a person picks it: it keeps a copy of at most 1024 pixels on the long
 * side, averaged in linear light, and none of the array given. It is immutable, and safe to share between sketches and
 * threads.
 *
 * [width] and [height] stay those of the photo given, as do the units of [Im4SketchBuilder.photoCrop].
 */
public class Im4Photo private constructor(
    /** The width of the photo given, in pixels. */
    public val width: Int,
    /** The height of the photo given, in pixels. */
    public val height: Int,
    reduced: Reduced,
) {
    /** The copy that is kept: 0xAARRGGBB, not premultiplied, [keptWidth] to a row. */
    internal val pixels: IntArray = reduced.pixels
    internal val keptWidth: Int = reduced.width
    internal val keptHeight: Int = reduced.height

    /**
     * Pixels are 0xAARRGGBB row by row, not premultiplied.
     *
     * @throws IllegalArgumentException when [width] or [height] is under 1 or over 4096, or [argb] is not
     * [width] x [height] long.
     */
    public constructor(argb: IntArray, width: Int, height: Int) : this(width, height, reduced(argb, width, height))

    internal constructor(width: Int, height: Int, readRow: (y: Int, into: IntArray) -> Unit) :
        this(width, height, reduce(width, height, readRow))

    override fun toString(): String = "Im4Photo($width x $height)"

    public companion object
}

internal class Reduced(val width: Int, val height: Int, val pixels: IntArray)

private fun requireSides(width: Int, height: Int) {
    require(width in 1..MAX_PHOTO_SIDE && height in 1..MAX_PHOTO_SIDE) { "A photo is 1 to 4096 a side" }
}

private fun reduced(argb: IntArray, width: Int, height: Int): Reduced {
    requireSides(width, height)
    require(argb.size == width * height) { "A photo needs width x height pixels" }
    return reduce(width, height) { y, into -> argb.copyInto(into, 0, y * width, (y + 1) * width) }
}

/** The pixels a cell covers along one side, and the share of the cell each gives. */
private class Cover(val first: Int, val shares: DoubleArray)

private fun covers(count: Int, size: Int): List<Cover> {
    val step = size.toDouble() / count
    return List(count) { cell ->
        val low = cell * step
        val high = minOf((cell + 1) * step, size.toDouble())
        val first = floor(low).toInt()
        Cover(
            first,
            DoubleArray(ceil(high).toInt() - first) {
                (minOf(high, first + it + 1.0) - maxOf(low, (first + it).toDouble())) / step
            },
        )
    }
}

/**
 * Reads a [width] x [height] photo a row at a time and averages it down to [KEPT_SIDE] on the long side, never up.
 * A pixel counts by its alpha, so that what a clear one holds does not show.
 */
private fun reduce(width: Int, height: Int, readRow: (y: Int, into: IntArray) -> Unit): Reduced {
    requireSides(width, height)
    val long = maxOf(width, height)
    val row = IntArray(width)
    if (long <= KEPT_SIDE) {
        val pixels = IntArray(width * height)
        for (y in 0 until height) {
            readRow(y, row)
            row.copyInto(pixels, y * width)
        }
        return Reduced(width, height, pixels)
    }
    val across = (width * KEPT_SIDE + long / 2) / long
    val down = (height * KEPT_SIDE + long / 2) / long
    val columns = covers(across.coerceAtLeast(1), width)
    val rows = covers(down.coerceAtLeast(1), height)
    val pixels = IntArray(columns.size * rows.size)
    // Alpha, then red, green and blue in linear light times alpha, for each column.
    val line = DoubleArray(columns.size * 4)
    val sum = DoubleArray(columns.size * 4)
    var lineRow = -1
    for (y in rows.indices) {
        sum.fill(0.0)
        val tall = rows[y]
        for (i in tall.shares.indices) {
            if (lineRow != tall.first + i) {
                lineRow = tall.first + i
                readRow(lineRow, row)
                averageRow(row, columns, line)
            }
            for (j in sum.indices) sum[j] += tall.shares[i] * line[j]
        }
        for (x in columns.indices) pixels[y * columns.size + x] = pixel(sum, x * 4)
    }
    return Reduced(columns.size, rows.size, pixels)
}

private fun averageRow(row: IntArray, columns: List<Cover>, into: DoubleArray) {
    for (x in columns.indices) {
        val wide = columns[x]
        var alpha = 0.0
        var red = 0.0
        var green = 0.0
        var blue = 0.0
        for (i in wide.shares.indices) {
            val argb = row[wide.first + i]
            val weight = wide.shares[i] * (argb ushr 24)
            alpha += weight
            red += weight * LINEAR[argb ushr 16 and 0xff]
            green += weight * LINEAR[argb ushr 8 and 0xff]
            blue += weight * LINEAR[argb and 0xff]
        }
        into[x * 4] = alpha
        into[x * 4 + 1] = red
        into[x * 4 + 2] = green
        into[x * 4 + 3] = blue
    }
}

private fun pixel(sum: DoubleArray, at: Int): Int {
    val alpha = sum[at]
    if (alpha <= 0) return 0

    fun channel(i: Int): Int {
        val linear = (sum[at + i] / alpha).coerceIn(0.0, 1.0)
        val srgb = if (linear <= 0.0031308) linear * 12.92 else 1.055 * linear.pow(1 / 2.4) - 0.055
        return (srgb * 255).roundToInt()
    }
    return (alpha.roundToInt() shl 24) or (channel(1) shl 16) or (channel(2) shl 8) or channel(3)
}

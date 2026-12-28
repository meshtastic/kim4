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

import kotlin.math.cbrt
import kotlin.math.floor
import kotlin.math.pow

/** The linear light of each 8 bit sRGB level. */
internal val LINEAR: DoubleArray =
    DoubleArray(256) {
        val c = it / 255.0
        if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
    }

/** The 4 bit level of an sRGB channel nearest to [linear] light. */
internal fun level4096(linear: Double): Int {
    val c = linear.coerceIn(0.0, 1.0)
    val srgb = if (c <= 0.0031308) c * 12.92 else 1.055 * c.pow(1 / 2.4) - 0.055
    return floor(srgb * 15 + 0.5).toInt().coerceIn(0, 15)
}

/** The rgb4096 entry nearest to a color in linear light. */
internal fun entry4096(red: Double, green: Double, blue: Double): Int =
    level4096(red) shl 8 or (level4096(green) shl 4) or level4096(blue)

/** The color of an rgb4096 entry in linear light. */
internal fun linearOf4096(entry: Int): DoubleArray =
    doubleArrayOf(LINEAR[(entry shr 8) * 17], LINEAR[(entry shr 4 and 15) * 17], LINEAR[(entry and 15) * 17])

/** The linear light of the 0xAARRGGBB colors in [argb], 3 numbers a pixel. */
internal fun linearOfArgb(argb: IntArray): DoubleArray {
    val linear = DoubleArray(argb.size * 3)
    for (i in argb.indices) {
        linear[i * 3] = LINEAR[argb[i] ushr 16 and 0xff]
        linear[i * 3 + 1] = LINEAR[argb[i] ushr 8 and 0xff]
        linear[i * 3 + 2] = LINEAR[argb[i] and 0xff]
    }
    return linear
}

/** Oklab of linear sRGB, 3 numbers a pixel in and out (Ottosson's matrices). */
internal fun oklab(linear: DoubleArray, lab: DoubleArray = DoubleArray(linear.size)): DoubleArray {
    for (i in linear.indices step 3) {
        val r = linear[i]
        val g = linear[i + 1]
        val b = linear[i + 2]
        val l = cbrt((0.4122214708 * r + 0.5363325363 * g + 0.0514459929 * b).coerceAtLeast(0.0))
        val m = cbrt((0.2119034982 * r + 0.6806995451 * g + 0.1073969566 * b).coerceAtLeast(0.0))
        val s = cbrt((0.0883024619 * r + 0.2817188376 * g + 0.6299787005 * b).coerceAtLeast(0.0))
        lab[i] = 0.2104542553 * l + 0.7936177850 * m - 0.0040720468 * s
        lab[i + 1] = 1.9779984951 * l - 2.4285922050 * m + 0.4505937099 * s
        lab[i + 2] = 0.0259040371 * l + 0.7827717662 * m - 0.8086757660 * s
    }
    return lab
}

/** The inverse of [oklab] for one color, written over the 3 numbers at [at], each held to 0..1. */
internal fun oklabToLinear(lightness: Double, a: Double, b: Double, into: DoubleArray, at: Int) {
    val l = (lightness + 0.3963377774 * a + 0.2158037573 * b).pow(3)
    val m = (lightness - 0.1055613458 * a - 0.0638541728 * b).pow(3)
    val s = (lightness - 0.0894841775 * a - 1.2914855480 * b).pow(3)
    into[at] = (4.0767416621 * l - 3.3077115913 * m + 0.2309699292 * s).coerceIn(0.0, 1.0)
    into[at + 1] = (-1.2684380046 * l + 2.6097574011 * m - 0.3413193965 * s).coerceIn(0.0, 1.0)
    into[at + 2] = (-0.0041960863 * l - 0.7034186147 * m + 1.7076147010 * s).coerceIn(0.0, 1.0)
}

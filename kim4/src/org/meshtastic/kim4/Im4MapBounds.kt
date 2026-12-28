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

import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.ln
import kotlin.math.sinh
import kotlin.math.sqrt
import kotlin.math.tan

private const val E7 = 1e-7

/**
 * Where an image lies on the map, in degrees. When [east] is less than [west] it crosses the 180th meridian.
 *
 * im4 itself carries no position: [Im4Document.mapBoundsOrNull] works it out from the message around it.
 */
@ExperimentalIm4Api
public class Im4MapBounds internal constructor(
    public val north: Double,
    public val west: Double,
    public val south: Double,
    public val east: Double,
    private val width: Int,
    private val height: Int,
) {
    /** The latitude at [y] cells below the top of the image. */
    public fun latitudeAt(y: Float): Double {
        val top = mercatorY(north)
        return latitude(top + (mercatorY(south) - top) * y / height)
    }

    /** The longitude at [x] cells from the left of the image, from -180 to 180. */
    public fun longitudeAt(x: Float): Double {
        val longitude = west + longitudeSpan(west, east) * x / width
        return if (longitude > 180) longitude - 360 else longitude
    }

    override fun toString(): String = "Im4MapBounds(north=$north, west=$west, south=$south, east=$east)"
}

/** The bottom edge follows from the image's shape, whose cells are square in Web Mercator. */
@OptIn(ExperimentalIm4Api::class)
internal fun mapBounds(northE7: Int, westE7: Int, eastE7: Int, width: Int, height: Int): Im4MapBounds? {
    val north = northE7 * E7
    val west = westE7 * E7
    val east = eastE7 * E7
    val onGlobe = north in -90.0..90.0 && west in -180.0..180.0 && east in -180.0..180.0
    if (!onGlobe || westE7 == eastE7) return null
    val top = mercatorY(north)
    val bottom = top + longitudeSpan(west, east) / 360 * height / width
    if (top <= 0 || bottom >= 1) return null
    return Im4MapBounds(north, west, latitude(bottom), east, width, height)
}

private fun longitudeSpan(west: Double, east: Double) = if (east > west) east - west else east - west + 360

private fun mercatorY(latitude: Double): Double {
    val t = tan(latitude * PI / 180)
    return (1 - ln(t + sqrt(t * t + 1)) / PI) / 2
}

private fun latitude(y: Double) = atan(sinh(PI * (1 - 2 * y))) * 180 / PI

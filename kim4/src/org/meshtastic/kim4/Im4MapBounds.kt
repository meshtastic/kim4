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

/** A place on the map, in degrees. */
public data class Im4Position(public val latitude: Double, public val longitude: Double)

/**
 * Where an image lies on the map, in degrees. When [east] is less than [west] it crosses the 180th meridian.
 *
 * im4 itself carries no position. The message around it gives three edges, and [of] works out the fourth.
 */
public data class Im4MapBounds(
    public val north: Double,
    public val west: Double,
    public val south: Double,
    public val east: Double,
) {
    /** The center of cell ([x], [y]) of an image that is [width] by [height] cells. */
    public fun center(x: Int, y: Int, width: Int, height: Int): Im4Position {
        val top = mercatorY(north)
        val latitude = latitude(top + (mercatorY(south) - top) * (y + 0.5) / height)
        val longitude = west + longitudeSpan(west, east) * (x + 0.5) / width
        return Im4Position(latitude, if (longitude > 180) longitude - 360 else longitude)
    }

    public companion object {
        /**
         * The bounds a sender gives as three edges in 1e-7 degrees. The fourth follows from the image's shape, whose
         * cells are square in Web Mercator. Null when the edges name no area or the image runs off the projection.
         */
        public fun of(northE7: Int, westE7: Int, eastE7: Int, width: Int, height: Int): Im4MapBounds? {
            val north = northE7 * E7
            val west = westE7 * E7
            val east = eastE7 * E7
            val onGlobe = north in -90.0..90.0 && west in -180.0..180.0 && east in -180.0..180.0
            if (!onGlobe || westE7 == eastE7 || width < 1 || height < 1) return null
            val top = mercatorY(north)
            val bottom = top + longitudeSpan(west, east) / 360 * height / width
            return if (top > 0 && bottom < 1) Im4MapBounds(north, west, latitude(bottom), east) else null
        }
    }
}

private fun longitudeSpan(west: Double, east: Double) = if (east > west) east - west else east - west + 360

private fun mercatorY(latitude: Double): Double {
    val t = tan(latitude * PI / 180)
    return (1 - ln(t + sqrt(t * t + 1)) / PI) / 2
}

private fun latitude(y: Double) = atan(sinh(PI * (1 - 2 * y))) * 180 / PI

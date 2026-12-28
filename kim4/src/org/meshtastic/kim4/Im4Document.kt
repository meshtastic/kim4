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

/**
 * A decoded image, ready to draw.
 *
 * Positions and sizes are in cells, with (0, 0) at the top left corner of the image and y growing downward. To draw it
 * [width] cells wide in a space of `w` pixels, scale by `w / width` and clip to the image.
 *
 * Colors are 0xAARRGGBB with opaque alpha, or 0 for "paint nothing".
 *
 * This and everything it holds is immutable, so it is safe to share between threads.
 */
public class Im4Document internal constructor(
    /** Width in cells, 1 to 256. */
    public val width: Int,
    /** Height in cells, 1 to 256. */
    public val height: Int,
    /** The color to fill the image with before drawing the figures, or 0 when the image is transparent. */
    public val backgroundArgb: Int,
    /** What to draw, bottom to top. */
    public val figures: List<Im4Figure>,
    /** The text the image shows, bottom to top, for accessibility and previews. */
    public val texts: List<String>,
    private val base: Int,
) {
    /**
     * Names this document as the base another is drawn over: the value to compare with `PacketMedia.im4_base`. It is
     * a hash of the packet, the same whether or not the packet has its optional END byte.
     */
    @ExperimentalIm4Api
    public val baseId: Int
        get() = base

    /**
     * Where the image lies on a map, given the three edges a `MapArea` message holds, in 1e-7 degrees. Null when the
     * edges name no area or the image runs off the Web Mercator projection.
     */
    @ExperimentalIm4Api
    public fun mapBoundsOrNull(northE7: Int, westE7: Int, eastE7: Int): Im4MapBounds? =
        mapBounds(northE7, westE7, eastE7, width, height)

    override fun toString(): String = "Im4Document(${width}x$height, ${figures.size} figures)"
}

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

/** The set of colors a document draws from, in wire order. */
public enum class Im4Profile(
    internal val colors: IntArray?,
    internal val indices: IntArray?,
    internal val blackEntry: Int,
) {
    Mono(MONO_COLORS, null, 1),
    Master4(MASTER4_COLORS, null, 3),
    Master8(MASTER8_COLORS, null, 2),
    Master16(MASTER16_COLORS, null, 2),
    Master32(MASTER32_COLORS, null, 3),
    Master64(MASTER64_COLORS, null, 7),
    Grayscale16(GRAYSCALE16_COLORS, null, 15),
    Grayscale32(GRAYSCALE32_COLORS, null, 31),
    Grayscale8(GRAYSCALE8_COLORS, null, 7),
    DynamicGlobal8(null, DYNAMIC_8_INDICES, 63),
    DynamicGlobal16(null, DYNAMIC_16_INDICES, 63),
    DynamicGlobal32(null, DYNAMIC_32_INDICES, 63),
    DynamicGlobal64(null, DYNAMIC_64_INDICES, 63),
    DynamicGlobal128(null, DYNAMIC_128_INDICES, 63),
    DynamicGlobal256(null, DYNAMIC_256_INDICES, 63),
    DynamicGlobal512(null, DYNAMIC_512_INDICES, 63),
    Rgb4096(null, null, 0),
    ;

    /** Number of color references the profile has. */
    internal val size: Int = colors?.size ?: indices?.size ?: 4096

    internal val whiteEntry: Int = if (colors == null && indices == null) 0xfff else 0

    internal val isDynamic: Boolean = indices != null

    internal val isGrayscale: Boolean
        get() = this == Grayscale8 || this == Grayscale16 || this == Grayscale32

    /** Bits in a color reference. */
    internal val colorBits: Int = maxOf(1, bitLength(size - 1))

    /** The palette entry [ref] names, or null when it is outside the profile. */
    internal fun entryOfRef(ref: Int): Int? = if (ref !in 0 until size) null else indices?.get(ref) ?: ref

    /**
     * The opaque 0xAARRGGBB color of [entry], a value from [Im4Document.palette] or [Im4Figure.Raster.pixels].
     *
     * @throws IllegalArgumentException when the profile has no such entry.
     */
    public fun argb(entry: Int): Int {
        val entries = colors?.size ?: if (indices != null) GLOBAL_512.size else size
        require(entry in 0 until entries) { "$name has no palette entry $entry" }
        val rgb =
            when {
                colors != null -> colors[entry]
                indices != null -> GLOBAL_512[entry]
                else -> ((entry shr 8) * 17 shl 16) or ((entry shr 4 and 15) * 17 shl 8) or ((entry and 15) * 17)
            }
        return rgb or (0xff shl 24)
    }
}

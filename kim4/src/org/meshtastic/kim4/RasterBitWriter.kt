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

/** Writes the bits [RasterBits] reads, least significant first within each byte. */
internal class RasterBitWriter {
    private var bytes = ByteArray(32)

    var bitLength = 0
        private set

    fun bits(value: Int, count: Int) {
        if ((bitLength + count + 7) / 8 > bytes.size) bytes = bytes.copyOf(maxOf(bytes.size * 2, bytes.size + 8))
        val used = bitLength and 7
        if (used + count <= 8) {
            if (count == 0) return
            val at = bitLength shr 3
            bytes[at] = (bytes[at].toInt() or ((value and ((1 shl count) - 1)) shl used)).toByte()
            bitLength += count
            return
        }
        var rest = value
        var left = count
        while (left > 0) {
            val offset = bitLength and 7
            val take = minOf(8 - offset, left)
            val at = bitLength shr 3
            bytes[at] = (bytes[at].toInt() or ((rest and ((1 shl take) - 1)) shl offset)).toByte()
            rest = rest ushr take
            left -= take
            bitLength += take
        }
    }

    fun bit(value: Boolean) = bits(if (value) 1 else 0, 1)

    fun varUint(value: Int) {
        var rest = value
        do {
            val low = rest and 0x7f
            rest = rest ushr 7
            bits(if (rest != 0) low or 0x80 else low, 8)
        } while (rest != 0)
    }

    fun compactUint(value: Int) {
        when {
            value <= 3 -> {
                bits(0, 1)
                bits(value, 2)
            }

            value <= 19 -> {
                bits(1, 2)
                bits(value - 4, 4)
            }

            value <= 275 -> {
                bits(3, 3)
                bits(value - 20, 8)
            }

            else -> {
                bits(7, 3)
                varUint(value)
            }
        }
    }

    /** A value in 0..[max], as [RasterBits.range] reads it. */
    fun range(value: Int, max: Int) {
        if (max <= 7) bits(value, bitLength(max)) else compactUint(value)
    }

    /** A value in 0..[max], as [RasterBits.bounded] reads it: past 275 the tail is as wide as [max] needs. */
    fun bounded(value: Int, max: Int) {
        if (max <= 7 || value <= 275) {
            range(value, max)
        } else {
            bits(7, 3)
            bits(value - 276, bitLength(max - 276))
        }
    }

    fun signed(value: Int) = compactUint(if (value < 0) -value * 2 - 1 else value * 2)

    fun zeros(count: Int) {
        var left = count
        while (left > 0) {
            bits(0, minOf(left, 32))
            left -= 32
        }
    }

    fun append(other: RasterBitWriter) {
        var left = other.bitLength
        var at = 0
        while (left > 0) {
            bits(other.bytes[at++].toInt() and 0xff, minOf(left, 8))
            left -= 8
        }
    }

    fun toByteArray(): ByteArray = bytes.copyOf((bitLength + 7) / 8)
}

/** The bits [RasterBitWriter.compactUint] writes for [value]. */
internal fun compactBits(value: Int): Int = when {
    value <= 3 -> 3
    value <= 19 -> 6
    value <= 275 -> 11
    else -> 3 + 8 * ((bitLength(value) + 6) / 7)
}

/** The bits [RasterBitWriter.range] writes. */
internal fun rangeBits(value: Int, max: Int): Int = if (max <= 7) bitLength(max) else compactBits(value)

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

private const val VARUINT_STEP = 0x80

/** Writes bits least significant first within each byte, as [DocumentBits] reads them. */
internal class BitWriter {
    private var bytes = ByteArray(16)

    /** How many bits have been written. */
    var length = 0
        private set

    fun bit(value: Boolean) {
        if (length == bytes.size * 8) bytes = bytes.copyOf(bytes.size * 2)
        if (value) bytes[length shr 3] = (bytes[length shr 3].toInt() or (1 shl (length and 7))).toByte()
        length++
    }

    fun bits(value: Int, count: Int) {
        require(count == 32 || value ushr count == 0) { "$value does not fit in $count bits" }
        for (shift in 0 until count) bit(value ushr shift and 1 != 0)
    }

    /** 0 + 2 bits, 10 + 4 bits, 110 + 8 bits, 111 + varuint. */
    fun compactUint(value: Int) {
        require(value >= 0) { "$value is negative" }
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

    private fun varUint(value: Int) {
        var rest = value
        while (rest >= VARUINT_STEP) {
            bits(rest and 0x7f or VARUINT_STEP, 8)
            rest = rest ushr 7
        }
        bits(rest, 8)
    }

    fun append(other: BitWriter) {
        for (i in 0 until other.length) bit(other.bytes[i shr 3].toInt() ushr (i and 7) and 1 != 0)
    }

    /** The bits in whole bytes, the last padded with zeros. */
    fun toByteArray(): ByteArray = bytes.copyOf((length + 7) / 8)
}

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

/** The first 4 bytes, big endian, of the SHA-256 of the bytes that hold the document's first [contentBits] bits. */
internal fun baseId(bytes: ByteArray, contentBits: Int): Int = sha256Head(bytes, (contentBits + 7) / 8)

/** The first word of the SHA-256 (FIPS 180-4) of the first [length] bytes of [bytes]. */
internal fun sha256Head(bytes: ByteArray, length: Int): Int {
    val padded = bytes.copyOf(length).copyOf((length + 9 + 63) / 64 * 64)
    padded[length] = 0x80.toByte()
    val bits = length * 8L
    for (i in 0 until 8) padded[padded.size - 1 - i] = (bits ushr (8 * i)).toByte()

    val hash = INITIAL_HASH.copyOf()
    val w = IntArray(64)
    for (block in padded.indices step 64) {
        for (i in 0 until 16) {
            w[i] = (0 until 4).fold(0) { word, j -> (word shl 8) or (padded[block + i * 4 + j].toInt() and 0xff) }
        }
        for (i in 16 until 64) {
            val s0 = w[i - 15].rotateRight(7) xor w[i - 15].rotateRight(18) xor (w[i - 15] ushr 3)
            val s1 = w[i - 2].rotateRight(17) xor w[i - 2].rotateRight(19) xor (w[i - 2] ushr 10)
            w[i] = w[i - 16] + s0 + w[i - 7] + s1
        }
        val v = hash.copyOf()
        for (i in 0 until 64) {
            val s1 = v[4].rotateRight(6) xor v[4].rotateRight(11) xor v[4].rotateRight(25)
            val choice = (v[4] and v[5]) xor (v[4].inv() and v[6])
            val t1 = v[7] + s1 + choice + ROUND_CONSTANTS[i] + w[i]
            val s0 = v[0].rotateRight(2) xor v[0].rotateRight(13) xor v[0].rotateRight(22)
            val majority = (v[0] and v[1]) xor (v[0] and v[2]) xor (v[1] and v[2])
            v.copyInto(v, destinationOffset = 1, startIndex = 0, endIndex = 7)
            v[4] += t1
            v[0] = t1 + s0 + majority
        }
        for (i in hash.indices) hash[i] += v[i]
    }
    return hash[0]
}

@OptIn(ExperimentalUnsignedTypes::class)
private val INITIAL_HASH =
    uintArrayOf(
        0x6a09e667u,
        0xbb67ae85u,
        0x3c6ef372u,
        0xa54ff53au,
        0x510e527fu,
        0x9b05688cu,
        0x1f83d9abu,
        0x5be0cd19u,
    ).asIntArray()

@OptIn(ExperimentalUnsignedTypes::class)
private val ROUND_CONSTANTS =
    uintArrayOf(
        0x428a2f98u, 0x71374491u, 0xb5c0fbcfu, 0xe9b5dba5u, 0x3956c25bu, 0x59f111f1u, 0x923f82a4u, 0xab1c5ed5u,
        0xd807aa98u, 0x12835b01u, 0x243185beu, 0x550c7dc3u, 0x72be5d74u, 0x80deb1feu, 0x9bdc06a7u, 0xc19bf174u,
        0xe49b69c1u, 0xefbe4786u, 0x0fc19dc6u, 0x240ca1ccu, 0x2de92c6fu, 0x4a7484aau, 0x5cb0a9dcu, 0x76f988dau,
        0x983e5152u, 0xa831c66du, 0xb00327c8u, 0xbf597fc7u, 0xc6e00bf3u, 0xd5a79147u, 0x06ca6351u, 0x14292967u,
        0x27b70a85u, 0x2e1b2138u, 0x4d2c6dfcu, 0x53380d13u, 0x650a7354u, 0x766a0abbu, 0x81c2c92eu, 0x92722c85u,
        0xa2bfe8a1u, 0xa81a664bu, 0xc24b8b70u, 0xc76c51a3u, 0xd192e819u, 0xd6990624u, 0xf40e3585u, 0x106aa070u,
        0x19a4c116u, 0x1e376c08u, 0x2748774cu, 0x34b0bcb5u, 0x391c0cb3u, 0x4ed8aa4au, 0x5b9cca4fu, 0x682e6ff3u,
        0x748f82eeu, 0x78a5636fu, 0x84c87814u, 0x8cc70208u, 0x90befffau, 0xa4506cebu, 0xbef9a3f7u, 0xc67178f2u,
    ).asIntArray()

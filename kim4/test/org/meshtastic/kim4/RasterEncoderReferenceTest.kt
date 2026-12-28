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

import kotlin.test.Test
import kotlin.test.assertEquals

/** The cases every target checks: one in this many, a number that no pattern of the generators divides. */
internal const val STRIDE = 7

/** What im4's Dart encoder writes, from scripts/gen_raster_fixtures.py. test@jvm checks the other cases. */
class RasterEncoderReferenceTest {
    @Test
    fun rastersEncodeAsTheReferenceDoes() {
        checkRasterBodies { it % STRIDE == 0 }
    }
}

/** Encodes the layers of the fixture cases [wanted] picks by number, which must give the reference's bytes. */
internal fun checkRasterBodies(wanted: (Int) -> Boolean) {
    val cases = RASTER_BODIES.joinToString("") { it.replace("\n", "") }.split(';')
    val wrong = mutableListOf<String>()
    for ((n, case) in cases.withIndex()) {
        if (!wanted(n)) continue
        val (profileIndex, flags, hex) = case.split(',')
        val profile = Profile.entries[profileIndex.toInt()]
        val body = byteArrayOf((flags.toInt() shl 4).toByte()) + hex.hexToByteArray()
        // The bytes say which pixels they hold, so the encoder gets the same input the reference had.
        val image = RasterDecoder(RasterBits(body), profile).decode(flags.toInt())
        val ours =
            encodeRaster(image.width, image.height, image.pixels, profile, false, { false }, image.transparent)
        val actual = "${ours.flags},${ours.payload.toHexString()}"
        if (actual != "$flags,$hex") {
            wrong += "case $n: ${image.width}x${image.height} $profile is $flags,$hex, not $actual"
        }
    }
    assertEquals(emptyList(), wrong.take(5), "${wrong.size} of ${cases.size} layers differ")
    assertEquals(RASTER_BODY_CASES, cases.size)
}

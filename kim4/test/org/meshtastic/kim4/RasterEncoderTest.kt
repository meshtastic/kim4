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

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class RasterEncoderTest {
    @Test
    fun everyAlgorithmDecodesToItsInput() {
        val random = Random(1)
        val stored = mutableSetOf<RasterAlgorithm>()
        repeat(200) { n ->
            val layer = layer(random, n)
            for (algorithm in NORMAL_ALGORITHMS) {
                for (scan in RasterScan.entries) {
                    for (quick in listOf(false, true)) {
                        val body = encodeRasterBlock(layer, algorithm, scan, layer.preferredBackground, quick)
                        if (body == null) continue
                        stored += algorithm
                        val what = "layer $n, ${layer.width}x${layer.height} ${layer.profile}, $algorithm $scan"
                        assertContentEquals(layer.pixels, decode(body, layer.profile).pixels, what)
                    }
                }
            }
        }
        assertEquals(NORMAL_ALGORITHMS.toSet(), stored)
    }

    @Test
    fun theQuickEncodingIsNeverLongerThanAnyForcedOne() {
        val allowed =
            listOf(
                RasterAlgorithm.RawLocal,
                RasterAlgorithm.CompactRle,
                RasterAlgorithm.VarUintRle,
                RasterAlgorithm.LzPixels,
                RasterAlgorithm.Quadtree,
                RasterAlgorithm.RowRepeat,
                RasterAlgorithm.Bitplanes,
                RasterAlgorithm.AdaptiveBitplanes,
                RasterAlgorithm.RowDelta,
                RasterAlgorithm.CompactRowDelta,
            )
        val random = Random(2)
        repeat(100) { n ->
            val layer = layer(random, n)
            val quick = quick(layer)
            assertContentEquals(layer.pixels, decode(quick, layer.profile).pixels)
            for (algorithm in allowed) {
                for (scan in RasterScan.entries) {
                    val forced = encodeRasterBlock(layer, algorithm, scan, layer.preferredBackground, true)
                    if (forced == null) continue
                    assertTrue(quick.payload.size <= forced.payload.size, "layer $n is longer than $algorithm $scan")
                }
            }
        }
    }

    /** Pixel art drawn larger than its grid: without row repeat its bytes double. */
    @Test
    fun repeatedRowsCostAboutOneRow() {
        val random = Random(3)
        val cells = IntArray(256) { intArrayOf(0xfff, 0x000, 0xf00, 0x0a5)[random.nextInt(4)] }
        fun size(side: Int): Int {
            val pixels = IntArray(side * side) { cells[it / side * 16 / side * 16 + it % side * 16 / side] }
            return quick(RasterLayer(side, side, pixels, Profile.Rgb4096, null)).payload.size
        }
        val small = size(32)
        val large = size(64)
        assertTrue(large * 10 < small * 13, "$large bytes at 64 against $small at 32")
    }

    @Test
    fun aCancelledSearchStillStoresTheLayer() {
        val layer = layer(Random(4), 2)
        val body =
            encodeRaster(layer.width, layer.height, layer.pixels, layer.profile, quick = false, isCancelled = { true })
        assertNotNull(body)
        assertContentEquals(layer.pixels, decode(body, layer.profile).pixels)
    }

    private fun quick(layer: RasterLayer) =
        encodeRaster(layer.width, layer.height, layer.pixels, layer.profile, quick = true, isCancelled = { false })

    private fun decode(body: RasterBody, profile: Profile): RasterImage {
        val bytes = byteArrayOf((body.flags shl 4).toByte()) + body.payload
        return RasterDecoder(RasterBits(bytes), profile).decode(body.flags)
    }

    /** Flat, striped, noisy, gradient, sparse on white and repeated rows, in turn. */
    private fun layer(random: Random, n: Int): RasterLayer {
        val profile =
            listOf(Profile.Rgb4096, Profile.Grayscale16, Profile.Rgb4096, Profile.Mono, Profile.DynamicGlobal512)
                .random(random)
        val entries = profile.indices ?: IntArray(profile.size) { it }
        // Mostly small, with a few of the largest a packet can carry.
        val limit = if (n % 20 == 0) 65 else 25
        val width = random.nextInt(1, limit)
        val height = random.nextInt(1, limit)
        val colors = IntArray(random.nextInt(1, 17)) { entries[random.nextInt(entries.size)] }
        val kind = n % 6
        if (kind == 4) colors[0] = profile.whiteEntry
        val row = IntArray(width) { colors[random.nextInt(colors.size)] }
        val pixels =
            IntArray(width * height) { i ->
                val x = i % width
                val y = i / width
                when (kind) {
                    0 -> colors[0]
                    1 -> colors[y % colors.size]
                    2 -> colors[random.nextInt(colors.size)]
                    3 -> colors[(x + y) * colors.size / (width + height)]
                    4 -> if (random.nextInt(8) == 0) colors[random.nextInt(colors.size)] else colors[0]
                    else -> if (y % 3 == 0 && x == y % width) colors[0] else row[x]
                }
            }
        return RasterLayer(width, height, pixels, profile, null)
    }
}

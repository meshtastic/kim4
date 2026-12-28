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

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The larger runs of [FitTest] and the two encoder reference tests, and a test too slow for the other targets. IM4_FUZZ_CASES sets
 * how many further sketches are fitted; a large number also repeats the slowest check on more photos.
 */
class FitFuzzTest {
    private val cases = System.getenv("IM4_FUZZ_CASES")?.toInt()

    @Test
    fun moreSketchesStayWithinTheirBudgetsAndDecode() {
        for (seed in FIT_CASES until FIT_CASES + (cases ?: DEFAULT_CASES)) {
            checkBudgets(seed)
            checkDecodes(seed)
        }
    }

    @Test
    fun moreBytesNeverGiveFewerCells() {
        checkMoreBytesGiveNoFewerCells(3 until 10)
    }

    @Test
    fun resultsOnlyGetBetterWithEveryCandidate() {
        for (seed in 0 until minOf(4, 1 + (cases ?: 0) / 100)) checkResultsGetBetter(seed)
    }

    @Test
    fun aCaptionKeepsItsLinesInsideTheImageOnEveryGrid() {
        checkCaptions(12..256)
    }

    @Test
    fun theOtherRastersEncodeAsTheReferenceDoes() {
        checkRasterBodies { it % STRIDE != 0 }
    }

    @Test
    fun theOtherDocumentsEncodeAsTheReferenceDoes() {
        checkDocuments { it % STRIDE != 0 }
    }

    /** White block letters on a green board over busy scenery, so that the letters need cells and the rest colors. */
    private fun sign(): IntArray {
        val scenery = picture(7, 256)
        val letters =
            listOf(
                "111100010010001111",
                "100100101011011001",
                "100001001010101111",
                "100001111010001100",
                "111101001010001100",
            )
        return IntArray(256 * 256) {
            val x = it % 256
            val y = it / 256
            val column = (x - 56) / 8
            val row = (y - 92) / 14
            val ink = x >= 56 && y >= 92 && column < 18 && row < 5 && letters[row][column] == '1'
            when {
                ink -> -1
                x in 36..219 && y in 70..185 -> 0xff006e3c.toInt()
                else -> scenery[it]
            }
        }
    }

    @Test
    fun aSignKeepsATwoColorAlternative() {
        val result = assertIs<Im4EncodeResult.Encoded>(Im4Encoder.fit(photoSketch(sign(), 256, 256), 217))
        val winner = result.encoding

        fun band(encoding: Im4Encoding) = listOf(2, 4, 8, 16).indexOfFirst { encoding.photoColors <= it }
        val bands = result.alternatives.map(::band)
        assertFalse(band(winner) in bands, "$winner and ${result.alternatives}")
        assertEquals(bands.distinct(), bands, "${result.alternatives}")
        if (winner.photoColors == 2) return
        val twoColors = assertNotNull(result.alternatives.find { it.photoColors == 2 }, "${result.alternatives}")
        if (winner.photoColors >= 5) {
            assertTrue(twoColors.document.width >= 1.5 * winner.document.width, "$twoColors beside $winner")
        }
    }

    @Test
    fun flatArtIsNotSearchedThroughEveryCandidate() {
        // Red, white and blue bands with soft edges, so that no cells match them exactly.
        val bands = intArrayOf(0xcc2222, 0xffffff, 0x113399)
        val argb = IntArray(256 * 256) {
            val y = it / 256
            val band = (y / 86).coerceAtMost(2)
            // 6 rows of ramp into the next band.
            val next = bands[(band + 1).coerceAtMost(2)]
            val ramp = (y - (band * 86 + 80)).coerceAtLeast(0)
            var color = 0xff
            for (shift in intArrayOf(16, 8, 0)) {
                val here = bands[band] shr shift and 0xff
                color = color shl 8 or (here + ((next shr shift and 0xff) - here) * ramp / 6)
            }
            color
        }
        // Automatic would call this a graphic, which is one candidate.
        val options = Im4EncodeOptionsBuilder(163).apply { look(Im4Look.Photo) }.build()
        val session = Im4Encoder.start(photoSketch(argb, 256, 256), options)
        var steps = 0
        while (!session.isFinished) {
            session.advance()
            steps++
        }

        // One step a candidate at the largest size, so 40 candidates take more.
        assertTrue(steps < 30, "$steps steps")
        val encoding = assertIs<Im4EncodeResult.Encoded>(session.result).encoding
        assertTrue(encoding.document.width >= 80, "$encoding")
    }

    @Test
    fun aFlatMapKeepsItsSmallMarks() {
        // Two grounds, a river, a red marker and a yellow dot, drawn at 768 and averaged to 256.
        fun at(x: Int, y: Int): Int {
            // The green ground is under the line through these.
            val shore =
                when {
                    x < 300 -> 500 - x * 80 / 300
                    x < 520 -> 420 + (x - 300) * 180 / 220
                    else -> 600 - (x - 520) * 80 / 248
                }
            val river =
                when {
                    y < 200 -> 100 + y * 80 / 200
                    y < 420 -> 180 - (y - 200) * 40 / 220
                    else -> 140 + (y - 420) * 120 / 348
                }
            fun within(cx: Int, cy: Int, r: Int) = (x - cx) * (x - cx) + (y - cy) * (y - cy) <= r * r
            return when {
                within(540, 200, 20) -> 0xdc1e1e
                within(312, 612, 12) -> 0xfad200
                abs(x - river) <= 13 -> 0x5a8cd2
                y >= shore -> 0x78aa6e
                else -> 0xe6e1c8
            }
        }
        val argb = IntArray(256 * 256) {
            var color = 0xff
            val samples = IntArray(9) { i -> at(it % 256 * 3 + i % 3, it / 256 * 3 + i / 3) }
            for (shift in intArrayOf(16, 8, 0)) color = color shl 8 or (samples.sumOf { s -> s shr shift and 0xff } / 9)
            color
        }
        for (budget in intArrayOf(163, 217)) {
            val result = Im4Encoder.fit(photoSketch(argb, 256, 256), budget)
            val encoded = assertIs<Im4EncodeResult.Encoded>(result)
            val raster = encoded.encoding.document.figures.filterIsInstance<Im4Raster>().single()
            val colors = raster.toArgbArray().toSet()
            fun channel(color: Int, shift: Int) = color shr shift and 0xff
            assertTrue(
                colors.any { channel(it, 16) > 180 && channel(it, 8) < 100 && channel(it, 0) < 100 },
                "no red at $budget: ${encoded.encoding}",
            )
            assertTrue(
                colors.any { channel(it, 16) > 180 && channel(it, 8) > 150 && channel(it, 0) < 100 },
                "no yellow at $budget: ${encoded.encoding}",
            )
            assertTrue(encoded.alternatives.isNotEmpty(), "$budget")
        }
    }

    private companion object {
        const val DEFAULT_CASES = 10
    }
}

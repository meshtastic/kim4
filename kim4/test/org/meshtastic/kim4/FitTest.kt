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

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** False while the document and raster encoders are stubs. */
private const val ENCODERS_MERGED = false

private const val CASES = 300

class FitTest {
    private val budgets = intArrayOf(40, 100, 158, 163, 217, 225)

    private class Case(
        val sketch: Im4Sketch,
        val texts: List<String>,
        val base: Im4Document?,
        private val photoColors: Int,
    ) {
        @OptIn(ExperimentalIm4Api::class)
        fun options(maxBytes: Int): Im4EncodeOptions {
            val builder = Im4EncodeOptionsBuilder(maxBytes)
            base?.let(builder::base)
            builder.photoColors(photoColors)
            return builder.build()
        }
    }

    /** A sketch with a few elements: square, 4:3 or 3:4, a third over a base and some of the rest with a photo. */
    private fun case(seed: Int): Case {
        val random = Random(seed)
        val (width, height) = listOf(320f to 320f, 320f to 240f, 240f to 320f)[seed % 3]
        val base = if (seed / 3 % 3 == 0) Im4Document(32, 24, 0, emptyList(), emptyList(), seed) else null
        val builder = Im4SketchBuilder(width, height)
        val hasPhoto = base == null && seed % 10 == 0
        if (hasPhoto) builder.photo(picture(seed, 48), 48, 48)
        val texts = mutableListOf<String>()

        fun x() = random.nextFloat() * width
        fun y() = random.nextFloat() * height
        fun color() = random.nextInt() or (0xff shl 24)
        repeat(1 + random.nextInt(5)) {
            when (random.nextInt(5)) {
                0 -> {
                    builder.beginStroke(color(), 4f)
                    repeat(2 + random.nextInt(20)) { builder.strokeTo(x(), y()) }
                    builder.endStroke()
                }

                1 -> builder.arrow(x(), y(), x(), y(), color(), 5f)

                2 -> builder.rectangle(x(), y(), x(), y(), color(), 0, 4f)

                3 -> builder.ellipse(x(), y(), x(), y(), color(), color(), 4f)

                else -> {
                    val text = listOf("On my way", "Camp 2", "Всё хорошо")[random.nextInt(3)]
                    builder.text(text, x(), y(), 24f, color())
                    texts += text
                }
            }
        }
        return Case(builder.build(), texts, base, if (hasPhoto) 2 + random.nextInt(15) else 0)
    }

    /** Soft colored waves with a few hard edged discs: something with both flat and busy parts. */
    private fun picture(seed: Int, side: Int): IntArray {
        val random = Random(seed)
        val phase = DoubleArray(6) { random.nextDouble() * 2 * PI }
        val discs = List(3) { Triple(random.nextInt(side), random.nextInt(side), side / 8 + random.nextInt(side / 6)) }
        val colors = IntArray(3) { random.nextInt() or (0xff shl 24) }
        return IntArray(side * side) {
            val x = it % side
            val y = it / side
            val disc = discs.indexOfLast { (cx, cy, r) -> (x - cx) * (x - cx) + (y - cy) * (y - cy) < r * r }
            if (disc >= 0) {
                colors[disc]
            } else {
                fun channel(i: Int) =
                    (128 + 110 * sin(6.0 * x / side + phase[i]) * cos(5.0 * y / side + phase[i + 3])).toInt()
                (0xff shl 24) or (channel(0) shl 16) or (channel(1) shl 8) or channel(2)
            }
        }
    }

    private fun photoSketch(argb: IntArray, side: Int): Im4Sketch =
        Im4SketchBuilder(side.toFloat(), side.toFloat()).apply { photo(argb, side, side) }.build()

    private fun encodings(result: Im4EncodeResult): List<Im4Encoding> = when (result) {
        is Im4EncodeResult.Encoded -> listOf(result.encoding) + result.alternatives
        is Im4EncodeResult.TooBig -> listOfNotNull(result.closest)
        is Im4EncodeResult.Pending -> emptyList()
    }

    @Test
    fun anEncodingNeverPassesItsBudget() {
        if (!ENCODERS_MERGED) return
        for (seed in 0 until CASES) {
            val case = case(seed)
            for (budget in budgets) {
                val session = Im4Encoder.start(case.sketch, case.options(budget))
                while (!session.isFinished) {
                    if (!session.advance()) continue
                    when (val result = session.result) {
                        is Im4EncodeResult.Encoded ->
                            for (encoding in encodings(result)) {
                                assertTrue(encoding.toByteArray().size <= budget, "seed $seed at $budget: $encoding")
                            }

                        is Im4EncodeResult.TooBig ->
                            result.closest?.let { assertTrue(it.byteCount > budget, "seed $seed at $budget: $it") }

                        is Im4EncodeResult.Pending -> error("seed $seed: a change to nothing")
                    }
                }
            }
        }
    }

    @Test
    fun whatIsEncodedDecodesToTheSketch() {
        if (!ENCODERS_MERGED) return
        for (seed in 0 until CASES) {
            val case = case(seed)
            val sketch = case.sketch
            val result = Im4Encoder.fit(sketch, case.options(budgets[seed % budgets.size]))
            for (encoding in encodings(result)) {
                val document = assertIs<Im4Result.Decoded>(Im4.decode(encoding.toByteArray()), "seed $seed").document
                val long = max(document.width, document.height)
                val grid = gridFor(long, sketch.width, sketch.height, 0.5)
                val expected = case.base?.let { it.width to it.height } ?: (grid.width to grid.height)
                assertEquals(expected, document.width to document.height, "seed $seed")
                val rasters = document.figures.count { it is Im4Raster }
                assertEquals(if (sketch.hasPhoto) 1 else 0, rasters, "seed $seed")
                assertEquals(case.texts, document.texts, "seed $seed")
                assertEquals(case.base != null, document.backgroundArgb == 0, "seed $seed")
            }
        }
    }

    @Test
    fun resultsOnlyGetBetter() {
        if (!ENCODERS_MERGED) return
        for (seed in 0 until 4) {
            val sketch = photoSketch(picture(seed, 96), 96)
            val options = Im4EncodeOptionsBuilder(if (seed % 2 == 0) 163 else 217).build()
            val source = PhotoSource(assertNotNull(sketch.photo), sketch.backgroundArgb, Grid(256, 256, 0.75))

            fun score(encoding: Im4Encoding): Score {
                val raster = encoding.document.figures.filterIsInstance<Im4Raster>().single()
                val drawn = raster.toArgbArray()
                val entries = IntArray(drawn.size) {
                    val argb = drawn[it]
                    (argb ushr 20 and 0xf shl 8) or (argb ushr 12 and 0xf shl 4) or (argb ushr 4 and 0xf)
                }
                return source.score(entries, raster.width, raster.height)
            }

            val session = Im4Encoder.start(sketch, options)
            val winners = mutableListOf<Im4Encoding>()
            while (!session.isFinished) {
                assertFalse(session.isRefined, "seed $seed")
                if (session.advance()) winners += assertIs<Im4EncodeResult.Encoded>(session.result).encoding
            }
            for ((last, next) in winners.zipWithNext()) {
                val refit = next.photoColors == last.photoColors && next.document.width >= last.document.width
                val before = score(last)
                val after = score(next)
                val dominated =
                    after.error >= before.error && after.structure <= before.structure &&
                        (after.error > before.error || after.structure < before.structure)
                assertFalse(!refit && dominated, "seed $seed: $next after $last")
            }
            assertTrue(session.isRefined, "seed $seed")

            val whole = encodings(Im4Encoder.fit(sketch, options))
            val stepped = encodings(session.result)
            assertEquals(stepped.size, whole.size, "seed $seed")
            for (i in whole.indices) assertContentEquals(stepped[i].toByteArray(), whole[i].toByteArray(), "seed $seed")
        }
    }

    @Test
    fun moreBytesNeverGiveFewerCells() {
        if (!ENCODERS_MERGED) return
        val only = listOf(Candidate(8, 0.006))
        var smaller = 0
        var larger = 0
        for (seed in 0 until 10) {
            val sketch = photoSketch(picture(seed, 96), 96)

            fun firstSize(maxBytes: Int): Int {
                val fitter = Fitter(sketch, Im4EncodeOptionsBuilder(maxBytes).build(), only)
                while (!fitter.advance()) assertFalse(fitter.isFinished, "seed $seed")
                return assertIs<Im4EncodeResult.Encoded>(fitter.result).encoding.document.width
            }
            val at163 = firstSize(163)
            val at217 = firstSize(217)
            assertTrue(at217 >= at163, "seed $seed: $at217 cells at 217 bytes, $at163 at 163")
            smaller += at163
            larger += at217
        }
        // A search that stops at its lower bound gives every photo the same size.
        assertTrue(larger > smaller)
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
        if (!ENCODERS_MERGED) return
        val result = assertIs<Im4EncodeResult.Encoded>(Im4Encoder.fit(photoSketch(sign(), 256), 217))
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

    /** 40 shaky lines: many points to say finely, two each once the shake is thinned away. */
    private fun scribble(): Im4Sketch {
        val random = Random(40)
        val builder = Im4SketchBuilder(320f, 320f)

        fun at() = 10 + random.nextFloat() * 300
        repeat(40) {
            val fromX = at()
            val fromY = at()
            val toX = at()
            val toY = at()
            builder.beginStroke(0xff000000.toInt(), 3f)
            for (i in 0..60) {
                builder.strokeTo(
                    fromX + (toX - fromX) * i / 60 + random.nextFloat() * 8 - 4,
                    fromY + (toY - fromY) * i / 60 + random.nextFloat() * 8 - 4,
                )
            }
            builder.endStroke()
        }
        return builder.build()
    }

    @Test
    fun aDrawingGivesUpDetailBeforeItFails() {
        if (!ENCODERS_MERGED) return
        val sketch = scribble()
        val finest = sketch.toDocument(gridFor(96, 320f, 320f, 0.5), null, overBase = false)
        assertTrue(finest.encode { error("A drawing has no raster") }.size > 600)

        val at163 = Im4Encoder.fit(sketch, 163)
        val at217 = assertIs<Im4EncodeResult.Encoded>(Im4Encoder.fit(sketch, 217))
        val at225 = assertIs<Im4EncodeResult.Encoded>(Im4Encoder.fit(sketch, 225))

        assertTrue(at217.encoding.simplified)
        val coarser = at163.encodingOrNull?.document?.width ?: 0
        assertTrue(at225.encoding.document.width >= coarser)
    }

    @Test
    fun aCancelledSessionKeepsItsResult() {
        if (!ENCODERS_MERGED) return
        val session = Im4Encoder.start(photoSketch(picture(1, 48), 48), Im4EncodeOptionsBuilder(217).build())
        while (!session.advance()) assertFalse(session.isFinished)
        val result = session.result

        session.cancel()

        assertFalse(session.advance())
        assertTrue(session.isFinished)
        assertSame(result, session.result)
    }
}

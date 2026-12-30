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

private val budgets = intArrayOf(40, 100, 158, 163, 217, 225)

/** The seeded sketches every target fits. test@jvm carries on from here. */
internal const val FIT_CASES = 6

internal class FitCase(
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
internal fun fitCase(seed: Int): FitCase {
    val random = Random(seed)
    val (width, height) = listOf(320f to 320f, 320f to 240f, 240f to 320f)[seed % 3]
    val base = if (seed / 3 % 3 == 0) Im4Document(32, 24, 0, emptyList(), emptyList(), seed) else null
    val builder = Im4SketchBuilder(width, height)
    val hasPhoto = base == null && seed % 10 == 5
    if (hasPhoto) builder.photo(Im4Photo(picture(seed, 48), 48, 48))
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
    return FitCase(builder.build(), texts, base, if (hasPhoto) 2 + random.nextInt(15) else 0)
}

/** Soft colored waves with a few hard edged discs: something with both flat and busy parts. */
internal fun picture(seed: Int, side: Int): IntArray {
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

/** A photo sketch of the first [height] rows of [argb]. A wide one is quicker to fit, as it is scored smaller. */
internal fun photoSketch(argb: IntArray, width: Int, height: Int): Im4Sketch =
    Im4SketchBuilder(width.toFloat(), height.toFloat()).apply {
        photo(Im4Photo(argb.copyOf(width * height), width, height))
    }
        .build()

private fun encodings(result: Im4EncodeResult): List<Im4Encoding> = when (result) {
    is Im4EncodeResult.Encoded -> listOf(result.encoding) + result.alternatives
    is Im4EncodeResult.TooBig -> listOfNotNull(result.closest)
    is Im4EncodeResult.Pending -> emptyList()
}

/** Every encoding a session of sketch [seed] shows, at every budget, is within it. */
internal fun checkBudgets(seed: Int) {
    val case = fitCase(seed)
    // A photo takes far longer to fit, so it gets a tight, a middle and a roomy budget.
    for (budget in if (case.sketch.hasPhoto) intArrayOf(40, 158, 217) else budgets) {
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

/** What fitting sketch [seed] gives decodes to that sketch. */
internal fun checkDecodes(seed: Int) {
    val case = fitCase(seed)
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

/** Over a session on photo [seed] the winner never gets worse, and the whole fit ends where the steps do. */
internal fun checkResultsGetBetter(
    seed: Int,
    photoColors: Int = 0,
    budget: Int = intArrayOf(100, 217, 163, 217)[seed],
) {
    val sketch = photoSketch(picture(seed, 96), 96, 24)
    val options =
        Im4EncodeOptionsBuilder(budget).apply { photoColors(photoColors) }.build()
    val source = PhotoSource(assertNotNull(sketch.photo), sketch.backgroundArgb, Grid(256, 64, 0.75))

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
        val before = score(last)
        val after = score(next)
        val dominated =
            after.error >= before.error && after.structure <= before.structure &&
                (after.error > before.error || after.structure < before.structure)
        assertFalse(dominated, "seed $seed: $next after $last")
    }
    assertTrue(session.isRefined, "seed $seed")

    val whole = encodings(Im4Encoder.fit(sketch, options))
    val stepped = encodings(session.result)
    assertEquals(stepped.size, whole.size, "seed $seed")
    for (i in whole.indices) assertContentEquals(stepped[i].toByteArray(), whole[i].toByteArray(), "seed $seed")
}

/** One candidate reaches no smaller a size on the photos of [seeds] with more bytes, and a larger one overall. */
internal fun checkMoreBytesGiveNoFewerCells(seeds: IntRange) {
    val only = listOf(Candidate(8, 0.006))
    var smaller = 0
    var larger = 0
    for (seed in seeds) {
        val sketch = photoSketch(picture(seed, 96), 96, 48)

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

class FitTest {
    @Test
    fun anEncodingNeverPassesItsBudget() {
        for (seed in 0 until FIT_CASES) checkBudgets(seed)
    }

    @Test
    fun whatIsEncodedDecodesToTheSketch() {
        for (seed in 0 until FIT_CASES) checkDecodes(seed)
    }

    @Test
    fun resultsOnlyGetBetter() {
        // One color count, so that a slow target tries 5 candidates and not 40. test@jvm runs them all. On this photo
        // the thorough search's largest size scores worse on both counts than the quick winner.
        checkResultsGetBetter(5, photoColors = 8, budget = 100)
    }

    @Test
    fun moreBytesNeverGiveFewerCells() {
        checkMoreBytesGiveNoFewerCells(0 until 3)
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
    fun aThinLineDrawingInAutomaticKeepsBlack() {
        // Lines 2 pixels wide, under half a cell of any size the drawing fits at.
        val argb = IntArray(256 * 256) {
            val x = it % 256
            val y = it / 256
            val frame =
                ((x in 40..41 || x in 214..215) && y in 40..215) || ((y in 40..41 || y in 214..215) && x in 40..215)
            val diagonal = x in 40..215 && y - x in 0..1
            if (frame || diagonal) 0xff000000.toInt() else -1
        }

        val result = Im4Encoder.fit(photoSketch(argb, 256, 256), 217)
        val encoding = assertIs<Im4EncodeResult.Encoded>(result).encoding

        assertEquals(Im4Look.LineArt, encoding.look)
        val raster = encoding.document.figures.filterIsInstance<Im4Raster>().single()
        val drawn = raster.toArgbArray()
        assertEquals(setOf(0xff000000.toInt(), -1), drawn.toSet())

        fun cell(pixel: Int) = pixel * raster.width / 256
        fun isBlack(x: Int, y: Int) = drawn[y * raster.width + x] == 0xff000000.toInt()
        // The top edge is unbroken.
        for (x in cell(48)..cell(207)) {
            assertTrue((cell(40)..cell(41)).any { isBlack(x, it) }, "column $x of $encoding")
        }
    }

    @OptIn(ExperimentalIm4Api::class)
    @Test
    fun aBaseLeavesTheBackgroundOpen() {
        val received =
            Im4SketchBuilder(320f, 240f).apply { rectangle(20f, 20f, 300f, 220f, -16777216, 0, 8f) }.build()
        val bytes = received.toDocument(Grid(32, 24, 0.5), null, overBase = false).encode { error("No raster") }
        val base = assertIs<Im4Result.Decoded>(Im4.decode(bytes)).document
        // Another shape than the base's, and a background of its own, neither of which may show.
        val sketch =
            Im4SketchBuilder(320f, 320f).apply {
                background(-65536)
                line(40f, 40f, 280f, 280f, -16776961, 8f)
            }.build()

        val options = Im4EncodeOptionsBuilder(217).apply { base(base) }.build()
        val encoding = assertIs<Im4EncodeResult.Encoded>(Im4Encoder.fit(sketch, options)).encoding

        assertEquals(32 to 24, encoding.document.width to encoding.document.height)
        assertEquals(0, encoding.document.backgroundArgb)
        assertEquals(base.baseId, encoding.baseId)
    }

    @Test
    fun aRestartedSessionShowsSoonerAndEndsWhereAFreshFitDoes() {
        val photo = Im4Photo(picture(5, 96).copyOf(96 * 24), 96, 24)
        fun sketch(left: Float, cropRight: Float) = im4Sketch(96f, 24f) {
            photo(photo)
            photoCrop(0f, 0f, cropRight, 24f)
            rectangle(left, 4f, left + 20f, 20f, 0xff000000.toInt(), 0, 2f)
        }
        val options = Im4EncodeOptionsBuilder(217).apply { photoColors(8) }.build()

        fun stepsToFirst(session: Im4EncodeSession): Int {
            var steps = 1
            while (!session.advance()) steps++
            return steps
        }

        fun assertEndsAsFit(session: Im4EncodeSession, sketch: Im4Sketch) {
            while (!session.isFinished) session.advance()
            val expected = encodings(Im4Encoder.fit(sketch, options))
            val actual = encodings(session.result)
            assertEquals(expected.size, actual.size)
            for (i in expected.indices) assertContentEquals(expected[i].toByteArray(), actual[i].toByteArray())
        }
        val old = Im4Encoder.start(sketch(10f, 96f), options)
        while (!old.isFinished) old.advance()

        val moved = sketch(40f, 96f)
        val restarted = old.restart(moved)
        val warm = stepsToFirst(restarted)
        val cold = stepsToFirst(Im4Encoder.start(moved, options))

        assertTrue(old.isFinished)
        assertTrue(warm < cold, "$warm steps after restart, $cold from the start")
        assertEndsAsFit(restarted, moved)
        // Another crop is other cells, so nothing kept from the last one may be used.
        val cropped = sketch(40f, 48f)
        assertEndsAsFit(restarted.restart(cropped), cropped)
    }

    @Test
    fun elementBytesFollowTheirElementsThroughFoldedFigures() {
        val black = 0xff000000.toInt()
        val sketch = im4Sketch(96f, 96f) {
            line(0f, 0f, 90f, 40f, 0, 2f)
            dot(10f, 80f, black, 4f)
            dot(20f, 80f, black, 4f)
            dot(30f, 80f, black, 4f)
            arrow(10f, 10f, 60f, 60f, black, 2f)
            beginStroke(black, 2f)
            for (i in 0..20) strokeTo(4f * i, if (i % 2 == 0) 30f else 70f)
            endStroke()
        }

        val encoding = assertIs<Im4EncodeResult.Encoded>(Im4Encoder.fit(sketch, 217)).encoding
        val bytes = encoding.elementBytes

        assertEquals(sketch.elementCount, bytes.size)
        assertEquals(0, bytes.first())
        assertTrue(bytes.drop(1).all { it > 0 }, "$bytes")
        assertEquals(bytes.lastIndex, bytes.indices.maxBy { bytes[it] }, "$bytes")
        // All but a header of a few bytes, and no more than the rounding adds.
        assertTrue(bytes.sum() in encoding.byteCount - 5..encoding.byteCount + bytes.size, "$bytes of $encoding")
    }

    @Test
    fun aCancelledSessionKeepsItsResult() {
        val session = Im4Encoder.start(photoSketch(picture(1, 48), 48, 48), Im4EncodeOptionsBuilder(217).build())
        while (!session.advance()) assertFalse(session.isFinished)
        val result = session.result

        session.cancel()

        assertFalse(session.advance())
        assertTrue(session.isFinished)
        assertSame(result, session.result)
    }
}

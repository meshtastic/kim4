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

import jdk.jfr.Recording
import jdk.jfr.consumer.RecordingFile
import java.io.File
import java.nio.file.Files
import java.time.Duration
import javax.imageio.ImageIO
import kotlin.random.Random

private const val WIDTH = 1024
private const val HEIGHT = 768
private const val RUNS = 5

/**
 * Times a fit, warm, and prints the median of 5 runs: for a 1024 x 768 photo at 163 and 217 bytes the time to the first
 * result, to the end of the quick search and to the refined result, then a 40 stroke drawing, then where the photo
 * fit's time goes by sampling. Takes an image to use as the photo in place of the generated one.
 */
object FitTiming {
    /** Frames that name a stage, checked from the innermost frame out. */
    private val stages =
        listOf(
            "scoring" to "PhotoScore",
            "raster encode" to "Raster",
            "resample" to "resample",
            "resample" to "adjust",
            "palette" to "quantize",
            "palette" to "medianCut",
            "palette" to ".palette",
            "labelling" to "smoothedLabels",
            "labelling" to "dither",
        )

    @JvmStatic
    fun main(args: Array<String>) {
        val photo = photoSketch(args.firstOrNull()?.let(::File))
        val budgets = intArrayOf(163, 217)
        for (budget in budgets) time(photo, budget)
        for (budget in budgets) {
            val runs = List(RUNS) { time(photo, budget) }
            val (first, search, refined) = List(3) { i -> runs.map { it[i] }.sorted()[RUNS / 2] }
            println("photo $budget bytes: first $first ms, quick search $search ms, refined $refined ms")
        }
        val drawing = drawing()
        repeat(RUNS) { check(Im4Encoder.fit(drawing, 217) !is Im4EncodeResult.Pending) }
        val times = List(RUNS) {
            val start = System.nanoTime()
            val result = Im4Encoder.fit(drawing, 217)
            check(result.encodingOrNull != null || result.closestOrNull != null)
            (System.nanoTime() - start) / 1_000_000.0
        }
        println("40 stroke drawing, 217 bytes: ${"%.1f".format(times.sorted()[RUNS / 2])} ms")
        split(photo, budgets)
    }

    private fun time(sketch: Im4Sketch, budget: Int): List<Long> {
        val start = System.nanoTime()
        fun elapsed() = (System.nanoTime() - start) / 1_000_000
        val fitter = Fitter(sketch, Im4EncodeOptionsBuilder(budget).build())
        var first = 0L
        var search = 0L
        while (!fitter.isFinished) {
            if (fitter.advance() && first == 0L) first = elapsed()
            if (fitter.isSearched && search == 0L) search = elapsed()
        }
        return listOf(first, search, elapsed())
    }

    private fun split(sketch: Im4Sketch, budgets: IntArray) {
        val file = Files.createTempFile("fit", ".jfr")
        try {
            Recording().use { recording ->
                recording.enable("jdk.ExecutionSample").withPeriod(Duration.ofMillis(2))
                recording.start()
                for (budget in budgets) time(sketch, budget)
                recording.stop()
                recording.dump(file)
            }
            val counts = mutableMapOf<String, Int>()
            for (event in RecordingFile.readAllEvents(file)) {
                val frames = event.stackTrace?.frames.orEmpty().map { "${it.method.type.name}.${it.method.name}" }
                val stage =
                    frames.firstNotNullOfOrNull { frame -> stages.firstOrNull { it.second in frame }?.first } ?: "other"
                counts[stage] = (counts[stage] ?: 0) + 1
            }
            val total = counts.values.sum()
            println(
                "samples $total: " + counts.entries.sortedByDescending { it.value }.joinToString {
                    "${it.key} ${100 * it.value / total}%"
                },
            )
        } finally {
            Files.delete(file)
        }
    }

    private fun photoSketch(file: File?): Im4Sketch {
        val argb =
            if (file == null) {
                generated()
            } else {
                val scaled = java.awt.image.BufferedImage(WIDTH, HEIGHT, java.awt.image.BufferedImage.TYPE_INT_ARGB)
                val graphics = scaled.createGraphics()
                graphics.setRenderingHint(
                    java.awt.RenderingHints.KEY_INTERPOLATION,
                    java.awt.RenderingHints.VALUE_INTERPOLATION_BICUBIC,
                )
                graphics.drawImage(ImageIO.read(file), 0, 0, WIDTH, HEIGHT, null)
                graphics.dispose()
                scaled.getRGB(0, 0, WIDTH, HEIGHT, null, 0, WIDTH)
            }
        return Im4SketchBuilder(320f, 240f).apply { photo(Im4Photo(argb, WIDTH, HEIGHT)) }.build()
    }

    /** A gradient with flat discs and a little noise. */
    private fun generated(): IntArray {
        val random = Random(1)
        val discs = List(12) { Triple(random.nextInt(WIDTH), random.nextInt(HEIGHT), 40 + random.nextInt(160)) }
        val colors = IntArray(discs.size) { random.nextInt() or (0xff shl 24) }
        return IntArray(WIDTH * HEIGHT) {
            val x = it % WIDTH
            val y = it / WIDTH
            val disc = discs.indexOfLast { (cx, cy, r) -> (x - cx) * (x - cx) + (y - cy) * (y - cy) < r * r }
            if (disc >= 0) {
                colors[disc]
            } else {
                val noise = random.nextInt(24)
                val red = x * 230 / WIDTH + noise
                val green = y * 230 / HEIGHT + noise
                (0xff shl 24) or (red shl 16) or (green shl 8) or (150 + noise)
            }
        }
    }

    /** 40 shaky lines. */
    private fun drawing(): Im4Sketch {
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
}

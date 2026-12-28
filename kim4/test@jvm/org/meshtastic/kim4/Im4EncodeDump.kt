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

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import kotlin.random.Random

/**
 * Fits seeded sketches and prints a line for each encoding, winners and alternatives: the hex of the document, a space,
 * and what [Im4Dump] makes of those bytes. `scripts/check_encoder_with_dart.sh` compares the two against im4's decoder.
 * Takes the number of sketches, 2000 by default, and the first seed.
 */
object Im4EncodeDump {
    private val budgets = intArrayOf(100, 163, 217, 225)
    private val captions =
        listOf("On my way", "Road closed, use the ridge path", "Treffpunkt am Parkplatz", "Всё хорошо", "ETA 14:30 🙂")

    @JvmStatic
    fun main(args: Array<String>) {
        val count = args.getOrNull(0)?.toInt() ?: 2000
        val first = args.getOrNull(1)?.toInt() ?: 0
        val lines = StringBuilder()
        for (seed in first until first + count) {
            val result = Im4Encoder.fit(sketch(seed), budgets[seed % budgets.size])
            val encodings =
                when (result) {
                    is Im4EncodeResult.Encoded -> listOf(result.encoding) + result.alternatives
                    else -> listOfNotNull(result.closestOrNull)
                }
            for (encoding in encodings) {
                lines.appendLine(encoding.toByteArray().joinToString("") { "%02x".format(it) })
            }
        }
        val hexes = lines.lines().filter { it.isNotEmpty() }
        val decoded = dump(lines.toString())
        check(hexes.size == decoded.size) { "${hexes.size} documents, ${decoded.size} decoded" }
        for (i in hexes.indices) println("${hexes[i]} ${decoded[i]}")
    }

    /** [Im4Dump] talks over stdin and stdout, so it is given both. */
    private fun dump(input: String): List<String> {
        val stdin = System.`in`
        val stdout = System.out
        val output = ByteArrayOutputStream()
        try {
            System.setIn(ByteArrayInputStream(input.toByteArray()))
            System.setOut(PrintStream(output, true, "UTF-8"))
            org.meshtastic.kim4.main(arrayOf("doc"))
        } finally {
            System.setIn(stdin)
            System.setOut(stdout)
        }
        return output.toString("UTF-8").lines().filter { it.isNotEmpty() }
    }

    /** Half have a photo and a third have text; all but the photos alone have a few figures. */
    private fun sketch(seed: Int): Im4Sketch {
        val random = Random(seed)
        val (width, height) = listOf(320f to 320f, 320f to 240f, 240f to 320f)[random.nextInt(3)]
        val builder = Im4SketchBuilder(width, height)
        val hasPhoto = seed % 2 == 0
        if (hasPhoto) builder.photo(Im4Photo(picture(random), PHOTO_SIDE, PHOTO_SIDE))

        fun x() = random.nextFloat() * width
        fun y() = random.nextFloat() * height
        fun color() = random.nextInt() or (0xff shl 24)
        if (seed % 3 == 0) {
            builder.text(captions[random.nextInt(captions.size)], x() / 2, y(), 28f, color())
        }
        repeat(if (hasPhoto) random.nextInt(3) else 1 + random.nextInt(6)) {
            when (random.nextInt(4)) {
                0 -> {
                    builder.beginStroke(color(), 4f)
                    repeat(2 + random.nextInt(30)) { builder.strokeTo(x(), y()) }
                    builder.endStroke()
                }

                1 -> builder.arrow(x(), y(), x(), y(), color(), 5f)

                2 -> builder.rectangle(x(), y(), x(), y(), color(), 0, 4f)

                else -> builder.ellipse(x(), y(), x(), y(), color(), color(), 4f)
            }
        }
        return builder.build()
    }

    /** A gradient with flat discs, noisy for every other one. */
    private fun picture(random: Random): IntArray {
        val from = IntArray(3) { random.nextInt(256) }
        val noise = if (random.nextBoolean()) 1 else 40
        val discs = List(random.nextInt(8)) {
            Triple(random.nextInt(PHOTO_SIDE), random.nextInt(PHOTO_SIDE), 4 + random.nextInt(20))
        }
        val colors = IntArray(discs.size) { random.nextInt() or (0xff shl 24) }
        return IntArray(PHOTO_SIDE * PHOTO_SIDE) {
            val x = it % PHOTO_SIDE
            val y = it / PHOTO_SIDE
            val disc = discs.indexOfLast { (cx, cy, r) -> (x - cx) * (x - cx) + (y - cy) * (y - cy) < r * r }
            if (disc >= 0) {
                colors[disc]
            } else {
                fun channel(i: Int) = (from[i] + (x + y * i) * 2 + random.nextInt(noise)).coerceAtMost(255)
                (0xff shl 24) or (channel(0) shl 16) or (channel(1) shl 8) or channel(2)
            }
        }
    }

    private const val PHOTO_SIDE = 80
}

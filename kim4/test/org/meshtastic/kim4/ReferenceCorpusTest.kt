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

import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals

/** The corpora jp-bennett/im4 checks its own decoders with. Its Dart decoder gave the expected results. */
class ReferenceCorpusTest {
    @Test
    fun documentsDecodeAsTheReferenceDoes() = check(DOCUMENTS, DOCUMENTS_CASES) { _, input ->
        // Not Im4.decode, which would hide a crash as Invalid.
        Digest().apply { add(DocumentDecoder(DocumentBits(input)).decode()) }.value
    }

    @Test
    fun rastersDecodeAsTheReferenceDoes() = check(RASTER, RASTER_CASES) { profile, input ->
        // A document cannot hold a shorter one.
        if (input.size < 3) invalid("Raster is too short")
        val image = RasterDecoder(RasterBits(input), Im4Profile.entries[profile]).decode(input[0].toInt() shr 4 and 15)
        Digest().apply { addRaster(image.width, image.height, image.transparent, image.pixels) }.value
    }

    @Test
    fun textsDecodeAsTheReferenceDoes() = check(TEXT, TEXT_CASES) { bitLength, input ->
        val bits = BooleanArray(bitLength) { input[it / 8].toInt() shr (7 - it % 8) and 1 == 1 }
        Digest().apply { add(TextDecoder(bits).decode()) }.value
    }

    private fun check(corpus: List<String>, cases: Int, decode: (parameter: Int, input: ByteArray) -> String) {
        val fixtures = FixtureReader(Base64.Mime.decode(corpus.joinToString("")))
        val wrong = mutableListOf<String>()
        var count = 0
        while (fixtures.hasNext()) {
            val kind = fixtures.byte()
            val parameter = fixtures.varUint()
            val input = fixtures.bytes(fixtures.varUint())
            val expected = listOf(DECODED, INVALID, UNSUPPORTED)[kind].ifEmpty { hex(fixtures.int()) }
            val actual =
                try {
                    decode(parameter, input)
                } catch (e: Im4Exception) {
                    if (e.unsupported) UNSUPPORTED else INVALID
                }
            if (actual != expected) wrong += "case $count: $parameter ${input.toHexString()} is $expected, not $actual"
            count++
        }
        assertEquals(emptyList(), wrong.take(SHOWN), "${wrong.size} of $count cases differ")
        assertEquals(cases, count)
    }

    private companion object {
        const val DECODED = ""
        const val INVALID = "invalid"
        const val UNSUPPORTED = "unsupported"
        const val SHOWN = 5
    }
}

private fun hex(value: Int) = value.toHexString()

/** Reads the stream scripts/gen_fixtures.py describes. */
private class FixtureReader(private val stream: ByteArray) {
    private var at = 0

    fun hasNext() = at < stream.size

    fun byte(): Int = stream[at++].toInt() and 0xff

    fun varUint(): Int {
        var value = 0
        var shift = 0
        do {
            val byte = byte()
            value = value or ((byte and 0x7f) shl shift)
            shift += 7
        } while (byte > 0x7f)
        return value
    }

    fun bytes(count: Int): ByteArray = stream.copyOfRange(at, at + count).also { at += count }

    fun int(): Int = byte() or (byte() shl 8) or (byte() shl 16) or (byte() shl 24)
}

/** Folds everything a decoder returns into 32 bits, in the order scripts/gen_fixtures.py does. */
private class Digest {
    private var hash = 0x811c9dc5.toInt()

    val value: String
        get() = hex(hash)

    private fun add(vararg values: Int?) {
        for (value in values) {
            hash = (hash xor (value ?: -1)) * 0x01000193
            hash = hash xor (hash ushr 15)
        }
    }

    private fun add(flag: Boolean) = add(if (flag) 1 else 0)

    private fun add(point: Im4Point) = add(point.x, point.y)

    private fun add(style: Im4Style) = add(style.fill, style.stroke, style.strokeWidth)

    fun add(text: String) {
        add(text.length)
        for (unit in text) add(unit.code)
    }

    fun addRaster(width: Int, height: Int, transparent: Int?, pixels: IntArray) {
        add(width, height, transparent, pixels.size)
        for (pixel in pixels) add(pixel)
    }

    fun add(document: Im4Document) {
        add(document.width, document.height, document.profile.ordinal, document.palette.size)
        for (entry in document.palette) add(entry)
        add(document.background)
        add(document.initialStyle)
        add(document.figures.size)
        for (figure in document.figures) add(figure)
    }

    private fun add(figure: Im4Figure) {
        when (figure) {
            is Im4Figure.Raster -> {
                add(1, figure.x, figure.y)
                addRaster(figure.width, figure.height, figure.transparent, figure.pixels)
            }

            is Im4Figure.Dot -> {
                add(2)
                add(figure.point)
            }

            is Im4Figure.Line -> {
                add(3)
                add(figure.start)
                add(figure.end)
            }

            is Im4Figure.Area -> {
                add(if (figure.ellipse) 5 else 4)
                add(figure.first)
                add(figure.second)
                add(figure.third)
            }

            is Im4Figure.Path -> {
                add(6)
                add(figure.closed)
                add(figure.points.size)
                for (point in figure.points) add(point)
            }

            is Im4Figure.Wave -> {
                add(7)
                add(figure.start)
                add(figure.end)
                add(figure.depth)
                add(figure.closed)
            }

            is Im4Figure.Text -> {
                add(8)
                add(figure.origin)
                add(figure.width, figure.fontSize, figure.align.ordinal, figure.font.family.ordinal)
                add(figure.font.bold)
                add(figure.font.italic)
                add(figure.text)
            }

            is Im4Figure.Group -> {
                add(9, figure.figures.size)
                for (nested in figure.figures) add(nested)
            }
        }
        if (figure is Im4Figure.Styled) add(figure.style)
    }
}

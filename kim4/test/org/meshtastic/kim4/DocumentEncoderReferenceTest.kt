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

private const val SHOWN = 5

/** Holds the encoder to the bytes of jp-bennett/im4's Dart encoder. */
class DocumentEncoderReferenceTest {
    @Test
    fun vectorDocumentsEncodeAsTheReferenceDoes() {
        checkDocuments { it % STRIDE == 0 }
    }

    // The documents hold decoded texts, so only this sees line breaks and combining marks before they are composed.
    @Test
    fun textsEncodeAsTheReferenceDoes() {
        val fixtures = CaseReader(ENCODED_TEXTS)
        val wrong = mutableListOf<String>()
        var count = 0
        while (fixtures.hasNext()) {
            val text = fixtures.next().decodeToString()
            val length = fixtures.next().foldRight(0) { byte, value -> value shl 7 or (byte.toInt() and 0x7f) }
            val data = fixtures.next()
            val expected = BooleanArray(length) { data[it / 8].toInt() shr (7 - it % 8) and 1 == 1 }
            if (!encodeText(text).contentEquals(expected)) wrong += "case $count: $text"
            count++
        }
        assertEquals(emptyList(), wrong.take(SHOWN), "${wrong.size} of $count texts differ")
        assertEquals(ENCODED_TEXTS_CASES, count)
    }
}

/** Encodes the documents of the fixture cases [wanted] picks by number, which must give the reference's bytes. */
internal fun checkDocuments(wanted: (Int) -> Boolean) {
    val fixtures = CaseReader(ENCODED_DOCUMENTS)
    val wrong = mutableListOf<String>()
    var count = 0
    while (fixtures.hasNext()) {
        val expected = fixtures.next()
        val number = count++
        if (!wanted(number)) continue
        val document = DocumentDecoder(DocumentBits(expected)).decode()
        val actual = document.encode { error("The fixtures have no raster layers") }
        if (!actual.contentEquals(expected)) {
            wrong += "case $number: ${expected.toHexString()} came out ${actual.toHexString()}"
        }
    }
    assertEquals(emptyList(), wrong.take(SHOWN), "${wrong.size} of $count documents differ")
    assertEquals(ENCODED_DOCUMENTS_CASES, count)
}

/** Reads the streams scripts/gen_encoder_fixtures.py writes. */
private class CaseReader(strings: List<String>) {
    private val stream = Base64.Mime.decode(strings.joinToString(""))
    private var at = 0

    fun hasNext() = at < stream.size

    fun next(): ByteArray {
        var length = 0
        var shift = 0
        do {
            val byte = stream[at++].toInt() and 0xff
            length = length or ((byte and 0x7f) shl shift)
            shift += 7
        } while (byte > 0x7f)
        return stream.copyOfRange(at, at + length).also { at += length }
    }
}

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
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull

@OptIn(ExperimentalIm4Api::class)
class Im4Test {
    @Test
    fun decodesWarningOutline() {
        val document = decoded(OUTLINE)

        assertEquals(128 to 128, document.width to document.height)
        val shape = assertIs<Im4Shape>(document.figures.single())
        assertEquals(listOf(0, 0xffffaa00.toInt(), 1f), listOf(shape.fillArgb, shape.strokeArgb, shape.strokeWidth))
        assertEquals("M38.5,98.5 L26.5,78.5 L83.5,29.5 L101.5,61.5 L75.5,76.5 Z", shape.commands())
    }

    @Test
    fun decodesRadar() {
        val document = decoded(RADAR)
        val raster = assertIs<Im4Raster>(document.figures.single())

        // Transparent, then the 12-bit colors 080, 0d0, d00, f80 and fe0.
        val colors = listOf(0L, 0xff008800, 0xff00dd00, 0xffdd0000, 0xffff8800, 0xffffee00).map { it.toInt() }
        val expected = RADAR_ROWS.filterNot { it == '\n' }.map { colors[maxOf(0, it - '0')] }
        assertEquals(32, raster.width)
        assertContentEquals(expected.toIntArray(), raster.toArgbArray())
        assertEquals(colors[5], raster.argb(column = 16, row = 5))
        assertEquals(0, raster.argb(column = 32, row = 0))
    }

    /** Mode 2 is reserved, and an empty packet has no mode. */
    @Test
    fun tellsUnsupportedFromInvalid() {
        assertIs<Im4Result.Unsupported>(Im4.decode(byteArrayOf(2)))
        assertIs<Im4Result.Invalid>(Im4.decode(byteArrayOf()))
    }

    /** One flipped or missing bit reaches the odd corners of the decoder that a whole packet does not. */
    @Test
    fun damagedPacketsNeverCrash() {
        val random = Random(4)
        for (packet in listOf(OUTLINE, RADAR)) {
            repeat(5000) {
                val damaged = packet.copyOf(random.nextInt(packet.size) + 1)
                repeat(random.nextInt(4)) {
                    val bit = random.nextInt(damaged.size * 8)
                    damaged[bit / 8] = (damaged[bit / 8].toInt() xor (1 shl bit % 8)).toByte()
                }
                val reason = (Im4.decode(damaged) as? Im4Result.Invalid)?.reason.orEmpty()
                assertEquals(false, reason.startsWith("Decoder failed"), "${damaged.toHexString()}: $reason")
            }
        }
    }

    /** The packet and ID jp-bennett/im4 tests with. Its END byte is optional, and the ID leaves it out. */
    @Test
    fun baseIdIgnoresOptionalEnd() {
        assertEquals(0xc5f7baf2.toInt(), decoded("088fd75808511445".hexToByteArray()).baseId)
        assertEquals(0xc5f7baf2.toInt(), decoded("088fd7580851144500".hexToByteArray()).baseId)
    }

    @Test
    fun bottomEdgeFollowsFromImageShape() {
        val bounds = assertNotNull(mapBounds(357838067, -981015000, -972685000, width = 128, height = 64))

        assertEquals(35.445212641675035, bounds.south, absoluteTolerance = 1e-9)
    }

    @Test
    fun placesCellsAcrossThe180thMeridian() {
        val bounds = assertNotNull(mapBounds(-170000000, 1790000000, -1790000000, width = 100, height = 50))

        assertEquals(-17.200716025206912, bounds.latitudeAt(10.5f), absoluteTolerance = 1e-9)
        assertEquals(-179.19, bounds.longitudeAt(90.5f), absoluteTolerance = 1e-9)
    }

    @Test
    fun refusesEdgesThatNameNoArea() {
        assertNull(mapBounds(0, 100000000, 100000000, width = 100, height = 10))
        assertNull(mapBounds(910000000, 0, 100000000, width = 10, height = 10))
        assertNull(mapBounds(-850000000, 0, 100000000, width = 10, height = 10))
    }

    private fun decoded(packet: ByteArray) = assertIs<Im4Result.Decoded>(Im4.decode(packet)).document

    private companion object {
        val OUTLINE = "83fd25413fd3464ec56baca5ae698b0b".hexToByteArray()

        val RADAR =
            (
                "07bede090207c9270a0000d094021a000100c01ff0011a812933111416b2a06b2cc598013204c854" +
                    "3a82d940800a5000d04836940490907034fbc49b47e663707ad9c3bdccf502d2c5250eecc079d8e5" +
                    "98cba59d4eefbc3a5ef54a3d79f1e055efb244640890a974043309a0aae81c624968b2010488b789" +
                    "17000e631024601078de2be74b731782000101dacfefd77e1010a0000227070408400820080202c1" +
                    "833f3f5f44bb5dd2ed5b00"
                )
                .hexToByteArray()

        val RADAR_ROWS =
            """
            ...........2221115111114522.....
            ..........22221115511115122.....
            ..........222111155115451222....
            .........2222111555554452222....
            .........222115115553445222.....
            .........221155554154341222.....
            .........221555545553452222.....
            .........221111155153311222.....
            .........22111155154441122......
            .........22221151555551222......
            ........22222215515541222.......
            .........2212215515541112.......
            .........2222215115551122.......
            .........2222211115451222.......
            .........222211115445122........
            ..........222111114411222.......
            .........2222221154511222.......
            .........212221154411222........
            .........22.21114451222.........
            .........2..211545122...........
            .........22.215445222...........
            .........12221444122............
            ........2.21543312.2............
            ..........1133411...............
            ........221333522...............
            .......2225345221...............
            ......221113312221..............
            ......112214412222..............
            .......22143522.................
            ......222143322.................
            ......222253422.................
            .......2211512..................
            """
                .trimIndent()
    }
}

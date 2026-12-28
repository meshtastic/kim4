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
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PhotoTest {
    /** The photo whose cells are [entries], [width] a row. */
    private fun source(entries: IntArray, width: Int): PhotoSource {
        val argb = IntArray(entries.size) { Profile.Rgb4096.argb(entries[it]) }
        val height = entries.size / width
        val photo = SketchPhoto(Im4Photo(argb, width, height), 0f, 0f, width.toFloat(), height.toFloat(), 0f, 0f, 0f)
        return PhotoSource(photo, -1, Grid(width, height, 0.75))
    }

    @Test
    fun anImageOfFewColorsKeepsThem() {
        val colors = intArrayOf(0x123, 0xc84, 0x5af, 0xeee)
        val entries = IntArray(32 * 32) { colors[(it % 32 / 4 + it / 32 / 4) % 4] }

        val raster = source(entries, 32).raster(32, 32, 4, 0.0, Im4Look.Photo)

        assertContentEquals(entries, raster.entries)
    }

    @Test
    fun halvingAveragesInLinearLight() {
        val checker = intArrayOf(0x000, 0xfff, 0xfff, 0x000)

        val raster = source(checker, 2).raster(1, 1, 2, 0.0, Im4Look.Photo)

        // Half the light of white is sRGB 188, which is level 11. Half of the sRGB number is level 7.
        assertEquals(0xbbb, raster.entries.single())
    }

    @Test
    fun aLargePhotoIsKeptSmallerWithClearPixelsCountingForNothing() {
        // Twice the kept width: black beside white on the left, clear red beside opaque blue on the right.
        val argb = IntArray(2048 * 2) {
            val odd = it % 2 == 1
            val color = if (it % 2048 < 1024) (if (odd) 0xffffffffu else 0xff000000u) else null
            color?.toInt() ?: if (odd) 0xff0000ff.toInt() else 0x00ff0000
        }

        val photo = Im4Photo(argb, 2048, 2)
        argb.fill(0)

        assertEquals(listOf(2048, 2, 1024, 1), listOf(photo.width, photo.height, photo.keptWidth, photo.keptHeight))
        // Half the light of white is sRGB 188. The clear red leaves no trace in the blue.
        assertEquals(0xffbcbcbc.toInt(), photo.pixels.first())
        assertEquals(0x800000ff.toInt(), photo.pixels.last())
    }

    @Test
    fun smoothingRemovesASpeck() {
        fun inBlock(cell: Int) = cell % 16 in 8..11 && cell / 16 in 8..11
        val speck = 3 * 16 + 3
        val entries = IntArray(16 * 16) { if (it == speck || inBlock(it)) 0x999 else 0x888 }
        val source = source(entries, 16)

        assertContentEquals(entries, source.raster(16, 16, 2, 0.0, Im4Look.Photo).entries)
        assertContentEquals(
            IntArray(16 * 16) { if (inBlock(it)) 0x999 else 0x888 },
            source.raster(16, 16, 2, 0.03, Im4Look.Photo).entries,
        )
    }

    @Test
    fun coloredLinesStayTheInksColor() {
        // Blue and red on white, and a red on a green that is as light as it is.
        for ((ink, ground) in listOf(0x12a to 0xfff, 0xd22 to 0xfff, 0xf00 to 0x0a0)) {
            val entries =
                IntArray(256 * 256) { if (it % 256 % 64 in 30..31 || it / 256 % 64 in 30..31) ink else ground }
            // One pixel of another shade of the ink must not stand for it.
            entries[30] = ink - 0x100
            val source = source(entries, 256)

            assertTrue(source.isBitonal(), "ink $ink")
            val raster = source.raster(48, 48, 2, 0.0, Im4Look.LineArt)

            assertEquals(setOf(ink, ground), raster.entries.toSet())
            // The line at pixel 30 is in cell 5.
            assertTrue((0 until 48).all { raster.entries[it * 48 + 5] == ink }, "ink $ink")
        }
    }

    @Test
    fun theCropIsWhatIsResampled() {
        val argb = IntArray(8 * 4) { if (it % 8 < 4) 0xffff0000.toInt() else 0xff0000ff.toInt() }
        val photo = SketchPhoto(Im4Photo(argb, 8, 4), 4f, 0f, 8f, 4f, 0f, 0f, 0f)

        val raster = PhotoSource(photo, -1, Grid(4, 4, 0.75)).raster(4, 4, 2, 0.0, Im4Look.Photo)

        assertContentEquals(IntArray(16) { 0x00f }, raster.entries)
    }
}

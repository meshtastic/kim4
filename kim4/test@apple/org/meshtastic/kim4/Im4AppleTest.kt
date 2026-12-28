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

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.UnsafeNumber
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import platform.Foundation.NSData
import platform.Foundation.create
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs

@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class, UnsafeNumber::class)
class Im4AppleTest {
    @Test
    fun decodesData() {
        val packet = "83fd25413fd3464ec56baca5ae698b0b".hexToByteArray()
        val data = packet.usePinned { NSData.create(bytes = it.addressOf(0), length = packet.size.convert()) }

        val shape = assertIs<Im4Shape>(assertIs<Im4Result.Decoded>(Im4.decode(data)).document.figures.single())
        assertEquals(0xffffaa00.toInt(), shape.strokeArgb)
        assertIs<Im4Result.Invalid>(Im4.decode(NSData()))
    }

    @Test
    fun aPhotoFromDataKeepsItsChannels() {
        // Opaque red, then half transparent blue with its color premultiplied, each as blue, green, red, alpha.
        val bytes = "0000ffff80000080".hexToByteArray()
        val data = bytes.usePinned { NSData.create(bytes = it.addressOf(0), length = bytes.size.convert()) }

        val sketch = Im4SketchBuilder(2f, 1f).apply { photo(data, 2, 1) }.build()

        assertContentEquals(intArrayOf(0xffff0000.toInt(), 0x800000ff.toInt()), sketch.photo?.argb)
    }

    /** Core Graphics reads each pixel as blue, green, red, alpha. */
    @Test
    fun givesPixelsInTheOrderCoreGraphicsReads() {
        val data = Im4Raster(0, 0, 2, 1, intArrayOf(0xff102030.toInt(), 0)).argbData()

        val bytes = data.bytes!!.reinterpret<ByteVar>().readBytes(data.length.convert())
        assertContentEquals("302010ff00000000".hexToByteArray(), bytes)
    }
}

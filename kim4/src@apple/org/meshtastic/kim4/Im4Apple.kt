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
import kotlinx.cinterop.plus
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import platform.Foundation.NSData
import platform.Foundation.create
import platform.posix.memcpy

/** [Im4.decode] for a Swift `Data`. */
@OptIn(ExperimentalForeignApi::class, UnsafeNumber::class)
public fun Im4.decode(data: NSData): Im4Result {
    val length = data.length.convert<ULong>()
    if (length > MAX_BYTES.toULong()) return Im4Result.Invalid("Document has too many bytes")
    val bytes = ByteArray(length.toInt())
    if (bytes.isNotEmpty()) bytes.usePinned { memcpy(it.addressOf(0), data.bytes, data.length.convert()) }
    return decode(bytes)
}

/**
 * [Im4Photo] for a bitmap of 4 bytes a pixel, `premultipliedFirst | byteOrder32Little`, no row padding. It reads
 * [data] a row at a time, so there is no second copy of the photo at its full size.
 *
 * @throws IllegalArgumentException when [width] or [height] is under 1 or over 4096, or [data] is not
 * [width] x [height] pixels.
 */
@OptIn(ExperimentalForeignApi::class, UnsafeNumber::class)
public fun Im4Photo.Companion.fromData(data: NSData, width: Int, height: Int): Im4Photo {
    require(width in 1..4096 && height in 1..4096) { "A photo is 1 to 4096 a side" }
    val rowBytes = width * Int.SIZE_BYTES
    require(data.length.convert<ULong>() == (rowBytes * height).toULong()) { "A photo needs width x height pixels" }
    val bytes = checkNotNull(data.bytes).reinterpret<ByteVar>()
    return Im4Photo(width, height) { y, into ->
        into.usePinned { memcpy(it.addressOf(0), bytes + y.toLong() * rowBytes, rowBytes.convert()) }
        for (i in into.indices) into[i] = unpremultiplied(into[i])
    }
}

private fun unpremultiplied(argb: Int): Int {
    val alpha = argb ushr 24
    if (alpha == 0) return 0

    fun plain(shift: Int) = minOf((argb ushr shift and 0xff) * 255 / alpha, 255) shl shift
    return (alpha shl 24) or plain(16) or plain(8) or plain(0)
}

/** The document as `Data`, for the `im4` field of a `PacketMedia` message. */
@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class, UnsafeNumber::class)
public fun Im4Encoding.toData(): NSData =
    toByteArray().usePinned { NSData.create(bytes = it.addressOf(0), length = byteCount.convert()) }

/**
 * The colors in one block, for a `CGImage` with 4 bytes a pixel and the bitmap info
 * `CGImageAlphaInfo.premultipliedFirst | CGBitmapInfo.byteOrder32Little`. Copies on every call, so keep the image.
 */
@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class, UnsafeNumber::class)
public fun Im4Raster.argbData(): NSData =
    pixels.usePinned { NSData.create(bytes = it.addressOf(0), length = (pixels.size * Int.SIZE_BYTES).convert()) }

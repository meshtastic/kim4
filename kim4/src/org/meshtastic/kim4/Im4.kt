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

/** Decodes im4, the Meshtastic format for a small vector and raster image in one packet. */
public object Im4 {
    /**
     * Decodes one im4 document, such as the `im4` field of a `PacketMedia` message.
     *
     * Bad input never throws. The result is held to the format's limits, so a packet from a stranger cannot make it
     * large: with repeats expanded, 4096 figures, 16384 path points, 16384 bytes of text, 262144 raster pixels and 8
     * nested groups.
     */
    @Suppress("TooGenericExceptionCaught")
    public fun decode(bytes: ByteArray): Im4Result = try {
        Im4Result.Decoded(DocumentDecoder(DocumentBits(bytes)).decode())
    } catch (e: Im4Exception) {
        if (e.unsupported) Im4Result.Unsupported(e.reason) else Im4Result.Invalid(e.reason)
    } catch (e: RuntimeException) {
        // No input is known to get here, but a stranger's packet must not crash the app if one does.
        Im4Result.Invalid("Decoder failed: $e")
    }
}

/** What [Im4.decode] made of its input. */
public sealed interface Im4Result {
    /** The input is a valid document. */
    public class Decoded internal constructor(public val document: Im4Document) : Im4Result

    /** The input is damaged, is not im4, or passes a limit of the format. [reason] is for logs. */
    public class Invalid internal constructor(public val reason: String) : Im4Result

    /**
     * The input uses a mode, command, color profile or text version this release does not know, so a newer one may
     * decode it. [reason] is for logs.
     */
    public class Unsupported internal constructor(public val reason: String) : Im4Result
}

internal class Im4Exception(val reason: String, val unsupported: Boolean = false) : Exception(reason)

internal fun invalid(reason: String): Nothing = throw Im4Exception(reason)

internal fun unsupported(reason: String): Nothing = throw Im4Exception(reason, unsupported = true)

internal fun bitLength(value: Int): Int = Int.SIZE_BITS - value.countLeadingZeroBits()

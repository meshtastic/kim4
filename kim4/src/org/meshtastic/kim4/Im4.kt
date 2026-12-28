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

import kotlin.jvm.JvmStatic

/** Decodes im4, the Meshtastic format for a small vector and raster image in one packet. */
@MustUseReturnValues
public object Im4 {
    /**
     * Decodes one im4 document, such as the `im4` field of a `PacketMedia` message.
     *
     * Bad input never throws. The result is held to the format's limits, so a packet from a stranger cannot make it
     * large: with repeats expanded, 4096 figures, 16384 path points, 16384 bytes of text, 262144 raster pixels and 8
     * nested groups.
     */
    @JvmStatic
    @Suppress("TooGenericExceptionCaught")
    public fun decode(bytes: ByteArray): Im4Result = try {
        if (bytes.size > MAX_BYTES) invalid("Document has too many bytes")
        Im4Result.Decoded(DocumentDecoder(DocumentBits(bytes)).decode().resolve(bytes))
    } catch (e: Im4Exception) {
        if (e.unsupported) Im4Result.Unsupported(e.reason) else Im4Result.Invalid(e.reason)
    } catch (e: RuntimeException) {
        // No input is known to get here, but a stranger's packet must not crash the app if one does.
        Im4Result.Invalid("Decoder failed: $e")
    }
}

/** Far more than any document within the format's limits needs, and few enough that counting bits cannot overflow. */
internal const val MAX_BYTES: Int = 1 shl 24

/** What [Im4.decode] made of its input. */
@MustUseReturnValues
public sealed interface Im4Result {
    /** The document, or null when the input was not decoded. */
    public val documentOrNull: Im4Document?
        get() = null

    /** The input is a valid document. */
    public class Decoded internal constructor(public val document: Im4Document) : Im4Result {
        override val documentOrNull: Im4Document
            get() = document

        override fun toString(): String = "Decoded($document)"
    }

    /** The input is damaged, is not im4, or passes a limit of the format. [reason] is for logs. */
    public class Invalid(public val reason: String) : Im4Result {
        override fun toString(): String = "Invalid($reason)"
    }

    /**
     * The input uses a mode, command, color profile or text version this release does not know, so a newer one may
     * decode it. [reason] is for logs.
     */
    public class Unsupported(public val reason: String) : Im4Result {
        override fun toString(): String = "Unsupported($reason)"
    }
}

internal class Im4Exception(val reason: String, val unsupported: Boolean = false) : Exception(reason)

internal fun invalid(reason: String): Nothing = throw Im4Exception(reason)

internal fun unsupported(reason: String): Nothing = throw Im4Exception(reason, unsupported = true)

internal fun bitLength(value: Int): Int = Int.SIZE_BITS - value.countLeadingZeroBits()

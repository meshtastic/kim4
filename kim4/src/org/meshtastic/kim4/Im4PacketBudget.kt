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

private const val FIXED32_FIELD = 5

/** How a `PacketMedia` message travels, which decides how many bytes it may hold. */
@ExperimentalIm4Api
public enum class Im4Carrier {
    /** A channel message that may go out unsigned. Nodes that require signatures drop it over [SignedBroadcast]'s size. */
    Broadcast,

    /** A channel message small enough for the sending node to sign. */
    SignedBroadcast,

    /** A direct message encrypted to the receiver's key, or a channel that authenticates its packets. */
    Authenticated,
}

/**
 * How many bytes of im4 one Meshtastic packet holds. Follows `PacketMedia`, which is not final.
 *
 * A packet on air is at most 255 bytes, 16 of them header, and authentication adds 12. Firmware adds 2 to every
 * packet it originates and signs with 66 when they fit, and Android sends at most 233 bytes of `Data`, of which the
 * port number and the two length prefixes take 8. A reply id and a base id take 5 each.
 */
@ExperimentalIm4Api
public object Im4PacketBudget {
    /**
     * The most bytes the `im4` field may hold. 225, 163 and 217 for the three carriers; 5 fewer when the message is
     * a [reply], and 5 fewer when it names a [base].
     */
    @JvmStatic
    public fun maxIm4Bytes(carrier: Im4Carrier, reply: Boolean, base: Boolean): Int {
        val most =
            when (carrier) {
                Im4Carrier.Broadcast -> 225
                Im4Carrier.SignedBroadcast -> 163
                Im4Carrier.Authenticated -> 217
            }
        return most - (if (reply) FIXED32_FIELD else 0) - (if (base) FIXED32_FIELD else 0)
    }
}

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

// Ported from jp-bennett/im4: Copyright (c) 2025 zjs81, Copyright (c) 2026 Jonathan Bennett. MIT, see LICENSE-im4.

package org.meshtastic.kim4

private const val BITMAP = 0
private const val SORTED_DELTA = 1
private const val RANGE_RUNS = 2
private const val BANK_BITMAPS = 3

/** Not a wire value: [BANK_BITMAPS] with its ordered bit set. */
private const val ORDERED_BANKS = 4

/** Bits that hold a palette index; none for a palette of one color. */
internal fun localBits(count: Int): Int = bitLength(count - 1)

/** The distinct [pixels], most frequent first, then by value. */
internal fun frequencyPalette(pixels: IntArray): IntArray {
    var highest = 0
    for (pixel in pixels) if (pixel > highest) highest = pixel
    val counts = IntArray(highest + 1)
    var distinct = 0
    for (pixel in pixels) if (counts[pixel]++ == 0) distinct++
    // One number a color that sorts by falling count, then by value.
    val keys = LongArray(distinct)
    var next = 0
    for (color in counts.indices) if (counts[color] > 0) keys[next++] = (-counts[color].toLong() shl 32) + color
    keys.sort()
    return IntArray(distinct) { keys[it].toInt() }
}

/**
 * How one profile's colors and local palettes go on the wire. [quick] tries only the frequency order and
 * always lists the colors.
 */
internal class RasterPalette(private val profile: Profile, private val quick: Boolean) {
    private val refs: Map<Int, Int>? = profile.indices?.let { all -> all.indices.associateBy { all[it] } }

    fun ref(entry: Int): Int = if (refs == null) entry else refs.getValue(entry)

    fun color(w: RasterBitWriter, entry: Int) = w.bits(ref(entry), profile.colorBits)

    // A search asks about one block once for every algorithm, and never changes a block's pixels.
    private var lastPixels: IntArray? = null
    private var lastFrequency = IntArray(0)

    private fun frequencyOf(pixels: IntArray): IntArray {
        if (pixels !== lastPixels) {
            lastFrequency = frequencyPalette(pixels)
            lastPixels = pixels
        }
        return lastFrequency
    }

    /** The palette orders to try, in the order that breaks a tie. */
    fun variants(pixels: IntArray, orderSensitive: Boolean, first: Int): List<IntArray> {
        val frequency = frequencyOf(pixels)
        if (quick) return listOf(frequency)
        val variants = mutableListOf(frequency)
        fun add(palette: IntArray) {
            if (variants.none { it.contentEquals(palette) }) variants += palette
        }
        if (orderSensitive) {
            if (first in frequency) add(intArrayOf(first) + frequency.filter { it != first }.toIntArray())
            add(pixels.distinct().toIntArray())
        }
        add(frequency.sortedBy { ref(it) }.toIntArray())
        return variants
    }

    fun write(w: RasterBitWriter, colors: IntArray) {
        val descriptor = if (quick) null else bestDescriptor(colors)
        if (descriptor == null) {
            flatPrefix(w, colors.size)
            for (entry in colors) color(w, entry)
            return
        }
        if (profile.size <= 64) w.bits(1, 1) else w.bits(15, 4)
        w.bits(minOf(descriptor, BANK_BITMAPS), 2)
        val refs = IntArray(colors.size) { ref(colors[it]) }
        when (descriptor) {
            BITMAP -> {
                val selected = BooleanArray(profile.size)
                for (ref in refs) selected[ref] = true
                for (used in selected) w.bit(used)
            }

            SORTED_DELTA -> {
                length(w, refs.size)
                w.bits(refs[0], profile.colorBits)
                for (i in 1 until refs.size) w.compactUint(refs[i] - refs[i - 1] - 1)
            }

            RANGE_RUNS -> {
                val runs = ranges(refs)
                w.range(runs.size - 1, profile.size - 1)
                for (run in runs) {
                    w.bits(run.first, profile.colorBits)
                    w.compactUint(run.last - run.first)
                }
            }

            BANK_BITMAPS -> bankBitmaps(w, refs)

            else -> orderedBanks(w, refs)
        }
    }

    private fun bankBitmaps(w: RasterBitWriter, refs: IntArray) {
        w.bits(0, 1)
        val mask = bankMask(refs)
        w.bits(mask, 8)
        for (bank in 0 until 8) {
            if (mask shr bank and 1 == 0) continue
            for (offset in 0 until 64) w.bit(bank * 64 + offset in refs)
        }
    }

    private fun orderedBanks(w: RasterBitWriter, refs: IntArray) {
        w.bits(1, 1)
        length(w, refs.size)
        val mask = bankMask(refs)
        val banks = (0 until 8).filter { mask shr it and 1 == 1 }
        w.bit(banks.size > 1)
        if (banks.size == 1) {
            w.bits(banks[0], 3)
            for (ref in refs) w.bits(ref and 63, 6)
            return
        }
        w.bits(mask, 8)
        for (ref in refs) {
            w.bits(banks.indexOf(ref shr 6), bitLength(banks.size - 1))
            w.bits(ref and 63, 6)
        }
    }

    private fun flatPrefix(w: RasterBitWriter, length: Int) {
        if (profile.size <= 64) {
            w.bits(0, 1)
            w.bits(length - 1, profile.colorBits)
        } else if (length <= 384) {
            if (length <= 64) {
                w.bits(0, 1)
                w.bits(length - 1, 6)
            } else if (length <= 128) {
                w.bits(1, 2)
                w.bits(length - 65, 6)
            } else {
                w.bits(3, 3)
                w.bits(length - 129, 8)
            }
        } else {
            w.bits(7, 4)
            w.bits(length - 385, 7)
        }
    }

    private fun flatPrefixBits(length: Int): Int = when {
        profile.size <= 64 -> 1 + profile.colorBits
        length <= 64 -> 7
        length <= 128 -> 8
        else -> 11
    }

    private fun length(w: RasterBitWriter, length: Int) {
        if (profile.size <= 64) {
            w.bits(length - 1, profile.colorBits)
        } else if (length <= 64) {
            w.bits(0, 1)
            w.bits(length - 1, 6)
        } else if (length <= 128) {
            w.bits(1, 2)
            w.bits(length - 65, 6)
        } else {
            w.bits(3, 2)
            w.bits(length - 129, bitLength(profile.size - 129))
        }
    }

    private fun lengthBits(length: Int): Int = when {
        profile.size <= 64 -> profile.colorBits
        length <= 64 -> 7
        length <= 128 -> 8
        else -> 2 + bitLength(profile.size - 129)
    }

    /** The descriptor that writes [colors] in the fewest bits, or null when listing them is no longer. */
    private fun bestDescriptor(colors: IntArray): Int? {
        val refs = IntArray(colors.size) { ref(colors[it]) }
        val prefix = if (profile.size <= 64) 3 else 6
        val sorted = (1 until refs.size).all { refs[it] > refs[it - 1] }
        var best = -1
        var bestBits = flatPrefixBits(refs.size) + refs.size * profile.colorBits

        // Strictly smaller only: a tie keeps the earlier form, and the flat list beats every equal descriptor.
        fun consider(descriptor: Int, bits: Int) {
            if (bits < bestBits) {
                best = descriptor
                bestBits = bits
            }
        }
        if (sorted) {
            consider(BITMAP, prefix + profile.size)
            var delta = prefix + lengthBits(refs.size) + profile.colorBits
            for (i in 1 until refs.size) delta += compactBits(refs[i] - refs[i - 1] - 1)
            consider(SORTED_DELTA, delta)
            val runs = ranges(refs)
            val runBits = runs.sumOf { profile.colorBits + compactBits(it.last - it.first) }
            consider(RANGE_RUNS, prefix + rangeBits(runs.size - 1, profile.size - 1) + runBits)
        }
        if (profile == Profile.DynamicGlobal512) {
            val banks = bankMask(refs).countOneBits()
            if (sorted) consider(BANK_BITMAPS, prefix + 1 + 8 + banks * 64)
            val choice = if (banks <= 1) 0 else bitLength(banks - 1)
            val head = prefix + 1 + lengthBits(refs.size) + 1 + if (banks == 1) 3 else 8
            consider(ORDERED_BANKS, head + refs.size * (6 + choice))
        }
        return best.takeIf { it >= 0 }
    }

    private fun bankMask(refs: IntArray): Int = refs.fold(0) { mask, ref -> mask or (1 shl (ref shr 6)) }

    private fun ranges(refs: IntArray): List<IntRange> {
        val runs = mutableListOf<IntRange>()
        var start = refs[0]
        for (i in 1..refs.size) {
            if (i == refs.size || refs[i] != refs[i - 1] + 1) {
                runs += start..refs[i - 1]
                if (i < refs.size) start = refs[i]
            }
        }
        return runs
    }
}

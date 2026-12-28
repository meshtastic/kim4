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

/** The block algorithms, in the order of their wire ids. [rank] breaks a tie between equal lengths. */
internal enum class RasterAlgorithm(val rank: Int) {
    RawGlobal(5),
    RawLocal(4),
    CompactRle(3),
    CompactSparse(1),
    BiColorMask(0),
    RowRepeat(2),
    LzPixels(6),
    Quadtree(6),
    Bitplanes(6),
    AdaptiveBitplanes(6),

    /** Level Normal never writes the two direct algorithms. */
    DirectBitplanes(6),
    CompactRowDelta(6),
    DirectRowDelta(6),
    RowDelta(7),
    VarUintRle(3),
    VarUintSparse(1),
    ;

    /** Reads pixels in one fixed order, so it has a compact header without a scan. */
    val scanIndependent: Boolean
        get() = this == RawGlobal || this == RawLocal || this == BiColorMask

    /** A palette in another order can change the length of the body, not only its bytes. */
    val orderSensitive: Boolean
        get() = this == Bitplanes || this == AdaptiveBitplanes || this == CompactRowDelta || this == RowDelta

    val sparse: Boolean
        get() = this == CompactSparse || this == VarUintSparse

    val readsBackground: Boolean
        get() = sparse || this == BiColorMask

    fun supports(scan: RasterScan): Boolean = scan == RasterScan.Rows || (!scanIndependent && this != Quadtree)
}

/** The order pixels are stored in, in the order of their wire ids. */
internal enum class RasterScan {
    Rows,
    Columns,
    SerpentineRows,
    SerpentineColumns,
    ;

    fun lineLength(width: Int, height: Int): Int = if (this == Rows || this == SerpentineRows) width else height

    /** [pixels], given row by row, in this order. */
    fun apply(pixels: IntArray, width: Int, height: Int): IntArray {
        if (this == Rows) return pixels
        val byRows = this == SerpentineRows
        val length = lineLength(width, height)
        return IntArray(width * height) { i ->
            val line = i / length
            val along = if (this != Columns && line and 1 == 1) length - 1 - i % length else i % length
            pixels[if (byRows) line * width + along else along * width + line]
        }
    }
}

/**
 * Writes the body of one block of pixels, given in scan order as lines of `line` pixels. A function that
 * returns false has nothing to say for that block, and what it wrote is to be thrown away.
 */
internal class RasterBlockWriter(private val profile: Profile, private val palette: RasterPalette) {
    /** With a palette of the block's own. [inheritedBackground] is set when the container named it already. */
    fun write(
        w: RasterBitWriter,
        algorithm: RasterAlgorithm,
        pixels: IntArray,
        line: Int,
        background: Int,
        inheritedBackground: Boolean,
    ): Boolean {
        fun writeBackground() {
            if (!inheritedBackground && background != profile.whiteEntry) palette.color(w, background)
        }
        when {
            algorithm == RasterAlgorithm.RawGlobal -> for (pixel in pixels) palette.color(w, pixel)

            algorithm.sparse -> {
                val foreground = pixels.filter { it != background }.distinct().sorted().toIntArray()
                if (foreground.isEmpty()) return false
                writeBackground()
                palette.write(w, foreground)
                sparse(w, algorithm, pixels, background, foreground)
            }

            algorithm == RasterAlgorithm.BiColorMask -> {
                val foreground = onlyForeground(pixels, background) ?: return false
                writeBackground()
                palette.color(w, foreground)
                for (pixel in pixels) w.bit(pixel == foreground)
            }

            else -> writeBestPalette(w, algorithm, pixels, line, background)
        }
        return true
    }

    private fun writeBestPalette(
        w: RasterBitWriter,
        algorithm: RasterAlgorithm,
        pixels: IntArray,
        line: Int,
        background: Int,
    ) {
        var best: RasterBitWriter? = null
        for (colors in palette.variants(pixels, algorithm.orderSensitive, background)) {
            val candidate = RasterBitWriter()
            palette.write(candidate, colors)
            indexed(candidate, algorithm, checkNotNull(indices(pixels, colors)), line, localBits(colors.size))
            if (best == null || candidate.bitLength < best.bitLength) best = candidate
        }
        w.append(checkNotNull(best))
    }

    /** With the palette [colors] that all the regions of a stream share. */
    fun writeShared(
        w: RasterBitWriter,
        algorithm: RasterAlgorithm,
        pixels: IntArray,
        line: Int,
        background: Int,
        colors: IntArray,
    ): Boolean {
        val bits = localBits(colors.size)
        when {
            algorithm == RasterAlgorithm.RawGlobal -> return false

            algorithm.sparse -> {
                if (pixels.all { it == background }) return false
                sparse(w, algorithm, pixels, background, colors)
            }

            algorithm == RasterAlgorithm.BiColorMask -> {
                val foreground = onlyForeground(pixels, background) ?: return false
                w.bits(colors.indexOf(foreground), bits)
                for (pixel in pixels) w.bit(pixel == foreground)
            }

            else -> indexed(w, algorithm, indices(pixels, colors) ?: return false, line, bits)
        }
        return true
    }

    /** The one color of [pixels] that is not [background], or null when there is none or more than one. */
    private fun onlyForeground(pixels: IntArray, background: Int): Int? {
        var foreground: Int? = null
        for (pixel in pixels) {
            if (pixel == background) continue
            if (foreground != null && pixel != foreground) return null
            foreground = pixel
        }
        return foreground
    }

    // A search stores one block with the same few palettes in one algorithm after another.
    private var indexedPixels: IntArray? = null
    private val indexed = mutableListOf<Pair<IntArray, IntArray?>>()

    private fun indices(pixels: IntArray, colors: IntArray): IntArray? {
        if (pixels !== indexedPixels) {
            indexedPixels = pixels
            indexed.clear()
        }
        for (i in indexed.indices) if (indexed[i].first.contentEquals(colors)) return indexed[i].second
        return findIndices(pixels, colors).also { indexed += colors to it }
    }

    private fun findIndices(pixels: IntArray, colors: IntArray): IntArray? {
        var highest = 0
        for (color in colors) if (color > highest) highest = color
        val index = IntArray(highest + 1) { -1 }
        for (i in colors.indices) index[colors[i]] = i
        val result = IntArray(pixels.size)
        for (i in pixels.indices) {
            val pixel = pixels[i]
            if (pixel > highest || index[pixel] < 0) return null
            result[i] = index[pixel]
        }
        return result
    }

    /** The bodies that store palette indices, [bits] wide. */
    private fun indexed(w: RasterBitWriter, algorithm: RasterAlgorithm, values: IntArray, line: Int, bits: Int) {
        when (algorithm) {
            RasterAlgorithm.RawLocal -> for (value in values) w.bits(value, bits)

            RasterAlgorithm.CompactRle -> forRuns(values) { color, start, length ->
                w.bits(color, bits)
                w.bounded(length - 1, values.size - start - 1)
            }

            RasterAlgorithm.VarUintRle -> forRuns(values) { color, _, length ->
                w.bits(color, bits)
                w.varUint(length)
            }

            RasterAlgorithm.LzPixels -> lz(w, values, bits)

            RasterAlgorithm.Quadtree -> quadtree(w, values, line, 0, 0, line, values.size / line, bits)

            RasterAlgorithm.RowRepeat -> rowRepeat(w, values, line, bits)

            RasterAlgorithm.Bitplanes -> for (plane in 0 until bits) plainPlane(w, values, plane)

            RasterAlgorithm.AdaptiveBitplanes -> for (plane in 0 until bits) adaptivePlane(w, values, plane)

            RasterAlgorithm.RowDelta -> RowDeltaWriter(values, line, bits).write(w)

            RasterAlgorithm.CompactRowDelta -> CompactRowDeltaWriter(values, line, bits).write(w)

            else -> error("$algorithm stores no palette indices")
        }
    }

    private fun sparse(
        w: RasterBitWriter,
        algorithm: RasterAlgorithm,
        pixels: IntArray,
        background: Int,
        colors: IntArray,
    ) {
        val starts = mutableListOf<Int>()
        val lengths = mutableListOf<Int>()
        forRuns(pixels) { color, start, length ->
            if (color != background) {
                starts += start
                lengths += length
            }
        }
        val compact = algorithm == RasterAlgorithm.CompactSparse
        if (compact) w.bounded(starts.size - 1, pixels.size - 1) else w.varUint(starts.size)
        var at = 0
        for (i in starts.indices) {
            val start = starts[i]
            if (compact) w.bounded(start - at, pixels.size - at - 1) else w.varUint(start - at)
            w.bits(colors.indexOf(pixels[start]), localBits(colors.size))
            if (compact) w.bounded(lengths[i] - 1, pixels.size - start - 1) else w.varUint(lengths[i])
            at = start + lengths[i]
        }
    }
}

private inline fun forRuns(values: IntArray, action: (value: Int, start: Int, length: Int) -> Unit) {
    var start = 0
    for (i in 1..values.size) {
        if (i == values.size || values[i] != values[start]) {
            action(values[start], start, i - start)
            start = i
        }
    }
}

private const val MIN_MATCH = 3
private const val MAX_MATCH_CANDIDATES = 48

/** Where each run of 3 values was last seen, chained back in time. */
private class LzIndex(private val values: IntArray, private val bits: Int) {
    // A table for palettes of up to 64 colors, and a map for the rest.
    private val table = if (bits * MIN_MATCH <= 18) IntArray(1 shl (bits * MIN_MATCH)) { -1 } else null
    private val map = if (table == null) HashMap<Long, Int>() else null
    private val previous = IntArray(values.size)

    private fun key(at: Int): Long =
        (values[at].toLong() shl (bits * 2)) or (values[at + 1].toLong() shl bits) or values[at + 2].toLong()

    /** The last place remembered that starts like [at], or -1. */
    fun latest(at: Int): Int {
        if (at + MIN_MATCH > values.size) return -1
        return table?.get(key(at).toInt()) ?: checkNotNull(map)[key(at)] ?: -1
    }

    fun before(at: Int): Int = previous[at]

    fun remember(at: Int) {
        if (at + MIN_MATCH > values.size) return
        previous[at] = latest(at)
        if (table != null) table[key(at).toInt()] = at else checkNotNull(map)[key(at)] = at
    }
}

/** Greedy LZ over palette indices. Level Normal never parses optimally. */
private fun lz(w: RasterBitWriter, values: IntArray, bits: Int) {
    val seen = LzIndex(values, bits)
    var literals = 0
    fun flush(end: Int) {
        if (literals == 0) return
        val start = end - literals
        w.bits(0, 1)
        w.range(literals - 1, values.size - start - 1)
        for (i in start until end) w.bits(values[i], bits)
        literals = 0
    }

    var at = 0
    while (at < values.size) {
        // The longest of the latest matches, and of the longest the nearest.
        var from = 0
        var length = 0
        var candidate = seen.latest(at)
        var tried = 0
        // Nothing older can be longer once a match reaches the end.
        while (candidate >= 0 && tried < MAX_MATCH_CANDIDATES && at + length < values.size) {
            // Not longer than the best so far: told by one pixel, without walking the match.
            if (length == 0 || values[candidate + length] == values[at + length]) {
                var matched = MIN_MATCH
                while (at + matched < values.size && values[candidate + matched] == values[at + matched]) matched++
                if (matched > length) {
                    from = candidate
                    length = matched
                }
            }
            candidate = seen.before(candidate)
            tried++
        }
        val distance = at - from
        val remaining = values.size - at
        val match =
            length >= MIN_MATCH &&
                rangeBits(distance - 1, at - 1) + rangeBits(length - MIN_MATCH, remaining - MIN_MATCH) <
                rangeBits(length - 1, remaining - 1) + length * bits
        if (match) {
            flush(at)
            w.bits(1, 1)
            w.range(distance - 1, at - 1)
            w.range(length - MIN_MATCH, remaining - MIN_MATCH)
            for (i in at until at + length) seen.remember(i)
            at += length
        } else {
            literals++
            seen.remember(at)
            at++
        }
    }
    flush(at)
}

private fun quadtree(
    w: RasterBitWriter,
    values: IntArray,
    stride: Int,
    x: Int,
    y: Int,
    width: Int,
    height: Int,
    bits: Int,
) {
    val first = values[y * stride + x]
    val solid = (y until y + height).all { row ->
        (x until x + width).all { values[row * stride + it] == first }
    }
    w.bit(solid)
    if (solid) {
        w.bits(first, bits)
        return
    }
    val left = width / 2
    val top = height / 2
    for (lower in 0..1) {
        val h = if (lower == 0) top else height - top
        for (right in 0..1) {
            val wide = if (right == 0) left else width - left
            if (wide > 0 && h > 0) {
                quadtree(w, values, stride, x + right * left, y + lower * top, wide, h, bits)
            }
        }
    }
}

private fun sameAsAbove(values: IntArray, line: Int, row: Int): Boolean =
    (row * line until (row + 1) * line).all { values[it] == values[it - line] }

private fun rowRepeat(w: RasterBitWriter, values: IntArray, line: Int, bits: Int) {
    for (x in 0 until line) w.bits(values[x], bits)
    for (row in 1 until values.size / line) {
        val same = sameAsAbove(values, line, row)
        w.bit(same)
        if (!same) for (i in row * line until (row + 1) * line) w.bits(values[i], bits)
    }
}

// Bitplanes

/** The lengths of the runs of equal bits in one plane. */
private fun planeRuns(values: IntArray, plane: Int): IntArray {
    val runs = IntArray(values.size)
    var count = 0
    var length = 1
    for (i in 1 until values.size) {
        if ((values[i] xor values[i - 1]) shr plane and 1 == 0) {
            length++
        } else {
            runs[count++] = length
            length = 1
        }
    }
    runs[count++] = length
    return runs.copyOf(count)
}

private fun runBits(runs: IntArray, count: Int): Int {
    var bits = 0
    var done = 0
    for (length in runs) {
        bits += rangeBits(length - 1, count - done - 1)
        done += length
    }
    return bits
}

private fun writeRuns(w: RasterBitWriter, runs: IntArray, count: Int) {
    var done = 0
    for (length in runs) {
        w.range(length - 1, count - done - 1)
        done += length
    }
}

private fun rawPlane(w: RasterBitWriter, values: IntArray, plane: Int) {
    w.bits(0, 1)
    for (value in values) w.bits(value shr plane and 1, 1)
}

private fun plainPlane(w: RasterBitWriter, values: IntArray, plane: Int) {
    val runs = planeRuns(values, plane)
    if (2 + runBits(runs, values.size) < 1 + values.size) {
        w.bits(1, 1)
        w.bits(values[0] shr plane and 1, 1)
        writeRuns(w, runs, values.size)
    } else {
        rawPlane(w, values, plane)
    }
}

/** 0 is 1, 10 is 2, 110 is 3, 111 starts a longer run. */
private fun shortRunBits(runs: IntArray, count: Int): Int {
    var bits = 0
    var done = 0
    for (length in runs) {
        bits += if (length <= 3) length else 3 + rangeBits(length - 4, count - done - 4)
        done += length
    }
    return bits
}

private fun positionBits(positions: IntArray, count: Int): Int {
    var bits = rangeBits(positions.size - 1, count - 1)
    var previous = -1
    for (i in positions.indices) {
        bits += rangeBits(positions[i] - previous - 1, count - previous - (positions.size - i - 1) - 2)
        previous = positions[i]
    }
    return bits
}

private fun writePositions(w: RasterBitWriter, positions: IntArray, count: Int) {
    w.range(positions.size - 1, count - 1)
    var previous = -1
    for (i in positions.indices) {
        w.range(positions[i] - previous - 1, count - previous - (positions.size - i - 1) - 2)
        previous = positions[i]
    }
}

/** Where [plane] of [values] holds [bit]. */
private fun positions(values: IntArray, plane: Int, bit: Int): IntArray {
    val found = IntArray(values.size)
    var count = 0
    for (i in values.indices) if (values[i] shr plane and 1 == bit) found[count++] = i
    return found.copyOf(count)
}

/** The shortest of the forms of one plane; the order of the comparisons breaks a tie. */
private fun adaptivePlane(w: RasterBitWriter, values: IntArray, plane: Int) {
    val count = values.size
    val runs = planeRuns(values, plane)
    val start = values[0] shr plane and 1
    val ones = positions(values, plane, 1)
    val zeros = positions(values, plane, 0)
    val constant = ones.isEmpty() || zeros.isEmpty()
    val raw = 1 + count
    val long = 3 + runBits(runs, count)
    val short = 4 + shortRunBits(runs, count)
    val first = if (constant) 5 else 5 + positionBits(ones, count)
    val second = if (constant) Int.MAX_VALUE else 5 + positionBits(zeros, count)
    when (minOf(raw, long, short, first, second)) {
        raw -> rawPlane(w, values, plane)

        long -> {
            w.bits(1, 2)
            w.bits(start, 1)
            writeRuns(w, runs, count)
        }

        short -> {
            w.bits(3, 3)
            w.bits(start, 1)
            var done = 0
            for (length in runs) {
                if (length <= 3) {
                    w.bits((1 shl (length - 1)) - 1, length)
                } else {
                    w.bits(7, 3)
                    w.range(length - 4, count - done - 4)
                }
                done += length
            }
        }

        first -> if (constant) {
            w.bits(if (ones.isEmpty()) 7 else 15, 5)
        } else {
            w.bits(23, 5)
            writePositions(w, ones, count)
        }

        else -> {
            w.bits(31, 5)
            writePositions(w, zeros, count)
        }
    }
}

// Row deltas

private const val SAME = 0
private const val LEFT = -1
private const val RIGHT = 1

/** Rows of palette indices, each predicted from the row above, shifted by one pixel either way. */
private abstract class RowsWriter(protected val values: IntArray, protected val line: Int, protected val bits: Int) {
    protected val rows = values.size / line

    // Every trial of a body asks for the same rows again.
    // A row is predicted from the one above, shifted by a pixel either way, and the first from a row of zeros.
    private val changed = arrayOfNulls<IntArray>(rows * 3)

    protected fun changes(row: Int, shift: Int): IntArray =
        changed[row * 3 + shift + 1] ?: findChanges(row, shift).also { changed[row * 3 + shift + 1] = it }

    private fun findChanges(row: Int, shift: Int): IntArray {
        var count = 0
        val found = IntArray(line)
        val start = row * line
        if (row == 0) {
            for (x in 0 until line) if (values[x] != 0) found[count++] = x
        } else {
            var from = (shift + line) % line
            for (x in 0 until line) {
                if (values[start + x] != values[start - line + from]) found[count++] = x
                if (++from == line) from = 0
            }
        }
        return found.copyOf(count)
    }

    protected fun value(w: RasterBitWriter, row: Int, x: Int) = w.bits(values[row * line + x], bits)

    protected fun raw(w: RasterBitWriter, row: Int) {
        for (x in 0 until line) value(w, row, x)
    }

    protected fun shifts(row: Int): IntArray = if (row == 0) intArrayOf(SAME) else intArrayOf(SAME, LEFT, RIGHT)

    /** Rows from [start] that each equal the one above; a virtual first row is all zeros. */
    protected fun repeats(start: Int): Int {
        var row = start
        while (row < rows && changes(row, SAME).isEmpty()) row++
        return row - start
    }

    protected fun allSame(row: Int, changed: IntArray): Boolean =
        changed.all { values[row * line + it] == values[row * line + changed[0]] }

    /** The starts and lengths of the unbroken stretches of [changed]. */
    protected fun segments(changed: IntArray): List<IntRange> {
        val segments = mutableListOf<IntRange>()
        var start = 0
        for (i in 1..changed.size) {
            if (i == changed.size || changed[i] != changed[i - 1] + 1) {
                segments += changed[start]..changed[i - 1]
                start = i
            }
        }
        return segments
    }

    protected fun mask(w: RasterBitWriter, changed: IntArray, from: Int, until: Int) {
        var next = 0
        for (x in from until until) {
            val here = next < changed.size && changed[next] == x
            w.bit(here)
            if (here) next++
        }
    }
}

private class RowDeltaWriter(values: IntArray, line: Int, bits: Int) : RowsWriter(values, line, bits) {
    private val position = bitLength(line - 1)

    fun write(w: RasterBitWriter) {
        // Whether the first row is predicted and whether predictions may shift: all four are written to compare.
        val trials = listOf(false to false, true to false, false to true, true to true)
            .map { (virtual, shift) -> RasterBitWriter().also { body(it, virtual, shift) } }
        val straight = minOf(trials[0].bitLength, trials[1].bitLength)
        val shift = minOf(trials[2].bitLength, trials[3].bitLength) < straight
        val at = if (shift) 2 else 0
        val virtual = trials[at + 1].bitLength < trials[at].bitLength
        w.bit(virtual)
        w.bit(shift)
        w.append(trials[if (virtual) at + 1 else at])
    }

    private fun body(w: RasterBitWriter, virtual: Boolean, shift: Boolean) {
        if (!virtual) raw(w, 0)
        var row = if (virtual) 0 else 1
        while (row < rows) {
            val repeats = repeats(row)
            if (repeats >= 2 && 4 + rangeBits(repeats - 2, rows - row - 2) < repeats * 2) {
                w.bits(3, 2)
                w.bits(3, 2)
                w.range(repeats - 2, rows - row - 2)
                row += repeats
            } else {
                row(w, row, shift)
                row++
            }
        }
    }

    private fun row(w: RasterBitWriter, row: Int, shifting: Boolean) {
        // The forms are 1 raw, 2 repeat, 3 indexed, and the extended mask, segments and same-value mask.
        var best = 2 + line * bits
        var form = RAW
        var bestShift = SAME
        var bestChanged = IntArray(0)
        for (shift in if (shifting) shifts(row) else intArrayOf(SAME)) {
            val changed = changes(row, shift)
            fun consider(candidate: Int, cost: Int) {
                if (cost < best) {
                    best = cost
                    form = candidate
                    bestShift = shift
                    bestChanged = changed
                }
            }
            val predictor =
                when {
                    !shifting -> 0
                    shift == SAME -> 1
                    else -> 2
                }
            val indexed = 2 + predictor + bitLength(line) + changed.size * (position + bits)
            if (changed.isEmpty()) {
                if (shift == SAME) consider(REPEAT, 2) else consider(INDEXED, indexed)
            } else {
                consider(INDEXED, indexed)
                val extended = 4 + predictor
                consider(MASK, extended + line + changed.size * bits)
                val geometry = position + segments(changed).size * position * 2
                consider(SEGMENTS, extended + geometry + changed.size * bits)
                if (allSame(row, changed)) consider(SAME_MASK, extended + line + bits)
            }
        }
        emit(w, row, form, bestShift, bestChanged, shifting)
    }

    private fun emit(w: RasterBitWriter, row: Int, form: Int, shift: Int, changed: IntArray, shifting: Boolean) {
        when (form) {
            RAW -> {
                w.bits(0, 2)
                raw(w, row)
            }

            REPEAT -> w.bits(1, 2)

            INDEXED -> {
                w.bits(2, 2)
                if (shifting) predictor(w, shift)
                w.bits(changed.size, bitLength(line))
                for (x in changed) {
                    w.bits(x, position)
                    value(w, row, x)
                }
            }

            else -> {
                w.bits(3, 2)
                w.bits(form - MASK, 2)
                if (shifting) predictor(w, shift)
                if (form == SEGMENTS) {
                    val segments = segments(changed)
                    w.bits(segments.size - 1, position)
                    for (segment in segments) {
                        w.bits(segment.first, position)
                        w.bits(segment.last - segment.first, position)
                        for (x in segment) value(w, row, x)
                    }
                } else {
                    mask(w, changed, 0, line)
                    if (form == SAME_MASK) value(w, row, changed[0]) else for (x in changed) value(w, row, x)
                }
            }
        }
    }

    private companion object {
        const val RAW = 0
        const val REPEAT = 1
        const val INDEXED = 2
        const val MASK = 3
        const val SEGMENTS = 4
        const val SAME_MASK = 5
    }
}

/** 0 keeps the row above in place, 10 takes it from the left, 11 from the right. */
private fun predictor(w: RasterBitWriter, shift: Int) {
    if (shift == SAME) w.bits(0, 1) else w.bits(if (shift == LEFT) 1 else 3, 2)
}

private class CompactRowDeltaWriter(values: IntArray, line: Int, bits: Int) : RowsWriter(values, line, bits) {
    fun write(w: RasterBitWriter) {
        val stored = RasterBitWriter().also { body(it, virtual = false) }
        val predicted = RasterBitWriter().also { body(it, virtual = true) }
        val virtual = predicted.bitLength < stored.bitLength
        w.bit(virtual)
        w.append(if (virtual) predicted else stored)
    }

    private fun body(w: RasterBitWriter, virtual: Boolean) {
        if (!virtual) raw(w, 0)
        var row = if (virtual) 0 else 1
        while (row < rows) {
            val repeats = repeats(row)
            if (repeats >= 2) {
                w.bits(REPEAT_RUN, 3)
                w.range(repeats - 2, rows - row - 2)
                row += repeats
            } else {
                row(w, row)
                row++
            }
        }
    }

    private fun positionsBits(changed: IntArray): Int {
        var total = rangeBits(changed.size - 1, line - 1)
        var previous = -1
        for (i in changed.indices) {
            total += rangeBits(changed[i] - previous - 1, line - previous - (changed.size - i - 1) - 2)
            previous = changed[i]
        }
        return total
    }

    private fun segmentsBits(segments: List<IntRange>): Int {
        var total = rangeBits(segments.size - 1, line - 1)
        var end = 0
        for (i in segments.indices) {
            val segment = segments[i]
            val after = segments.size - i - 1
            total += rangeBits(segment.first - end, line - end - after - 1)
            total += rangeBits(segment.last - segment.first, line - segment.first - after - 1)
            end = segment.last + 1
        }
        return total
    }

    private fun row(w: RasterBitWriter, row: Int) {
        var best = 3 + line * bits
        var form = RAW
        var bestShift = SAME
        var bestChanged = IntArray(0)
        for (shift in shifts(row)) {
            val changed = changes(row, shift)
            fun consider(candidate: Int, cost: Int) {
                if (cost < best) {
                    best = cost
                    form = candidate
                    bestShift = shift
                    bestChanged = changed
                }
            }
            val head = 3 + if (shift == SAME) 1 else 2
            if (changed.isEmpty()) {
                if (shift == SAME) consider(REPEAT, 3) else consider(PREDICTED, head)
                continue
            }
            val absolute = changed.size * bits
            val positions = head + positionsBits(changed)
            consider(INDEXED, positions + absolute)
            if (allSame(row, changed)) consider(SAME_VALUE, positions + bits)
            consider(SEGMENTS, head + segmentsBits(segments(changed)) + absolute)
            val span = changed.last() - changed[0] + 1
            val bounds = rangeBits(changed[0], line - 1) + rangeBits(span - 1, line - changed[0] - 1)
            consider(TRIMMED_MASK, head + bounds + span + absolute)
        }
        emit(w, row, form, bestShift, bestChanged)
    }

    private fun emit(w: RasterBitWriter, row: Int, form: Int, shift: Int, changed: IntArray) {
        w.bits(form, 3)
        if (form == REPEAT) return
        if (form == RAW) {
            raw(w, row)
            return
        }
        predictor(w, shift)
        when (form) {
            INDEXED, SAME_VALUE -> {
                w.range(changed.size - 1, line - 1)
                var previous = -1
                for (i in changed.indices) {
                    w.range(changed[i] - previous - 1, line - previous - (changed.size - i - 1) - 2)
                    previous = changed[i]
                }
                if (form == SAME_VALUE) value(w, row, changed[0]) else for (x in changed) value(w, row, x)
            }

            SEGMENTS -> {
                val segments = segments(changed)
                w.range(segments.size - 1, line - 1)
                var end = 0
                for (i in segments.indices) {
                    val segment = segments[i]
                    val after = segments.size - i - 1
                    w.range(segment.first - end, line - end - after - 1)
                    w.range(segment.last - segment.first, line - segment.first - after - 1)
                    end = segment.last + 1
                }
                for (x in changed) value(w, row, x)
            }

            TRIMMED_MASK -> {
                val start = changed[0]
                val span = changed.last() - start + 1
                w.range(start, line - 1)
                w.range(span - 1, line - start - 1)
                mask(w, changed, start, start + span)
                for (x in changed) value(w, row, x)
            }
        }
    }

    private companion object {
        const val REPEAT = 0
        const val RAW = 1
        const val INDEXED = 2
        const val SAME_VALUE = 3
        const val SEGMENTS = 4
        const val TRIMMED_MASK = 5
        const val REPEAT_RUN = 6
        const val PREDICTED = 7
    }
}

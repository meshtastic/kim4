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

/** A raster layer after its origin: the layer's 4 flag bits and the bytes of its body. */
internal class RasterBody(val flags: Int, val payload: ByteArray)

/**
 * The shortest body found for a [width] by [height] layer of [entries], values for [Profile.argb] row by row.
 *
 * With [quick] false the search is the reference's level Normal and gives its bytes. With [quick] true it
 * tries a subset that costs a small fraction of that. Once [isCancelled] answers true the best found so far
 * is returned, after at least one candidate.
 */
internal fun encodeRaster(
    width: Int,
    height: Int,
    entries: IntArray,
    profile: Profile,
    quick: Boolean,
    isCancelled: () -> Boolean,
    transparent: Int? = null,
): RasterBody = RasterSearch(RasterLayer(width, height, entries, profile, transparent), quick, isCancelled).run()

/** The layouts of a body, in the order of their wire ids. */
internal enum class RasterContainer {
    Block,
    CompactBlock,
    BoundsBlock,
    CompactBoundsBlock,
    Regions,
    CompactRegions,
    SolidBackground,
    SolidRects,
}

internal class RasterLayer(
    val width: Int,
    val height: Int,
    val pixels: IntArray,
    val profile: Profile,
    private val transparent: Int?,
) {
    init {
        require(width in 1..256 && height in 1..256) { "A raster layer is 1 to 256 on each side" }
        require(pixels.size == width * height) { "A $width by $height layer has ${width * height} pixels" }
    }

    private val refs: Set<Int>? = profile.indices?.toSet()

    init {
        require(pixels.all(::isEntry) && (transparent == null || isEntry(transparent))) {
            "Every color must be an entry of $profile"
        }
    }

    private fun isEntry(entry: Int): Boolean = refs?.contains(entry) ?: (entry in 0 until profile.size)

    /** The flag bits, which travel in the document and not in the body. */
    fun flags(scan: RasterScan, implicitWhite: Boolean): Int =
        (if (transparent != null) 8 else 0) or (if (implicitWhite) 4 else 0) or scan.ordinal

    /** The start of a body: the size, the container and the transparent color. */
    fun preamble(container: RasterContainer, context: Int): RasterBitWriter {
        val w = RasterBitWriter()
        dimensions(w)
        w.bits(container.ordinal shl 5 or context, 8)
        if (transparent != null) RasterPalette(profile, quick = false).color(w, transparent)
        return w
    }

    private fun dimensions(w: RasterBitWriter) {
        when {
            width == height && width <= 64 -> {
                w.bits(0, 2)
                w.bits(width - 1, 6)
            }

            width <= 32 && height <= 32 -> {
                w.bits(1, 2)
                w.bits(width - 1, 5)
                w.bits(height - 1, 5)
            }

            width <= 64 && height <= 64 -> {
                w.bits(2, 2)
                w.bits(width - 1, 6)
                w.bits(height - 1, 6)
            }

            else -> {
                w.bits(3, 2)
                w.bit(width != height)
                w.bits(width - 1, 8)
                if (width != height) w.bits(height - 1, 8)
            }
        }
    }

    /** The background a body assumes: the transparent color, else white. */
    val preferredBackground: Int = transparent ?: profile.whiteEntry
}

/** The algorithms of level Normal, in the order that breaks a tie between equal lengths. */
internal val NORMAL_ALGORITHMS =
    listOf(
        RasterAlgorithm.RawGlobal,
        RasterAlgorithm.RawLocal,
        RasterAlgorithm.CompactRle,
        RasterAlgorithm.VarUintRle,
        RasterAlgorithm.LzPixels,
        RasterAlgorithm.Quadtree,
        RasterAlgorithm.Bitplanes,
        RasterAlgorithm.AdaptiveBitplanes,
        RasterAlgorithm.CompactRowDelta,
        RasterAlgorithm.RowDelta,
        RasterAlgorithm.RowRepeat,
        RasterAlgorithm.CompactSparse,
        RasterAlgorithm.VarUintSparse,
        RasterAlgorithm.BiColorMask,
    )

/** Top-level blocks that are the same whatever the background. */
private val PLAIN_ALGORITHMS =
    listOf(
        RasterAlgorithm.RawGlobal,
        RasterAlgorithm.RawLocal,
        RasterAlgorithm.CompactRle,
        RasterAlgorithm.VarUintRle,
        RasterAlgorithm.LzPixels,
        RasterAlgorithm.Quadtree,
        RasterAlgorithm.RowRepeat,
    )

/** Top-level blocks tried once for each background candidate. */
private val BACKGROUND_ALGORITHMS =
    listOf(
        RasterAlgorithm.Bitplanes,
        RasterAlgorithm.AdaptiveBitplanes,
        RasterAlgorithm.RowDelta,
        RasterAlgorithm.CompactRowDelta,
        RasterAlgorithm.CompactSparse,
        RasterAlgorithm.VarUintSparse,
        RasterAlgorithm.BiColorMask,
    )

/** What the quick search leaves out: every color written in full, and everything that reads the background. */
private val NOT_QUICK =
    setOf(
        RasterAlgorithm.RawGlobal,
        RasterAlgorithm.CompactSparse,
        RasterAlgorithm.VarUintSparse,
        RasterAlgorithm.BiColorMask,
    )

private val NORMAL_SCANS = listOf(RasterScan.Rows, RasterScan.Columns, RasterScan.SerpentineRows)

private const val MAX_BACKGROUNDS = 4
private const val MAX_SOLID_RECTS = 64
private const val SOLID_RECT_RANK = 6
private const val SOLID_RANK = 5
private const val REGIONS_RANK = 8

/**
 * One block over the whole layer, or null when [algorithm] in [scan] cannot store it. This is one candidate of
 * [encodeRaster], on its own so that tests reach the forms a search rarely picks.
 */
internal fun encodeRasterBlock(
    layer: RasterLayer,
    algorithm: RasterAlgorithm,
    scan: RasterScan,
    background: Int,
    quick: Boolean,
): RasterBody? {
    val blocks = RasterBlockWriter(layer.profile, RasterPalette(layer.profile, quick))
    val w = blockStream(layer, blocks, algorithm, scan, background) ?: return null
    val implicit = algorithm.readsBackground && background == layer.profile.whiteEntry
    return RasterBody(layer.flags(scan, implicit), w.toByteArray())
}

private fun blockStream(
    layer: RasterLayer,
    blocks: RasterBlockWriter,
    algorithm: RasterAlgorithm,
    scan: RasterScan,
    background: Int,
    scanned: (RasterScan) -> IntArray = { it.apply(layer.pixels, layer.width, layer.height) },
): RasterBitWriter? {
    if (!algorithm.supports(scan)) return null
    val container = if (algorithm.scanIndependent) RasterContainer.CompactBlock else RasterContainer.Block
    val w = layer.preamble(container, algorithm.ordinal)
    val pixels = scanned(scan)
    val line = scan.lineLength(layer.width, layer.height)
    val written = blocks.write(w, algorithm, pixels, line, background, inheritedBackground = false)
    return w.takeIf { written }
}

private class RasterSearch(
    private val layer: RasterLayer,
    private val quick: Boolean,
    private val isCancelled: () -> Boolean,
) {
    private val white = layer.profile.whiteEntry
    private val palette = RasterPalette(layer.profile, quick)
    private val blocks = RasterBlockWriter(layer.profile, palette)
    private var best: RasterBitWriter? = null
    private var bestFlags = 0
    private var bestRank = 0
    private val scanned = arrayOfNulls<IntArray>(RasterScan.entries.size)

    private fun scanned(scan: RasterScan): IntArray = scanned[scan.ordinal]
        ?: scan.apply(layer.pixels, layer.width, layer.height).also { scanned[scan.ordinal] = it }

    private fun stopped(): Boolean = best != null && isCancelled()

    /** Keeps the shortest; of equal lengths the lower rank, and of equal ranks the first. */
    private fun offer(w: RasterBitWriter, flags: Int, rank: Int) {
        val current = best
        val length = (w.bitLength + 7) / 8
        val currentLength = if (current == null) Int.MAX_VALUE else (current.bitLength + 7) / 8
        if (length < currentLength || (length == currentLength && rank < bestRank)) {
            best = w
            bestFlags = flags
            bestRank = rank
        }
    }

    fun run(): RasterBody {
        val backgrounds = backgrounds()
        if (!quick) {
            solid()
            for (background in backgrounds) {
                solidRects(background)
                RasterRegionSearch(layer, background, blocks, palette, isCancelled).search {
                    offer(it, layer.flags(RasterScan.Rows, background == white), REGIONS_RANK)
                }
                bounds(background)
            }
        }
        for (scan in if (quick) RasterScan.entries else NORMAL_SCANS) {
            for (algorithm in PLAIN_ALGORITHMS) block(algorithm, scan, layer.preferredBackground)
            for (background in backgrounds) {
                for (algorithm in BACKGROUND_ALGORITHMS) block(algorithm, scan, background)
            }
        }
        val w = checkNotNull(best) { "No raster candidate" }
        return RasterBody(bestFlags, w.toByteArray())
    }

    /** The preferred background, then, unless [quick], the most common colors. */
    private fun backgrounds(): List<Int> {
        val preferred = listOf(layer.preferredBackground)
        if (quick) return preferred
        return (preferred + frequencyPalette(layer.pixels).asList()).distinct().take(MAX_BACKGROUNDS)
    }

    private fun block(algorithm: RasterAlgorithm, scan: RasterScan, background: Int) {
        if (stopped() || (quick && algorithm in NOT_QUICK)) return
        val w = blockStream(layer, blocks, algorithm, scan, background, ::scanned) ?: return
        offer(w, layer.flags(scan, algorithm.readsBackground && background == white), algorithm.rank)
    }

    private fun solid() {
        val color = layer.pixels[0]
        if (layer.pixels.any { it != color }) return
        val implicit = color == white
        val ref = if (implicit) 0 else palette.ref(color)
        val w = layer.preamble(RasterContainer.SolidBackground, ref and 31)
        if (!implicit && layer.profile.colorBits > 5) w.bits(ref shr 5, layer.profile.colorBits - 5)
        offer(w, layer.flags(RasterScan.Rows, implicit), SOLID_RANK)
    }

    private fun solidRects(background: Int) {
        for (vertical in listOf(false, true)) {
            val rects = if (stopped()) emptyList() else mergedRuns(background, vertical)
            if (rects.size in 1..MAX_SOLID_RECTS) offerRects(background, rects)
        }
    }

    private fun offerRects(background: Int, rects: List<Pair<RasterRect, Int>>) {
        val implicit = background == white
        val w = layer.preamble(RasterContainer.SolidRects, (rects.size - 1) and 31)
        if (!implicit) palette.color(w, background)
        val colors = frequencyPalette(IntArray(rects.size) { rects[it].second })
        palette.write(w, colors)
        w.bits((rects.size - 1) shr 5, 1)
        for ((rect, color) in rects) {
            w.rect(rect, layer.width, layer.height, compact = true)
            w.bits(colors.indexOf(color), localBits(colors.size))
        }
        offer(w, layer.flags(RasterScan.Rows, implicit), SOLID_RECT_RANK)
    }

    /**
     * Each run of one color along a row (a column when [vertical]) as a rectangle, joined to the run of the
     * same place and length on the line before.
     */
    private fun mergedRuns(background: Int, vertical: Boolean): List<Pair<RasterRect, Int>> {
        val merged = mutableListOf<Pair<RasterRect, Int>>()
        val latest = HashMap<Triple<Int, Int, Int>, Int>()
        val lines = if (vertical) layer.width else layer.height
        val length = if (vertical) layer.height else layer.width
        for (line in 0 until lines) {
            fun at(i: Int) = layer.pixels[if (vertical) i * layer.width + line else line * layer.width + i]
            var i = 0
            while (i < length) {
                val color = at(i)
                val start = i++
                if (color == background) continue
                while (i < length && at(i) == color) i++
                val key = Triple(start, i - start, color)
                val index = latest[key]
                val previous = index?.let { merged[it].first }
                if (previous != null && vertical && previous.x + previous.width == line) {
                    merged[index] = RasterRect(previous.x, previous.y, previous.width + 1, previous.height) to color
                } else if (previous != null && !vertical && previous.y + previous.height == line) {
                    merged[index] = RasterRect(previous.x, previous.y, previous.width, previous.height + 1) to color
                } else {
                    latest[key] = merged.size
                    val rect =
                        if (vertical) {
                            RasterRect(line, start, 1, i - start)
                        } else {
                            RasterRect(start, line, i - start, 1)
                        }
                    merged += rect to color
                }
            }
        }
        return merged
    }

    /** Blocks over the rectangle that holds everything but [background]. */
    private fun bounds(background: Int) {
        val whole = RasterRect(0, 0, layer.width, layer.height)
        val at = layer.tightBounds(background, whole) ?: return
        if (at.width == layer.width && at.height == layer.height) return
        val cut = at.cut(layer.pixels, layer.width)
        for (scan in NORMAL_SCANS) {
            val pixels = scan.apply(cut, at.width, at.height)
            val line = scan.lineLength(at.width, at.height)
            for (algorithm in NORMAL_ALGORITHMS) {
                if (stopped()) return
                if (algorithm == RasterAlgorithm.Quadtree && scan != RasterScan.Rows) continue
                val body = RasterBitWriter()
                if (blocks.write(body, algorithm, pixels, line, background, inheritedBackground = true)) {
                    offerBounds(background, at, scan, algorithm, body)
                }
            }
        }
    }

    private fun offerBounds(
        background: Int,
        at: RasterRect,
        scan: RasterScan,
        algorithm: RasterAlgorithm,
        body: RasterBitWriter,
    ) {
        val implicit = background == white
        for (compact in listOf(false, true)) {
            if (compact && !algorithm.supports(scan)) continue
            val container = if (compact) RasterContainer.CompactBoundsBlock else RasterContainer.BoundsBlock
            val w = layer.preamble(container, algorithm.ordinal)
            if (!implicit) palette.color(w, background)
            w.rect(at, layer.width, layer.height, compact)
            w.append(body)
            offer(w, layer.flags(scan, implicit), algorithm.rank)
        }
    }
}

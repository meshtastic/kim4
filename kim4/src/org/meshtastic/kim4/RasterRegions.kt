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

private const val MAX_REGIONS = 12
private const val MAX_BEAM_PIXELS = 4096
private const val BEAM_WIDTH = 3
private const val BEAM_DEPTH = 2
private const val BEAM_NEIGHBORS_OF_A_KIND = 4
private const val MAX_SPARSE_LINE = 2

/** The scans a region may use. */
private val REGION_SCANS = listOf(RasterScan.Rows, RasterScan.Columns, RasterScan.SerpentineRows)

internal data class RasterRect(val x: Int, val y: Int, val width: Int, val height: Int) {
    val area: Int
        get() = width * height

    fun overlaps(other: RasterRect): Boolean =
        x < other.x + other.width && x + width > other.x && y < other.y + other.height && y + height > other.y

    fun union(other: RasterRect): RasterRect {
        val left = minOf(x, other.x)
        val top = minOf(y, other.y)
        val right = maxOf(x + width, other.x + other.width)
        val bottom = maxOf(y + height, other.y + other.height)
        return RasterRect(left, top, right - left, bottom - top)
    }

    fun cut(source: IntArray, stride: Int): IntArray {
        val result = IntArray(area)
        for (row in 0 until height) {
            val from = (y + row) * stride + x
            source.copyInto(result, row * width, from, from + width)
        }
        return result
    }
}

/** A rectangle of a [imageWidth] by [imageHeight] image, in 8 bits a field or in as few as can hold it. */
internal fun RasterBitWriter.rect(rect: RasterRect, imageWidth: Int, imageHeight: Int, compact: Boolean) {
    bits(rect.x, if (compact) bitLength(imageWidth - 1) else 8)
    bits(rect.y, if (compact) bitLength(imageHeight - 1) else 8)
    bits(rect.width - 1, if (compact) bitLength(imageWidth - rect.x - 1) else 8)
    bits(rect.height - 1, if (compact) bitLength(imageHeight - rect.y - 1) else 8)
}

/** The smallest rectangle inside [area] that holds every pixel other than [background], or null. */
internal fun RasterLayer.tightBounds(background: Int, area: RasterRect): RasterRect? {
    var left = Int.MAX_VALUE
    var top = Int.MAX_VALUE
    var right = -1
    var bottom = -1
    for (y in area.y until area.y + area.height) {
        for (x in area.x until area.x + area.width) {
            if (pixels[y * width + x] == background) continue
            left = minOf(left, x)
            top = minOf(top, y)
            right = maxOf(right, x)
            bottom = maxOf(bottom, y)
        }
    }
    return if (right < 0) null else RasterRect(left, top, right - left + 1, bottom - top + 1)
}

/** Ways to cover the pixels of a layer that are not [background] with rectangles. */
private class RasterCovers(private val layer: RasterLayer, private val background: Int) {
    private val width = layer.width
    private val height = layer.height

    private fun isSet(x: Int, y: Int): Boolean = layer.pixels[y * width + x] != background

    /** The bounds of each 8-connected component. */
    fun components(): List<RasterRect> {
        val visited = BooleanArray(width * height)
        val result = mutableListOf<RasterRect>()
        val queue = IntArray(width * height)
        for (start in visited.indices) {
            if (visited[start] || layer.pixels[start] == background) continue
            visited[start] = true
            queue[0] = start
            var pending = 1
            var left = width
            var top = height
            var right = -1
            var bottom = -1
            while (pending > 0) {
                val index = queue[--pending]
                val x = index % width
                val y = index / width
                left = minOf(left, x)
                top = minOf(top, y)
                right = maxOf(right, x)
                bottom = maxOf(bottom, y)
                for (ny in maxOf(y - 1, 0)..minOf(y + 1, height - 1)) {
                    for (nx in maxOf(x - 1, 0)..minOf(x + 1, width - 1)) {
                        val next = ny * width + nx
                        if (visited[next] || layer.pixels[next] == background) continue
                        visited[next] = true
                        queue[pending++] = next
                    }
                }
            }
            result += RasterRect(left, top, right - left + 1, bottom - top + 1)
        }
        return result
    }

    /** Lines [from] until [until] of [area]: its columns when [columns], else its rows. */
    private fun slice(area: RasterRect, columns: Boolean, from: Int, until: Int): RasterRect? {
        if (until <= from) return null
        val part =
            if (columns) {
                RasterRect(area.x + from, area.y, until - from, area.height)
            } else {
                RasterRect(area.x, area.y + from, area.width, until - from)
            }
        return layer.tightBounds(background, part)
    }

    private fun count(area: RasterRect, columns: Boolean, line: Int): Int = if (columns) {
        (area.y until area.y + area.height).count { isSet(area.x + line, it) }
    } else {
        (area.x until area.x + area.width).count { isSet(it, area.y + line) }
    }

    /** The cut along lines holding at most [most] set pixels that saves the most area, rows before columns. */
    private fun bestCut(area: RasterRect, most: Int): List<RasterRect>? {
        var best: List<RasterRect>? = null
        var bestSaved = 0
        for (columns in listOf(false, true)) {
            val length = if (columns) area.width else area.height
            var line = 0
            while (line < length) {
                var end = line + 1
                if (count(area, columns, line) <= most) {
                    // An empty line is dropped one at a time; a stretch of sparse lines becomes a part of its own.
                    if (most > 0) while (end < length && count(area, columns, end) <= most) end++
                    val parts =
                        listOfNotNull(
                            slice(area, columns, 0, line),
                            if (most > 0) slice(area, columns, line, end) else null,
                            slice(area, columns, end, length),
                        )
                    val saved = area.area - parts.sumOf { it.area }
                    if (parts.size >= 2 && saved > bestSaved) {
                        best = parts
                        bestSaved = saved
                    }
                }
                line = end
            }
        }
        return best
    }

    /** [regions] cut again and again, or an empty list when that changes nothing or passes the limit. */
    fun split(regions: List<RasterRect>, most: Int): List<RasterRect> {
        val result = mutableListOf<RasterRect>()
        fun cut(area: RasterRect) {
            val parts = bestCut(area, most)
            if (parts == null) {
                result += area
                return
            }
            for (part in parts) {
                cut(part)
                if (result.size > MAX_REGIONS) return
            }
        }
        for (region in regions) {
            cut(region)
            if (result.size > MAX_REGIONS) return emptyList()
        }
        return if (result == regions) emptyList() else result
    }

    /** Takes the largest rectangle of set pixels at the first uncovered one, until none is left. */
    fun greedy(): List<RasterRect> {
        // The second prefers the widest of equal areas, every other the tallest.
        val strategies =
            listOf(
                Triple(1, 1, false),
                Triple(1, 1, true),
                Triple(-1, 1, false),
                Triple(1, -1, false),
                Triple(-1, -1, false),
            )
        for ((dx, dy, widest) in strategies) {
            val regions = greedy(dx, dy, widest)
            if (regions.isNotEmpty()) return regions
        }
        return emptyList()
    }

    private fun greedy(dx: Int, dy: Int, widest: Boolean): List<RasterRect> {
        val covered = BooleanArray(width * height)
        val regions = mutableListOf<RasterRect>()
        fun free(x: Int, y: Int) = !covered[y * width + x] && isSet(x, y)

        fun run(x: Int, y: Int): Int {
            var length = 0
            var at = x
            while (at in 0 until width && free(at, y)) {
                length++
                at += dx
            }
            return length
        }
        for (row in 0 until height) {
            val y = if (dy > 0) row else height - 1 - row
            for (column in 0 until width) {
                val x = if (dx > 0) column else width - 1 - column
                if (!free(x, y)) continue
                var bestWidth = 1
                var bestHeight = 1
                var across = run(x, y)
                var tall = 1
                var at = y
                while (at in 0 until height) {
                    val here = run(x, at)
                    if (here == 0) break
                    across = minOf(across, here)
                    val more = across * tall - bestWidth * bestHeight
                    if (more > 0 || (more == 0 && if (widest) across > bestWidth else tall > bestHeight)) {
                        bestWidth = across
                        bestHeight = tall
                    }
                    tall++
                    at += dy
                }
                val rect =
                    RasterRect(
                        if (dx > 0) x else x - bestWidth + 1,
                        if (dy > 0) y else y - bestHeight + 1,
                        bestWidth,
                        bestHeight,
                    )
                regions += rect
                if (regions.size > MAX_REGIONS) return emptyList()
                for (cy in rect.y until rect.y + rect.height) {
                    covered.fill(true, cy * width + rect.x, cy * width + rect.x + rect.width)
                }
            }
        }
        return regions
    }

    /** Layouts one step from [regions]: the four cheapest merges, then the four splits that save the most. */
    fun neighbors(regions: List<RasterRect>): List<List<RasterRect>> {
        val merges = mutableListOf<Pair<List<RasterRect>, Int>>()
        for (left in regions.indices) {
            for (right in left + 1 until regions.size) {
                val merged = regions[left].union(regions[right])
                val layout = regions.filterIndexed { i, _ -> i != left && i != right } + merged
                if (disjoint(layout)) {
                    merges += sortedRegions(layout) to merged.area - regions[left].area - regions[right].area
                }
            }
        }
        val splits = mutableListOf<Pair<List<RasterRect>, Int>>()
        if (regions.size < MAX_REGIONS) {
            for ((index, region) in regions.withIndex()) {
                for (columns in listOf(true, false)) {
                    val length = if (columns) region.width else region.height
                    for (at in 1 until length) {
                        val parts =
                            listOfNotNull(slice(region, columns, 0, at), slice(region, columns, at, length))
                        val saved = region.area - parts.sumOf { it.area }
                        if (parts.size == 2 && saved > 0) {
                            val layout = regions.filterIndexed { i, _ -> i != index } + parts
                            if (disjoint(layout)) splits += sortedRegions(layout) to -saved
                        }
                    }
                }
            }
        }
        // Equal costs are common and only a few are kept, so the reference's unstable sort decides which.
        val byCost = Comparator<Pair<List<RasterRect>, Int>> { a, b -> a.second.compareTo(b.second) }
        dartSort(merges, byCost)
        dartSort(splits, byCost)
        return (merges.take(BEAM_NEIGHBORS_OF_A_KIND) + splits.take(BEAM_NEIGHBORS_OF_A_KIND))
            .map { it.first }
            .distinct()
    }
}

private fun sortedRegions(regions: List<RasterRect>): List<RasterRect> =
    regions.sortedWith(compareBy({ it.y }, { it.x }, { it.height }, { it.width }))

private fun disjoint(regions: List<RasterRect>): Boolean =
    regions.indices.all { i -> (i + 1 until regions.size).none { regions[i].overlaps(regions[it]) } }

/** How one region is stored: [bits] counts its body only. */
private class RegionBlock(val algorithm: RasterAlgorithm, val scan: RasterScan, val bits: Int) {
    val headerBits: Int = if (algorithm.scanIndependent) 5 else 7
}

/** The blocks of a layout under one choice of header and palette. */
private class RegionPlan(val blocks: List<RegionBlock>, val palette: IntArray?, val bits: Int)

/** Which of the optional parts of a compact region stream are used. */
private class RegionOptions(val common: Boolean, val delta: Boolean, val shared: Boolean)

/** In the order that breaks a tie between equal lengths. */
private val REGION_OPTIONS =
    listOf(false, true).flatMap { common ->
        listOf(false, true).flatMap { shared ->
            listOf(false, true).map { delta -> RegionOptions(common, delta, shared) }
        }
    }

private data class BlockKey(
    val rect: RasterRect,
    val algorithm: RasterAlgorithm,
    val scan: RasterScan,
    val palette: List<Int>?,
)

/** The region streams of [layer] over one [background]. */
internal class RasterRegionSearch(
    private val layer: RasterLayer,
    private val background: Int,
    private val blocks: RasterBlockWriter,
    private val palette: RasterPalette,
    private val isCancelled: () -> Boolean,
) {
    private val white = background == layer.profile.whiteEntry
    private val covers = RasterCovers(layer, background)
    private val sizes = HashMap<BlockKey, Int>()
    private val scans = HashMap<RasterRect, Array<IntArray>>()

    /** Calls [offer] with the shortest stream of each layout worth trying. */
    fun search(offer: (RasterBitWriter) -> Unit) {
        for (layout in layouts()) {
            if (isCancelled()) return
            if (layout.regions.size >= 2) layout.best()?.let(offer)
        }
    }

    private fun layouts(): List<Layout> {
        val components = covers.components()
        if (components.isEmpty()) return emptyList()
        val seen = mutableSetOf<List<RasterRect>>()
        val result = mutableListOf<Layout>()
        val found =
            listOf(components, covers.split(components, 0), covers.split(components, MAX_SPARSE_LINE), covers.greedy())
        for (regions in found) {
            val sorted = sortedRegions(regions)
            if (sorted.size in 1..MAX_REGIONS && disjoint(sorted) && seen.add(sorted)) result += Layout(sorted)
        }
        if (result.isNotEmpty() && layer.pixels.size <= MAX_BEAM_PIXELS) {
            for (layout in beam(result)) if (seen.add(layout.regions)) result += layout
        }
        return result
    }

    /** Merges and splits of [initial] that a shared palette makes shorter than all of them. */
    private fun beam(initial: List<Layout>): List<Layout> {
        val byCost = Comparator<Pair<Layout, Int>> { a, b -> a.second.compareTo(b.second) }
        val seen = initial.mapTo(mutableSetOf()) { it.regions }
        val states = initial.mapNotNull { layout -> layout.sharedBytes()?.let { layout to it } }.toMutableList()
        if (states.isEmpty()) return emptyList()
        dartSort(states, byCost)
        val bestExisting = states[0].second
        var beam: List<Pair<Layout, Int>> = states.take(BEAM_WIDTH)
        val improved = mutableListOf<Pair<Layout, Int>>()
        repeat(BEAM_DEPTH) {
            val next = mutableListOf<Pair<Layout, Int>>()
            for ((state, _) in beam) {
                for (regions in covers.neighbors(state.regions)) {
                    val layout = if (isCancelled() || !seen.add(regions)) null else Layout(regions)
                    val bytes = layout?.sharedBytes()
                    if (layout != null && bytes != null) {
                        next += layout to bytes
                        if (bytes < bestExisting) improved += layout to bytes
                    }
                }
            }
            if (next.isNotEmpty()) {
                dartSort(next, byCost)
                beam = next.take(BEAM_WIDTH)
            }
        }
        dartSort(improved, byCost)
        return improved.take(BEAM_WIDTH).map { it.first }
    }

    private fun pixels(rect: RasterRect, scan: RasterScan): IntArray {
        val orders =
            scans.getOrPut(rect) {
                val cut = rect.cut(layer.pixels, layer.width)
                Array(REGION_SCANS.size) { REGION_SCANS[it].apply(cut, rect.width, rect.height) }
            }
        return orders[REGION_SCANS.indexOf(scan)]
    }

    private fun writeBody(
        w: RasterBitWriter,
        rect: RasterRect,
        algorithm: RasterAlgorithm,
        scan: RasterScan,
        shared: IntArray?,
    ): Boolean {
        val values = pixels(rect, scan)
        val line = scan.lineLength(rect.width, rect.height)
        return if (shared == null) {
            blocks.write(w, algorithm, values, line, background, inheritedBackground = true)
        } else {
            blocks.writeShared(w, algorithm, values, line, background, shared)
        }
    }

    private fun block(rect: RasterRect, algorithm: RasterAlgorithm, scan: RasterScan, shared: IntArray?): RegionBlock? {
        val bits =
            sizes.getOrPut(BlockKey(rect, algorithm, scan, shared?.asList())) {
                val w = RasterBitWriter()
                if (writeBody(w, rect, algorithm, scan, shared)) w.bitLength else 0
            }
        return if (bits == 0) null else RegionBlock(algorithm, scan, bits)
    }

    private fun forEachForm(action: (RasterAlgorithm, RasterScan) -> Unit) {
        for (scan in REGION_SCANS) {
            for (algorithm in NORMAL_ALGORITHMS) {
                if (algorithm != RasterAlgorithm.RawGlobal && algorithm.supports(scan)) action(algorithm, scan)
            }
        }
    }

    private fun paletteBits(colors: IntArray): Int = RasterBitWriter().also { palette.write(it, colors) }.bitLength

    /** One rectangle cover, with the plans its stream variants choose from. */
    private inner class Layout(val regions: List<RasterRect>) {
        private val allPixels by lazy {
            val cuts = regions.map { it.cut(layer.pixels, layer.width) }
            IntArray(cuts.sumOf { it.size }).also { all ->
                var at = 0
                for (cut in cuts) {
                    cut.copyInto(all, at)
                    at += cut.size
                }
            }
        }
        private val anyOrder by lazy { palette.variants(allPixels, orderSensitive = false, first = background) }
        private val ordered by lazy { palette.variants(allPixels, orderSensitive = true, first = background) }

        private val individual by lazy { individual(null) }
        private val common by lazy { common(shared = false) }
        private val sharedIndividual by lazy {
            var best: RegionPlan? = null
            for (colors in ordered) {
                val plan = individual(colors) ?: continue
                if (best == null || plan.bits < best.bits) best = plan
            }
            best
        }
        private val sharedCommon by lazy { if (regions.size < 3) null else common(shared = true) }

        /** Each region in the form that suits it; [RegionPlan.bits] includes the headers and the palette. */
        private fun individual(shared: IntArray?): RegionPlan? {
            var total = if (shared == null) 0 else paletteBits(shared)
            val chosen = mutableListOf<RegionBlock>()
            for (rect in regions) {
                var best: RegionBlock? = null
                forEachForm { algorithm, scan ->
                    val block = block(rect, algorithm, scan, shared) ?: return@forEachForm
                    val current = best
                    if (current == null || shorter(block.headerBits + block.bits, algorithm, current)) best = block
                }
                val block = best ?: return null
                chosen += block
                total += block.headerBits + block.bits
            }
            return RegionPlan(chosen, shared, total)
        }

        private fun shorter(bits: Int, algorithm: RasterAlgorithm, than: RegionBlock): Boolean {
            val other = than.headerBits + than.bits
            return bits < other || (bits == other && algorithm.rank < than.algorithm.rank)
        }

        /** Every region in one form, named once. */
        private fun common(shared: Boolean): RegionPlan? {
            var best: RegionPlan? = null
            forEachForm { algorithm, scan ->
                val palettes =
                    when {
                        !shared -> listOf(null)
                        algorithm.orderSensitive -> ordered
                        else -> anyOrder
                    }
                for (colors in palettes) {
                    val chosen = regions.mapNotNull { block(it, algorithm, scan, colors) }
                    if (chosen.size < regions.size) continue
                    var total = chosen[0].headerBits + chosen.sumOf { it.bits }
                    if (colors != null) total += paletteBits(colors)
                    val current = best
                    val better =
                        current == null ||
                            total < current.bits ||
                            (total == current.bits && algorithm.rank < current.blocks[0].algorithm.rank)
                    if (better) best = RegionPlan(chosen, colors, total)
                }
            }
            return best
        }

        private fun plan(options: RegionOptions): RegionPlan? = when {
            options.shared -> if (options.common) sharedCommon else sharedIndividual
            else -> if (options.common) common else individual
        }

        /** The stream, with [body] writing what follows each region's header. */
        private fun stream(
            compact: Boolean,
            options: RegionOptions,
            plan: RegionPlan,
            body: (RasterBitWriter, RasterRect, RegionBlock) -> Unit,
        ): RasterBitWriter {
            val container = if (compact) RasterContainer.CompactRegions else RasterContainer.Regions
            val w = layer.preamble(container, regions.size - 1)
            if (!white) palette.color(w, background)
            if (compact) {
                w.bit(options.common)
                w.bit(options.delta)
                w.bit(options.shared)
                if (options.common) form(w, plan.blocks[0])
                plan.palette?.let { palette.write(w, it) }
            }
            var previous: RasterRect? = null
            for ((i, rect) in regions.withIndex()) {
                val last = previous
                if (options.delta && last != null) {
                    w.signed(rect.x - last.x)
                    w.signed(rect.y - last.y)
                    w.signed(rect.width - last.width)
                    w.signed(rect.height - last.height)
                } else {
                    w.rect(rect, layer.width, layer.height, compact)
                }
                previous = rect
                if (!options.common) form(w, plan.blocks[i])
                body(w, rect, plan.blocks[i])
            }
            return w
        }

        private fun form(w: RasterBitWriter, block: RegionBlock) {
            w.bits(block.algorithm.ordinal, 5)
            if (!block.algorithm.scanIndependent) w.bits(block.scan.ordinal, 2)
        }

        private fun bytes(compact: Boolean, options: RegionOptions, plan: RegionPlan): Int =
            (stream(compact, options, plan) { w, _, block -> w.zeros(block.bits) }.bitLength + 7) / 8

        /** The length of the shortest stream with a shared palette, which ranks layouts in the beam. */
        fun sharedBytes(): Int? = REGION_OPTIONS.filter { it.shared }
            .mapNotNull { options -> plan(options)?.let { bytes(true, options, it) } }
            .minOrNull()

        fun best(): RasterBitWriter? {
            var options = REGION_OPTIONS[0]
            var compact = false
            var fewest = individual?.let { bytes(false, options, it) } ?: Int.MAX_VALUE
            for (candidate in REGION_OPTIONS) {
                val length = bytes(true, candidate, plan(candidate) ?: continue)
                if (length < fewest) {
                    fewest = length
                    options = candidate
                    compact = true
                }
            }
            val plan = plan(options) ?: return null
            return stream(compact, options, plan) { w, rect, block ->
                check(writeBody(w, rect, block.algorithm, block.scan, plan.palette))
            }
        }
    }
}

/** Dart's `List.sort`, which leaves equal elements in an order of its own past 33 of them. */
private fun <T> dartSort(list: MutableList<T>, order: Comparator<T>, left: Int = 0, right: Int = list.size - 1) {
    if (right - left <= 32) {
        for (i in left + 1..right) {
            val element = list[i]
            var j = i
            while (j > left && order.compare(list[j - 1], element) > 0) {
                list[j] = list[j - 1]
                j--
            }
            list[j] = element
        }
    } else {
        dualPivotSort(list, order, left, right)
    }
}

private fun <T> dualPivotSort(a: MutableList<T>, order: Comparator<T>, left: Int, right: Int) {
    fun compare(x: T, y: T) = order.compare(x, y)
    val sixth = (right - left + 1) / 6
    val index1 = left + sixth
    val index5 = right - sixth
    val index3 = (left + right) / 2
    val index2 = index3 - sixth
    val index4 = index3 + sixth

    val five = mutableListOf(a[index1], a[index2], a[index3], a[index4], a[index5])
    fun exchange(i: Int, j: Int) {
        if (compare(five[i], five[j]) > 0) five[i] = five.set(j, five[i])
    }
    for ((i, j) in listOf(0 to 1, 3 to 4, 0 to 2, 1 to 2, 0 to 3, 2 to 3, 1 to 4, 1 to 2, 3 to 4)) exchange(i, j)
    val pivot1 = five[1]
    val pivot2 = five[3]
    a[index1] = five[0]
    a[index3] = five[2]
    a[index5] = five[4]
    a[index2] = a[left]
    a[index4] = a[right]

    var less = left + 1
    var great = right - 1
    val equalPivots = compare(pivot1, pivot2) == 0
    var k = less
    if (equalPivots) {
        while (k <= great) {
            val element = a[k]
            var side = compare(element, pivot1)
            if (side < 0) {
                if (k != less) {
                    a[k] = a[less]
                    a[less] = element
                }
                less++
            } else if (side > 0) {
                while (compare(a[great], pivot1) > 0) great--
                side = compare(a[great], pivot1)
                if (side < 0) {
                    a[k] = a[less]
                    a[less++] = a[great]
                } else {
                    a[k] = a[great]
                }
                a[great--] = element
            }
            k++
        }
    } else {
        while (k <= great) {
            val element = a[k]
            if (compare(element, pivot1) < 0) {
                if (k != less) {
                    a[k] = a[less]
                    a[less] = element
                }
                less++
            } else if (compare(element, pivot2) > 0) {
                while (great >= k && compare(a[great], pivot2) > 0) great--
                if (great >= k) {
                    if (compare(a[great], pivot1) < 0) {
                        a[k] = a[less]
                        a[less++] = a[great]
                    } else {
                        a[k] = a[great]
                    }
                    a[great--] = element
                }
            }
            k++
        }
    }

    a[left] = a[less - 1]
    a[less - 1] = pivot1
    a[right] = a[great + 1]
    a[great + 1] = pivot2
    dartSort(a, order, left, less - 2)
    dartSort(a, order, great + 2, right)
    if (equalPivots) return

    if (less < index1 && great > index5) {
        while (compare(a[less], pivot1) == 0) less++
        while (compare(a[great], pivot2) == 0) great--
        k = less
        while (k <= great) {
            val element = a[k]
            if (compare(element, pivot1) == 0) {
                if (k != less) {
                    a[k] = a[less]
                    a[less] = element
                }
                less++
            } else if (compare(element, pivot2) == 0) {
                while (great >= k && compare(a[great], pivot2) == 0) great--
                if (great >= k) {
                    if (compare(a[great], pivot1) < 0) {
                        a[k] = a[less]
                        a[less++] = a[great]
                    } else {
                        a[k] = a[great]
                    }
                    a[great--] = element
                }
            }
            k++
        }
    }
    dartSort(a, order, less, great)
}

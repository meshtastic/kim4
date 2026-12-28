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

import kotlin.concurrent.Volatile
import kotlin.math.abs

private const val MIN_SIDE = 12
private const val MAX_PHOTO_CELLS = 96

/** Flat art shown nearly as it is in [FLAT_COLORS] colors at [FLAT_SIDE] cells leaves little to search for. */
private const val FLAT_COLORS = 4
private const val FLAT_SIDE = 80

/** How many sizes past its own the thorough search of a pick of flat art tries. */
private const val FLAT_WALK = 2
private val FLAT_LAMBDAS = listOf(0.0, 0.006)
private const val DETECT_SIDE = 64
private const val REFERENCE_SIDE = 256
private const val PHOTO_EPSILON = 0.75
private const val FIRST_LAMBDA = 0.006
private const val MAX_COLORS = 16
private const val TINY = 1e-9
private val FIRST_COLORS = listOf(4, 8)
private val LAMBDAS = listOf(0.0, 0.002, 0.006, 0.015, 0.03)
private val AUTO_COLORS = listOf(2, 3, 4, 5, 6, 8, 12, 16)
private val PHOTO_COLORS = listOf(4, 5, 6, 8, 12, 16)
private val GRAY_COLORS = listOf(2, 3, 4, 6, 8, 12, 16)

/** The last color count of each band an alternative is picked from. */
private val BANDS = listOf(2, 4, 8, MAX_COLORS)

/** A drawing's attempts, finest first: cells along the long side, and how far a thinned stroke may stray. */
private val LADDER =
    listOf(96 to 0.5, 96 to 1.0, 64 to 0.5, 64 to 1.0, 64 to 1.5, 48 to 1.0, 48 to 1.5, 32 to 1.0, 32 to 1.5, 32 to 2.5)

/** One way to quantize the photo. [own] takes the [colors] colors of flat art themselves as the palette. */
internal data class Candidate(val colors: Int, val lambda: Double, val own: Boolean = false)

/** Everything a raster body depends on. */
private data class BodyKey(
    val width: Int,
    val height: Int,
    val profile: Profile,
    val quick: Boolean,
    val transparent: Int?,
    val pixels: List<Int>,
)

/** A candidate at the largest size found to fit. */
private class Found(
    val candidate: Candidate,
    val size: Int,
    val encoding: Im4Encoding,
    val error: Double,
    val structure: Double,
    /** The entries its cells have. */
    val colors: IntArray,
)

/**
 * The search behind an [Im4EncodeSession]. Each [advance] runs [steps] to its next pause, with at most one attempt at
 * encoding in between. [only] replaces the photo candidates of the look.
 */
internal class Fitter(
    private val sketch: Im4Sketch,
    private val options: Im4EncodeOptions,
    private val only: List<Candidate>? = null,
) {
    var result: Im4EncodeResult = Im4EncodeResult.Pending()
        private set

    var isRefined: Boolean = false
        private set

    /** Whether the quick search of a photo is over, which only the timing program reads. */
    var isSearched: Boolean = false
        private set

    @Volatile
    private var cancelled = false

    val isFinished: Boolean
        get() = cancelled || isRefined

    private var changed = false
    private var closest: Im4Encoding? = null
    private var published = emptyList<Im4Encoding>()

    /** The raster bodies written so far: candidates that differ in smoothing often give the same cells. */
    private val bodies = mutableMapOf<BodyKey, RasterBody>()
    private val texts = mutableMapOf<String, BooleanArray>()

    private val steps =
        iterator {
            val photo = sketch.photo
            if (photo == null) drawing() else photo(photo)
        }

    fun advance(): Boolean {
        if (isFinished) return false
        changed = false
        if (steps.hasNext()) steps.next()
        return changed
    }

    fun cancel() {
        cancelled = true
    }

    /** Makes [encodings], the winner first, the result, unless it already is or the session was cancelled. */
    private fun publish(encodings: List<Im4Encoding>) {
        val distinct = encodings.distinctBy { it.toByteArray().asList() }
        if (cancelled || distinct == published) return
        published = distinct
        result = Im4EncodeResult.Encoded(distinct.first(), distinct.drop(1))
        changed = true
    }

    private fun tooBig() {
        if (cancelled) return
        result = Im4EncodeResult.TooBig(closest)
        changed = true
    }

    /** The encoding of one attempt, or null when it is over the budget or past a limit of the format. */
    @OptIn(ExperimentalIm4Api::class)
    private fun attempt(
        grid: Grid,
        photo: PhotoRaster?,
        quick: Boolean,
        simplified: Boolean,
        look: Im4Look?,
    ): Im4Encoding? {
        val raw = sketch.toDocument(grid, photo, overBase = options.base != null)
        val bytes =
            raw.encode(texts) {
                val key = BodyKey(it.width, it.height, raw.profile, quick, it.transparent, it.pixels.asList())
                bodies.getOrPut(key) {
                    encodeRaster(it.width, it.height, it.pixels, raw.profile, quick, { cancelled }, it.transparent)
                }
            }
        val fits = bytes.size <= options.maxBytes
        val smallest = closest
        if (!fits && smallest != null && smallest.byteCount <= bytes.size) return null
        val document = Im4.decode(bytes).documentOrNull ?: return null
        val baseId = options.base?.baseId ?: 0
        val encoding = Im4Encoding(bytes, document, photo?.colors ?: 0, simplified, baseId, look)
        if (fits) return encoding
        closest = encoding
        return null
    }

    private suspend fun SequenceScope<Unit>.drawing() {
        val base = options.base
        // A base fixes the size, which leaves only the thinning to give up.
        val rungs = if (base == null) LADDER else LADDER.distinctBy { it.second }
        for ((index, rung) in rungs.withIndex()) {
            val (side, epsilon) = rung
            val grid =
                if (base == null) {
                    gridFor(side, sketch.width, sketch.height, epsilon)
                } else {
                    Grid(base.width, base.height, epsilon)
                }
            val encoding = attempt(grid, null, quick = true, simplified = index > 0, look = null)
            if (encoding != null) {
                publish(listOf(encoding))
                isRefined = true
                return
            }
            if (index < rungs.lastIndex) yield(Unit)
        }
        tooBig()
        isRefined = true
    }

    private suspend fun SequenceScope<Unit>.photo(photo: SketchPhoto) {
        val reference = gridFor(REFERENCE_SIDE, sketch.width, sketch.height, PHOTO_EPSILON)
        val search = PhotoSearch(PhotoSource(photo, sketch.backgroundArgb, reference))
        with(search) {
            quick()
            isSearched = true
            refine()
        }
        isRefined = true
    }

    private inner class PhotoSearch(private val source: PhotoSource) {
        private val look =
            when {
                options.look != Im4Look.Automatic -> options.look
                source.isBitonal() -> Im4Look.LineArt
                source.isGraphic(grid(DETECT_SIDE).width, grid(DETECT_SIDE).height) -> Im4Look.Graphic
                else -> Im4Look.Photo
            }
        private val colors =
            when {
                options.photoColors != 0 -> listOf(options.photoColors)
                look == Im4Look.Graphic -> listOf(MAX_COLORS)
                look == Im4Look.LineArt -> listOf(2)
                look == Im4Look.BlackAndWhite || look == Im4Look.Dithered -> GRAY_COLORS
                options.look == Im4Look.Automatic -> AUTO_COLORS
                else -> PHOTO_COLORS
            }
        private val lambdas =
            when (look) {
                Im4Look.Graphic, Im4Look.Dithered -> listOf(0.0)
                Im4Look.LineArt -> listOf(0.0, FIRST_LAMBDA)
                else -> LAMBDAS
            }
        private val found = mutableListOf<Found>()

        /** The size each searched candidate reached, [MIN_SIDE] for one that fits at none. */
        private val sizes = mutableListOf<Pair<Candidate, Int>>()

        /** Whether a candidate has shown the photo to be flat art, and large. */
        private var isFlat = false

        private fun grid(size: Int) = gridFor(size, sketch.width, sketch.height, PHOTO_EPSILON)

        private fun raster(candidate: Candidate, size: Int): PhotoRaster {
            val grid = grid(size)
            return source.raster(grid.width, grid.height, candidate.colors, candidate.lambda, look, candidate.own)
        }

        /** The two candidates that give the first result: two middle color counts, smoothed where the look is. */
        private fun first(): List<Candidate> {
            val middle =
                if (colors.containsAll(FIRST_COLORS)) {
                    FIRST_COLORS
                } else {
                    listOf(colors[(colors.size - 1) / 2], colors[colors.size / 2]).distinct()
                }
            val lambda = if (FIRST_LAMBDA in lambdas) FIRST_LAMBDA else lambdas.first()
            return middle.map { Candidate(it, lambda) }
        }

        suspend fun SequenceScope<Unit>.quick() {
            val first = only ?: first()
            val rest =
                if (only != null) {
                    emptyList()
                } else {
                    colors.flatMap { k -> lambdas.map { Candidate(k, it) } } - first.toSet()
                }
            val all = first + rest
            for ((index, candidate) in all.withIndex()) {
                search(candidate)
                if (index >= first.lastIndex && found.isNotEmpty()) publishBest()
                if (index >= first.lastIndex && isFlat) break
                if (index < all.lastIndex) yield(Unit)
            }
            // A palette worked out from the cells loses a small mark, so flat art also gets its own colors.
            // The fewest colors give the largest alternative to it.
            if (isFlat && source.flatColors.size > 1) {
                val fewest = Candidate(colors.first(), FIRST_LAMBDA)
                val more = FLAT_LAMBDAS.map { Candidate(source.flatColors.size, it, own = true) } + fewest
                for (candidate in more.filter { it !in first }) {
                    yield(Unit)
                    search(candidate)
                    publishBest()
                }
            }
            if (found.isEmpty()) tooBig()
        }

        /** Bisects for the largest size that fits, starting at the size of the nearest candidate already searched. */
        private suspend fun SequenceScope<Unit>.search(candidate: Candidate) {
            val hint =
                sizes.minByOrNull { (other, _) ->
                    abs(colors.indexOf(other.colors) - colors.indexOf(candidate.colors)) +
                        abs(lambdas.indexOf(other.lambda) - lambdas.indexOf(candidate.lambda))
                }?.second
            val search = SizeSearch(hint)
            var best: Found? = null
            while (true) {
                val size = search.next()
                val raster = raster(candidate, size)
                val encoding = attempt(grid(size), raster, quick = true, simplified = false, look)
                if (encoding != null) best = found(candidate, size, encoding, raster)
                search.record(encoding != null)
                if (search.isDone) break
                yield(Unit)
            }
            best?.let {
                found += it
                // Only the encoder's own choice of colors for a photo has enough candidates to be worth ending.
                val open = look == Im4Look.Photo && options.photoColors == 0 && !isFlat
                if (open && it.size >= FLAT_SIDE && it.encoding.photoColors <= FLAT_COLORS) {
                    isFlat = source.isNearlyExact(raster(candidate, it.size))
                }
            }
            sizes += candidate to (best?.size ?: MIN_SIDE)
        }

        /**
         * [entries] best first: each error over the least of all [among], color and structure added. For flat art, what
         * shows more of its colors comes before that, then what is large, as a small size can score well only on how
         * its cells happen to line up.
         */
        private fun ranked(entries: List<Found>, among: List<Found>): List<Found> {
            val error = among.minOf { it.error }.coerceAtLeast(TINY)
            val loss = among.minOf { 1 - it.structure }.coerceAtLeast(TINY)
            val byScore =
                compareBy<Found> { it.error / error + (1 - it.structure) / loss }
                    .thenByDescending { it.size }
                    .thenBy { it.candidate.colors }
            if (!isFlat) return entries.sortedWith(byScore)
            val shown = entries.associateWith { source.flatColorsIn(it.colors) }
            return entries.sortedWith(
                compareByDescending<Found> { shown.getValue(it) }.thenByDescending { it.size >= FLAT_SIDE }
                    .then(byScore),
            )
        }

        private fun found(candidate: Candidate, size: Int, encoding: Im4Encoding, raster: PhotoRaster) =
            Found(candidate, size, encoding, raster.error, raster.structure, raster.entries.toSet().toIntArray())

        private fun band(found: Found) = BANDS.indexOfFirst { found.encoding.photoColors <= it }

        /**
         * The winner of [entries], then the best of each other band of color counts, without those that have no more
         * colors and fewer cells than another pick.
         */
        private fun picks(entries: List<Found>, among: List<Found> = entries): List<Found> {
            val ranked = ranked(entries, among)
            val winner = ranked.first()
            val others = ranked.filter { band(it) != band(winner) }.distinctBy(::band)
            val picks = listOf(winner) + others.sortedBy(::band)
            return picks.filter { pick ->
                pick === winner ||
                    picks.none { it.encoding.photoColors >= pick.encoding.photoColors && it.size > pick.size }
            }
        }

        private fun publishBest() {
            val picks = picks(found)
            // While the search runs, only a new winner is news.
            if (picks.first().encoding !== published.firstOrNull()) publish(picks.map { it.encoding })
        }

        /**
         * The thorough search at the size each pick has, then at each size up while it fits. Scores swing from one
         * size to the next, so the picks are ranked anew over all of them.
         */
        suspend fun SequenceScope<Unit>.refine() {
            if (found.isEmpty()) return
            val picks = picks(found)
            publish(picks.map { it.encoding })
            val refined = mutableListOf<Found>()
            for (pick in picks) {
                // The quick encoding stands until the thorough one of the same cells replaces it.
                var atStart = pick
                var size = pick.size
                val last = if (isFlat) minOf(size + FLAT_WALK, MAX_PHOTO_CELLS) else MAX_PHOTO_CELLS
                while (size <= last) {
                    yield(Unit)
                    val raster = raster(pick.candidate, size)
                    val encoding = attempt(grid(size), raster, quick = false, simplified = false, look) ?: break
                    val entry = found(pick.candidate, size, encoding, raster)
                    if (size == pick.size) atStart = entry else refined += entry
                    size++
                }
                refined += atStart
            }
            publish(picks(refined, found + refined).map { it.encoding })
        }
    }

    /** A bisection of 12 to 80 that, given a [hint], first looks near it in steps that double. */
    private class SizeSearch(private val hint: Int?) {
        private var fits = MIN_SIDE - 1
        private var fails = MAX_PHOTO_CELLS + 1
        private var probe = 0
        private var step = 1

        val isDone: Boolean
            get() = fails - fits == 1

        fun next(): Int {
            val middle = (fits + fails) / 2
            probe =
                when {
                    hint == null -> middle
                    probe == 0 -> hint
                    fails > MAX_PHOTO_CELLS -> minOf(MAX_PHOTO_CELLS, fits + step)
                    fits < MIN_SIDE -> maxOf(MIN_SIDE, fails - step)
                    else -> middle
                }
            return probe
        }

        fun record(fitted: Boolean) {
            if (fitted) fits = probe else fails = probe
            if (probe != hint) step *= 2
        }
    }
}

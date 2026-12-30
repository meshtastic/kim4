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

/** How many sizes under the previous winner's an edited sketch is tried at before the search starts over. */
private const val WARM_WALK = 8

/** The most raster bodies kept, which bounds what a chain of edits holds on to. */
private const val MAX_BODIES = 256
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

/** Everything a raster body depends on. [pixels] is never written. */
internal class BodyKey(
    private val width: Int,
    private val height: Int,
    private val profile: Profile,
    private val quick: Boolean,
    private val transparent: Int?,
    private val pixels: IntArray,
) {
    private val hash = listOf(width, height, profile, quick, transparent, pixels.contentHashCode()).hashCode()

    override fun equals(other: Any?): Boolean = other is BodyKey && hash == other.hash && width == other.width &&
        height == other.height && profile == other.profile && quick == other.quick &&
        transparent == other.transparent && pixels.contentEquals(other.pixels)

    override fun hashCode(): Int = hash
}

/** A pick to try first after an edit. */
internal class Winner(val candidate: Candidate, val size: Int, val quick: Boolean)

/**
 * What a photo search leaves for the one after an edit. Nothing in it is written again, as the search it came from may
 * still be in a step on another thread.
 */
internal class PhotoMemo(
    private val sketch: Im4Sketch,
    val look: Im4Look,
    val cache: PhotoCache,
    val bodies: Map<BodyKey, RasterBody>,
    val winner: Winner?,
) {
    /** Whether [other] differs from the sketch searched only in what is drawn. */
    fun isFor(other: Im4Sketch): Boolean = other.photo == sketch.photo &&
        other.backgroundArgb == sketch.backgroundArgb && other.width == sketch.width && other.height == sketch.height
}

/** A candidate at the largest size found to fit. */
private class Found(
    val candidate: Candidate,
    val size: Int,
    val encoding: Im4Encoding,
    val error: Double,
    val structure: Double,
    /** The entries its cells have. */
    val colors: IntArray,
    private val quick: Boolean,
) {
    fun asWinner() = Winner(candidate, size, quick)
}

/**
 * The search behind an [Im4EncodeSession]. Each [advance] runs [steps] to its next pause, with at most one attempt at
 * encoding in between. [only] replaces the photo candidates of the look.
 */
internal class Fitter(
    private val sketch: Im4Sketch,
    val options: Im4EncodeOptions,
    private val only: List<Candidate>? = null,
    previous: PhotoMemo? = null,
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

    /** The only state another thread reads, through [restarted]. */
    @Volatile
    private var memo: PhotoMemo? = previous?.takeIf { it.isFor(sketch) }

    /** Whether a previous winner stands as the result, which only the end of the search replaces. */
    private var isWarm = false
    private var winner: Winner? = memo?.winner
    private var photoSearch: PhotoSearch? = null

    /** The raster bodies written so far: candidates that differ in smoothing often give the same cells. */
    private val bodies: MutableMap<BodyKey, RasterBody> = memo?.bodies.orEmpty().toMutableMap()
    private val texts = mutableMapOf<String, BooleanArray>()
    private val curves: CurveCache = mutableMapOf()

    /** Which elements have a figure on each grid tried. */
    private val drawn = mutableMapOf<Triple<Int, Int, Double>, List<Boolean>>()

    private val steps =
        iterator {
            val photo = sketch.photo
            if (photo == null) drawing() else photo(photo)
        }

    fun advance(): Boolean {
        if (isFinished) return false
        changed = false
        if (steps.hasNext()) steps.next()
        photoSearch?.let { memo = PhotoMemo(sketch, it.look, it.source.cache(), bodies.toMap(), winner) }
        return changed
    }

    /** A search of [sketch], an edit of this one's, that reuses what it can. Safe from any thread. */
    fun restarted(sketch: Im4Sketch): Fitter = Fitter(sketch, options, only, memo)

    fun cancel() {
        cancelled = true
    }

    /** Makes [encodings], the winner first, the result, unless it already is or the session was cancelled. */
    private fun publish(encodings: List<Im4Encoding>, best: Winner? = null) {
        val distinct = encodings.distinctBy { it.toByteArray().asList() }
        if (best != null) winner = best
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
        val raw = sketch.toDocument(grid, photo, overBase = options.base != null, curves)
        val figureBits = IntArray(raw.figures.size)
        val bytes = raw.encode(texts, figureBits) { body(it, raw.profile, quick) }
        val fits = bytes.size <= options.maxBytes
        val smallest = closest
        if (!fits && smallest != null && smallest.byteCount <= bytes.size) return null
        val document = Im4.decode(bytes).documentOrNull ?: return null
        val baseId = options.base?.baseId ?: 0
        val elementBytes = elementBytes(grid, raw, figureBits)
        val encoding = Im4Encoding(bytes, document, photo?.colors ?: 0, simplified, baseId, look, elementBytes)
        if (fits) return encoding
        closest = encoding
        return null
    }

    private fun body(layer: RawFigure.Raster, profile: Profile, quick: Boolean): RasterBody {
        val key = BodyKey(layer.width, layer.height, profile, quick, layer.transparent, layer.pixels)
        bodies[key]?.let { return it }
        val body =
            encodeRaster(layer.width, layer.height, layer.pixels, profile, quick, { cancelled }, layer.transparent)
        // A cancelled encode stops at the best it has, which a later search must not take for the whole answer.
        if (!cancelled) {
            if (bodies.size >= MAX_BODIES) bodies.remove(bodies.keys.first())
            bodies[key] = body
        }
        return body
    }

    /** The bytes of [figureBits] by element: the drawn elements have one figure each, after any raster. */
    private fun elementBytes(grid: Grid, raw: RawDocument, figureBits: IntArray): List<Int> {
        var next = raw.figures.count { it is RawFigure.Raster }
        return drawnOn(grid).map { if (it) (figureBits[next++] + Byte.SIZE_BITS - 1) / Byte.SIZE_BITS else 0 }
    }

    private fun drawnOn(grid: Grid): List<Boolean> = drawn.getOrPut(Triple(grid.width, grid.height, grid.epsilon)) {
        sketch.elements.map { element ->
            val alone = Im4Sketch(sketch.width, sketch.height, sketch.backgroundArgb, null, listOf(element))
            alone.toDocument(grid, null, overBase = true, curves = null).figures.isNotEmpty()
        }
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
        val previous = memo
        val source = PhotoSource(photo, sketch.backgroundArgb, reference, previous?.cache)
        val search = PhotoSearch(source, previous?.look)
        photoSearch = search
        previous?.winner?.let { warmStart(search, it) }
        with(search) {
            quick()
            isSearched = true
            refine()
        }
        isRefined = true
    }

    /** Publishes the previous winner at its size, or at the largest of a few below it that the edit still fits. */
    private suspend fun SequenceScope<Unit>.warmStart(search: PhotoSearch, previous: Winner) {
        var size = previous.size
        var quick = previous.quick
        val smallest = maxOf(MIN_SIDE, size - WARM_WALK)
        while (!isWarm && size >= smallest) {
            val raster = search.raster(previous.candidate, size)
            val encoding = attempt(search.grid(size), raster, quick, simplified = false, search.look)
            if (encoding != null) {
                publish(listOf(encoding), Winner(previous.candidate, size, quick))
                isWarm = true
            }
            size--
            quick = true
            yield(Unit)
        }
        // The search must end where a new one would, so these attempts leave no closest behind.
        closest = null
    }

    private inner class PhotoSearch(val source: PhotoSource, knownLook: Im4Look?) {
        val look =
            knownLook ?: when {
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

        fun grid(size: Int) = gridFor(size, sketch.width, sketch.height, PHOTO_EPSILON)

        fun raster(candidate: Candidate, size: Int): PhotoRaster {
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
                if (encoding != null) best = found(candidate, size, encoding, raster, quick = true)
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

        private fun found(candidate: Candidate, size: Int, encoding: Im4Encoding, raster: PhotoRaster, quick: Boolean) =
            Found(
                candidate,
                size,
                encoding,
                raster.error,
                raster.structure,
                raster.entries.toSet().toIntArray(),
                quick,
            )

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

        private fun show(picks: List<Found>) = publish(picks.map { it.encoding }, picks.first().asWinner())

        private fun publishBest() {
            if (isWarm) return
            val picks = picks(found)
            // While the search runs, only a new winner is news.
            if (picks.first().encoding !== published.firstOrNull()) show(picks)
        }

        /**
         * The thorough search at the size each pick has, then at each size up while it fits. Scores swing from one
         * size to the next, so the picks are ranked anew over all of them.
         */
        suspend fun SequenceScope<Unit>.refine() {
            if (found.isEmpty()) return
            val picks = picks(found)
            if (!isWarm) show(picks)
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
                    val entry = found(pick.candidate, size, encoding, raster, quick = false)
                    if (size == pick.size) atStart = entry else refined += entry
                    size++
                }
                refined += atStart
            }
            show(picks(refined, found + refined))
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

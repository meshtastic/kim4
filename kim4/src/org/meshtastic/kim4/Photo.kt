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

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.sqrt

private const val MID_GRAY = 0.18
private const val KMEANS_PASSES = 4
private const val LABEL_PASSES = 4
private const val DITHER_STRENGTH = 0.5
private const val MAX_COLORS = 16
private const val GRAPHIC_COLORS = 8
private const val GRAPHIC_COVER = 0.99
private const val BITONAL_DISTANCE = 0.35
private const val BITONAL_RADIUS = 0.1
private const val BITONAL_COVER = 0.9
private const val BITONAL_SAMPLE = 7
private const val NEAR_RADIUS = 0.05
private const val NEAR_COVER = 0.95

/** Colors closer than this in Oklab count as one of the colors of flat art. */
private const val SAME_COLOR = 0.08

/** A color of flat art fills at least one in this many of the reference pixels, away from its edges. */
private const val SMALLEST_AREA = 8000

/** Ink under this share of line art is thin lines, which keep a cell from [INK_COVER] of it on. */
private const val THIN_INK = 0.2
private const val INK_COVER = 0.3

/**
 * A photo as cells: [entries] are rgb4096 values row by row, in [colors] colors. [error] and [structure] score it
 * against the photo, and are worked out when first read, since most cells are only measured for their size in bytes.
 */
internal class PhotoRaster(
    val width: Int,
    val height: Int,
    val entries: IntArray,
    val colors: Int,
    measure: () -> Score,
) {
    private val score by lazy(measure)

    val error: Double
        get() = score.error

    val structure: Double
        get() = score.structure
}

/** The resampled images and palettes of a [PhotoSource]. Neither the maps nor their arrays are written again. */
internal class PhotoCache(val images: Map<Pair<Int, Int>, DoubleArray>, val palettes: Map<List<Any>, IntArray>)

/**
 * The photo of one encode. It keeps the photo resampled to each size asked for, and each palette.
 *
 * [reference] is the size cells are scored at. [cache] is from a source of the same photo, background and reference.
 */
internal class PhotoSource(
    private val photo: SketchPhoto,
    backgroundArgb: Int,
    private val reference: Grid,
    cache: PhotoCache? = null,
) {
    // A transparent background has no color to blend with, so white stands in.
    private val background = if (paints(backgroundArgb)) backgroundArgb else -1

    // The crop in the pixels the photo keeps.
    private val left = photo.left.toDouble() * photo.image.keptWidth / photo.image.width
    private val right = photo.right.toDouble() * photo.image.keptWidth / photo.image.width
    private val top = photo.top.toDouble() * photo.image.keptHeight / photo.image.height
    private val bottom = photo.bottom.toDouble() * photo.image.keptHeight / photo.image.height
    private val images: MutableMap<Pair<Int, Int>, DoubleArray> = cache?.images.orEmpty().toMutableMap()
    private val palettes: MutableMap<List<Any>, IntArray> = cache?.palettes.orEmpty().toMutableMap()
    private val scorer by lazy {
        PhotoScore(image(reference.width, reference.height), reference.width, reference.height)
    }

    /**
     * The colors of the areas of one color, the largest first: what a viewer of flat art would name, however small.
     * Edges, where colors mix, are not areas.
     */
    val flatColors: IntArray by lazy {
        val width = reference.width
        val entries = entries(image(width, reference.height))
        val inside = entries.indices.filter { i ->
            val entry = entries[i]
            i % width > 0 && i % width < width - 1 && i >= width && i < entries.size - width &&
                entries[i - 1] == entry && entries[i + 1] == entry &&
                entries[i - width] == entry && entries[i + width] == entry
        }
        val smallest = max(entries.size / SMALLEST_AREA, 1)
        val colors = mutableListOf<Int>()
        for ((entry, count) in counts(IntArray(inside.size) { entries[inside[it]] }).entries.sortedByDescending {
            it.value
        }) {
            if (count >= smallest && !shows(colors.toIntArray(), entry)) colors += entry
        }
        colors.take(MAX_COLORS).toIntArray()
    }

    /** A snapshot for a later source. */
    fun cache(): PhotoCache = PhotoCache(images.toMap(), palettes.toMap())

    /** How many of [flatColors] are among [entries]. */
    fun flatColorsIn(entries: IntArray): Int = flatColors.count { shows(entries, it) }

    private fun shows(entries: IntArray, color: Int): Boolean {
        if (entries.isEmpty()) return false
        val lab = oklab((intArrayOf(color) + entries).flatMap { linearOf4096(it).asList() }.toDoubleArray())
        return (1..entries.size).any { distance(lab, it, lab, 0) < SAME_COLOR * SAME_COLOR }
    }

    /**
     * The photo as [width] x [height] cells in at most [colors] colors, smoothed by [lambda]. [own] takes
     * [flatColors] as the colors.
     */
    fun raster(width: Int, height: Int, colors: Int, lambda: Double, look: Im4Look, own: Boolean = false): PhotoRaster {
        val linear = image(width, height).let { if (look == Im4Look.BlackAndWhite) gray(it) else it }
        val palette =
            if (own) {
                flatColors
            } else {
                palettes.getOrPut(listOf(width, height, colors, look)) {
                    palette(linear, colors, look)
                }
            }
        val paletteLab = oklab(palette.flatMap { linearOf4096(it).asList() }.toDoubleArray())
        val labels =
            if (look == Im4Look.Dithered) {
                dither(linear, width, palette, paletteLab)
            } else {
                smoothedLabels(oklab(linear), width, paletteLab, lambda)
            }
        if (look == Im4Look.LineArt) keepThinInk(linear, palette, labels)
        val entries = IntArray(labels.size) { palette[labels[it]] }
        val used = entries.toSet().size.coerceIn(2, MAX_COLORS)
        return PhotoRaster(width, height, entries, used) { score(entries, width, height) }
    }

    /** Scores [entries], [width] x [height] cells, against the photo. */
    fun score(entries: IntArray, width: Int, height: Int): Score =
        scorer.measure(IntArray(entries.size) { Profile.Rgb4096.argb(entries[it]) }, width, height)

    /** Whether at [width] x [height] a few colors cover nearly all of the photo. */
    fun isGraphic(width: Int, height: Int): Boolean {
        val counts = counts(entries(image(width, height)))
        return counts.values.sortedDescending().take(GRAPHIC_COLORS).sum() >= GRAPHIC_COVER * width * height
    }

    /**
     * The two colors that stand for the photo at reference size, the one of fewer pixels first: each the most frequent
     * color of its cluster. [apart] is the Oklab distance between the cluster centers, and [close] the share of pixels
     * near one of them.
     */
    private class TwoColors(val palette: IntArray, val apart: Double, val close: Double)

    private val twoColors by lazy {
        val image = image(reference.width, reference.height)
        val lab = oklab(image)
        val pixels = lab.size / 3
        val sample = DoubleArray((pixels + BITONAL_SAMPLE - 1) / BITONAL_SAMPLE * 3) {
            lab[it / 3 * BITONAL_SAMPLE * 3 + it % 3]
        }
        val centers = medianCut(sample, 2)
        val entries = entries(image)
        if (centers.size < 6) {
            TwoColors(intArrayOf(entries[0]), 0.0, 1.0)
        } else {
            val labels = kmeans(lab, centers)
            val clusters = List(2) { label -> entries.filterIndexed { i, _ -> labels[i] == label } }
            val palette = clusters.filter { it.isNotEmpty() }.sortedBy { it.size }
                .map { cluster -> counts(cluster.toIntArray()).maxBy { it.value }.key }
            val close =
                labels.indices.count { distance(lab, it, centers, labels[it]) < BITONAL_RADIUS * BITONAL_RADIUS }
            TwoColors(
                palette.distinct().toIntArray(),
                sqrt(distance(centers, 0, centers, 1)),
                close.toDouble() / pixels,
            )
        }
    }

    /** Whether the photo is close to two colors far apart, as drawings, documents and codes are. */
    fun isBitonal(): Boolean = twoColors.apart >= BITONAL_DISTANCE && twoColors.close >= BITONAL_COVER

    /** Whether [raster] gives nearly every cell a color close to its own, as it can for flat art alone. */
    fun isNearlyExact(raster: PhotoRaster): Boolean {
        val own = oklab(image(raster.width, raster.height))
        val given = oklab(raster.entries.flatMap { linearOf4096(it).asList() }.toDoubleArray())
        val near = raster.entries.indices.count { distance(own, it, given, it) < NEAR_RADIUS * NEAR_RADIUS }
        return near >= NEAR_COVER * raster.entries.size
    }

    /**
     * Adds to the ink of line art with little of it. The nearest color asks a cell to be nearly all of a dark ink,
     * which loses a line thinner than a cell. [palette] has the ink first.
     */
    private fun keepThinInk(linear: DoubleArray, palette: IntArray, labels: IntArray) {
        if (palette.size != 2) return
        val ink = linearOf4096(palette[0])
        val ground = linearOf4096(palette[1])
        val away = DoubleArray(3) { ink[it] - ground[it] }
        val length = away.sumOf { it * it }
        // How far each cell is from the ground's color towards the ink's.
        val cover = DoubleArray(labels.size) { cell ->
            var along = 0.0
            for (channel in 0 until 3) along += (linear[cell * 3 + channel] - ground[channel]) * away[channel]
            (along / length).coerceIn(0.0, 1.0)
        }
        if (cover.average() >= THIN_INK) return
        for (cell in labels.indices) if (cover[cell] >= INK_COVER) labels[cell] = 0
    }

    /** The adjusted crop averaged down to [width] x [height] in linear light, 3 numbers a pixel. */
    private fun image(width: Int, height: Int): DoubleArray =
        images.getOrPut(width to height) { adjust(resample(width, height)) }

    private fun resample(width: Int, height: Int): DoubleArray {
        val image = photo.image
        val columns = spans(left, right, width, image.keptWidth)
        val rows = spans(top, bottom, height, image.keptHeight)
        val behind = linearOfArgb(intArrayOf(background))
        val result = DoubleArray(width * height * 3)
        val line = DoubleArray(width * 3)
        var lineRow = -1

        fun average(row: Int) {
            for (x in 0 until width) {
                val span = columns[x]
                for (channel in 0 until 3) line[x * 3 + channel] = span.outside * behind[channel]
                for (i in span.weights.indices) {
                    val color = blend(image.pixels[row * image.keptWidth + span.first + i])
                    val weight = span.weights[i]
                    line[x * 3] += weight * LINEAR[color ushr 16 and 0xff]
                    line[x * 3 + 1] += weight * LINEAR[color ushr 8 and 0xff]
                    line[x * 3 + 2] += weight * LINEAR[color and 0xff]
                }
            }
            lineRow = row
        }

        for (y in 0 until height) {
            val span = rows[y]
            val start = y * width * 3
            for (i in 0 until width * 3) result[start + i] = span.outside * behind[i % 3]
            for (i in span.weights.indices) {
                if (lineRow != span.first + i) average(span.first + i)
                for (j in line.indices) result[start + j] += span.weights[i] * line[j]
            }
        }
        return result
    }

    /** The source pixels under one cell along one axis, and the share of the cell that is off the photo. */
    private class Span(val first: Int, val weights: DoubleArray, val outside: Double)

    private fun spans(from: Double, to: Double, count: Int, size: Int): List<Span> {
        val step = (to - from) / count
        return List(count) { cell ->
            val low = (from + cell * step).coerceIn(0.0, size.toDouble())
            val high = (from + (cell + 1) * step).coerceIn(0.0, size.toDouble())
            val first = floor(low).toInt()
            val weights =
                DoubleArray((ceil(high).toInt() - first).coerceAtLeast(0)) {
                    (minOf(high, first + it + 1.0) - maxOf(low, (first + it).toDouble())) / step
                }
            Span(first, weights, (1 - weights.sum()).coerceAtLeast(0.0))
        }
    }

    private fun blend(argb: Int): Int {
        val alpha = argb ushr 24
        if (alpha == 0xff) return argb
        fun channel(shift: Int): Int {
            val over = (argb ushr shift and 0xff) * alpha + (background ushr shift and 0xff) * (0xff - alpha)
            return (over + 127) / 0xff shl shift
        }
        return channel(16) or channel(8) or channel(0)
    }

    private fun adjust(linear: DoubleArray): DoubleArray {
        val brightness = photo.brightness.toDouble()
        val contrast = photo.contrast.toDouble()
        if (brightness != 0.0 || contrast != 0.0) {
            for (i in linear.indices) {
                val value = (linear[i] - MID_GRAY) * (1 + contrast) + MID_GRAY + 0.5 * brightness
                linear[i] = value.coerceIn(0.0, 1.0)
            }
        }
        if (photo.saturation != 0f) {
            val lab = oklab(linear)
            val scale = 1.0 + photo.saturation
            for (i in linear.indices step 3) {
                oklabToLinear(lab[i], lab[i + 1] * scale, lab[i + 2] * scale, linear, i)
            }
        }
        return linear
    }

    /** The image's lightness alone. */
    private fun gray(linear: DoubleArray): DoubleArray {
        val lab = oklab(linear)
        return DoubleArray(linear.size) {
            val lightness = lab[it - it % 3]
            lightness * lightness * lightness
        }
    }

    private fun entries(linear: DoubleArray) =
        IntArray(linear.size / 3) { entry4096(linear[it * 3], linear[it * 3 + 1], linear[it * 3 + 2]) }

    private fun counts(entries: IntArray): Map<Int, Int> {
        val counts = mutableMapOf<Int, Int>()
        for (entry in entries) counts[entry] = (counts[entry] ?: 0) + 1
        return counts
    }

    private fun palette(linear: DoubleArray, colors: Int, look: Im4Look): IntArray = when (look) {
        Im4Look.Graphic ->
            counts(entries(linear)).entries.sortedByDescending { it.value }.take(colors).map { it.key }.toIntArray()

        // The photo's own colors: cells of a thin line are never as dark as the line.
        Im4Look.LineArt -> twoColors.palette

        else -> quantize(linear, colors)
    }

    /** Median cut in Oklab, k-means, then each color as the linear light mean of its pixels. */
    private fun quantize(linear: DoubleArray, colors: Int): IntArray {
        val lab = oklab(linear)
        val centers = medianCut(lab, colors)
        val labels = kmeans(lab, centers)
        return means(linear, labels, centers.size / 3)
            .filterNotNull()
            .map { entry4096(it[0], it[1], it[2]) }
            .distinct()
            .toIntArray()
    }

    /** Moves [centers] by k-means passes over [lab] and returns each pixel's nearest. */
    private fun kmeans(lab: DoubleArray, centers: DoubleArray): IntArray {
        var labels = nearest(lab, centers)
        repeat(KMEANS_PASSES) {
            val means = means(lab, labels, centers.size / 3)
            for (i in centers.indices) means[i / 3]?.let { centers[i] = it[i % 3] }
            labels = nearest(lab, centers)
        }
        return labels
    }

    /** The mean of the pixels of each label, or null for a label without any. */
    private fun means(pixels: DoubleArray, labels: IntArray, count: Int): List<DoubleArray?> {
        val sums = List(count) { DoubleArray(3) }
        val sizes = IntArray(count)
        for (i in labels.indices) {
            for (channel in 0 until 3) sums[labels[i]][channel] += pixels[i * 3 + channel]
            sizes[labels[i]]++
        }
        return sums.mapIndexed { label, sum ->
            if (sizes[label] == 0) null else DoubleArray(3) { sum[it] / sizes[label] }
        }
    }

    private fun medianCut(lab: DoubleArray, count: Int): DoubleArray {
        fun range(box: List<Int>, axis: Int) = box.maxOf { lab[it * 3 + axis] } - box.minOf { lab[it * 3 + axis] }

        fun widest(box: List<Int>) = (0 until 3).maxBy { range(box, it) }

        fun weight(box: List<Int>) = if (box.size < 2) -1.0 else range(box, widest(box)) * sqrt(box.size.toDouble())

        val boxes = mutableListOf(List(lab.size / 3) { it })
        val weights = mutableListOf(weight(boxes[0]))
        while (boxes.size < count) {
            val index = weights.indices.maxBy { weights[it] }
            if (weights[index] < 0) break
            val box = boxes.removeAt(index)
            weights.removeAt(index)
            val axis = widest(box)
            val sorted = box.sortedBy { lab[it * 3 + axis] }
            for (half in listOf(sorted.subList(0, sorted.size / 2), sorted.subList(sorted.size / 2, sorted.size))) {
                boxes += half
                weights += weight(half)
            }
        }
        return boxes.flatMap { box -> List(3) { axis -> box.sumOf { lab[it * 3 + axis] } / box.size } }.toDoubleArray()
    }

    private fun distance(lab: DoubleArray, pixel: Int, centers: DoubleArray, center: Int): Double {
        var sum = 0.0
        for (channel in 0 until 3) {
            val difference = lab[pixel * 3 + channel] - centers[center * 3 + channel]
            sum += difference * difference
        }
        return sum
    }

    private fun nearest(lab: DoubleArray, centers: DoubleArray) = IntArray(lab.size / 3) { pixel ->
        var best = 0
        var least = distance(lab, pixel, centers, 0)
        for (center in 1 until centers.size / 3) {
            val away = distance(lab, pixel, centers, center)
            if (away < least) {
                best = center
                least = away
            }
        }
        best
    }

    /**
     * The nearest color of each cell, then passes that charge a cell for each neighbor with another color, in squared
     * Oklab distance. The two halves of a checkerboard take turns, so that no cell moves along with its neighbor.
     */
    private fun smoothedLabels(lab: DoubleArray, width: Int, centers: DoubleArray, lambda: Double): IntArray {
        val labels = nearest(lab, centers)
        if (lambda == 0.0) return labels
        val colors = centers.size / 3
        val height = labels.size / width
        val distances = DoubleArray(labels.size * colors) { distance(lab, it / colors, centers, it % colors) }
        val cost = DoubleArray(colors)
        repeat(LABEL_PASSES * 2) { pass ->
            for (y in 0 until height) {
                for (x in (y + pass) % 2 until width step 2) {
                    val cell = y * width + x
                    for (color in 0 until colors) cost[color] = distances[cell * colors + color]
                    if (x > 0) cost[labels[cell - 1]] -= lambda
                    if (x < width - 1) cost[labels[cell + 1]] -= lambda
                    if (y > 0) cost[labels[cell - width]] -= lambda
                    if (y < height - 1) cost[labels[cell + width]] -= lambda
                    var best = 0
                    for (color in 1 until colors) if (cost[color] < cost[best]) best = color
                    labels[cell] = best
                }
            }
        }
        return labels
    }

    /** Floyd-Steinberg in linear light at part strength, turning around at the end of each row. */
    private fun dither(linear: DoubleArray, width: Int, palette: IntArray, centers: DoubleArray): IntArray {
        val work = linear.copyOf()
        val height = linear.size / 3 / width
        val labels = IntArray(width * height)
        val colors = palette.map { linearOf4096(it) }
        val wanted = DoubleArray(3)
        for (y in 0 until height) {
            val ahead = if (y % 2 == 0) 1 else -1
            for (step in 0 until width) {
                val x = if (ahead == 1) step else width - 1 - step
                val at = (y * width + x) * 3
                for (channel in 0 until 3) wanted[channel] = work[at + channel].coerceIn(0.0, 1.0)
                val lab = oklab(wanted)
                val label = colors.indices.minBy { distance(lab, 0, centers, it) }
                labels[y * width + x] = label

                fun spread(dx: Int, dy: Int, share: Double) {
                    if (x + dx !in 0 until width || y + dy >= height) return
                    val to = ((y + dy) * width + x + dx) * 3
                    for (channel in 0 until 3) {
                        val error = (work[at + channel] - colors[label][channel]) * DITHER_STRENGTH
                        work[to + channel] += error * share
                    }
                }
                spread(ahead, 0, 7.0 / 16)
                spread(-ahead, 1, 3.0 / 16)
                spread(0, 1, 5.0 / 16)
                spread(ahead, 1, 1.0 / 16)
            }
        }
        return labels
    }
}

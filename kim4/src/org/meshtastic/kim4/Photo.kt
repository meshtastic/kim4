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
import kotlin.math.roundToInt
import kotlin.math.sqrt

private const val MID_GRAY = 0.18
private const val KMEANS_PASSES = 4
private const val LABEL_PASSES = 4
private const val DITHER_STRENGTH = 0.5
private const val LINE_ART_CONTRAST = 0.5
private const val MAX_COLORS = 16
private const val GRAPHIC_COLORS = 8
private const val GRAPHIC_COVER = 0.99
private const val BITONAL_CONTRAST = 0.6
private const val BITONAL_RADIUS = 0.1
private const val BITONAL_COVER = 0.9
private const val BITONAL_SAMPLE = 7

/** Dark ink under this share of line art is thin lines, which keep a cell from [INK_COVER] of it on. */
private const val THIN_INK = 0.2
private const val INK_COVER = 0.3

/** A larger crop is first reduced to about this on its long side. */
private const val BASE_SIDE = 512
private const val BLACK = 0x000
private const val WHITE = 0xfff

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

/**
 * The photo of one encode. It keeps the photo resampled to each size asked for, and each palette.
 *
 * [reference] is the size cells are scored at.
 */
internal class PhotoSource(private val photo: SketchPhoto, backgroundArgb: Int, private val reference: Grid) {
    // A transparent background has no color to blend with, so white stands in.
    private val background = if (paints(backgroundArgb)) backgroundArgb else -1

    // The crop in the pixels the photo keeps.
    private val left = photo.left.toDouble() * photo.image.keptWidth / photo.image.width
    private val right = photo.right.toDouble() * photo.image.keptWidth / photo.image.width
    private val top = photo.top.toDouble() * photo.image.keptHeight / photo.image.height
    private val bottom = photo.bottom.toDouble() * photo.image.keptHeight / photo.image.height
    private val images = mutableMapOf<Pair<Int, Int>, DoubleArray>()
    private val palettes = mutableMapOf<List<Any>, IntArray>()
    private val scorer by lazy {
        PhotoScore(image(reference.width, reference.height), reference.width, reference.height)
    }

    /** The photo as [width] x [height] cells in at most [colors] colors, smoothed by [lambda]. */
    fun raster(width: Int, height: Int, colors: Int, lambda: Double, look: Im4Look): PhotoRaster {
        val linear = image(width, height).let { if (look == Im4Look.BlackAndWhite) gray(it) else it }
        val palette = palettes.getOrPut(listOf(width, height, colors, look)) { palette(linear, colors, look) }
        val paletteLab = oklab(palette.flatMap { linearOf4096(it).asList() }.toDoubleArray())
        val labels =
            if (look == Im4Look.Dithered) {
                dither(linear, width, palette, paletteLab)
            } else {
                thinInkLabels(linear, palette, look) ?: smoothedLabels(oklab(linear), width, paletteLab, lambda)
            }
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

    /** Whether the photo is close to two colors far apart in lightness, as drawings, documents and codes are. */
    fun isBitonal(width: Int, height: Int): Boolean {
        val lab = oklab(image(width, height))
        val sample = DoubleArray((width * height + BITONAL_SAMPLE - 1) / BITONAL_SAMPLE * 3) {
            lab[it / 3 * BITONAL_SAMPLE * 3 + it % 3]
        }
        val centers = medianCut(sample, 2)
        if (centers.size < 6) return false
        val labels = kmeans(lab, centers)
        if (abs(centers[0] - centers[3]) < BITONAL_CONTRAST) return false
        val close = labels.indices.count { distance(lab, it, centers, labels[it]) < BITONAL_RADIUS * BITONAL_RADIUS }
        return close >= BITONAL_COVER * labels.size
    }

    /** Whether [raster] gives every cell the profile's color nearest to it, which no other colors improve on. */
    fun isExact(raster: PhotoRaster): Boolean =
        entries(image(raster.width, raster.height)).contentEquals(raster.entries)

    /**
     * The labels of line art with a little dark ink, or null for anything else. The nearest color would ask a cell to
     * be nearly all ink, which loses a line thinner than a cell. [palette] has the ink first.
     */
    private fun thinInkLabels(linear: DoubleArray, palette: IntArray, look: Im4Look): IntArray? {
        if (look != Im4Look.LineArt || palette.size != 2) return null
        fun luminance(rgb: DoubleArray, at: Int) = 0.2126 * rgb[at] + 0.7152 * rgb[at + 1] + 0.0722 * rgb[at + 2]
        val ink = luminance(linearOf4096(palette[0]), 0)
        val ground = luminance(linearOf4096(palette[1]), 0)
        val cover = DoubleArray(linear.size / 3) {
            ((ground - luminance(linear, it * 3)) / (ground - ink)).coerceIn(0.0, 1.0)
        }
        if (cover.average() >= THIN_INK) return null
        return IntArray(cover.size) { if (cover[it] >= INK_COVER) 0 else 1 }
    }

    /** The adjusted crop averaged down to [width] x [height] in linear light, 3 numbers a pixel. */
    private fun image(width: Int, height: Int): DoubleArray =
        images.getOrPut(width to height) { adjust(resample(width, height)) }

    /** The crop in linear light, reduced once, or null when it is small enough to resample from as it is. */
    private val reduced: Linear? by lazy {
        val across = right - left
        val down = bottom - top
        // Never under the reference size where the crop has that much, however long and thin it is.
        val scale =
            maxOf(
                BASE_SIDE / maxOf(across, down),
                minOf(1.0, reference.width / across),
                minOf(1.0, reference.height / down),
            )
        if (scale >= 1) {
            null
        } else {
            val width = (across * scale).roundToInt().coerceAtLeast(1)
            val height = (down * scale).roundToInt().coerceAtLeast(1)
            Linear(width, height, resampleSource(width, height))
        }
    }

    private class Linear(val width: Int, val height: Int, val pixels: DoubleArray)

    private fun resample(width: Int, height: Int): DoubleArray {
        val from = reduced ?: return resampleSource(width, height)
        val columns = spans(0.0, from.width.toDouble(), width, from.width)
        val rows = spans(0.0, from.height.toDouble(), height, from.height)
        return areaAverage(columns, rows) { line, at, column, row, weight ->
            val index = (row * from.width + column) * 3
            line[at] += weight * from.pixels[index]
            line[at + 1] += weight * from.pixels[index + 1]
            line[at + 2] += weight * from.pixels[index + 2]
        }
    }

    private fun resampleSource(width: Int, height: Int): DoubleArray {
        val image = photo.image
        val columns = spans(left, right, width, image.keptWidth)
        val rows = spans(top, bottom, height, image.keptHeight)
        return areaAverage(columns, rows) { line, at, column, row, weight ->
            val color = blend(image.pixels[row * image.keptWidth + column])
            line[at] += weight * LINEAR[color ushr 16 and 0xff]
            line[at + 1] += weight * LINEAR[color ushr 8 and 0xff]
            line[at + 2] += weight * LINEAR[color and 0xff]
        }
    }

    /** Averages over the cells of [columns] and [rows], [add] adding a source pixel to a line of cells. */
    private inline fun areaAverage(
        columns: List<Span>,
        rows: List<Span>,
        add: (line: DoubleArray, at: Int, column: Int, row: Int, weight: Double) -> Unit,
    ): DoubleArray {
        val width = columns.size
        val behind = linearOfArgb(intArrayOf(background))
        val result = DoubleArray(width * rows.size * 3)
        val line = DoubleArray(width * 3)
        var lineRow = -1
        for (y in rows.indices) {
            val span = rows[y]
            val start = y * width * 3
            for (i in 0 until width * 3) result[start + i] = span.outside * behind[i % 3]
            for (i in span.weights.indices) {
                val row = span.first + i
                if (lineRow != row) {
                    for (x in 0 until width) {
                        val across = columns[x]
                        for (channel in 0 until 3) line[x * 3 + channel] = across.outside * behind[channel]
                        for (k in across.weights.indices) add(line, x * 3, across.first + k, row, across.weights[k])
                    }
                    lineRow = row
                }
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
        Im4Look.LineArt -> lineArtPalette(entries(image(reference.width, reference.height)))

        else -> quantize(linear, colors)
    }

    /** Black and white, or the darkest and lightest color of a photo that has little contrast. */
    private fun lineArtPalette(entries: IntArray): IntArray {
        val found = entries.distinct()
        val lab = oklab(found.flatMap { linearOf4096(it).asList() }.toDoubleArray())
        val dark = found.indices.minBy { lab[it * 3] }
        val light = found.indices.maxBy { lab[it * 3] }
        return if (lab[light * 3] - lab[dark * 3] < LINE_ART_CONTRAST) {
            intArrayOf(found[dark], found[light]).distinct().toIntArray()
        } else {
            intArrayOf(BLACK, WHITE)
        }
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

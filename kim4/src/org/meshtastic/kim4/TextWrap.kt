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

private fun isSpace(c: Char) = c == ' ' || c == '\t' || c == '\u00a0' || c == '\u3000' || c in '\u2000'..'\u200b'

internal fun wrapText(text: String, width: Float, measureWidth: (String) -> Float): List<String> =
    text.replace("\r", "").split('\n').flatMap { wrapParagraph(it, width, measureWidth) }

/**
 * Adds up widths rather than measuring each line as it grows, so the cost stays in proportion to the text however many
 * words end up on one line.
 */
private fun wrapParagraph(paragraph: String, width: Float, measureWidth: (String) -> Float): List<String> {
    val lines = mutableListOf<String>()
    var start = 0
    var used = 0f
    var hasInk = false

    fun breakUnlessFits(from: Int, partWidth: Float) {
        if (!hasInk || used + partWidth <= width + TOLERANCE) return
        lines += paragraph.substring(start, from).trimEnd(::isSpace)
        start = from
        used = 0f
        hasInk = false
    }

    fun add(from: Int, partWidth: Float) {
        breakUnlessFits(from, partWidth)
        used += partWidth
        hasInk = true
    }
    var at = 0
    while (at < paragraph.length) {
        val end = paragraph.runEnd(at)
        val runWidth = measureWidth(paragraph.substring(at, end))
        if (isSpace(paragraph[at])) {
            used += runWidth
        } else {
            breakUnlessFits(at, runWidth)
            if (used + runWidth <= width + TOLERANCE) {
                add(at, runWidth)
            } else {
                // Wider than the room on a line of its own, so it breaks between characters.
                var from = at
                while (from < end) {
                    val to = from + if (paragraph[from].isHighSurrogate() && from + 1 < end) 2 else 1
                    add(from, measureWidth(paragraph.substring(from, to)))
                    from = to
                }
            }
        }
        at = end
    }
    lines += paragraph.substring(start).trimEnd(::isSpace)
    return lines
}

/** The end of the run of spaces, or of other characters, that starts at [from]. */
private fun String.runEnd(from: Int): Int {
    val space = isSpace(this[from])
    var end = from + 1
    while (end < length && isSpace(this[end]) == space) end++
    return end
}

/** Keeps a line that fits exactly from breaking on a rounding error. */
private const val TOLERANCE = 1e-3f

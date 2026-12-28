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

internal fun wrapText(text: String, width: Float, measurer: Im4TextMeasurer): List<String> =
    text.replace("\r", "").split('\n').flatMap { wrapParagraph(it, width, measurer) }

private fun wrapParagraph(paragraph: String, width: Float, measurer: Im4TextMeasurer): List<String> {
    val lines = mutableListOf<String>()
    var start = 0
    var hasInk = false
    var at = 0

    fun fits(end: Int) = measurer.width(paragraph.substring(start, end)) <= width

    fun breakBefore(index: Int) {
        lines += paragraph.substring(start, index)
        start = index
        hasInk = false
    }
    while (at < paragraph.length) {
        if (isSpace(paragraph[at])) {
            at++
            continue
        }
        var end = at
        while (end < paragraph.length && !isSpace(paragraph[end])) end++
        if (hasInk && !fits(end)) breakBefore(at)
        if (!fits(end)) {
            // Wider than the box, so break inside the word.
            while (at < end) {
                val next = at + if (paragraph[at].isHighSurrogate() && at + 1 < end) 2 else 1
                if (hasInk && !fits(next)) breakBefore(at)
                hasInk = true
                at = next
            }
        }
        hasInk = true
        at = end
    }
    lines += paragraph.substring(start)
    return lines
}

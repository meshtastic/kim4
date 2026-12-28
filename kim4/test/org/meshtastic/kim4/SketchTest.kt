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

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

private const val BLACK = 0xff000000.toInt()
private const val RED = 0xffff0000.toInt()

class SketchTest {
    @Test
    fun textNeedsAFontWithASize() {
        val builder = Im4SketchBuilder(64f, 64f)
        for (size in floatArrayOf(0f, -8f)) {
            assertFailsWith<IllegalArgumentException> { builder.text("a", 0f, 0f, size, BLACK) }
            assertFailsWith<IllegalArgumentException> {
                builder.text("a", 0f, 0f, size, BLACK, 0, 32f, Im4Align.Left)
            }
        }
    }

    @Test
    fun theTopmostElementIsHit() {
        val sketch =
            im4Sketch(100f, 100f) {
                rectangle(10f, 10f, 60f, 60f, BLACK, RED, 1f)
                rectangle(30f, 30f, 80f, 80f, BLACK, 0, 1f)
            }
        // Inside both, off the upper one's outline.
        assertEquals(0, sketch.elementAt(45f, 45f, 2f))
        // On the upper one's outline, inside the lower one.
        assertEquals(1, sketch.elementAt(30f, 45f, 2f))
        assertEquals(-1, sketch.elementAt(83.5f, 45f, 2f))
    }
}

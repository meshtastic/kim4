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

/**
 * A photo as cells: [entries] are rgb4096 values row by row, in [colors] colors. [error] and [structure] score it
 * against the photo.
 */
internal class PhotoRaster(
    val width: Int,
    val height: Int,
    val entries: IntArray,
    val colors: Int,
    val error: Double,
    val structure: Double,
)

internal class PhotoSource(photo: SketchPhoto, backgroundArgb: Int) {
    fun raster(width: Int, height: Int, colors: Int, lambda: Double, look: Im4Look): PhotoRaster = TODO()
}

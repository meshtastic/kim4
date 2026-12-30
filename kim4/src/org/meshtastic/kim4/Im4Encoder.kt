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

import kotlin.experimental.ExperimentalObjCName
import kotlin.jvm.JvmStatic
import kotlin.native.ObjCName

/** How a photo is turned into cells and colors. */
public enum class Im4Look {
    /** The encoder picks the look and weighs size against colors for this photo. */
    Automatic,

    /** A photograph: 4 to 16 colors in flat areas. */
    Photo,

    /** A logo, icon, screenshot or pixel art: the image's own few colors, hard edges. */
    Graphic,

    /** A drawing, document or code of one color on another, kept in the photo's own 2 colors. */
    @OptIn(ExperimentalObjCName::class)
    @ObjCName("lineArt")
    LineArt,

    /** A photograph in shades of gray. */
    @OptIn(ExperimentalObjCName::class)
    @ObjCName("blackAndWhite")
    BlackAndWhite,

    /** A photograph with a scattering of dots that suggests more colors. It is sent smaller. */
    Dithered,
}

/** What an encode may spend and how it should look. Immutable. Make one with [Im4EncodeOptionsBuilder]. */
public class Im4EncodeOptions internal constructor(
    /** The most bytes the encoding may take. */
    public val maxBytes: Int,
    /** How the photo is treated. */
    public val look: Im4Look,
    /** The number of photo colors asked for, 2 to 16, or 0 for the encoder's choice. */
    public val photoColors: Int,
    internal val base: Im4Document?,
) {
    /** Whether the encoding is drawn over a base document. */
    public val hasBase: Boolean
        get() = base != null

    override fun toString(): String =
        "Im4EncodeOptions(maxBytes=$maxBytes, look=$look, photoColors=$photoColors, hasBase=$hasBase)"
}

/**
 * Builds an [Im4EncodeOptions].
 *
 * @throws IllegalArgumentException when [maxBytes] is under [Im4Encoder.MIN_BYTES].
 */
public class Im4EncodeOptionsBuilder(private val maxBytes: Int) {
    private var look = Im4Look.Automatic
    private var photoColors = 0
    private var base: Im4Document? = null

    init {
        require(maxBytes >= Im4Encoder.MIN_BYTES) { "maxBytes is under ${Im4Encoder.MIN_BYTES}" }
    }

    /** How the photo is treated. [Im4Look.Automatic] until set. */
    public fun look(look: Im4Look) {
        this.look = look
    }

    /**
     * Fixes the number of photo colors, 2 to 16; 0, the default, lets the encoder choose.
     *
     * A fixed number is a hard limit, for a caller who wants that many colors. A UI which remembers a person's pick
     * should keep the default and choose among the encoding and the alternatives by their
     * [photoColors][Im4Encoding.photoColors].
     *
     * @throws IllegalArgumentException for any other number.
     */
    public fun photoColors(colors: Int) {
        require(colors == 0 || colors in 2..16) { "photoColors is 0 or 2 to 16" }
        photoColors = colors
    }

    /**
     * Draws the encoding over [base], an image received earlier: nothing is painted behind the sketch, the sketch
     * takes the base's shape, and [Im4Encoding.baseId] names the base. A sketch with a photo cannot have a base.
     */
    @ExperimentalIm4Api
    public fun base(base: Im4Document) {
        this.base = base
    }

    public fun build(): Im4EncodeOptions = Im4EncodeOptions(maxBytes, look, photoColors, base)
}

/** Encodes im4, the Meshtastic format for a small vector and raster image in one packet. */
@MustUseReturnValues
public object Im4Encoder {
    /** The smallest `maxBytes` accepted. */
    public const val MIN_BYTES: Int = 16

    /**
     * Starts encoding [sketch]. Nothing is computed until [Im4EncodeSession.advance] is called.
     *
     * @throws IllegalArgumentException when [sketch] is empty, or has a photo and [options] a base.
     */
    @JvmStatic
    public fun start(sketch: Im4Sketch, options: Im4EncodeOptions): Im4EncodeSession {
        requireEncodable(sketch, options)
        return Im4EncodeSession(Fitter(sketch, options))
    }

    /**
     * Encodes [sketch] to the end: [start], then [Im4EncodeSession.advance] until it is finished.
     *
     * @throws IllegalArgumentException as [start] does.
     */
    @JvmStatic
    public fun fit(sketch: Im4Sketch, options: Im4EncodeOptions): Im4EncodeResult {
        val session = start(sketch, options)
        while (!session.isFinished) session.advance()
        return session.result
    }

    /**
     * [fit] with [Im4Look.Automatic] in at most [maxBytes] bytes.
     *
     * @throws IllegalArgumentException when [sketch] is empty or [maxBytes] is under [MIN_BYTES].
     */
    @JvmStatic
    public fun fit(sketch: Im4Sketch, maxBytes: Int): Im4EncodeResult =
        fit(sketch, Im4EncodeOptionsBuilder(maxBytes).build())
}

private fun requireEncodable(sketch: Im4Sketch, options: Im4EncodeOptions) {
    require(!sketch.isEmpty) { "The sketch is empty" }
    require(!sketch.hasPhoto || !options.hasBase) { "A sketch with a photo cannot have a base" }
}

/**
 * One encode in progress. Call [advance] in a loop off the main thread, and show [result] whenever it returns true:
 * the first result arrives quickly and later ones are better. Read [isRefined] after the loop too, since a step can
 * set it without changing [result]. Stop calling to abandon the encode, or call [cancel] from another thread.
 *
 * Use it from one thread at a time; only [cancel] and [restart] are safe from any thread.
 */
public class Im4EncodeSession internal constructor(private val fitter: Fitter) {
    /** The best result so far. [Im4EncodeResult.Pending] until the first step that produces one. */
    public val result: Im4EncodeResult
        get() = fitter.result

    /** Whether there is nothing left to try, or [cancel] was called. */
    public val isFinished: Boolean
        get() = fitter.isFinished

    /** Whether [result] has had the thorough search, so that it is what [Im4Encoder.fit] would return. */
    public val isRefined: Boolean
        get() = fitter.isRefined

    /**
     * Does one step, at most one attempt at encoding. Returns whether [result] changed.
     * Does nothing and returns false when [isFinished].
     */
    public fun advance(): Boolean = fitter.advance()

    /** Makes the next [advance] finish the session. Safe from any thread, and safe to call twice. */
    public fun cancel() {
        fitter.cancel()
    }

    /**
     * Cancels this session and starts one for [sketch], an edit of its sketch, with the same options. When the photo,
     * its crop and adjustments, the background and the sketch's size are unchanged, the new session reuses the work
     * done on them and tries the previous winner first, so that its first result comes sooner. It ends with what
     * [Im4Encoder.fit] would return. Do not call [advance] on this session afterwards; a step already running on
     * another thread is harmless.
     *
     * @throws IllegalArgumentException as [Im4Encoder.start] does, and then this session goes on.
     */
    public fun restart(sketch: Im4Sketch): Im4EncodeSession {
        requireEncodable(sketch, fitter.options)
        fitter.cancel()
        return Im4EncodeSession(fitter.restarted(sketch))
    }
}

/** What an encode has made of a sketch. */
@MustUseReturnValues
public sealed interface Im4EncodeResult {
    /** The encoding to send, or null when there is none. */
    public val encodingOrNull: Im4Encoding?
        get() = null

    /** The smallest attempt at a sketch that does not fit, or null. */
    public val closestOrNull: Im4Encoding?
        get() = null

    /** No attempt has finished yet. */
    public class Pending internal constructor() : Im4EncodeResult {
        override fun toString(): String = "Pending"
    }

    /**
     * The sketch fits. Send [encoding]. [alternatives] are other encodings that also fit and look different: more
     * cells with fewer colors, or the reverse. It never holds [encoding] and may be empty.
     */
    public class Encoded internal constructor(
        public val encoding: Im4Encoding,
        public val alternatives: List<Im4Encoding>,
    ) : Im4EncodeResult {
        override val encodingOrNull: Im4Encoding
            get() = encoding

        override fun toString(): String = "Encoded($encoding, ${alternatives.size} alternatives)"
    }

    /** Nothing fits. [closest] is the smallest attempt, or null when every attempt passes a limit of the format. */
    public class TooBig internal constructor(public val closest: Im4Encoding?) : Im4EncodeResult {
        override val closestOrNull: Im4Encoding?
            get() = closest

        override fun toString(): String = "TooBig($closest)"
    }
}

/** One encoding of a sketch, and what it gave up to get there. Immutable. */
public class Im4Encoding internal constructor(
    private val bytes: ByteArray,
    /** What a receiver draws: these bytes decoded. Its width and height are the size in cells. */
    public val document: Im4Document,
    /** How many photo colors the encoding uses, which can be fewer than were asked for. 0 without a photo. */
    public val photoColors: Int,
    /** Whether strokes were simplified, or the grid made coarser, beyond the first attempt. */
    public val simplified: Boolean,
    /** The value for `PacketMedia.im4_base`, or 0 when the encoding has no base. */
    public val baseId: Int,
    /** The look the photo was made with, never [Im4Look.Automatic], or null without a photo. */
    public val look: Im4Look?,
    /**
     * About how many bytes each element of the sketch takes, by element index, 0 for one that draws nothing. The photo
     * and the header are not counted. Each is rounded up, and an element may be written as a repeat of another or
     * share a command with its neighbors, so removing it can save more or less than this.
     */
    public val elementBytes: List<Int>,
) {
    /** How many bytes it takes. */
    public val byteCount: Int
        get() = bytes.size

    /** A copy of the document, for the `im4` field of a `PacketMedia` message. */
    public fun toByteArray(): ByteArray = bytes.copyOf()

    override fun toString(): String = "Im4Encoding($byteCount bytes, $document)"
}

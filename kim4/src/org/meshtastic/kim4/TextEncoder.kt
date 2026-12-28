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

private const val SPACE = 0x20
private const val LINE_FEED = 0x0a
private const val NO_LANGUAGE = 7
private const val UTF8_RUN_BYTES = 32
private const val PUNCTUATION_BITS = 8
private const val PRIMARY_BITS = 7
private const val EXTENSION_BITS = 9
private const val SHIFT_BITS = 5
private const val TOGGLE_LANGUAGE_BITS = 6
private const val SWITCH_LANGUAGE_BITS = 17
private const val UTF8_RUN_OVERHEAD_BITS = 14
private const val CASE_MODE_BITS = 9

/** The bits of [text] as Im4Txt, in the order they are sent: the shortest of the language models and raw UTF-8. */
internal fun encodeText(text: String): BooleanArray {
    val runes = normalize(text)
    val letters = Letters(runes, Casing.of(runes))
    var best: Built? = null

    fun consider(first: Int, second: Int?, plan: Plan?) {
        val built = Built(first, second, plan)
        if (best.let { it == null || built.isBetterThan(it) }) best = built
    }
    // Two languages plan alike whichever starts, so each pair shares what it has worked out.
    for (low in TXT_MODELS.indices) {
        consider(low, null, Planner(letters, low, LANGUAGE_NONE).plan(low))
        for (high in low + 1 until TXT_MODELS.size) {
            val planner = Planner(letters, low, high)
            consider(low, high, planner.plan(low))
            consider(high, low, planner.plan(high))
        }
    }
    val chosen = checkNotNull(best) { "There is no language model" }
    val planned = TextBits()
    planned.header(chosen.first, chosen.second ?: NO_LANGUAGE)
    var plan = chosen.plan
    while (plan != null) {
        letters.write(planned, plan)
        plan = plan.rest
    }
    val raw = rawUtf8(runes)
    val rawBytes = (raw.size + 7) / 8
    val plannedBytes = (planned.size + 7) / 8
    val useRaw = if (rawBytes != plannedBytes) rawBytes < plannedBytes else raw.size < planned.size
    return if (useRaw) raw.toBooleanArray() else planned.toBooleanArray()
}

private fun rawUtf8(runes: IntArray): TextBits {
    val bits = TextBits()
    bits.header(NO_LANGUAGE, 1)
    bits.add(0, 4)
    utf8(runes, 0, runes.size).forEach { bits.add(it.toInt() and 0xff, 8) }
    return bits
}

/** Im4Txt packs each field most significant bit first. */
private class TextBits {
    private val bits = mutableListOf<Boolean>()

    val size: Int
        get() = bits.size

    fun add(value: Int, count: Int) {
        for (shift in count - 1 downTo 0) bits += value ushr shift and 1 != 0
    }

    /** Version 1, model generation 0, then the two language fields. */
    fun header(first: Int, second: Int) {
        add(1, 3)
        add(0, 3)
        add(first, 3)
        add(second, 3)
    }

    fun toBooleanArray(): BooleanArray = bits.toBooleanArray()
}

private const val LANGUAGE_NONE = -1

// A node's context: the start, after punctuation, or FIRST_SYMBOL plus the symbol last written.
private const val AT_START = 0
private const val AFTER_PUNCTUATION = 1
private const val FIRST_SYMBOL = 2
private const val CONTEXTS = 66

/** What each model makes of each character, worked out once for all language pairs. */
private class Letters(val runes: IntArray, private val casing: Casing) {
    val languages = TXT_MODELS.size

    val punctuation = IntArray(runes.size) { TXT_PUNCTUATION.indexOf(runes[it]) }

    /** The symbol each model writes a character as, or -1. */
    private val symbols =
        IntArray(runes.size * languages) {
            val model = TXT_MODELS[it % languages]
            val position = it / languages
            val rune = model.normalize(runes[position])
            if (rune == null || (position in casing.shifts && model.caseOf(rune) == null)) -1 else model.indexOf(rune)
        }

    val supported =
        BooleanArray(runes.size) { position ->
            punctuation[position] >= 0 || TXT_MODELS.any { it.normalize(runes[position]) != null }
        }

    fun symbol(position: Int, language: Int): Int = symbols[position * languages + language]

    fun shifted(position: Int): Boolean = position in casing.shifts

    fun togglesCaps(position: Int): Boolean = position in casing.toggles

    /** Writes the tokens of the first step of [plan]. */
    fun write(out: TextBits, plan: Plan) {
        val value = plan.choice ushr KIND_BITS
        when (plan.choice and (1 shl KIND_BITS) - 1) {
            KIND_PUNCTUATION -> {
                out.add(6, 3)
                out.add(value, 5)
            }

            KIND_RUN -> {
                val run = utf8(runes, plan.position, value)
                control(out, 2)
                out.add(run.size - 1, 5)
                run.forEach { out.add(it.toInt() and 0xff, 8) }
            }

            else -> writeSymbol(out, value)
        }
    }

    private fun writeSymbol(out: TextBits, value: Int) {
        val language = value and 7
        val symbol = value ushr 3 and 63
        val rank = (value ushr 9 and 7) - 1
        val reach = value ushr 12 and 3
        if (reach == REACH_TOGGLED) out.add(62, 6)
        if (reach == REACH_SWITCHED) {
            control(out, 0)
            out.add(language, 8)
        }
        if (value and (1 shl 14) != 0) control(out, 3)
        if (value and (1 shl 15) != 0) out.add(30, 5)
        val primary = TXT_MODELS[language].primaryCount
        when {
            // Ranks 0 to 3 are 00, 010, 0110 and 0111.
            rank == 0 -> out.add(0, 2)

            rank == 1 -> out.add(2, 3)

            rank > 1 -> out.add(rank + 4, 4)

            symbol < primary -> {
                out.add(2, 2)
                out.add(symbol, 5)
            }

            else -> {
                out.add(14, 4)
                out.add(symbol - primary, 5)
            }
        }
    }

    private fun control(out: TextBits, code: Int) {
        out.add(63, 6)
        out.add(code, 3)
    }

    /** Where [symbol] stands among the four predictions of [context], or -1. */
    fun rankOf(language: Int, symbol: Int, context: Int): Int {
        val model = TXT_MODELS[language]
        val rune = TXT_RUNES[model.symbolOffset + symbol]
        for (rank in 0 until 4) {
            val predicted =
                when (context) {
                    AT_START -> model.startTop4[rank]
                    AFTER_PUNCTUATION -> model.punctuationStartTop4[rank]
                    else -> TXT_TOP4[model.top4Offset + (context - FIRST_SYMBOL) * 4 + rank]
                }
            if (TXT_RUNES[model.symbolOffset + predicted] == rune) return rank
        }
        return -1
    }

    companion object {
        /** A symbol token: 3 bits of language, 6 of symbol, 3 of rank, 2 of reach, then caps lock and shift. */
        fun pack(language: Int, symbol: Int, rank: Int, reach: Int, caps: Boolean, shift: Boolean): Int {
            val flags = (if (caps) 1 shl 14 else 0) or (if (shift) 1 shl 15 else 0)
            val value = language or (symbol shl 3) or (rank + 1 shl 9) or (reach shl 12) or flags
            return KIND_SYMBOL or (value shl KIND_BITS)
        }
    }
}

// How a token takes its characters, packed into Plan.choice from the low bits up.
private const val KIND_SYMBOL = 0
private const val KIND_PUNCTUATION = 1
private const val KIND_RUN = 2
private const val KIND_BITS = 2
private const val REACH_TOGGLED = 1
private const val REACH_SWITCHED = 2

/**
 * The best way to encode the text from one point: [choice] takes the characters from [position], then comes [rest].
 */
private class Plan(
    val characters: Int,
    val bits: Int,
    val tokenCount: Int,
    val switches: Int,
    val top4Hits: Int,
    val position: Int,
    val choice: Int,
    val rest: Plan?,
)

private class Built(val first: Int, val second: Int?, val plan: Plan?) {
    fun isBetterThan(other: Built): Boolean = ORDER.compare(this, other) < 0

    private companion object {
        val ORDER: Comparator<Built> =
            compareByDescending<Built> { it.plan?.characters ?: 0 }
                .thenBy { it.plan?.bits ?: 0 }
                .thenBy { it.plan?.switches ?: 0 }
                .thenBy { if (it.second == null) 1 else 2 }
                .thenBy { it.first }
                .thenBy { it.second ?: Int.MAX_VALUE }
    }
}

/** Plans the text for the languages [low] and [high], the latter [LANGUAGE_NONE] when there is one language. */
private class Planner(private val letters: Letters, private val low: Int, private val high: Int) {
    private val size = letters.runes.size
    private val memo = arrayOfNulls<Plan>(size * letters.languages * CONTEXTS)
    private val pending = mutableListOf<Int>()

    // The best candidate of the node being worked out, and whether every candidate's rest was known.
    private var complete = true
    private var characters = 0
    private var bits = 0
    private var tokens = 0
    private var switches = 0
    private var hits = 0
    private var choice = 0
    private var rest: Plan? = null

    // An explicit stack, so that a long text does not overflow the call stack.
    fun plan(language: Int): Plan? {
        if (size == 0) return null
        val root = node(0, language, AT_START)
        pending += root
        while (pending.isNotEmpty()) {
            val node = pending.last()
            if (memo[node] != null) {
                pending.removeAt(pending.lastIndex)
                continue
            }
            val depth = pending.size
            val position = node / CONTEXTS / letters.languages
            complete = true
            characters = 0
            candidates(position, node / CONTEXTS % letters.languages, node % CONTEXTS)
            if (complete) {
                memo[node] = Plan(characters, bits, tokens, switches, hits, position, choice, rest)
                pending.removeAt(depth - 1)
            }
        }
        return memo[root]
    }

    private fun node(position: Int, language: Int, context: Int) =
        (position * letters.languages + language) * CONTEXTS + context

    /** The ways to write the character at [position]: punctuation, then the current, other and remaining languages. */
    private fun candidates(position: Int, language: Int, context: Int) {
        val punctuation = letters.punctuation[position]
        if (punctuation >= 0) punctuation(position, language, context, punctuation)
        symbol(position, language, context, 0)
        val toggled =
            when {
                high == LANGUAGE_NONE -> LANGUAGE_NONE
                language == low -> high
                language == high -> low
                else -> LANGUAGE_NONE
            }
        if (toggled != LANGUAGE_NONE) symbol(position, toggled, AT_START, REACH_TOGGLED)
        for (other in 0 until letters.languages) {
            if (other != language && other != toggled) symbol(position, other, AT_START, REACH_SWITCHED)
        }
        // No character was covered, so no model and no punctuation can take this one.
        if (complete && characters == 0) utf8Run(position, language)
    }

    private fun punctuation(position: Int, language: Int, context: Int, id: Int) {
        val rune = letters.runes[position]
        val after =
            when {
                rune == LINE_FEED -> AT_START
                rune != SPACE -> AFTER_PUNCTUATION
                context >= FIRST_SYMBOL -> context
                else -> AT_START
            }
        offer(position + 1, language, after, 1, PUNCTUATION_BITS, 1, 0, 0, KIND_PUNCTUATION or (id shl KIND_BITS))
    }

    /** The character as a symbol of [language], when that model can write it. */
    private fun symbol(position: Int, language: Int, context: Int, reach: Int) {
        val symbol = letters.symbol(position, language)
        if (symbol < 0) return
        val rank = letters.rankOf(language, symbol, context)
        val caps = letters.togglesCaps(position)
        val shift = letters.shifted(position)
        var cost =
            when {
                rank >= 0 -> minOf(rank + 2, 4)
                symbol < TXT_MODELS[language].primaryCount -> PRIMARY_BITS
                else -> EXTENSION_BITS
            }
        var count = 1
        if (reach != 0) {
            cost += if (reach == REACH_TOGGLED) TOGGLE_LANGUAGE_BITS else SWITCH_LANGUAGE_BITS
            count++
        }
        if (caps) {
            cost += CASE_MODE_BITS
            count++
        }
        if (shift) {
            cost += SHIFT_BITS
            count++
        }
        val packed = Letters.pack(language, symbol, rank, reach, caps, shift)
        val switched = if (reach == 0) 0 else 1
        val hit = if (rank >= 0) 1 else 0
        offer(position + 1, language, FIRST_SYMBOL + symbol, 1, cost, count, switched, hit, packed)
    }

    /** The characters from [position] that no model has, as UTF-8. */
    private fun utf8Run(position: Int, language: Int) {
        var end = position
        var length = 0
        while (end < size && !letters.supported[end]) {
            length += utf8(letters.runes, end, end + 1).size
            if (length > UTF8_RUN_BYTES && end > position) break
            end++
        }
        // A character that needs a shift no model can give still goes out, alone.
        if (end == position) end++
        val cost = UTF8_RUN_OVERHEAD_BITS + utf8(letters.runes, position, end).size * 8
        offer(end, language, AT_START, end - position, cost, 1, 0, 0, KIND_RUN or (end shl KIND_BITS))
    }

    /**
     * Takes the candidate if it beats the best so far by characters covered, then bits, tokens, language switches and
     * predictions. The first of equals stays.
     */
    private fun offer(
        next: Int,
        language: Int,
        context: Int,
        covers: Int,
        cost: Int,
        count: Int,
        switched: Int,
        hit: Int,
        packed: Int,
    ) {
        var after: Plan? = null
        if (next < size) {
            val node = node(next, language, context)
            after = memo[node]
            if (after == null) {
                pending += node
                complete = false
            }
        }
        if (!complete) return
        val allCharacters = covers + (after?.characters ?: 0)
        val allBits = cost + (after?.bits ?: 0)
        val allTokens = count + (after?.tokenCount ?: 0)
        val allSwitches = switched + (after?.switches ?: 0)
        val allHits = hit + (after?.top4Hits ?: 0)
        val wins =
            when {
                characters == 0 -> true
                allCharacters != characters -> allCharacters > characters
                allBits != bits -> allBits < bits
                allTokens != tokens -> allTokens < tokens
                allSwitches != switches -> allSwitches < switches
                else -> allHits > hits
            }
        if (wins) {
            characters = allCharacters
            bits = allBits
            tokens = allTokens
            switches = allSwitches
            hits = allHits
            choice = packed
            rest = after
        }
    }
}

private fun TxtModel.indexOf(rune: Int): Int {
    for (i in primaryCount + extensionCount - 1 downTo 0) if (TXT_RUNES[symbolOffset + i] == rune) return i
    return -1
}

/** The uppercase form of the symbol [rune], or null when it has none. */
private fun TxtModel.caseOf(rune: Int): Int? {
    for (i in 0 until caseCount) if (TXT_RUNES[caseOffset + i * 2] == rune) return TXT_RUNES[caseOffset + i * 2 + 1]
    return null
}

/** [rune] as a symbol of this model, lowercased if need be. */
private fun TxtModel.normalize(rune: Int): Int? {
    if (indexOf(rune) >= 0) return rune
    for (i in 0 until caseCount) if (TXT_RUNES[caseOffset + i * 2 + 1] == rune) return TXT_RUNES[caseOffset + i * 2]
    return null
}

/** Where to switch caps lock and where to shift one letter, chosen apart from the languages. */
private class Casing(val toggles: Set<Int>, val shifts: Set<Int>) {
    private data class Cost(val bits: Int, val toggles: Int, val shifts: Int) {
        fun isUnder(other: Cost?): Boolean =
            other == null || compareValuesBy(this, other, { it.bits }, { it.toggles }, { it.shifts }) < 0
    }

    companion object {
        fun of(runes: IntArray): Casing {
            val positions = mutableListOf<Int>()
            val upper = mutableListOf<Boolean>()
            runes.forEachIndexed { position, rune ->
                val model = TXT_MODELS.firstOrNull { m -> m.normalize(rune)?.let(m::caseOf) != null }
                if (model != null) {
                    positions += position
                    upper += model.normalize(rune) != rune
                }
            }
            if (positions.isEmpty()) return Casing(emptySet(), emptySet())

            // The cheapest cost of ending each letter with caps off (0) and on (1), and the state it came from.
            var costs = arrayOf<Cost?>(Cost(0, 0, 0), null)
            val from = mutableListOf<IntArray>()
            for (wantsUpper in upper) {
                val next = arrayOfNulls<Cost>(2)
                val came = IntArray(2)
                for (before in 0..1) {
                    val cost = costs[before] ?: continue
                    for (after in 0..1) {
                        val toggle = if (before != after) 1 else 0
                        val shift = if (wantsUpper != (after == 1)) 1 else 0
                        val candidate =
                            Cost(
                                cost.bits + toggle * CASE_MODE_BITS + shift * SHIFT_BITS,
                                cost.toggles + toggle,
                                cost.shifts + shift,
                            )
                        if (candidate.isUnder(next[after])) {
                            next[after] = candidate
                            came[after] = before
                        }
                    }
                }
                costs = next
                from += came
            }

            var state = if (checkNotNull(costs[0]).isUnder(costs[1])) 0 else 1
            val toggles = mutableSetOf<Int>()
            val shifts = mutableSetOf<Int>()
            for (i in positions.indices.reversed()) {
                val before = from[i][state]
                if (before != state) toggles += positions[i]
                if (upper[i] != (state == 1)) shifts += positions[i]
                state = before
            }
            return Casing(toggles, shifts)
        }
    }
}

// The pairs of a letter and a combining mark that the models have as one letter.
private val COMPOSED: Map<String, Char> =
    listOf(
        "a\u0300\u00e0 a\u0302\u00e2 A\u0300\u00c0 A\u0302\u00c2 c\u0327\u00e7 C\u0327\u00c7",
        "e\u0300\u00e8 e\u0301\u00e9 e\u0302\u00ea e\u0308\u00eb E\u0300\u00c8 E\u0301\u00c9 E\u0302\u00ca E\u0308\u00cb",
        "i\u0300\u00ec i\u0302\u00ee i\u0308\u00ef I\u0300\u00cc I\u0302\u00ce I\u0308\u00cf",
        "o\u0302\u00f4 o\u0308\u00f6 O\u0302\u00d4 O\u0308\u00d6",
        "u\u0300\u00f9 u\u0302\u00fb u\u0308\u00fc U\u0300\u00d9 U\u0302\u00db U\u0308\u00dc",
        "\u0435\u0308\u0451 \u0415\u0308\u0401 \u0438\u0306\u0439 \u0418\u0306\u0419",
        "\u0456\u0308\u0457 \u0406\u0308\u0407 \u0443\u0306\u045e \u0423\u0306\u040e",
    ).flatMap { it.split(' ') }.associate { it.substring(0, 2) to it[2] }

/** The code points of [text] with line breaks as line feeds and the models' letters composed. */
private fun normalize(text: String): IntArray {
    val runes = codePoints(text.replace("\r\n", "\n").replace('\r', '\n'))
    val out = mutableListOf<Int>()
    var i = 0
    while (i < runes.size) {
        val composed =
            if (i + 1 < runes.size && runes[i] <= 0xffff && runes[i + 1] <= 0xffff) {
                COMPOSED["${runes[i].toChar()}${runes[i + 1].toChar()}"]
            } else {
                null
            }
        if (composed != null) {
            out += composed.code
            i += 2
        } else {
            out += runes[i]
            i++
        }
    }
    return out.toIntArray()
}

private fun codePoints(text: String): IntArray {
    val out = mutableListOf<Int>()
    var i = 0
    while (i < text.length) {
        val high = text[i]
        val low = if (i + 1 < text.length) text[i + 1] else null
        if (high.isHighSurrogate() && low != null && low.isLowSurrogate()) {
            out += 0x10000 + ((high.code - 0xd800) shl 10) + (low.code - 0xdc00)
            i += 2
        } else {
            out += high.code
            i++
        }
    }
    return out.toIntArray()
}

/** The code points from [start] to [end] as UTF-8. A lone surrogate becomes U+FFFD, on every target. */
private fun utf8(runes: IntArray, start: Int, end: Int): ByteArray {
    val out = mutableListOf<Byte>()
    fun tail(rune: Int, shift: Int) {
        out += (0x80 or (rune ushr shift and 0x3f)).toByte()
    }
    for (i in start until end) {
        val rune = if (runes[i] in 0xd800..0xdfff) 0xfffd else runes[i]
        when {
            rune < 0x80 -> out += rune.toByte()

            rune < 0x800 -> {
                out += (0xc0 or (rune ushr 6)).toByte()
                tail(rune, 0)
            }

            rune < 0x10000 -> {
                out += (0xe0 or (rune ushr 12)).toByte()
                tail(rune, 6)
                tail(rune, 0)
            }

            else -> {
                out += (0xf0 or (rune ushr 18)).toByte()
                tail(rune, 12)
                tail(rune, 6)
                tail(rune, 0)
            }
        }
    }
    return out.toByteArray()
}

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
private const val SHIFT_BITS = 5
private const val TOGGLE_LANGUAGE_BITS = 6
private const val SWITCH_LANGUAGE_BITS = 17
private const val UTF8_RUN_OVERHEAD_BITS = 14
private const val CASE_MODE_BITS = 9

/** The bits of [text] as Im4Txt, in the order they are sent: the shortest of the language models and raw UTF-8. */
internal fun encodeText(text: String): BooleanArray {
    val runes = normalize(text)
    val casing = Casing.of(runes)
    var best: Built? = null
    for (first in TXT_MODELS.indices) {
        for (second in TXT_MODELS.indices + null) {
            if (second == first) continue
            val built = Built(first, second, Planner(runes, casing, first, second).plan())
            if (best == null || built.isBetterThan(best)) best = built
        }
    }
    val chosen = checkNotNull(best) { "There is no language model" }
    val planned = TextBits()
    planned.header(chosen.first, chosen.second ?: NO_LANGUAGE)
    var token = chosen.plan.tokens
    while (token != null) {
        token.write(planned)
        token = token.next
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

/** One token of a plan, and those after it. */
private class Token(val kind: Kind, val value: Int, val next: Token?, val bytes: ByteArray? = null) {
    enum class Kind {
        Top4,
        Primary,
        Punctuation,
        Extension,
        Shift,
        ToggleLanguage,
        SwitchLanguage,
        ToggleCaseMode,
        Utf8Run,
    }

    fun write(out: TextBits) {
        when (kind) {
            // Ranks 0 to 3 are 00, 010, 0110 and 0111.
            Kind.Top4 ->
                when (value) {
                    0 -> out.add(0, 2)
                    1 -> out.add(2, 3)
                    else -> out.add(value + 4, 4)
                }

            Kind.Primary -> {
                out.add(2, 2)
                out.add(value, 5)
            }

            Kind.Punctuation -> {
                out.add(6, 3)
                out.add(value, 5)
            }

            Kind.Extension -> {
                out.add(14, 4)
                out.add(value, 5)
            }

            Kind.Shift -> out.add(30, 5)

            Kind.ToggleLanguage -> out.add(62, 6)

            Kind.SwitchLanguage -> {
                control(out, 0)
                out.add(value, 8)
            }

            Kind.ToggleCaseMode -> control(out, 3)

            Kind.Utf8Run -> {
                val run = checkNotNull(bytes) { "A run has bytes" }
                control(out, 2)
                out.add(run.size - 1, 5)
                run.forEach { out.add(it.toInt() and 0xff, 8) }
            }
        }
    }

    private fun control(out: TextBits, code: Int) {
        out.add(63, 6)
        out.add(code, 3)
    }
}

/** How a run of the text is best encoded, and what that costs. */
private class Plan(
    val characters: Int,
    val bits: Int,
    val tokenCount: Int,
    val switches: Int,
    val top4Hits: Int,
    val tokens: Token?,
) {
    fun prepend(
        kind: Token.Kind,
        value: Int,
        cost: Int,
        covers: Int = 0,
        switched: Int = 0,
        hits: Int = 0,
        bytes: ByteArray? = null,
    ) = Plan(
        characters + covers,
        bits + cost,
        tokenCount + 1,
        switches + switched,
        top4Hits + hits,
        Token(kind, value, tokens, bytes),
    )
}

private val PLAN_ORDER: Comparator<Plan> =
    compareByDescending<Plan> { it.characters }
        .thenBy { it.bits }
        .thenBy { it.tokenCount }
        .thenBy { it.switches }
        .thenByDescending { it.top4Hits }

private class Built(val first: Int, val second: Int?, val plan: Plan) {
    fun isBetterThan(other: Built): Boolean = ORDER.compare(this, other) < 0

    private companion object {
        val ORDER: Comparator<Built> =
            compareByDescending<Built> { it.plan.characters }
                .thenBy { it.plan.bits }
                .thenBy { it.plan.switches }
                .thenBy { if (it.second == null) 1 else 2 }
                .thenBy { it.first }
                .thenBy { it.second ?: Int.MAX_VALUE }
    }
}

/** What the next symbol is predicted from: the start, punctuation, or the symbol [previous]. */
private data class Context(val previous: Int) {
    companion object {
        val Start = Context(-1)
        val AfterPunctuation = Context(-2)
    }
}

private data class Node(val position: Int, val language: Int, val context: Context)

/** One way to encode the character at a node: [wrap] puts its tokens before the plan of the rest. */
private class Step(val rest: Node, val wrap: (Plan) -> Plan)

private class Planner(
    private val runes: IntArray,
    private val casing: Casing,
    private val first: Int,
    private val second: Int?,
) {
    private val memo = HashMap<Node, Plan>()

    // An explicit stack, so that a long text does not overflow the call stack.
    fun plan(): Plan {
        val root = Node(0, first, Context.Start)
        val pending = mutableListOf(root)
        while (pending.isNotEmpty()) {
            val node = pending.last()
            if (node.position >= runes.size || node in memo) {
                pending.removeAt(pending.lastIndex)
                continue
            }
            val steps = steps(node)
            val missing = steps.filter { it.rest.position < runes.size && it.rest !in memo }
            if (missing.isEmpty()) {
                memo[node] = steps.map { it.wrap(planOf(it.rest)) }.minWith(PLAN_ORDER)
                pending.removeAt(pending.lastIndex)
            } else {
                missing.forEach { pending += it.rest }
            }
        }
        return planOf(root)
    }

    private fun planOf(node: Node): Plan =
        if (node.position >= runes.size) Plan(0, 0, 0, 0, 0, null) else memo.getValue(node)

    private fun steps(node: Node): List<Step> {
        val position = node.position
        val rune = runes[position]
        val steps = mutableListOf<Step>()
        val punctuation = TXT_PUNCTUATION.indexOf(rune)
        if (punctuation >= 0) {
            val context =
                when {
                    rune == LINE_FEED -> Context.Start
                    rune != SPACE -> Context.AfterPunctuation
                    node.context.previous >= 0 -> node.context
                    else -> Context.Start
                }
            steps +=
                Step(Node(position + 1, node.language, context)) {
                    it.prepend(Token.Kind.Punctuation, punctuation, PUNCTUATION_BITS, covers = 1)
                }
        }
        symbol(position, node.language, node.context)?.let { steps += it }
        val toggled =
            when {
                second == null -> null
                node.language == first -> second
                node.language == second -> first
                else -> null
            }
        if (toggled != null) {
            symbol(position, toggled, Context.Start)?.let { step ->
                steps +=
                    Step(step.rest) {
                        step.wrap(it).prepend(Token.Kind.ToggleLanguage, 0, TOGGLE_LANGUAGE_BITS, switched = 1)
                    }
            }
        }
        for (other in TXT_MODELS.indices) {
            if (other == node.language || other == toggled) continue
            symbol(position, other, Context.Start)?.let { step ->
                steps +=
                    Step(step.rest) {
                        step.wrap(it).prepend(Token.Kind.SwitchLanguage, other, SWITCH_LANGUAGE_BITS, switched = 1)
                    }
            }
        }
        if (steps.isEmpty()) steps += utf8Run(position, node.language)
        return steps
    }

    /** The character as a symbol of [language], or null when that model cannot write it. */
    private fun symbol(position: Int, language: Int, context: Context): Step? {
        val model = TXT_MODELS[language]
        val rune = model.normalize(runes[position]) ?: return null
        val shift = position in casing.shifts
        if (shift && model.caseOf(rune) == null) return null
        val at = model.indexOf(rune)
        val rank = model.rankOf(rune, context)
        val kind: Token.Kind
        val value: Int
        val cost: Int
        if (rank >= 0) {
            kind = Token.Kind.Top4
            value = rank
            cost = minOf(rank + 2, 4)
        } else if (at < model.primaryCount) {
            kind = Token.Kind.Primary
            value = at
            cost = 7
        } else {
            kind = Token.Kind.Extension
            value = at - model.primaryCount
            cost = 9
        }
        val toggle = position in casing.toggles
        return Step(Node(position + 1, language, Context(rune))) {
            var plan = it.prepend(kind, value, cost, covers = 1, hits = if (rank >= 0) 1 else 0)
            if (shift) plan = plan.prepend(Token.Kind.Shift, 0, SHIFT_BITS)
            if (toggle) plan = plan.prepend(Token.Kind.ToggleCaseMode, 0, CASE_MODE_BITS)
            plan
        }
    }

    /** The characters from [position] that no model has, as UTF-8. */
    private fun utf8Run(position: Int, language: Int): Step {
        var end = position
        var length = 0
        while (end < runes.size && !isSupported(runes[end])) {
            length += utf8(runes, end, end + 1).size
            if (length > UTF8_RUN_BYTES && end > position) break
            end++
        }
        // A character that needs a shift no model can give still goes out, alone.
        if (end == position) end++
        val bytes = utf8(runes, position, end)
        val covers = end - position
        return Step(Node(end, language, Context.Start)) {
            it.prepend(Token.Kind.Utf8Run, 0, UTF8_RUN_OVERHEAD_BITS + bytes.size * 8, covers, bytes = bytes)
        }
    }

    private fun isSupported(rune: Int): Boolean =
        rune in TXT_PUNCTUATION || TXT_MODELS.any { it.normalize(rune) != null }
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

/** Where [rune] stands among the four predictions, or -1. */
private fun TxtModel.rankOf(rune: Int, context: Context): Int {
    val previous = if (context.previous >= 0) indexOf(context.previous) else -1
    for (rank in 0 until 4) {
        val predicted =
            when {
                context == Context.Start -> startTop4[rank]
                context == Context.AfterPunctuation -> punctuationStartTop4[rank]
                previous >= 0 -> TXT_TOP4[top4Offset + previous * 4 + rank]
                else -> return -1
            }
        if (TXT_RUNES[symbolOffset + predicted] == rune) return rank
    }
    return -1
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

package com.zenread.data.ai.comments

import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.random.Random

/**
 * Gives every slot its own length, shape and catchphrase allowance (docs/ai-comments.md §6.4).
 * Without this the model writes each persona's comment the same way every time: the
 * catchphrase first, then a sentence shaped like the sample. Pure.
 */
object SlotStyler {
    /** Share of slots that may use a catchphrase. */
    const val CATCHPHRASE_RATE = 0.2

    /** Share of slots that get a [Form]. */
    const val FORM_RATE = 0.5

    /** Share of slots far shorter than the persona usually writes. */
    const val SHORT_RATE = 0.2

    /** How many of a persona's latest comments in the book the styler, prompt and polisher look at. */
    const val HISTORY = 4

    /**
     * [recent] maps persona id → what it said lately in this book, newest first: a persona that
     * used a catchphrase in either of its last two comments does not get one now.
     */
    fun style(slots: List<CommentSlot>, recent: Map<Int, List<String>>, random: Random): List<CommentSlot> {
        val forms = mutableMapOf<Int, MutableSet<Form>>()
        val phrased = mutableSetOf<Int>()
        return slots.map { slot ->
            val p = slot.persona
            val length = length(p, slot.filler, random)
            val catchphrase = p.catchphrases.isNotEmpty() && p.id !in phrased &&
                random.nextDouble() < CATCHPHRASE_RATE &&
                recent[p.id].orEmpty().take(2).none { text -> p.catchphrases.any { text.contains(it, ignoreCase = true) } }
            if (catchphrase) phrased += p.id
            val taken = forms.getOrPut(p.id) { mutableSetOf() }
            val form = if (slot.filler || random.nextDouble() >= FORM_RATE) {
                null
            } else {
                Form.entries.filter { it !in taken && fits(it, slot.angle, length, p) }
                    .takeIf { it.isNotEmpty() }
                    ?.let { it[random.nextInt(it.size)] }
            }
            form?.let { taken += it }
            slot.copy(style = SlotStyle(length, form, catchphrase))
        }
    }

    /** Mostly toward the short end of the persona's range, sometimes far below it. */
    internal fun length(p: Persona, filler: Boolean, random: Random): Int {
        val lo = p.minLength.coerceAtLeast(1)
        val hi = p.maxLength.coerceAtLeast(lo)
        if (filler || random.nextDouble() < SHORT_RATE) {
            val shortLo = maxOf(2, lo / 2)
            return random.nextInt(shortLo, maxOf(shortLo, lo) + 1)
        }
        return lo + ((hi - lo) * random.nextDouble().pow(1.6)).roundToInt()
    }

    private fun fits(form: Form, angle: Angle, length: Int, p: Persona): Boolean = when (form) {
        Form.SOUND -> length <= maxOf(4, p.minLength)
        Form.QUOTE_BIT -> angle != Angle.QUOTE_RESONANCE && length > maxOf(4, p.minLength)
        Form.QUESTION -> angle != Angle.ASK
        else -> true
    }
}

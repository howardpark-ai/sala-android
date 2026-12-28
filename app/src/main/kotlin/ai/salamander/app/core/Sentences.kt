package ai.salamander.app.core

import ai.salamander.app.R

/** When the numbered sentences are due: the first a few seconds after the call connects, then one every [everyMs]. Times are since the connect. */
class SentenceSchedule(val firstMs: Long = 3_000, val everyMs: Long = 30_000) {
    init {
        require(firstMs >= 0 && everyMs > 0)
    }

    /** How many sentences are due within the first [elapsedMs] of the call. */
    fun plannedBy(elapsedMs: Long): Int =
        if (elapsedMs < firstMs) 0 else ((elapsedMs - firstMs) / everyMs + 1).toInt()
}

/**
 * Hands out each due number once. After a timer that slept, only the newest due sentence is read; the ones slept through are counted as
 * planned and never read.
 */
class SentenceTicker(private val schedule: SentenceSchedule) {
    private var handedOut = 0

    /** @return the numbers that became due since the last call, in order; empty when none did. */
    fun due(elapsedMs: Long): IntRange {
        val planned = schedule.plannedBy(elapsedMs)
        if (planned <= handedOut) return IntRange.EMPTY
        val range = (handedOut + 1)..planned
        handedOut = planned
        return range
    }
}

object Sentences {
    private val TEXTS = listOf(
        R.string.sentence_01,
        R.string.sentence_02,
        R.string.sentence_03,
        R.string.sentence_04,
        R.string.sentence_05,
        R.string.sentence_06,
        R.string.sentence_07,
        R.string.sentence_08,
        R.string.sentence_09,
        R.string.sentence_10,
    )

    fun text(number: Int): String {
        require(number >= 1)
        return Words.of(R.string.sentence_numbered, number, Words.of(TEXTS[(number - 1) % TEXTS.size]))
    }
}

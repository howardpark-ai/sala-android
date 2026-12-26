package ai.salamander.app.core

import ai.salamander.app.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SentencesTest : WithWords() {
    @Test
    fun oneSentenceEveryThirtySecondsFromTheThird() {
        val schedule = SentenceSchedule()
        assertEquals(0, schedule.plannedBy(0))
        assertEquals(0, schedule.plannedBy(2_999))
        assertEquals(1, schedule.plannedBy(3_000))
        assertEquals(1, schedule.plannedBy(32_999))
        assertEquals(2, schedule.plannedBy(33_000))
        assertEquals(120, schedule.plannedBy(3_600_000))
    }

    @Test
    fun eachNumberIsHandedOutOnceAndASleptTimerGetsThemTogether() {
        val ticker = SentenceTicker(SentenceSchedule())
        assertTrue(ticker.due(1_000).isEmpty())
        assertEquals(1..1, ticker.due(3_000))
        assertTrue(ticker.due(4_000).isEmpty())
        assertEquals(2..4, ticker.due(100_000))
        assertTrue(ticker.due(50_000).isEmpty())
    }

    @Test
    fun sentencesCarryTheirNumberAndRepeatTheText() {
        assertTrue(Sentences.text(1).startsWith(Words.of(R.string.sentence_numbered, 1, "")))
        assertTrue(Sentences.text(11).startsWith(Words.of(R.string.sentence_numbered, 11, "")))
        assertEquals(Sentences.text(1).substringAfter(". "), Sentences.text(11).substringAfter(". "))
    }
}

package ai.salamander.app.core

import ai.salamander.app.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

class SummaryTest : WithWords() {
    private fun at(ms: Long, kind: Kind, detail: String = "") = Event(1_795_789_800_000 + ms, ms, kind, detail)

    private val run = listOf(
        at(0, Kind.START),
        at(1_000, Kind.ACTIVE, "connected"),
        at(4_000, Kind.TTS_DUE, "no. 1"),
        at(9_000, Kind.TTS_DONE, "no. 1"),
        at(10_000, Kind.HEARD, "hello there"),
        at(20_000, Kind.SILENCE_ON),
        at(25_000, Kind.SILENCE_OFF),
        at(34_000, Kind.TTS_DUE, "no. 2"),
        at(40_000, Kind.HOLD, "system asked"),
        at(41_000, Kind.HOLD, "again"),
        at(64_000, Kind.TTS_DUE, "no. 3"),
        at(70_000, Kind.RESUME, "app asked"),
        at(80_000, Kind.QUIET_ON),
        at(90_000, Kind.ERROR, "x"),
        at(100_000, Kind.ALIVE, Words.of(R.string.stall_line, Summary.STALL_PREFIX, 7)),
        at(101_000, Kind.DISCONNECT, "car asked to end: LOCAL"),
        at(121_000, Kind.END, "done"),
    )

    @Test
    fun countsOneRun() {
        val s = Summary.of(run)
        assertTrue(s.connected)
        assertTrue(s.ended)
        assertEquals(120_000, s.durationMs)
        assertEquals(1, s.holds)
        assertEquals(30_000, s.heldMs)
        assertEquals(1, s.silencings)
        assertEquals(5_000, s.silencedMs)
        assertEquals(1, s.quietSpells)
        assertEquals(41_000, s.quietMs) // left open: lasts to the end
        assertEquals(1, s.sentencesRead)
        // 120 s of call: sentences at 3, 33, 63 and 93 s, although only three were reported as due
        assertEquals(4, s.sentencesPlanned)
        assertEquals(listOf("hello there"), s.heard.map { it.detail })
        assertEquals("car asked to end: LOCAL", s.disconnect)
        assertEquals(1, s.errors)
        assertEquals(1, s.stalls)
    }

    @Test
    fun aCutOffRunLastsToItsLastLine() {
        val s = Summary.of(run.takeWhile { it.sinceStartMs < 64_000 })
        assertTrue(s.connected)
        assertFalse(s.ended)
        assertEquals(40_000, s.durationMs)
        assertEquals(1, s.holds)
        assertEquals(1_000, s.heldMs) // still held at the last line
        assertNull(s.disconnect)
        assertTrue(s.render().contains(Words.of(R.string.status_incomplete)))
    }

    @Test
    fun aRunThatNeverConnected() {
        val s = Summary.of(listOf(at(0, Kind.START), at(10_000, Kind.ERROR, "x"), at(10_001, Kind.END)))
        assertFalse(s.connected)
        assertEquals(0, s.durationMs)
        assertEquals(0, s.sentencesPlanned)
        assertTrue(s.render().contains(Words.of(R.string.not_connected)))
        assertFalse(Summary.of(emptyList()).connected)
    }

    @Test
    fun theTextCarriesTheNumbers() {
        val text = Summary.of(run).render(TimeZone.getTimeZone("Asia/Seoul"))
        assertTrue(text, text.contains(Words.of(R.string.summary_start, "2026-11-27 23:30")))
        assertTrue(text, text.contains(Words.of(R.string.summary_duration, "2:00")))
        assertTrue(text, text.contains(Words.of(R.string.summary_holds, 1, "0:30")))
        assertTrue(text, text.contains(Words.of(R.string.summary_sentences, 1, 4)))
    }

    @Test
    fun durations() {
        assertEquals("0:00", Summary.duration(-5))
        assertEquals("0:01", Summary.duration(1_400))
        assertEquals("59:59", Summary.duration(3_599_000))
        assertEquals("1:00:05", Summary.duration(3_605_000))
    }
}

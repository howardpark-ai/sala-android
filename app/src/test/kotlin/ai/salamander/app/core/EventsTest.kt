package ai.salamander.app.core

import ai.salamander.app.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File
import java.util.TimeZone

class EventsTest : WithWords() {
    private val seoul = TimeZone.getTimeZone("Asia/Seoul")

    @Test
    fun aLineKeepsTabsNewlinesAndBackslashes() {
        val event = Event(1_000, 20, Kind.HEARD, "a\tb\nc\\d\\t")
        val line = event.encode()
        assertEquals(1, line.lines().size)
        assertEquals(event, Event.decode(line))
    }

    @Test
    fun brokenLinesAreSkipped() {
        assertNull(Event.decode(""))
        assertNull(Event.decode("1\t2\tHEARD"))
        assertNull(Event.decode("x\t2\tHEARD\tt"))
        assertNull(Event.decode("1\t2\tNOSUCH\tt"))
    }

    @Test
    fun theScreenLineShowsClockLabelAndText() {
        val wall = 1_795_789_800_123 // 2026-11-27 23:30:00.123 KST
        assertEquals("23:30:00.123  ${Words.of(R.string.word_hold)}  system asked", Event(wall, 0, Kind.HOLD, "system asked").display(seoul))
        assertEquals("23:30:00.123  ${Words.of(R.string.kind_silence_off)}", Event(wall, 0, Kind.SILENCE_OFF, "").display(seoul))
    }

    @Test
    fun theLogIsOnDiskLineByLineAndTimedByTheMonotonicClock() = withTempFolder { dir ->
        var wall = 5_000L
        var mono = 100L
        val seen = mutableListOf<Event>()
        val file = File(dir, "events.log")
        val log = EventLog(file, { wall }, { mono }, seen::add)
        mono = 1_100
        wall = 1 // the clock was set back; the durations must not care
        log.add(Kind.ACTIVE, "connected")
        // readable before the log is closed: a killed app keeps its lines
        assertEquals(listOf(Event(1, 1_000, Kind.ACTIVE, "connected")), EventLog.read(file))
        log.close()
        log.add(Kind.TTS, "after close")
        assertEquals(1, EventLog.read(file).size)
        assertEquals(2, seen.size)
        file.appendText("12\t")
        assertEquals(1, EventLog.read(file).size)
    }

    @Test
    fun aMissingLogReadsAsEmpty() = withTempFolder { dir ->
        assertEquals(emptyList<Event>(), EventLog.read(File(dir, "none")))
    }
}

package ai.salamander.app.core

import ai.salamander.app.R
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.TimeZone
import java.util.zip.ZipFile

class RunStoreTest : WithWords() {
    private val seoul = TimeZone.getTimeZone("Asia/Seoul")
    private val when1 = 1_795_789_800_000 // 2026-11-27 23:30:00 KST

    @Test
    fun runsAreNamedByTheirStartAndListedNewestFirst() = withTempFolder { dir ->
        val store = RunStore(File(dir, "runs"))
        assertEquals(emptyList<File>(), store.list())
        val first = store.create(when1, seoul)
        val twin = store.create(when1, seoul)
        val later = store.create(when1 + 60_000, seoul)
        assertEquals("20261127-233000", first.name)
        assertEquals("20261127-233000-2", twin.name)
        assertTrue(File(later, RunStore.AUDIO).isDirectory)
        File(dir, "runs/other").mkdirs()
        assertEquals(listOf(later, twin, first), store.list())
        assertEquals(first, store.get(first.name))
        assertNull(store.get("../runs"))
    }

    @Test
    fun deletingKeepsTheRunInProgressAndForeignFolders() = withTempFolder { dir ->
        val store = RunStore(dir)
        val old = store.create(when1, seoul)
        val current = store.create(when1 + 60_000, seoul)
        val other = File(dir, "other").apply { mkdirs() }
        File(old, "audio/chunk-0001.wav").writeText("x")
        assertEquals(1, store.deleteAll(keep = current.name))
        assertEquals(listOf(current), store.list())
        assertTrue(other.isDirectory)
        assertEquals(1, store.deleteAll())
        assertEquals(emptyList<File>(), store.list())
    }

    @Test
    fun theZipHoldsTheSummaryTheLogAndTheRecordings() = withTempFolder { dir ->
        val run = RunStore(File(dir, "runs")).create(when1, seoul)
        val log = Event(when1, 0, Kind.ACTIVE, "connected").encode() + "\n" +
            Event(when1 + 5_000, 5_000, Kind.HEARD, "hello there").encode() + "\n"
        File(run, RunStore.LOG).writeText(log)
        val sound = byteArrayOf(1, 2, 3)
        File(run, "audio/chunk-0002.wav").writeBytes(sound)
        File(run, "audio/chunk-0001.wav").writeBytes(sound)
        val zip = File(dir, "share/x.zip")
        RunStore.zip(run, zip, seoul)
        ZipFile(zip).use { z ->
            assertEquals(
                listOf("summary.txt", "events.log", "audio/chunk-0001.wav", "audio/chunk-0002.wav").map { "${run.name}/$it" },
                z.entries().toList().map { it.name },
            )
            fun bytes(name: String) = z.getInputStream(z.getEntry("${run.name}/$name")).use { it.readBytes() }
            assertArrayEquals(sound, bytes("audio/chunk-0001.wav"))
            assertEquals(log, bytes("events.log").toString(Charsets.UTF_8))
            val summary = bytes("summary.txt").toString(Charsets.UTF_8)
            assertTrue(summary, summary.contains(Words.of(R.string.summary_duration, "0:05")))
            assertTrue(summary, summary.contains("${Words.of(R.string.heard)}\n23:30:05.000  ${Words.of(R.string.kind_heard)}  hello there"))
        }
    }

    @Test
    fun aFailedZipLeavesNoHalfFile() = withTempFolder { dir ->
        val run = RunStore(File(dir, "runs")).create(when1, seoul)
        // a recording that cannot be read makes the zip fail halfway
        val sound = File(run, "audio/chunk-0001.wav").apply { writeText("x") }
        check(sound.setReadable(false))
        val zip = File(dir, "x.zip")
        val failed = runCatching { RunStore.zip(run, zip, seoul) }.isFailure
        sound.setReadable(true)
        assertTrue(failed)
        assertTrue(!zip.exists())
    }
}

class CodesTest : WithWords() {
    @Test
    fun namesKnownAndUnknownNumbers() {
        assertEquals("LOCAL", Codes.disconnect(2))
        assertEquals("CODE_99", Codes.disconnect(99))
        assertEquals("LOSS_TRANSIENT", Codes.focus(-2))
        assertEquals("IN_COMMUNICATION", Codes.audioMode(3))
        assertEquals("NO_MATCH", Codes.recognizerError(7))
        assertEquals(Words.of(R.string.endpoint_bluetooth), Codes.endpoint(2))
    }
}

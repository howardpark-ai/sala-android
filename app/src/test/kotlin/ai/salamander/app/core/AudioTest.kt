package ai.salamander.app.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.sound.sampled.AudioSystem

class WavChunkWriterTest : WithWords() {
    private fun dataSize(file: File) = ByteBuffer.wrap(file.readBytes(), 40, 4).order(ByteOrder.LITTLE_ENDIAN).int

    @Test
    fun splitsTheSoundIntoPlayableChunks() = withTempFolder { dir ->
        // 1000 samples a second, chunks of one second = 2000 bytes
        val sound = ByteArray(5_000) { (it % 251).toByte() }
        WavChunkWriter(dir, 1_000, chunkMs = 1_000).use { writer ->
            sound.toList().chunked(700).forEach { writer.write(it.toByteArray()) }
        }
        val files = dir.listFiles()!!.sortedBy { it.name }
        assertEquals(listOf("chunk-0001.wav", "chunk-0002.wav", "chunk-0003.wav"), files.map { it.name })
        assertEquals(listOf(2_000, 2_000, 1_000), files.map(::dataSize))
        assertArrayEquals(sound, files.flatMap { it.readBytes().drop(44) }.toByteArray())
        val format = AudioSystem.getAudioInputStream(files[2]).use { it.format to it.frameLength }
        assertEquals(1_000f, format.first.sampleRate, 0f)
        assertEquals(1, format.first.channels)
        assertEquals(16, format.first.sampleSizeInBits)
        assertEquals(500, format.second)
    }

    @Test
    fun theHeaderIsCurrentBeforeTheFileIsClosed() = withTempFolder { dir ->
        val writer = WavChunkWriter(dir, 1_000, chunkMs = 60_000, headerEveryMs = 1_000)
        writer.write(ByteArray(1_500))
        val file = File(dir, "chunk-0001.wav")
        assertEquals(0, dataSize(file))
        writer.write(ByteArray(600))
        assertEquals(2_100, dataSize(file))
        writer.write(ByteArray(10)) // written after the header patch, at the end of the file
        assertEquals(44L + 2_110, file.length())
        writer.close()
        assertEquals(2_110, dataSize(file))
        writer.close()
    }

    @Test
    fun numberingGoesOnAfterAHold() = withTempFolder { dir ->
        WavChunkWriter(dir, 1_000).use { it.write(ByteArray(10)) }
        WavChunkWriter(dir, 1_000).use { it.write(ByteArray(10)) }
        assertEquals(listOf("chunk-0001.wav", "chunk-0002.wav"), dir.list()!!.sorted())
    }
}

class QuietDetectorTest : WithWords() {
    @Test
    fun reportsDigitalSilenceOnceAndItsEnd() {
        val detector = QuietDetector(1_000, afterMs = 1_000)
        val silent = ByteArray(1_000) // half a second
        val live = ByteArray(1_000).apply { this[999] = 1 }
        assertNull(detector.feed(silent))
        assertEquals(true, detector.feed(silent))
        assertNull(detector.feed(silent))
        assertTrue(detector.isQuiet)
        assertEquals(false, detector.feed(live))
        assertNull(detector.feed(live))
        assertNull(detector.feed(silent)) // counts from zero again
        assertNull(detector.feed(live))
    }

    @Test
    fun looksOnlyAtTheBytesThatWereRead() {
        val detector = QuietDetector(1_000, afterMs = 100)
        val buffer = ByteArray(400).apply { this[300] = 7 }
        assertEquals(true, detector.feed(buffer, 200))
    }
}

class AudioFeedTest : WithWords() {
    private fun waitFor(condition: () -> Boolean) {
        val until = System.nanoTime() + 5_000_000_000
        while (!condition()) {
            check(System.nanoTime() < until) { "timed out" }
            Thread.sleep(5)
        }
    }

    @Test
    fun carriesThePiecesInOrderAndCopiesThem() {
        val out = ByteArrayOutputStream()
        val feed = AudioFeed(out)
        val buffer = byteArrayOf(1, 2, 9)
        feed.offer(buffer, 2)
        buffer[0] = 3
        feed.offer(buffer, 1)
        waitFor { feed.written == 3L }
        feed.close()
        feed.join(5_000)
        assertArrayEquals(byteArrayOf(1, 2, 3), out.toByteArray())
    }

    @Test
    fun neverBlocksWhenNobodyReadsAndDropsTheOldest() {
        val source = PipedInputStream(16)
        val feed = AudioFeed(PipedOutputStream(source), capacity = 4)
        repeat(100) { feed.offer(ByteArray(64)) }
        assertTrue(feed.dropped > 0)
        assertTrue(feed.written <= 64)
        feed.close()
        source.close() // frees the blocked writer
        feed.join(5_000)
    }

    @Test
    fun aReaderThatGoesAwayEndsTheFeedQuietly() {
        var closed = false
        val feed = AudioFeed(object : OutputStream() {
            override fun write(b: Int) = throw IOException("gone")
            override fun close() {
                closed = true
            }
        })
        feed.offer(ByteArray(4))
        feed.join(5_000)
        assertTrue(closed)
        feed.offer(ByteArray(4))
        assertEquals(0, feed.written)
    }
}

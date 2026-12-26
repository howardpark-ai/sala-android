package ai.salamander.app.core

import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.io.RandomAccessFile
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * 16-bit mono PCM saved as numbered WAV files of [chunkMs] each. The header is brought up to date every few seconds, so a file cut off by a
 * killed process still plays up to that point. Not thread-safe: the capture thread owns it.
 */
class WavChunkWriter(
    private val dir: File,
    private val sampleRate: Int,
    chunkMs: Long = 60_000,
    private val headerEveryMs: Long = 5_000,
) : AutoCloseable {
    private val chunkBytes = bytesFor(chunkMs)
    private var file: RandomAccessFile? = null
    private var written = 0L
    private var headerAt = 0L

    /** The number of the last file opened; numbering continues after the files already in the folder. */
    var index: Int = dir.listFiles()?.mapNotNull { NAME.matchEntire(it.name)?.groupValues?.get(1)?.toInt() }?.maxOrNull() ?: 0
        private set

    private fun bytesFor(ms: Long): Long = sampleRate * 2L * ms / 1000

    @Throws(IOException::class)
    fun write(data: ByteArray, length: Int = data.size) {
        var offset = 0
        while (offset < length) {
            val out = file ?: open()
            val n = minOf((length - offset).toLong(), chunkBytes - written).toInt()
            out.write(data, offset, n)
            written += n
            offset += n
            if (written >= chunkBytes) {
                close()
            } else if (written - headerAt >= bytesFor(headerEveryMs)) {
                patchHeader(out)
            }
        }
    }

    private fun open(): RandomAccessFile {
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("cannot make $dir")
        index++
        val out = RandomAccessFile(File(dir, "chunk-%04d.wav".format(index)), "rw")
        out.setLength(0)
        out.write(header(sampleRate, 0))
        file = out
        written = 0
        headerAt = 0
        return out
    }

    private fun patchHeader(out: RandomAccessFile) {
        val end = out.filePointer
        out.seek(0)
        out.write(header(sampleRate, written))
        out.seek(end)
        headerAt = written
    }

    @Throws(IOException::class)
    override fun close() {
        val out = file ?: return
        file = null
        try {
            patchHeader(out)
        } finally {
            out.close()
        }
    }

    companion object {
        private val NAME = Regex("""chunk-(\d+)\.wav""")

        /** The 44-byte header of a PCM WAV file with [dataBytes] of 16-bit mono sound. */
        fun header(sampleRate: Int, dataBytes: Long): ByteArray {
            val h = ByteArray(44)
            fun text(at: Int, value: String) = value.toByteArray(Charsets.US_ASCII).copyInto(h, at)
            fun le(at: Int, value: Long, size: Int) {
                for (i in 0 until size) h[at + i] = (value shr (8 * i)).toByte()
            }
            text(0, "RIFF")
            le(4, 36 + dataBytes, 4)
            text(8, "WAVE")
            text(12, "fmt ")
            le(16, 16, 4)
            le(20, 1, 2) // PCM
            le(22, 1, 2) // one channel
            le(24, sampleRate.toLong(), 4)
            le(28, sampleRate * 2L, 4)
            le(32, 2, 2)
            le(34, 16, 2)
            text(36, "data")
            le(40, dataBytes, 4)
            return h
        }
    }
}

/**
 * Watches for stretches of exact digital silence, which is what a muted or silenced microphone delivers (a live one always carries some
 * noise). Reports once when a stretch has lasted [afterMs] and once when sound comes back.
 */
class QuietDetector(private val sampleRate: Int, private val afterMs: Long = 5_000) {
    private var quietSamples = 0L
    private var reported = false

    /** @return true when a quiet stretch has just begun to count, false when it has just ended, null when nothing changed. */
    fun feed(data: ByteArray, length: Int = data.size): Boolean? {
        var silent = true
        for (i in 0 until length) {
            if (data[i] != 0.toByte()) {
                silent = false
                break
            }
        }
        if (!silent) {
            quietSamples = 0
            return if (reported) false.also { reported = false } else null
        }
        quietSamples += length / 2
        if (!reported && quietSamples * 1000 / sampleRate >= afterMs) {
            reported = true
            return true
        }
        return null
    }

    /** Whether a reported stretch is still open. */
    val isQuiet: Boolean get() = reported
}

/**
 * Carries captured sound to a reader that may be slow or not reading at all (the speech recognizer, over a pipe). [offer] never blocks: when
 * the queue is full the oldest piece is dropped. The writing happens on a thread of its own.
 */
class AudioFeed(private val out: OutputStream, capacity: Int = 50) : AutoCloseable {
    private val queue = ArrayBlockingQueue<ByteArray>(capacity)
    private val writtenBytes = AtomicLong()
    private val droppedPieces = AtomicLong()

    @Volatile
    private var open = true

    private val worker = Thread({
        try {
            while (open) {
                val piece = queue.poll(100, TimeUnit.MILLISECONDS) ?: continue
                out.write(piece)
                writtenBytes.addAndGet(piece.size.toLong())
            }
        } catch (_: IOException) {
            // the reader closed its end
        } catch (_: InterruptedException) {
            // closing
        } finally {
            open = false
            try {
                out.close()
            } catch (_: IOException) {
                // already closed
            }
        }
    }, "audio-feed").apply {
        isDaemon = true
        start()
    }

    val written: Long get() = writtenBytes.get()
    val dropped: Long get() = droppedPieces.get()

    fun offer(data: ByteArray, length: Int = data.size) {
        if (!open) return
        val piece = data.copyOf(length)
        while (!queue.offer(piece)) {
            if (queue.poll() != null) droppedPieces.incrementAndGet()
        }
    }

    /** Does not wait for a writer blocked on a full pipe: closing the pipe's read end frees it. */
    override fun close() {
        open = false
        queue.clear()
    }

    /** For tests: waits for the writing thread to end. */
    fun join(ms: Long) = worker.join(ms)
}

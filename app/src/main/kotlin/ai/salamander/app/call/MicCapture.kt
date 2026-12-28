package ai.salamander.app.call

import ai.salamander.app.R
import ai.salamander.app.core.Codes
import ai.salamander.app.core.EventLog
import ai.salamander.app.core.Kind
import ai.salamander.app.core.QuietDetector
import ai.salamander.app.core.WavChunkWriter
import ai.salamander.app.core.Words
import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioRecordingConfiguration
import android.media.AudioRouting
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Handler
import android.os.Looper
import android.os.Process
import java.io.File
import java.io.IOException

/**
 * The one microphone capture of the app (voice communication source). What it hears is saved as WAV chunks and handed to [onSound].
 * [start] and [stop] are called on the main thread; the reading runs on a thread of its own.
 */
class MicCapture(
    context: Context,
    private val audioDir: File,
    private val log: EventLog,
    private val onSound: (ByteArray, Int) -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private val mainExecutor = context.mainExecutor
    private var session: Session? = null

    @Volatile
    private var capturedBytes = 0L

    /** The reading stopped on an error; the call asks for a new capture. */
    @Volatile
    var failed = false
        private set

    val recordedMs: Long get() = capturedBytes * 1000 / (RATE * 2)

    private inner class Session(val record: AudioRecord) {
        @Volatile
        var running = true
        var silenced = false
        var quiet = false
        var route: String? = null
        var thread: Thread? = null

        val recordingCallback = object : AudioManager.AudioRecordingCallback() {
            override fun onRecordingConfigChanged(configs: MutableList<AudioRecordingConfiguration>) {
                val mine = configs.firstOrNull { it.clientAudioSessionId == record.audioSessionId } ?: return
                silencing(mine.isClientSilenced)
            }
        }
        val routingListener = AudioRouting.OnRoutingChangedListener { logRoute() }

        fun silencing(now: Boolean) {
            if (!running || now == silenced) return
            silenced = now
            if (now) log.add(Kind.SILENCE_ON, Words.of(R.string.mic_blocked)) else log.add(Kind.SILENCE_OFF, "")
        }

        fun logRoute() {
            if (!running) return
            val device = record.routedDevice ?: return
            val name = "${Codes.audioDevice(device.type)} (${device.productName})"
            if (name != route) {
                route = name
                log.add(Kind.ROUTE, Words.of(R.string.mic_route, name))
            }
        }
    }

    @SuppressLint("MissingPermission")
    fun start(): Boolean {
        if (session != null) return true
        failed = false
        val record: AudioRecord
        try {
            val minimum = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            record = AudioRecord.Builder()
                .setAudioSource(MediaRecorder.AudioSource.VOICE_COMMUNICATION)
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(RATE)
                        .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .build(),
                )
                .setBufferSizeInBytes(maxOf(minimum * 4, RATE * 4))
                .build()
        } catch (e: Exception) {
            return fail(Words.of(R.string.rec_create_failed, e.javaClass.simpleName, e.message))
        }
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            return fail(Words.of(R.string.rec_init_failed))
        }
        val next = Session(record)
        try {
            record.registerAudioRecordingCallback(mainExecutor, next.recordingCallback)
            record.addOnRoutingChangedListener(next.routingListener, main)
            record.startRecording()
        } catch (e: Exception) {
            release(next)
            return fail(Words.of(R.string.rec_start_failed, e.javaClass.simpleName, e.message))
        }
        if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
            release(next)
            return fail(Words.of(R.string.rec_not_started))
        }
        session = next
        log.add(
            Kind.MIC,
            Words.of(R.string.rec_started, RATE, available(AcousticEchoCanceler.isAvailable())) +
                Words.of(R.string.noise_suppression, available(NoiseSuppressor.isAvailable())),
        )
        next.logRoute()
        record.activeRecordingConfiguration?.let { next.silencing(it.isClientSilenced) }
        next.thread = Thread({ read(next) }, "mic-capture").also { it.start() }
        return true
    }

    private fun read(current: Session) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        val buffer = ByteArray(RATE / 10 * 2) // a tenth of a second
        val writer = WavChunkWriter(audioDir, RATE)
        val detector = QuietDetector(RATE)
        var saving = true
        var pieces = 0L
        try {
            while (current.running) {
                val n = current.record.read(buffer, 0, buffer.size)
                if (!current.running) break
                if (n < 0) {
                    log.add(Kind.ERROR, Words.of(R.string.mic_read_error, n))
                    failed = true
                    break
                }
                if (n == 0) {
                    Thread.sleep(10)
                    continue
                }
                capturedBytes += n
                if (saving && pieces++ % 600 == 0L && audioDir.usableSpace < MIN_FREE_BYTES) {
                    saving = false
                    log.add(Kind.ERROR, Words.of(R.string.storage_low))
                }
                if (saving) {
                    try {
                        writer.write(buffer, n)
                    } catch (e: IOException) {
                        saving = false
                        log.add(Kind.ERROR, Words.of(R.string.write_failed, e.message))
                    }
                }
                when (detector.feed(buffer, n)) {
                    true -> {
                        current.quiet = true
                        log.add(Kind.QUIET_ON, Words.of(R.string.silent_input))
                    }
                    false -> {
                        current.quiet = false
                        log.add(Kind.QUIET_OFF, "")
                    }
                    null -> Unit
                }
                onSound(buffer, n)
            }
        } catch (e: Exception) {
            if (current.running) {
                log.add(Kind.ERROR, Words.of(R.string.rec_error, e.javaClass.simpleName, e.message))
                failed = true
            }
        } finally {
            try {
                writer.close()
            } catch (e: IOException) {
                log.add(Kind.ERROR, Words.of(R.string.close_failed, e.message))
            }
        }
    }

    fun stop(why: String) {
        val current = session ?: return
        session = null
        current.running = false
        try {
            current.record.stop() // wakes a blocked read
        } catch (_: IllegalStateException) {
            // already stopped
        }
        current.thread?.join(2_000)
        release(current)
        // a stretch left open ends with the capture, so that the time without a recording is not counted as silencing
        if (current.silenced) log.add(Kind.SILENCE_OFF, Words.of(R.string.rec_stopped))
        if (current.quiet) log.add(Kind.QUIET_OFF, Words.of(R.string.rec_stopped))
        log.add(Kind.MIC, Words.of(R.string.rec_stopped_why, why))
    }

    private fun release(current: Session) {
        current.running = false
        try {
            current.record.unregisterAudioRecordingCallback(current.recordingCallback)
            current.record.removeOnRoutingChangedListener(current.routingListener)
        } catch (_: Exception) {
            // never registered
        }
        current.record.release()
    }

    private fun fail(message: String): Boolean {
        log.add(Kind.ERROR, message)
        failed = true
        return false
    }

    private fun available(yes: Boolean) = if (yes) Words.of(R.string.word_present) else Words.of(R.string.word_none)

    companion object {
        const val RATE = 16_000
        private const val MIN_FREE_BYTES = 200L * 1024 * 1024
    }
}

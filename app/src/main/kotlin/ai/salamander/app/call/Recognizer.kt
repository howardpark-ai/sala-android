package ai.salamander.app.call

import ai.salamander.app.R
import ai.salamander.app.core.AudioFeed
import ai.salamander.app.core.Codes
import ai.salamander.app.core.EventLog
import ai.salamander.app.core.Kind
import ai.salamander.app.core.RecognizerPolicy
import ai.salamander.app.core.Words
import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognitionService
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.annotation.RequiresApi
import java.io.IOException

/**
 * Feeds the app's own capture to the phone's speech recognizer through a pipe (Android 13 and newer), the on-device one when there is one.
 * A session that ends is followed by a new one for as long as the call is active. Main thread only, except [offer].
 */
class Recognizer(private val context: Context, private val log: EventLog) {
    private val main = Handler(Looper.getMainLooper())
    private val policy = RecognizerPolicy()
    private var engine: SpeechRecognizer? = null
    private var onDevice = false
    private var useDefault = false
    private var running = false
    private var announced: String? = null
    private var session = 0
    private var open = false
    private var startedAt = 0L
    private var heardFromAt = 0L
    private var partial = ""
    private var language: String? = null
    private var notReadingReported = false
    private var lastError = 0
    private var sameErrors = 0

    @Volatile
    private var feed: AudioFeed? = null
    private var readEnd: ParcelFileDescriptor? = null

    private val next = Runnable { begin() }

    /** Writes into the log which recognizers the phone has and which speech models are there. */
    fun logSupport() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            log.add(Kind.RECOGNIZER, Words.of(R.string.android_too_old))
            return
        }
        val services = context.packageManager
            .queryIntentServices(Intent(RecognitionService.SERVICE_INTERFACE), 0)
            .map { it.serviceInfo.packageName }
        log.add(
            Kind.RECOGNIZER,
            Words.of(R.string.ondevice_available, if (SpeechRecognizer.isOnDeviceRecognitionAvailable(context)) Words.of(R.string.word_present) else Words.of(R.string.word_none)) +
                Words.of(R.string.recognition_services, services.joinToString().ifEmpty { Words.of(R.string.word_none) }),
        )
        SpeechModels.check(context) { _, _, line -> log.add(Kind.RECOGNIZER, line) }
    }

    fun start() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || running) return
        running = true
        main.removeCallbacks(next)
        begin()
    }

    fun stop() {
        if (!running) return
        running = false
        main.removeCallbacks(next)
        keepPartial()
        end(destroy = true)
    }

    fun offer(data: ByteArray, length: Int) {
        feed?.offer(data, length)
    }

    /** About once a second while the call is active. */
    fun tick() {
        if (!running || !open || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val now = SystemClock.elapsedRealtime()
        val current = feed ?: return
        // a pipe holds about two seconds of sound; if no more than that ever left and pieces are being dropped, nobody is reading
        if (!notReadingReported && now - startedAt > 10_000 && current.written < 100_000 && current.dropped > 0) {
            notReadingReported = true
            log.add(Kind.ERROR, Words.of(R.string.recognizer_not_reading))
        }
        if (now - heardFromAt > QUIET_SESSION_MS) {
            log.add(Kind.RECOGNIZER, Words.of(R.string.restart_no_answer, QUIET_SESSION_MS / 1000))
            keepPartial()
            end(destroy = true)
            main.postDelayed(next, 500)
        }
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun create(): SpeechRecognizer? {
        if (!useDefault && SpeechRecognizer.isOnDeviceRecognitionAvailable(context)) {
            try {
                val created = SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
                onDevice = true
                announce(Words.of(R.string.ondevice_used))
                return created
            } catch (e: UnsupportedOperationException) {
                useDefault = true
                log.add(Kind.RECOGNIZER, Words.of(R.string.ondevice_create_failed, e.message))
            }
        }
        if (!SpeechRecognizer.isRecognitionAvailable(context)) return null
        onDevice = false
        announce(Words.of(R.string.default_used))
        return SpeechRecognizer.createSpeechRecognizer(context)
    }

    private fun announce(text: String) {
        if (text != announced) {
            announced = text
            log.add(Kind.RECOGNIZER, text)
        }
    }

    private fun begin() {
        if (!running || open || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        try {
            val current = engine ?: create()
            if (current == null) {
                log.add(Kind.ERROR, Words.of(R.string.no_recognition_service))
                running = false
                return
            }
            engine = current
            val pipe = ParcelFileDescriptor.createPipe()
            readEnd = pipe[0]
            feed = AudioFeed(ParcelFileDescriptor.AutoCloseOutputStream(pipe[1]))
            session++
            open = true
            startedAt = SystemClock.elapsedRealtime()
            heardFromAt = startedAt
            partial = ""
            current.setRecognitionListener(Listener(session))
            current.startListening(intent(pipe[0]))
        } catch (e: Exception) {
            log.add(Kind.ERROR, Words.of(R.string.recognizer_start_failed, e.javaClass.simpleName, e.message))
            end(destroy = true)
            main.postDelayed(next, 10_000)
        }
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun intent(audio: ParcelFileDescriptor): Intent =
        SpeechModels.intent(context, "ko-KR").apply {
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, audio)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, MicCapture.RATE)
            // one long session for as long as the pipe is open, where the recognizer can do that
            putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_AUDIO_SOURCE)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val languages = ArrayList(ai.salamander.app.core.Models.WANTED)
                putExtra(RecognizerIntent.EXTRA_ENABLE_LANGUAGE_DETECTION, true)
                putStringArrayListExtra(RecognizerIntent.EXTRA_LANGUAGE_DETECTION_ALLOWED_LANGUAGES, languages)
                putExtra(RecognizerIntent.EXTRA_ENABLE_LANGUAGE_SWITCH, RecognizerIntent.LANGUAGE_SWITCH_BALANCED)
                putStringArrayListExtra(RecognizerIntent.EXTRA_LANGUAGE_SWITCH_ALLOWED_LANGUAGES, languages)
            }
        }

    /** Ends the open session. Callbacks that still arrive for it are ignored. */
    private fun end(destroy: Boolean) {
        open = false
        session++
        feed?.close()
        feed = null
        if (destroy) {
            try {
                engine?.cancel()
                engine?.destroy()
            } catch (_: Exception) {
                // the service is gone already
            }
            engine = null
        }
        try {
            readEnd?.close() // also frees a writer blocked on a full pipe
        } catch (_: IOException) {
            // already closed
        }
        readEnd = null
    }

    private fun heard(text: String) {
        if (text.isBlank()) return
        log.add(Kind.HEARD, text)
        partial = ""
        lastError = 0
        policy.onSuccess()
    }

    /** Words recognized so far but not yet final are written down rather than lost with the session. */
    private fun keepPartial() {
        if (partial.isNotBlank()) log.add(Kind.HEARD, Words.of(R.string.partial_result, partial))
        partial = ""
    }

    private fun first(bundle: Bundle?): String =
        bundle?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()

    private inner class Listener(private val mine: Int) : RecognitionListener {
        private fun current(): Boolean {
            if (mine != session || !open) return false
            heardFromAt = SystemClock.elapsedRealtime()
            return true
        }

        override fun onReadyForSpeech(params: Bundle?) {
            current()
        }

        override fun onBeginningOfSpeech() {
            current()
        }

        override fun onRmsChanged(rmsdB: Float) = Unit

        override fun onBufferReceived(buffer: ByteArray?) = Unit

        override fun onEndOfSpeech() {
            current()
        }

        override fun onPartialResults(partialResults: Bundle?) {
            if (!current()) return
            val text = first(partialResults)
            if (text.isNotBlank()) partial = text
        }

        override fun onResults(results: Bundle?) {
            if (!current()) return
            heard(first(results))
            keepPartial()
            end(destroy = false)
            main.postDelayed(next, 200)
        }

        override fun onSegmentResults(segmentResults: Bundle) {
            if (!current()) return
            heard(first(segmentResults))
        }

        override fun onEndOfSegmentedSession() {
            if (!current()) return
            keepPartial()
            end(destroy = false)
            main.postDelayed(next, 200)
        }

        override fun onLanguageDetection(results: Bundle) {
            if (!current() || Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return
            val detected = results.getString(SpeechRecognizer.DETECTED_LANGUAGE) ?: return
            if (detected != language) {
                language = detected
                log.add(Kind.RECOGNIZER, Words.of(R.string.language_detected, detected))
            }
        }

        override fun onError(error: Int) {
            if (!current()) return
            keepPartial()
            val age = SystemClock.elapsedRealtime() - startedAt
            val action = policy.onError(error, onDevice, age)
            val quietEnd = (error == RecognizerPolicy.NO_MATCH || error == RecognizerPolicy.SPEECH_TIMEOUT) && action.delayMs <= 250
            if (!quietEnd) {
                sameErrors = if (error == lastError) sameErrors + 1 else 1
                lastError = error
                // the same error again and again is written once, then every tenth time
                if (sameErrors == 1 || sameErrors % 10 == 0) {
                    log.add(
                        Kind.ERROR,
                        Words.of(R.string.recognizer_error, Codes.recognizerError(error), if (onDevice) Words.of(R.string.word_ondevice) else Words.of(R.string.word_default)) +
                            (if (sameErrors > 1) Words.of(R.string.error_count, sameErrors) else "") + ")",
                    )
                }
            }
            if (action is RecognizerPolicy.Next.Fallback) {
                useDefault = true
                log.add(Kind.RECOGNIZER, Words.of(R.string.switched_to_default))
            }
            end(destroy = true)
            main.postDelayed(next, action.delayMs)
        }

        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }

    private companion object {
        const val QUIET_SESSION_MS = 120_000L
    }
}

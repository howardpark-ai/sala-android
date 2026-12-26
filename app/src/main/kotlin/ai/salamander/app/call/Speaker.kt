package ai.salamander.app.call

import ai.salamander.app.R
import ai.salamander.app.core.EventLog
import ai.salamander.app.core.Kind
import ai.salamander.app.core.Words
import android.content.Context
import android.media.AudioAttributes
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

/** Reads the numbered sentences through the call's audio route. */
class Speaker(private val context: Context, private val log: EventLog) {
    private val main = Handler(Looper.getMainLooper())
    private var engine: TextToSpeech? = null
    private var ready = false
    private var closed = false

    /** A sentence that came due while the engine was still starting. */
    private var waiting: Pair<Int, String>? = null

    fun start() {
        try {
            // posted: a failing engine may answer before the constructor has returned
            engine = TextToSpeech(context) { status -> main.post { onReady(status) } }
        } catch (e: Exception) {
            log.add(Kind.ERROR, Words.of(R.string.tts_start_failed, e.message))
        }
    }

    private fun onReady(status: Int) {
        val tts = engine ?: return
        if (closed) return
        if (status != TextToSpeech.SUCCESS) {
            log.add(Kind.ERROR, Words.of(R.string.tts_init_failed, status))
            return
        }
        val language = tts.setLanguage(Locale.KOREA)
        if (language == TextToSpeech.LANG_MISSING_DATA || language == TextToSpeech.LANG_NOT_SUPPORTED) {
            log.add(Kind.ERROR, Words.of(R.string.tts_no_language, language, tts.defaultEngine))
        }
        tts.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build(),
        )
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String) {
                log.add(Kind.TTS, Words.of(R.string.tts_reading_start, utteranceId))
            }

            override fun onDone(utteranceId: String) {
                log.add(Kind.TTS_DONE, Words.of(R.string.tts_number, utteranceId))
            }

            @Deprecated("required by the base class")
            override fun onError(utteranceId: String) {
                log.add(Kind.ERROR, Words.of(R.string.tts_read_failed, utteranceId))
            }

            override fun onError(utteranceId: String, errorCode: Int) {
                log.add(Kind.ERROR, Words.of(R.string.tts_read_failed_code, utteranceId, errorCode))
            }

            override fun onStop(utteranceId: String, interrupted: Boolean) {
                log.add(Kind.TTS, Words.of(R.string.tts_stopped, utteranceId))
            }
        })
        val network = runCatching { tts.voice?.isNetworkConnectionRequired }.getOrNull()
        log.add(
            Kind.TTS,
            Words.of(R.string.tts_ready, tts.defaultEngine) + if (network == true) Words.of(R.string.tts_needs_network) else "",
        )
        ready = true
        waiting?.let { (number, text) -> speak(number, text) }
        waiting = null
    }

    fun speak(number: Int, text: String) {
        val tts = engine
        if (tts == null || !ready) {
            waiting = number to text
            log.add(Kind.TTS, Words.of(R.string.tts_not_ready, number))
            return
        }
        if (tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, number.toString()) != TextToSpeech.SUCCESS) {
            log.add(Kind.ERROR, Words.of(R.string.tts_request_failed, number))
        }
    }

    fun stop() {
        waiting = null
        engine?.stop()
    }

    fun close() {
        closed = true
        stop()
        engine?.setOnUtteranceProgressListener(null)
        engine?.shutdown()
        engine = null
    }
}

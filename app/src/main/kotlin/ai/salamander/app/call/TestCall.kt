package ai.salamander.app.call

import ai.salamander.app.R
import ai.salamander.app.core.Codes
import ai.salamander.app.core.Event
import ai.salamander.app.core.EventLog
import ai.salamander.app.core.Kind
import ai.salamander.app.core.ResumePolicy
import ai.salamander.app.core.RunStore
import ai.salamander.app.core.SentenceSchedule
import ai.salamander.app.core.SentenceTicker
import ai.salamander.app.core.Sentences
import ai.salamander.app.core.Summary
import ai.salamander.app.core.Words
import android.annotation.SuppressLint
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.telecom.DisconnectCause
import android.util.Log
import androidx.core.telecom.CallAttributesCompat
import androidx.core.telecom.CallControlResult
import androidx.core.telecom.CallControlScope
import androidx.core.telecom.CallsManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

/**
 * One test call, from adding it to the phone's call system to the last line of its log. Everything here runs on the main thread; only the
 * capture thread and the speech engines' callbacks come from elsewhere, and they only write to the log.
 */
class TestCall(private val service: CallService) {
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val dir: File = runStore(service).create(System.currentTimeMillis())
    private val log = EventLog(File(dir, RunStore.LOG), System::currentTimeMillis, SystemClock::elapsedRealtime, ::show)
    private val audioManager = service.getSystemService(AudioManager::class.java)
    private val watch = AudioWatch(service, log)
    private val speaker = Speaker(service, log)
    private val recognizer = Recognizer(service, log)
    private val mic = MicCapture(service, File(dir, RunStore.AUDIO), log, ::onSound)
    private val ticker = SentenceTicker(SentenceSchedule())
    private val resume = ResumePolicy()

    private var state = CallState.CONNECTING
    private var control: CallControlScope? = null
    private var activeSince: Long? = null
    private var finished = false
    private var resuming = false
    private var muted: Boolean? = null
    private var startedAt = 0L
    private var aliveAt = 0L
    private var micRetryAt = 0L

    @Volatile
    private var tickedAt = 0L

    private val ticking = object : Runnable {
        override fun run() {
            tick()
            if (!finished) main.postDelayed(this, TICK_MS)
        }
    }
    private val nudge = Runnable { tick() }

    private fun show(event: Event) {
        // the system log gets the same lines for a check over adb, except what was said
        val detail = if (event.kind == Kind.HEARD) "(${event.detail.length} chars)" else event.detail
        Log.i(CallService.TAG, "${event.kind.name} $detail")
        CallHub.add(event)
    }

    @SuppressLint("MissingPermission")
    fun start() {
        startedAt = SystemClock.elapsedRealtime()
        tickedAt = startedAt
        aliveAt = startedAt
        CallHub.newRun(dir.name)
        log.add(
            Kind.START,
            Words.of(R.string.device_header, Build.MANUFACTURER, Build.MODEL, Build.VERSION.RELEASE, Build.VERSION.SDK_INT, versionName()),
        )
        watch.start()
        speaker.start()
        recognizer.logSupport()
        main.postDelayed(ticking, TICK_MS)

        val calls = CallsManager(service)
        calls.registerAppWithTelecom(CallsManager.CAPABILITY_BASELINE)
        val attributes = CallAttributesCompat(
            displayName = service.getString(R.string.caller_name),
            address = Uri.parse("sip:call-test@localhost"),
            direction = CallAttributesCompat.DIRECTION_OUTGOING,
            callType = CallAttributesCompat.CALL_TYPE_AUDIO_CALL,
            callCapabilities = CallAttributesCompat.SUPPORTS_SET_INACTIVE,
        )
        log.add(Kind.CALL, Words.of(R.string.call_added_to_system))
        scope.launch {
            try {
                calls.addCall(
                    attributes,
                    onAnswer = { type -> log.add(Kind.CALL, Words.of(R.string.system_answer, type)) },
                    onDisconnect = { cause -> onSystemDisconnect(cause) },
                    onSetActive = {
                        log.add(Kind.CALL, Words.of(R.string.system_resume))
                        becomeActive(Words.of(R.string.by_system_request))
                    },
                    onSetInactive = {
                        log.add(Kind.CALL, Words.of(R.string.system_hold))
                        becomeHeld(Words.of(R.string.by_system_request))
                    },
                ) {
                    onAdded(this)
                }
                log.add(Kind.CALL, Words.of(R.string.session_ended))
                finish(Words.of(R.string.call_session_ended))
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                log.add(Kind.ERROR, Words.of(R.string.call_add_failed, describe(e)))
                finish(Words.of(R.string.call_error))
            }
        }
    }

    private fun onAdded(call: CallControlScope) {
        control = call
        log.add(Kind.CALL, Words.of(R.string.call_added))
        if (state == CallState.ENDING || finished) {
            call.launch { call.disconnect(DisconnectCause(DisconnectCause.LOCAL)) }
            return
        }
        // Android looks for the call notification in the seconds after a call is added: show it again now that there is one
        try {
            service.goForeground()
        } catch (e: Exception) {
            log.add(Kind.ERROR, Words.of(R.string.notification_failed, describe(e)))
        }
        call.launch {
            when (val result = call.setActive()) {
                is CallControlResult.Success -> becomeActive(Words.of(R.string.connected_reason))
                is CallControlResult.Error -> {
                    log.add(Kind.ERROR, Words.of(R.string.connect_failed_code, result.errorCode))
                    requestEnd(Words.of(R.string.connect_failed))
                }
            }
        }
        call.launch {
            call.currentCallEndpoint.collect { log.add(Kind.ROUTE, Words.of(R.string.endpoint_current, Codes.endpoint(it.type), it.name)) }
        }
        call.launch {
            call.availableEndpoints.collect { list ->
                log.add(Kind.ROUTE, Words.of(R.string.endpoints_available) + list.joinToString { "${Codes.endpoint(it.type)} (${it.name})" })
            }
        }
        call.launch {
            call.isMuted.collect { now ->
                if (now != muted) {
                    if (muted != null || now) log.add(Kind.MIC, if (now) Words.of(R.string.call_muted_on) else Words.of(R.string.call_muted_off))
                    muted = now
                }
            }
        }
    }

    private fun becomeActive(how: String) {
        if (finished || state == CallState.ENDING || state == CallState.ACTIVE) return
        val first = activeSince == null
        if (first) {
            activeSince = SystemClock.elapsedRealtime()
            CallHub.activeSince = activeSince
            log.add(Kind.ACTIVE, how)
        } else {
            log.add(Kind.RESUME, how)
        }
        resume.onResumed()
        setState(CallState.ACTIVE)
        watch.requestFocus()
        startMic()
        recognizer.start()
    }

    private fun becomeHeld(why: String) {
        if (finished || state != CallState.ACTIVE) {
            log.add(Kind.CALL, Words.of(R.string.hold_not_active, state.name))
            return
        }
        val mode = audioManager.mode
        log.add(Kind.HOLD, Words.of(R.string.why_audio_mode, why, Codes.audioMode(mode)))
        setState(CallState.HELD)
        resume.onHold(mode)
        stopSound(Words.of(R.string.word_hold))
    }

    private fun startMic() {
        if (!mic.start()) micRetryAt = SystemClock.elapsedRealtime() + MIC_RETRY_MS
    }

    private fun stopSound(why: String) {
        speaker.stop()
        recognizer.stop()
        mic.stop(why)
    }

    /** From the capture thread: the sound goes on to the recognizer, and keeps the timer going if the screen-off phone let it lag. */
    private fun onSound(data: ByteArray, length: Int) {
        recognizer.offer(data, length)
        if (SystemClock.elapsedRealtime() - tickedAt > TICK_MS * 2) {
            main.removeCallbacks(nudge)
            main.post(nudge)
        }
    }

    private fun tick() {
        if (finished) return
        val now = SystemClock.elapsedRealtime()
        val gap = now - tickedAt
        tickedAt = now
        if (gap > STALL_MS) log.add(Kind.ALIVE, Words.of(R.string.stall_line, Summary.STALL_PREFIX, gap / 1000))

        val since = activeSince
        if (since == null) {
            if (state == CallState.CONNECTING && now - startedAt > CONNECT_MS) {
                log.add(Kind.ERROR, Words.of(R.string.connect_timeout_line, CONNECT_MS / 1000))
                requestEnd(Words.of(R.string.connect_timed_out))
            }
            return
        }
        if (state == CallState.ENDING) return

        val due = ticker.due(now - since)
        for (number in due) {
            log.add(Kind.TTS_DUE, Words.of(R.string.tts_number, number))
            when {
                number != due.last -> log.add(Kind.TTS, Words.of(R.string.tts_skipped_timer, number))
                state != CallState.ACTIVE -> log.add(Kind.TTS, Words.of(R.string.tts_skipped_held, number))
                else -> speaker.speak(number, Sentences.text(number))
            }
        }

        if (state == CallState.HELD && !resuming && resume.shouldResume(audioManager.mode, now)) askToResume()
        if (state == CallState.ACTIVE) {
            if (mic.failed && now >= micRetryAt) {
                micRetryAt = now + MIC_RETRY_MS
                log.add(Kind.MIC, Words.of(R.string.rec_restarted))
                mic.stop(Words.of(R.string.word_error))
                startMic()
            }
            watch.check()
            recognizer.tick()
        }
        if (now - aliveAt >= ALIVE_MS) {
            aliveAt = now
            log.add(
                Kind.ALIVE,
                Words.of(R.string.alive_times, Summary.duration(now - since), Summary.duration(mic.recordedMs)) +
                    Words.of(R.string.alive_state, service.getString(state.label), Codes.audioMode(audioManager.mode)),
            )
        }
    }

    /** The phone call that put us on hold is over and the system has not resumed us: ask for the call back. */
    private fun askToResume() {
        val call = control ?: return
        resuming = true
        log.add(Kind.CALL, Words.of(R.string.resume_by_app))
        call.launch {
            try {
                when (val result = call.setActive()) {
                    is CallControlResult.Success -> becomeActive(Words.of(R.string.by_app_request))
                    is CallControlResult.Error -> log.add(Kind.ERROR, Words.of(R.string.resume_failed_code, result.errorCode))
                }
            } finally {
                resuming = false
            }
        }
    }

    /** The system ends the call: the car's or a headset's hang-up button, another call, or Android itself. Must return quickly. */
    private fun onSystemDisconnect(cause: DisconnectCause) {
        log.add(
            Kind.DISCONNECT,
            Words.of(R.string.system_disconnect, Codes.disconnect(cause.code)) +
                (cause.reason?.takeIf { it.isNotEmpty() }?.let { " ($it)" } ?: "") +
                Words.of(R.string.audio_mode_suffix, Codes.audioMode(audioManager.mode)),
        )
        if (finished || state == CallState.ENDING) return
        setState(CallState.ENDING)
        stopSound(Words.of(R.string.end))
        main.post { finish(Words.of(R.string.system_end_request)) }
    }

    /** The end button on the screen or in the notification, or the app giving up. */
    fun requestEnd(by: String) {
        if (finished || state == CallState.ENDING) return
        log.add(Kind.DISCONNECT, Words.of(R.string.ended_by, by))
        setState(CallState.ENDING)
        stopSound(Words.of(R.string.end))
        val call = control
        if (call == null) {
            finish(by)
            return
        }
        scope.launch {
            val result = withTimeoutOrNull(DISCONNECT_MS) { call.disconnect(DisconnectCause(DisconnectCause.LOCAL)) }
            when (result) {
                null -> log.add(Kind.ERROR, Words.of(R.string.end_no_answer))
                is CallControlResult.Error -> log.add(Kind.ERROR, Words.of(R.string.end_failed_code, result.errorCode))
                is CallControlResult.Success -> log.add(Kind.CALL, Words.of(R.string.ended_by_system))
            }
            finish(by)
        }
    }

    /** Safe to call more than once: only the first call counts. */
    fun finish(why: String) {
        if (finished) return
        finished = true
        main.removeCallbacks(ticking)
        main.removeCallbacks(nudge)
        stopSound(Words.of(R.string.end))
        speaker.close()
        watch.stop()
        val since = activeSince
        val length = if (since == null) Words.of(R.string.not_connected) else Words.of(R.string.call_length, Summary.duration(SystemClock.elapsedRealtime() - since))
        log.add(Kind.END, Words.of(R.string.end_line, why, length, Summary.duration(mic.recordedMs)))
        log.close()
        // after a moment, so that the call library can close its session before its coroutines are cancelled
        main.postDelayed({ scope.cancel() }, DISCONNECT_MS)
        service.callEnded()
    }

    private fun setState(next: CallState) {
        state = next
        CallHub.update(next, dir.name)
    }

    private fun versionName() = service.packageManager.getPackageInfo(service.packageName, 0).versionName

    private fun describe(e: Exception): String =
        if (e is androidx.core.telecom.CallException) Words.of(R.string.call_exception, e.code) else "${e.javaClass.simpleName}: ${e.message}"

    private companion object {
        const val TICK_MS = 1_000L
        const val STALL_MS = 5_000L
        const val ALIVE_MS = 30_000L
        const val CONNECT_MS = 10_000L
        const val DISCONNECT_MS = 5_000L
        const val MIC_RETRY_MS = 5_000L
    }
}

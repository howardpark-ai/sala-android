package ai.salamander.app.call

import ai.salamander.app.R
import ai.salamander.app.core.Codes
import ai.salamander.app.core.EventLog
import ai.salamander.app.core.Kind
import ai.salamander.app.core.PlaybackChanges
import ai.salamander.app.core.Sound
import ai.salamander.app.core.Words
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.os.Build
import android.os.Handler
import android.os.Looper

/**
 * Logs what happens to the phone's audio during the call: devices, the communication route, the audio mode, the system mute, focus and what is
 * playing. The focus request is expected to be refused: the phone's call system holds audio focus for the call.
 */
class AudioWatch(private val context: Context, private val log: EventLog) {
    private val main = Handler(Looper.getMainLooper())
    private val manager = context.getSystemService(AudioManager::class.java)
    private var mode: Int? = null
    private var micMuted: Boolean? = null
    private var focus: AudioFocusRequest? = null
    private var focusLost = false
    private var modeListener: Any? = null
    private var deviceListener: Any? = null
    private val playbackChanges = PlaybackChanges()

    private val playback = object : AudioManager.AudioPlaybackCallback() {
        override fun onPlaybackConfigChanged(configs: MutableList<AudioPlaybackConfiguration>) = playing(configs)
    }

    private val devices = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) = list(Words.of(R.string.device_connected), added)

        override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) = list(Words.of(R.string.device_disconnected), removed)

        private fun list(what: String, found: Array<out AudioDeviceInfo>) {
            val names = found.map { "${Codes.audioDevice(it.type)} (${it.productName}, ${if (it.isSource) Words.of(R.string.device_input) else Words.of(R.string.device_output)})" }
            if (names.isNotEmpty()) log.add(Kind.AUDIO, "$what: ${names.joinToString()}")
        }
    }

    fun start() {
        manager.registerAudioDeviceCallback(devices, main)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val onMode = AudioManager.OnModeChangedListener { check() }
            manager.addOnModeChangedListener(context.mainExecutor, onMode)
            modeListener = onMode
            val onDevice = AudioManager.OnCommunicationDeviceChangedListener { device ->
                log.add(
                    Kind.ROUTE,
                    Words.of(R.string.comm_device) + (device?.let { "${Codes.audioDevice(it.type)} (${it.productName})" } ?: Words.of(R.string.word_default)),
                )
            }
            manager.addOnCommunicationDeviceChangedListener(context.mainExecutor, onDevice)
            deviceListener = onDevice
        }
        check()
        manager.registerAudioPlaybackCallback(playback, main)
        playing(manager.activePlaybackConfigurations)
    }

    /** Logs what is playing on the phone (navigation guidance among it) when that changes. */
    private fun playing(configs: List<AudioPlaybackConfiguration>) {
        val sounds = configs.map { Sound(it.audioAttributes.usage, it.audioAttributes.contentType) }
        playbackChanges.line(sounds)?.let { log.add(Kind.AUDIO, it) }
    }

    /** Logs the audio mode and the system-wide microphone mute when they change; also called by the once-a-second timer. */
    fun check() {
        val now = manager.mode
        if (now != mode) {
            mode = now
            log.add(Kind.AUDIO, Words.of(R.string.audio_mode, Codes.audioMode(now)))
        }
        val muted = manager.isMicrophoneMute
        if (muted != micMuted) {
            if (micMuted != null || muted) log.add(Kind.MIC, if (muted) Words.of(R.string.mic_muted) else Words.of(R.string.mic_unmuted))
            micMuted = muted
        }
    }

    fun requestFocus() {
        if (focus != null && !focusLost) return
        abandon()
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            .setOnAudioFocusChangeListener({ change ->
                focusLost = change == AudioManager.AUDIOFOCUS_LOSS
                log.add(Kind.FOCUS, Codes.focus(change))
            }, main)
            .build()
        val result = manager.requestAudioFocus(request)
        focus = request
        focusLost = result != AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        log.add(
            Kind.FOCUS,
            Words.of(R.string.focus_request) + when (result) {
                AudioManager.AUDIOFOCUS_REQUEST_GRANTED -> Words.of(R.string.focus_granted)
                AudioManager.AUDIOFOCUS_REQUEST_DELAYED -> Words.of(R.string.focus_delayed)
                else -> Words.of(R.string.focus_refused)
            },
        )
    }

    private fun abandon() {
        focus?.let { manager.abandonAudioFocusRequest(it) }
        focus = null
    }

    fun stop() {
        manager.unregisterAudioDeviceCallback(devices)
        manager.unregisterAudioPlaybackCallback(playback)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            (modeListener as? AudioManager.OnModeChangedListener)?.let { manager.removeOnModeChangedListener(it) }
            (deviceListener as? AudioManager.OnCommunicationDeviceChangedListener)?.let {
                manager.removeOnCommunicationDeviceChangedListener(it)
            }
        }
        modeListener = null
        deviceListener = null
        abandon()
    }
}

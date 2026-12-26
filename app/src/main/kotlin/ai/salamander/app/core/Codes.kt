package ai.salamander.app.core

import ai.salamander.app.R

/** Names for the platform's numbers, kept here (same values as the Android constants) so that the log reads the same in a test off the phone. */
object Codes {
    const val MODE_NORMAL = 0
    const val MODE_RINGTONE = 1
    const val MODE_IN_CALL = 2
    const val MODE_IN_COMMUNICATION = 3

    fun audioMode(mode: Int): String = when (mode) {
        MODE_NORMAL -> "NORMAL"
        MODE_RINGTONE -> "RINGTONE"
        MODE_IN_CALL -> "IN_CALL"
        MODE_IN_COMMUNICATION -> "IN_COMMUNICATION"
        4 -> "CALL_SCREENING"
        5 -> "CALL_REDIRECT"
        6 -> "COMMUNICATION_REDIRECT"
        else -> "MODE_$mode"
    }

    /** android.telecom.DisconnectCause codes. */
    fun disconnect(code: Int): String = when (code) {
        0 -> "UNKNOWN"
        1 -> "ERROR"
        2 -> "LOCAL"
        3 -> "REMOTE"
        4 -> "CANCELED"
        5 -> "MISSED"
        6 -> "REJECTED"
        7 -> "BUSY"
        8 -> "RESTRICTED"
        9 -> "OTHER"
        10 -> "CONNECTION_MANAGER_NOT_SUPPORTED"
        11 -> "ANSWERED_ELSEWHERE"
        12 -> "CALL_PULLED"
        else -> "CODE_$code"
    }

    /** android.media.AudioManager focus changes. */
    fun focus(change: Int): String = when (change) {
        1 -> "GAIN"
        2 -> "GAIN_TRANSIENT"
        3 -> "GAIN_TRANSIENT_MAY_DUCK"
        4 -> "GAIN_TRANSIENT_EXCLUSIVE"
        -1 -> "LOSS"
        -2 -> "LOSS_TRANSIENT"
        -3 -> "LOSS_TRANSIENT_CAN_DUCK"
        else -> "FOCUS_$change"
    }

    /** android.media.AudioAttributes usage and content type of a playing sound. */
    fun sound(usage: Int, contentType: Int): String {
        val name = when (usage) {
            0 -> Words.of(R.string.usage_unknown)
            1 -> Words.of(R.string.usage_media)
            2 -> Words.of(R.string.word_call)
            3 -> Words.of(R.string.usage_signalling)
            4 -> Words.of(R.string.usage_alarm)
            5, 7, 8, 9, 10 -> Words.of(R.string.usage_notification)
            6 -> Words.of(R.string.usage_ringtone)
            11 -> Words.of(R.string.usage_accessibility)
            12 -> Words.of(R.string.usage_navigation)
            13 -> Words.of(R.string.usage_sonification)
            14 -> Words.of(R.string.usage_game)
            16 -> Words.of(R.string.usage_assistant)
            else -> Words.of(R.string.usage_other, usage)
        }
        return when (contentType) {
            1 -> Words.of(R.string.content_speech, name)
            2 -> Words.of(R.string.content_music, name)
            3 -> Words.of(R.string.content_movie, name)
            4 -> Words.of(R.string.content_effect, name)
            else -> name
        }
    }

    /** android.speech.SpeechRecognizer error codes. */
    fun recognizerError(code: Int): String = when (code) {
        1 -> "NETWORK_TIMEOUT"
        2 -> "NETWORK"
        3 -> "AUDIO"
        4 -> "SERVER"
        5 -> "CLIENT"
        6 -> "SPEECH_TIMEOUT"
        7 -> "NO_MATCH"
        8 -> "RECOGNIZER_BUSY"
        9 -> "INSUFFICIENT_PERMISSIONS"
        10 -> "TOO_MANY_REQUESTS"
        11 -> "SERVER_DISCONNECTED"
        12 -> "LANGUAGE_NOT_SUPPORTED"
        13 -> "LANGUAGE_UNAVAILABLE"
        14 -> "CANNOT_CHECK_SUPPORT"
        15 -> "CANNOT_LISTEN_TO_DOWNLOAD_EVENTS"
        else -> "ERROR_$code"
    }

    /** android.media.AudioDeviceInfo types. */
    fun audioDevice(type: Int): String = when (type) {
        1 -> Words.of(R.string.device_earpiece)
        2 -> Words.of(R.string.device_speaker)
        3, 4 -> Words.of(R.string.device_wired)
        7 -> Words.of(R.string.device_bt_call)
        8 -> Words.of(R.string.device_bt_media)
        11, 12, 22 -> Words.of(R.string.device_usb)
        15 -> Words.of(R.string.device_builtin_mic)
        18 -> Words.of(R.string.device_telephony)
        23 -> Words.of(R.string.device_hearing_aid)
        24 -> Words.of(R.string.device_speaker_safe)
        26 -> Words.of(R.string.device_ble_headset)
        27 -> Words.of(R.string.device_ble_speaker)
        30 -> Words.of(R.string.device_ble_broadcast)
        else -> Words.of(R.string.device_other, type)
    }

    /** androidx.core.telecom.CallEndpointCompat types. */
    fun endpoint(type: Int): String = when (type) {
        1 -> Words.of(R.string.device_earpiece)
        2 -> Words.of(R.string.endpoint_bluetooth)
        3 -> Words.of(R.string.device_wired)
        4 -> Words.of(R.string.device_speaker)
        5 -> Words.of(R.string.endpoint_streaming)
        else -> Words.of(R.string.endpoint_unknown)
    }
}

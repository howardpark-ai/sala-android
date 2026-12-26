package ai.salamander.app.core

/**
 * Decides when the app may take its held call back by itself. Telecom holds our call when a phone call is answered but does not promise to
 * un-hold it afterwards. The app asks for it back only when all of this is true: we are on hold, a mobile phone call (ringing or in call) was
 * seen during this hold, that call is over for [settleMs], and the system has not resumed us in the meantime. A hold from anything else (the
 * car's hold button, another internet call) is left alone.
 */
class ResumePolicy(private val settleMs: Long = 3_000, private val retryMs: Long = 5_000, private val maxAttempts: Int = 3) {
    private var held = false
    private var phoneCallSeen = false
    private var clearSince: Long? = null
    private var attempts = 0
    private var lastAttemptAt = 0L

    fun onHold(mode: Int) {
        held = true
        phoneCallSeen = isPhoneCall(mode)
        clearSince = null
        attempts = 0
    }

    fun onResumed() {
        held = false
        phoneCallSeen = false
        clearSince = null
    }

    /** Called about once a second with the current audio mode. @return true when the app should ask to be made active now. */
    fun shouldResume(mode: Int, nowMs: Long): Boolean {
        if (!held) return false
        if (isPhoneCall(mode)) {
            phoneCallSeen = true
            clearSince = null
            attempts = 0
            return false
        }
        // any other mode (screening, redirect) is a phone call still being handled
        if (mode != Codes.MODE_NORMAL && mode != Codes.MODE_IN_COMMUNICATION) {
            clearSince = null
            return false
        }
        if (!phoneCallSeen) return false
        val since = clearSince ?: nowMs.also { clearSince = it }
        if (nowMs - since < settleMs || attempts >= maxAttempts) return false
        if (attempts > 0 && nowMs - lastAttemptAt < retryMs) return false
        attempts++
        lastAttemptAt = nowMs
        return true
    }

    private fun isPhoneCall(mode: Int) = mode == Codes.MODE_RINGTONE || mode == Codes.MODE_IN_CALL
}

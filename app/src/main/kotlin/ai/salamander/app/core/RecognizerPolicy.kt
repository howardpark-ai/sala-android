package ai.salamander.app.core

/**
 * What to do after the speech recognizer ends a session with an error. It never gives up: a test drive lasts an hour. It leaves the on-device
 * recognizer for the default one when the on-device one cannot do the job.
 */
class RecognizerPolicy(
    private val fallbackAfter: Int = 3,
    private val quickMs: Long = 1_500,
    private val baseDelayMs: Long = 500,
    private val maxDelayMs: Long = 30_000,
) {
    sealed class Next {
        abstract val delayMs: Long

        data class Restart(override val delayMs: Long) : Next()

        /** Switch from the on-device recognizer to the default one. */
        data class Fallback(override val delayMs: Long) : Next()
    }

    private var failures = 0

    /** A session produced text, so the recognizer works. */
    fun onSuccess() {
        failures = 0
    }

    fun onError(code: Int, onDevice: Boolean, sessionAgeMs: Long): Next {
        // silence ends a session with one of these two; that is normal, unless it comes back at once again and again
        if ((code == NO_MATCH || code == SPEECH_TIMEOUT) && sessionAgeMs >= quickMs) {
            failures = 0
            return Next.Restart(250)
        }
        val unusable = code == INSUFFICIENT_PERMISSIONS || code == LANGUAGE_NOT_SUPPORTED || code == LANGUAGE_UNAVAILABLE
        if (onDevice && unusable) {
            failures = 0
            return Next.Fallback(baseDelayMs)
        }
        failures++
        // quiet endings do not count against the on-device recognizer
        if (onDevice && code != NO_MATCH && code != SPEECH_TIMEOUT && code != BUSY && failures >= fallbackAfter) {
            failures = 0
            return Next.Fallback(baseDelayMs)
        }
        val floor = if (code == TOO_MANY_REQUESTS || unusable) 10_000L else baseDelayMs
        val grown = baseDelayMs shl minOf(failures - 1, 16)
        return Next.Restart(minOf(maxOf(floor, grown), maxDelayMs))
    }

    companion object {
        const val SPEECH_TIMEOUT = 6
        const val NO_MATCH = 7
        const val BUSY = 8
        const val INSUFFICIENT_PERMISSIONS = 9
        const val TOO_MANY_REQUESTS = 10
        const val LANGUAGE_NOT_SUPPORTED = 12
        const val LANGUAGE_UNAVAILABLE = 13
    }
}

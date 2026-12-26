package ai.salamander.app.core

/**
 * Model downloads asked for one at a time: the next language only after the recognizer has answered for the one before, so that a second
 * request never lands while the first is still being taken in.
 */
class DownloadQueue(languages: List<String>, private val ask: (String) -> Unit) {
    private val waiting = ArrayDeque(languages)
    private var current: String? = null

    fun start() {
        if (current == null) advance()
    }

    /** The recognizer finished, scheduled or refused the request for [language]. A late or repeated answer changes nothing. */
    fun answered(language: String) {
        if (language == current) advance()
    }

    /** Asks for nothing more. */
    fun stop() {
        waiting.clear()
        current = null
    }

    private fun advance() {
        val next = waiting.removeFirstOrNull()
        current = next
        if (next != null) ask(next)
    }
}

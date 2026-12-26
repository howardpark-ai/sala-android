package ai.salamander.app.core

import ai.salamander.app.R

/** One sound playing on the phone, as far as Android tells an ordinary app: what it is for and what kind it is, never which app plays it. */
data class Sound(val usage: Int, val contentType: Int)

/** Turns the list of playing sounds into a log line when it changes, so that a log shows when navigation guidance played during a call. */
class PlaybackChanges {
    private var last: String? = null

    /** The line for what is playing now, or null when it reads the same as the last one. */
    fun line(playing: List<Sound>): String? {
        val names = playing
            .sortedWith(compareBy(Sound::usage, Sound::contentType))
            .map { Codes.sound(it.usage, it.contentType) }
            .groupingBy { it }
            .eachCount()
            .map { (name, count) -> if (count > 1) Words.of(R.string.sound_count, name, count) else name }
        val line = "$PREFIX: " + if (names.isEmpty()) Words.of(R.string.word_none) else names.joinToString()
        if (line == last) return null
        last = line
        return line
    }

    companion object {
        val PREFIX: String get() = Words.of(R.string.sound_playing)
    }
}

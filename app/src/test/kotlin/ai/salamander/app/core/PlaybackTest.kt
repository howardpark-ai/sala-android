package ai.salamander.app.core

import ai.salamander.app.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlaybackTest : WithWords() {
    private val speech = 1
    private val navigation = Sound(usage = 12, contentType = speech)
    private val call = Sound(usage = 2, contentType = speech)

    @Test
    fun namesWhatIsPlayingAndSaysWhenNothingIs() {
        val changes = PlaybackChanges()
        assertEquals("${Words.of(R.string.sound_playing)}: ${Words.of(R.string.word_none)}", changes.line(emptyList()))
        assertEquals("${Words.of(R.string.sound_playing)}: ${Words.of(R.string.content_speech, Words.of(R.string.usage_navigation))}", changes.line(listOf(navigation)))
        assertEquals("${Words.of(R.string.sound_playing)}: ${Words.of(R.string.word_none)}", changes.line(emptyList()))
    }

    @Test
    fun writesOnlyAChangeWhateverOrderTheSystemListsThem() {
        val changes = PlaybackChanges()
        assertEquals("${Words.of(R.string.sound_playing)}: ${Words.of(R.string.content_speech, Words.of(R.string.word_call))}, ${Words.of(R.string.content_speech, Words.of(R.string.usage_navigation))}", changes.line(listOf(navigation, call)))
        assertNull(changes.line(listOf(call, navigation)))
        assertEquals("${Words.of(R.string.sound_playing)}: ${Words.of(R.string.content_speech, Words.of(R.string.word_call))}", changes.line(listOf(call)))
    }

    @Test
    fun countsTwoOfTheSameKindAndKeepsAnUnknownOne() {
        val changes = PlaybackChanges()
        assertEquals(
            "${Words.of(R.string.sound_playing)}: ${Words.of(R.string.sound_count, Words.of(R.string.content_music, Words.of(R.string.usage_media)), 2)}, ${Words.of(R.string.usage_other, 1002)}",
            changes.line(listOf(Sound(1, 2), Sound(1002, 0), Sound(1, 2))),
        )
    }
}

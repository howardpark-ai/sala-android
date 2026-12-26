package ai.salamander.app.core

import ai.salamander.app.R
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** What happened. [label] is what the screen shows; [name] is what the file holds, so it must not be renamed. */
enum class Kind(private val labelId: Int) {
    START(R.string.word_start),
    CALL(R.string.word_call),
    ACTIVE(R.string.kind_active),
    HOLD(R.string.word_hold),
    RESUME(R.string.kind_resume),
    DISCONNECT(R.string.kind_disconnect),
    END(R.string.kind_end),
    ROUTE(R.string.kind_route),
    FOCUS(R.string.kind_focus),
    AUDIO(R.string.kind_audio),
    MIC(R.string.kind_mic),
    SILENCE_ON(R.string.kind_silence_on),
    SILENCE_OFF(R.string.kind_silence_off),
    QUIET_ON(R.string.kind_quiet_on),
    QUIET_OFF(R.string.kind_quiet_off),
    TTS_DUE(R.string.kind_tts_due),
    TTS_DONE(R.string.kind_tts_done),
    TTS(R.string.kind_tts),
    HEARD(R.string.kind_heard),
    RECOGNIZER(R.string.kind_recognizer),
    ALIVE(R.string.kind_alive),
    ERROR(R.string.word_error),
    ;

    val label: String get() = Words.of(labelId)
}

/**
 * One line of events.log: wall-clock milliseconds, milliseconds since the run began (monotonic, so a clock change cannot bend a duration),
 * the kind and a free text, separated by tabs.
 */
data class Event(val wallMs: Long, val sinceStartMs: Long, val kind: Kind, val detail: String) {
    fun encode(): String = "$wallMs\t$sinceStartMs\t${kind.name}\t${escape(detail)}"

    fun display(zone: TimeZone = TimeZone.getDefault()): String {
        val clock = SimpleDateFormat("HH:mm:ss.SSS", Locale.US).apply { timeZone = zone }.format(Date(wallMs))
        return if (detail.isEmpty()) "$clock  ${kind.label}" else "$clock  ${kind.label}  $detail"
    }

    companion object {
        fun decode(line: String): Event? {
            val parts = line.split('\t', limit = 4)
            if (parts.size != 4) return null
            val wall = parts[0].toLongOrNull() ?: return null
            val since = parts[1].toLongOrNull() ?: return null
            val kind = Kind.entries.firstOrNull { it.name == parts[2] } ?: return null
            return Event(wall, since, kind, unescape(parts[3]))
        }

        private fun escape(text: String): String =
            text.replace("\\", "\\\\").replace("\t", "\\t").replace("\n", "\\n").replace("\r", "\\r")

        private fun unescape(text: String): String {
            val out = StringBuilder(text.length)
            var i = 0
            while (i < text.length) {
                val c = text[i]
                if (c == '\\' && i + 1 < text.length) {
                    out.append(
                        when (val next = text[i + 1]) {
                            't' -> '\t'
                            'n' -> '\n'
                            'r' -> '\r'
                            else -> next
                        },
                    )
                    i += 2
                } else {
                    out.append(c)
                    i++
                }
            }
            return out.toString()
        }
    }
}

/**
 * The event log of one run. Every line is written through to the file at once, so a run that the system kills still has its log.
 * Safe to call from any thread.
 */
class EventLog(
    private val file: File,
    private val wallClock: () -> Long,
    private val monotonicClock: () -> Long,
    private val onEvent: (Event) -> Unit = {},
) : AutoCloseable {
    private val startedAt = monotonicClock()
    private var out: FileOutputStream? = FileOutputStream(file, true)

    fun add(kind: Kind, detail: String = ""): Event {
        val event: Event
        synchronized(this) {
            event = Event(wallClock(), monotonicClock() - startedAt, kind, detail)
            try {
                out?.write((event.encode() + "\n").toByteArray(Charsets.UTF_8))
            } catch (_: java.io.IOException) {
                // a full disk must not end the call; the screen still shows the line
            }
        }
        onEvent(event)
        return event
    }

    @Synchronized
    override fun close() {
        out?.close()
        out = null
    }

    companion object {
        /** Reads a log back; a line cut off by a killed process is skipped. */
        fun read(file: File): List<Event> =
            if (!file.isFile) emptyList() else file.readLines(Charsets.UTF_8).mapNotNull(Event::decode)
    }
}

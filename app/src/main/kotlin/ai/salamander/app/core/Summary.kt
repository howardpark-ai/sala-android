package ai.salamander.app.core

import ai.salamander.app.R
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** The numbers of one run, worked out from its events alone. */
data class Summary(
    val startedWallMs: Long?,
    /** From the moment the call became active to its end (or to the last line written, when the run was cut off). */
    val durationMs: Long,
    val connected: Boolean,
    val ended: Boolean,
    val holds: Int,
    val heldMs: Long,
    val silencings: Int,
    val silencedMs: Long,
    val quietSpells: Int,
    val quietMs: Long,
    val sentencesRead: Int,
    val sentencesPlanned: Int,
    val heard: List<Event>,
    val disconnect: String?,
    val errors: Int,
    /** The longest stretch in which the app's one-second timer did not fire, as the app itself reported it. */
    val stalls: Int,
) {
    fun render(zone: TimeZone = TimeZone.getDefault()): String {
        val date = startedWallMs?.let {
            SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).apply { timeZone = zone }.format(Date(it))
        } ?: "-"
        val status = when {
            !connected -> Words.of(R.string.not_connected)
            ended -> Words.of(R.string.status_completed)
            else -> Words.of(R.string.status_incomplete)
        }
        return buildString {
            appendLine(Words.of(R.string.summary_start, date))
            appendLine(Words.of(R.string.summary_status, status))
            appendLine(Words.of(R.string.summary_duration, duration(durationMs)))
            appendLine(Words.of(R.string.summary_holds, holds, duration(heldMs)))
            appendLine(Words.of(R.string.summary_silencings, silencings, duration(silencedMs)))
            appendLine(Words.of(R.string.summary_quiet, quietSpells, duration(quietMs)))
            appendLine(Words.of(R.string.summary_sentences, sentencesRead, sentencesPlanned))
            appendLine(Words.of(R.string.summary_heard, heard.size))
            appendLine(Words.of(R.string.summary_stalls, stalls))
            appendLine(Words.of(R.string.summary_errors, errors))
            append(Words.of(R.string.summary_disconnect, disconnect ?: "-"))
        }
    }

    companion object {
        /** The start of the text of an ALIVE line that reports a stalled timer. */
        val STALL_PREFIX: String get() = Words.of(R.string.stall_prefix)

        fun duration(ms: Long): String {
            val total = (ms.coerceAtLeast(0) + 500) / 1000
            val h = total / 3600
            val m = (total % 3600) / 60
            val s = total % 60
            return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
        }

        fun of(events: List<Event>, schedule: SentenceSchedule = SentenceSchedule()): Summary {
            val active = events.firstOrNull { it.kind == Kind.ACTIVE }
            val end = events.firstOrNull { it.kind == Kind.END }
            val lastAt = end?.sinceStartMs ?: events.maxOfOrNull { it.sinceStartMs } ?: 0L
            val duration = if (active == null) 0L else (lastAt - active.sinceStartMs).coerceAtLeast(0)
            val holds = spans(events, Kind.HOLD, Kind.RESUME, lastAt)
            val silences = spans(events, Kind.SILENCE_ON, Kind.SILENCE_OFF, lastAt)
            val quiet = spans(events, Kind.QUIET_ON, Kind.QUIET_OFF, lastAt)
            val due = events.count { it.kind == Kind.TTS_DUE }
            return Summary(
                startedWallMs = events.firstOrNull()?.wallMs,
                durationMs = duration,
                connected = active != null,
                ended = end != null,
                holds = holds.count,
                heldMs = holds.totalMs,
                silencings = silences.count,
                silencedMs = silences.totalMs,
                quietSpells = quiet.count,
                quietMs = quiet.totalMs,
                sentencesRead = events.count { it.kind == Kind.TTS_DONE },
                // by the clock, so that a timer that slept through some sentences shows as missed ones
                sentencesPlanned = if (active == null) 0 else maxOf(due, schedule.plannedBy(duration)),
                heard = events.filter { it.kind == Kind.HEARD },
                disconnect = events.firstOrNull { it.kind == Kind.DISCONNECT }?.detail,
                errors = events.count { it.kind == Kind.ERROR },
                stalls = events.count { it.kind == Kind.ALIVE && it.detail.startsWith(STALL_PREFIX) },
            )
        }

        private data class Spans(val count: Int, val totalMs: Long)

        /** Pairs each opening event with the next closing one; a second opening inside a span is the same span; one left open lasts until [lastAt]. */
        private fun spans(events: List<Event>, open: Kind, close: Kind, lastAt: Long): Spans {
            var count = 0
            var total = 0L
            var since: Long? = null
            for (event in events) {
                if (event.kind == open && since == null) {
                    since = event.sinceStartMs
                    count++
                } else if (event.kind == close && since != null) {
                    total += event.sinceStartMs - since
                    since = null
                }
            }
            if (since != null) total += (lastAt - since).coerceAtLeast(0)
            return Spans(count, total)
        }
    }
}

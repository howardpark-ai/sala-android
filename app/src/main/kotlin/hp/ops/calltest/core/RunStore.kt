// one added comment line
package hp.ops.calltest.core

import hp.ops.calltest.R
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** The folders of the test runs: <root>/<yyyyMMdd-HHmmss>/ holds events.log and audio/. */
class RunStore(private val root: File) {
    fun create(nowMs: Long, zone: TimeZone = TimeZone.getDefault()): File {
        val base = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).apply { timeZone = zone }.format(Date(nowMs))
        var dir = File(root, base)
        var n = 2
        while (dir.exists()) dir = File(root, "$base-${n++}")
        if (!File(dir, AUDIO).mkdirs()) throw IOException("cannot make $dir")
        return dir
    }

    /** Newest first. */
    fun list(): List<File> =
        root.listFiles()?.filter { it.isDirectory && NAME.matches(it.name) }?.sortedByDescending { it.name }.orEmpty()

    fun get(id: String): File? = list().firstOrNull { it.name == id }

    /** Deletes every run but [keep] (the one in progress). @return how many were deleted. */
    fun deleteAll(keep: String? = null): Int = list().filter { it.name != keep }.count { it.deleteRecursively() }

    companion object {
        const val LOG = "events.log"
        const val AUDIO = "audio"
        private val NAME = Regex("""\d{8}-\d{6}(-\d+)?""")

        /** The mark in a run's folder that the server has its record. It is not part of the zip. */
        private const val SENT = "sent"

        fun isSent(run: File): Boolean = File(run, SENT).isFile

        fun markSent(run: File) = File(run, SENT).writeText("")

        /**
         * Writes the run's summary, readable log and recordings into [zip]. Only the zip is shared. A run in progress can be zipped: each file
         * is taken as long as it is at that moment.
         */
        fun zip(run: File, zip: File, zone: TimeZone = TimeZone.getDefault()) {
            val events = EventLog.read(File(run, LOG))
            val parent = zip.parentFile
            if (parent != null && !parent.isDirectory && !parent.mkdirs()) throw IOException("cannot make $parent")
            var complete = false
            try {
                ZipOutputStream(zip.outputStream().buffered()).use { out ->
                    fun entry(name: String, write: () -> Unit) {
                        out.putNextEntry(ZipEntry("${run.name}/$name"))
                        write()
                        out.closeEntry()
                    }
                    entry("summary.txt") { out.write(report(events, zone).toByteArray(Charsets.UTF_8)) }
                    val log = File(run, LOG)
                    if (log.isFile) entry(LOG) { log.inputStream().use { it.copyTo(out) } }
                    File(run, AUDIO).listFiles()?.filter { it.isFile }?.sortedBy { it.name }?.forEach { file ->
                        entry("$AUDIO/${file.name}") { file.inputStream().use { it.copyTo(out) } }
                    }
                }
                complete = true
            } finally {
                if (!complete) zip.delete()
            }
        }

        /** The text of the result view: the numbers, the recognized lines, then the whole log. */
        fun report(events: List<Event>, zone: TimeZone = TimeZone.getDefault()): String = buildString {
            appendLine(Summary.of(events).render(zone))
            appendLine()
            appendLine(Words.of(R.string.heard))
            val heard = events.filter { it.kind == Kind.HEARD }
            if (heard.isEmpty()) appendLine("-") else heard.forEach { appendLine(it.display(zone)) }
            appendLine()
            appendLine(Words.of(R.string.log))
            events.forEach { appendLine(it.display(zone)) }
        }
    }
}

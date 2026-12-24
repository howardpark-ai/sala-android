package hp.ops.calltest.sala

import hp.ops.calltest.core.RunStore
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Sends the record of a finished call (the zip that Share makes) to the sala server, once: a run is marked sent only when the server says it has
 * it, and a run without the mark is tried again on the next pass. No Android classes, so the JVM tests run it. Server contract:
 *   POST /api/call-record (Content-Type application/zip, the WebView's cookies) -> 200 {"ok": true, ..}; anything else means not stored.
 * Nothing here puts a cookie value into a message: every line it logs is safe for logcat.
 */
object RecordUpload {
    private const val PATH = "/api/call-record"
    private const val CONNECT_MS = 15_000
    private const val READ_MS = 60_000
    private const val MAX_BODY = 4096
    private val ACCEPTED = Regex(""""ok"\s*:\s*true""")

    sealed class Outcome {
        object Sent : Outcome()

        /** This record did not go through (the server will not take it, or the connection broke while it was sent); the others are still tried. */
        data class Failed(val why: String) : Outcome()

        /** Nothing can be sent now (offline, signed out, server trouble): the pass ends here. */
        data class Unavailable(val why: String) : Outcome()
    }

    fun outcome(status: Int, body: String): Outcome = when {
        status == 200 && ACCEPTED.containsMatchIn(body) -> Outcome.Sent
        status == 400 || status == 413 || status == 415 -> Outcome.Failed("HTTP $status")
        status in 300..399 || status == 401 || status == 403 -> Outcome.Unavailable("signed out or not allowed (HTTP $status)")
        else -> Outcome.Unavailable("the server did not take it (HTTP $status)")
    }

    /**
     * Zips and sends each run of [runs] that is not marked sent, oldest first. [runs] must hold finished runs only. [work] is a folder of this
     * pass alone for the zips.
     */
    fun pass(runs: List<File>, work: File, send: (File) -> Outcome, log: (String) -> Unit, sent: () -> Unit = {}) {
        work.deleteRecursively() // a zip left by a process that was killed while sending
        for (run in runs.sortedBy { it.name }) {
            if (!run.isDirectory || RunStore.isSent(run)) continue
            val zip = File(work, "${run.name}.zip")
            try {
                RunStore.zip(run, zip)
                log("${run.name}: sending ${zip.length()} bytes")
                when (val outcome = send(zip)) {
                    Outcome.Sent -> {
                        RunStore.markSent(run)
                        log("${run.name}: sent")
                        sent()
                    }
                    is Outcome.Failed -> log("${run.name}: not sent, ${outcome.why}; kept for the next try")
                    is Outcome.Unavailable -> {
                        log("${run.name}: not sent, ${outcome.why}; kept for the next try")
                        return
                    }
                }
            } catch (e: IOException) {
                log("${run.name}: not sent, ${e.javaClass.simpleName} on the phone's files; kept for the next try")
            } finally {
                zip.delete()
            }
        }
    }

    /** POSTs [zip] to [site] with the WebView's [cookies] for it. A redirect is not followed, so the cookies go to [site] only. Off the main thread. */
    fun post(zip: File, cookies: String?, site: String = SalaLogic.HOME_URL): Outcome {
        if (cookies.isNullOrBlank()) return Outcome.Unavailable("signed out (no cookies)")
        var connection: HttpURLConnection? = null
        return try {
            connection = URL(site + PATH).openConnection() as HttpURLConnection
            connection.requestMethod = "POST"
            connection.connectTimeout = CONNECT_MS
            connection.readTimeout = READ_MS
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/zip")
            connection.setRequestProperty("Cookie", cookies)
            connection.setFixedLengthStreamingMode(zip.length())
            connection.connect()
            send(zip, connection)
        } catch (e: IOException) {
            Outcome.Unavailable("no connection to the server (${e.javaClass.simpleName})")
        } finally {
            connection?.disconnect()
        }
    }

    /** The transfer on an open connection. A break here counts against this record only: one that never gets through must not hold the others. */
    private fun send(zip: File, connection: HttpURLConnection): Outcome = try {
        connection.outputStream.use { out -> zip.inputStream().use { it.copyTo(out) } }
        val status = connection.responseCode
        val stream = if (status in 200..299) connection.inputStream else connection.errorStream
        val body = stream?.use { SalaLogic.readCapped(it, MAX_BODY) }
        outcome(status, body?.toString(Charsets.UTF_8) ?: "")
    } catch (e: IOException) {
        Outcome.Failed("the connection broke while sending (${e.javaClass.simpleName})")
    }
}

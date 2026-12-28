package ai.salamander.app

import ai.salamander.app.screen.SalaLogic
import java.net.HttpURLConnection
import java.net.URL

/**
 * The one place the app's requests are set up. Every request follows no redirect (a cookie goes to the address asked and nowhere else) and
 * uses no cache. Nothing here catches or logs: each caller decides what a failure means. No Android classes, so the JVM tests run it.
 */
internal object SalaHttp {
    /** A connection to [url], not yet connected. [open] is replaced by a test. */
    fun request(
        url: String,
        method: String,
        connectMs: Int,
        readMs: Int = connectMs,
        headers: Map<String, String> = emptyMap(),
        open: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection },
    ): HttpURLConnection {
        val connection = open(URL(url))
        connection.requestMethod = method
        connection.connectTimeout = connectMs
        connection.readTimeout = readMs
        connection.instanceFollowRedirects = false
        connection.useCaches = false
        headers.forEach { (name, value) -> connection.setRequestProperty(name, value) }
        return connection
    }

    /** The answer's body, from the error stream when [status] is not a 2xx: null when there is none, or when it is longer than [cap]. */
    fun body(connection: HttpURLConnection, status: Int, cap: Int): ByteArray? {
        val stream = if (status in 200..299) connection.inputStream else connection.errorStream
        return stream?.use { SalaLogic.readCapped(it, cap) }
    }

    /** Sends [json] and returns the HTTP status. The answer's body is read and dropped. */
    fun sendJson(connection: HttpURLConnection, json: String): Int {
        connection.doOutput = true
        connection.outputStream.use { it.write(json.toByteArray(Charsets.UTF_8)) }
        // Reading the status is what sends the request.
        val code = connection.responseCode
        runCatching { (if (code >= 400) connection.errorStream else connection.inputStream)?.use { it.readBytes() } }
        return code
    }
}

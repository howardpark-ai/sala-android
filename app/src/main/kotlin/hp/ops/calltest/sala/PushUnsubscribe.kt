package hp.ops.calltest.sala

import java.net.HttpURLConnection
import java.net.URL

/** Tells the sala server to drop this phone's push subscription (POST api/push/unsubscribe {"endpoint"}), so a signed-out phone gets no notifications. Never logs the endpoint. */
object PushUnsubscribe {
    const val PATH = "/api/push/unsubscribe"

    /** The request body: the endpoint as a JSON string with the characters JSON needs escaped. */
    fun body(endpoint: String): String {
        val sb = StringBuilder("{\"endpoint\":\"")
        for (c in endpoint) when {
            c == '"' -> sb.append("\\\"")
            c == '\\' -> sb.append("\\\\")
            c < ' ' -> sb.append("\\u%04x".format(c.code))
            else -> sb.append(c)
        }
        return sb.append("\"}").toString()
    }

    /** True when there is something to send: an endpoint and a cookie. */
    fun canSend(endpoint: String?, cookies: String?): Boolean = !endpoint.isNullOrBlank() && !cookies.isNullOrBlank()

    /** Best effort, off the main thread; returns the HTTP status or a short reason with no address in it. Redirects are not followed. */
    fun post(endpoint: String, cookies: String, site: String = SalaLogic.HOME_URL): String {
        var connection: HttpURLConnection? = null
        return try {
            connection = URL(site + PATH).openConnection() as HttpURLConnection
            connection.requestMethod = "POST"
            connection.connectTimeout = 10_000
            connection.readTimeout = 10_000
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            connection.setRequestProperty("Cookie", cookies)
            connection.outputStream.use { it.write(body(endpoint).toByteArray(Charsets.UTF_8)) }
            // Reading the status is what sends the request.
            val code = connection.responseCode
            runCatching { (if (code >= 400) connection.errorStream else connection.inputStream)?.use { it.readBytes() } }
            "status $code"
        } catch (e: Exception) {
            "failed (${e.javaClass.simpleName})"
        } finally {
            connection?.disconnect()
        }
    }
}

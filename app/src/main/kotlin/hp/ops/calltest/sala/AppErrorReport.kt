package hp.ops.calltest.sala

import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * A small error report for a main frame that failed to load (POST /sessions/api/app-error, through the board's `/sessions/` pass-through; JSON of at most 1 KB, the WebView's cookie header): the kind, a
 * code, the route shape (no host, query or ids), the app version, the SDK, whether it follows a retry, and a bounded time. No free text, no error
 * description. The server answers 204 when it kept the report; any other answer keeps it here, in one pending slot (the newest replaces the older),
 * for the next start. No Android classes here, so the unit tests run it; the sender never logs and never reports its own failure.
 */
object AppErrorReport {
    const val PATH = "/sessions/api/app-error"
    const val LOAD_ERROR = "load-error"
    const val HTTP_ERROR = "http-error"
    const val START_TIMEOUT = "start-timeout"
    const val MIN_GAP_MS = 30_000L
    const val MAX_PER_DAY = 20
    const val MAX_PATH = 80
    const val MAX_T_CLIENT = 3_600_000L
    private const val DAY_MS = 86_400_000L
    private val KEEP = setOf("app-signin", "app-update")
    private val WORD = Regex("[a-z]{1,20}")

    /** The route shape of an address: no scheme, host, query or fragment; any segment that is not a plain lowercase word (a number, an item key) is ":id". At most [MAX_PATH] chars. */
    fun shape(url: String?): String {
        if (url.isNullOrBlank()) return "/"
        var rest = url.substringBefore('#').substringBefore('?')
        val scheme = rest.indexOf("://")
        rest = if (scheme >= 0) rest.substring(scheme + 3).let { it.substring(it.indexOf('/').let { i -> if (i < 0) it.length else i }) } else rest
        val segments = rest.split('/').filter { it.isNotEmpty() }.map { if (it in KEEP || WORD.matches(it)) it else ":id" }
        val path = "/" + segments.joinToString("/")
        return if (path.length <= MAX_PATH) path else path.substring(0, MAX_PATH)
    }

    fun json(kind: String, code: Int, path: String, app: String, sdk: Int, retry: Boolean, tClientMs: Long): String =
        "{\"kind\":\"" + kind + "\",\"code\":" + code + ",\"path\":\"" + path.filter { it in ' '..'~' && it != '"' && it != '\\' } + "\"," +
            "\"app\":\"" + app.filter { it.isLetterOrDigit() || it == '.' || it == '-' }.take(20) + "\",\"sdk\":" + sdk + ",\"retry\":" + retry + "," +
            "\"t_client\":" + tClientMs.coerceIn(0, MAX_T_CLIENT) + "}"

    /** What the app keeps in its own storage folder: the throttle's numbers and the one pending report. */
    class Store(private val dir: File, private val clock: () -> Long = System::currentTimeMillis) {
        private val throttleFile get() = File(dir, "sala-app-error-throttle")
        private val pendingFile get() = File(dir, "sala-app-error-pending")

        /** True (and counted) when a send is allowed now: at least [MIN_GAP_MS] since the last one and under [MAX_PER_DAY] today. */
        @Synchronized
        fun allow(): Boolean {
            val now = clock()
            val parts = runCatching { throttleFile.readText().trim().split(' ').map { it.toLong() } }.getOrNull()
            val last = parts?.getOrNull(0) ?: 0L
            val day = parts?.getOrNull(1) ?: -1L
            val count = parts?.getOrNull(2) ?: 0L
            val today = now / DAY_MS
            val n = if (day == today) count else 0L
            if (last != 0L && now - last in 0 until MIN_GAP_MS) return false
            if (n >= MAX_PER_DAY) return false
            runCatching { throttleFile.writeText(now.toString() + " " + today + " " + (n + 1)) }
            return true
        }

        @Synchronized fun savePending(json: String) { runCatching { pendingFile.writeText(json) } }
        @Synchronized fun pending(): String? = runCatching { pendingFile.readText() }.getOrNull()?.takeIf { it.isNotBlank() }
        @Synchronized fun clearPending() { runCatching { pendingFile.delete() } }
    }

    /** Keeps [json] as the pending report, then sends it when the throttle and the cookie allow; only a 204 clears it. Off the main thread. */
    fun submit(store: Store, json: String, cookies: String?, site: String = SalaLogic.HOME_URL) {
        store.savePending(json)
        flush(store, cookies, site)
    }

    /** Sends the pending report, if any, when a session cookie exists and the throttle allows. A 204 clears it; anything else (offline, 401, 403, 5xx) keeps it. */
    fun flush(store: Store, cookies: String?, site: String = SalaLogic.HOME_URL) {
        val json = store.pending() ?: return
        if (cookies.isNullOrBlank() || !store.allow()) return
        if (post(json, cookies, site) == 204) store.clearPending()
    }

    /** The HTTP status, or -1 when the request failed. Redirects are not followed. */
    fun post(
        json: String,
        cookies: String,
        site: String = SalaLogic.HOME_URL,
        open: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection },
    ): Int {
        var connection: HttpURLConnection? = null
        return try {
            connection = open(URL(site + PATH))
            connection.requestMethod = "POST"
            connection.connectTimeout = 5_000
            connection.readTimeout = 5_000
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            connection.setRequestProperty("Cookie", cookies)
            connection.setRequestProperty("Origin", site) // the pass-through refuses a write without the board's own origin (403)
            connection.outputStream.use { it.write(json.toByteArray(Charsets.UTF_8)) }
            val code = connection.responseCode
            runCatching { (if (code >= 400) connection.errorStream else connection.inputStream)?.use { it.readBytes() } }
            code
        } catch (e: Exception) {
            -1
        } finally {
            connection?.disconnect()
        }
    }
}

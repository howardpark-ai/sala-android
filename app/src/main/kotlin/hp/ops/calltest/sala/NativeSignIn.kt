package hp.ops.calltest.sala

import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.NoCredentialException
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * The native sign-in (Credential Manager "Sign in with Google"): the pure rules and the two HTTP calls to the server. No Android classes except
 * the androidx.credentials exception types, so the JVM tests run it. Server contract:
 *   POST /app-signin/nonce  -> 200, body = a one-use nonce (base64url, 300 s)
 *   POST /app-signin/google (id_token=..&nonce=.. as a form) -> 204 + Set-Cookie __Host-sala_app; 400 any failure, 429 rate limited, 404 feature off.
 * No function here puts an ID token, a nonce or a cookie value into a message: every text it returns is safe for the probe bar and logcat.
 */
object NativeSignIn {
    const val COOKIE_NAME = "__Host-sala_app"

    /** Cloudflare Access's session cookie: the only one the server honours off the tailnet (the browser sign-in, [BrowserSignIn], brings it). */
    const val ACCESS_COOKIE_NAME = "CF_Authorization"
    const val NOT_SET_UP = "sign-in is not set up (web client id missing)"

    /** A sign-in that succeeded this recently and still ends at the web sign-in page means the server did not take the session. */
    const val DID_NOT_TAKE_MS = 30_000L

    private const val TIMEOUT_MS = 15_000
    private const val MAX_BODY = 4096
    private val SESSION_COOKIES = setOf(COOKIE_NAME, ACCESS_COOKIE_NAME)
    private val NONCE = Regex("[A-Za-z0-9_-]{16,512}")

    enum class Kind { NOT_SET_UP, CANCELLED, NO_ACCOUNT, CREDENTIAL, REFUSED, RATE_LIMITED, OFF, UNAVAILABLE, UNEXPECTED, NETWORK }

    /** [message] is what the person reads; a cancelled sign-in is [quiet] (the sign-in button shows again and no error banner). */
    data class Failure(val kind: Kind, val message: String) {
        val quiet: Boolean get() = kind == Kind.CANCELLED
    }

    /** One cookie from a Set-Cookie header: [header] is the whole header value as `CookieManager.setCookie` takes it. */
    class SessionCookie(val name: String, val header: String) {
        override fun toString() = "SessionCookie($name)" // never the value
    }

    sealed class Reply {
        class Nonce(val value: String) : Reply() { override fun toString() = "Nonce" }
        class Session(val cookies: List<SessionCookie>) : Reply()
        class Failed(val failure: Failure) : Reply()
    }

    // ---- decisions

    /** The WebView needs a sign-in when its cookies for the site carry no (or an empty) session cookie: the app's own or Access's. */
    fun hasSession(cookieHeader: String?): Boolean =
        cookieHeader?.split(';')?.any { part ->
            val p = part.trim()
            p.substringBefore('=') in SESSION_COOKIES && p.contains('=') && p.substringAfter('=').isNotEmpty()
        } ?: false

    fun needsSignIn(cookieHeader: String?): Boolean = !hasSession(cookieHeader)

    enum class NavDecision { START, ALREADY_RUNNING, DID_NOT_TAKE }

    /**
     * The WebView was sent to a web sign-in page (an expired session). Start the native sign-in, unless one is running, or one succeeded
     * within [DID_NOT_TAKE_MS] and the server still sends the WebView to sign in (a loop to stop).
     */
    fun decideOnSignInPage(running: Boolean, lastSuccessAt: Long?, now: Long): NavDecision = when {
        running -> NavDecision.ALREADY_RUNNING
        lastSuccessAt != null && now - lastSuccessAt in 0 until DID_NOT_TAKE_MS -> NavDecision.DID_NOT_TAKE
        else -> NavDecision.START
    }

    // ---- error mapping

    fun fromStatus(status: Int): Failure = when (status) {
        400 -> Failure(Kind.REFUSED, "the server refused this sign-in (HTTP 400)")
        429 -> Failure(Kind.RATE_LIMITED, "too many sign-in tries, wait a minute and tap sign in again (HTTP 429)")
        404 -> Failure(Kind.OFF, "app sign-in is switched off on the server (HTTP 404)")
        // the board's own answer when sala is slow or away: the person is still signed in, so it is a "try again", never a sign-out and never a browser sign-in
        502, 503, 504 -> Failure(Kind.UNAVAILABLE, "the server is not reachable right now, tap sign in again in a minute (HTTP $status)")
        else -> Failure(Kind.UNEXPECTED, "unexpected answer from the server (HTTP $status)")
    }

    fun fromCredentialError(e: Throwable): Failure = when (e) {
        is GetCredentialCancellationException -> Failure(Kind.CANCELLED, "sign-in cancelled")
        is NoCredentialException -> Failure(Kind.NO_ACCOUNT, "no Google account on this phone")
        is GetCredentialException -> Failure(Kind.CREDENTIAL, "Google sign-in failed: ${e.type}: ${e.message ?: "(no message)"}")
        else -> Failure(Kind.CREDENTIAL, "Google sign-in failed: ${e.javaClass.simpleName}: ${e.message ?: "(no message)"}")
    }

    fun fromNetwork(e: IOException) = Failure(Kind.NETWORK, "no answer from the server (${e.javaClass.simpleName})")

    // ---- request and answer text

    fun formBody(idToken: String, nonce: String): String =
        "id_token=" + URLEncoder.encode(idToken, "UTF-8") + "&nonce=" + URLEncoder.encode(nonce, "UTF-8")

    /** The nonce from the nonce answer's body, or null when it is not base64url text of a plausible length. */
    fun parseNonce(body: String): String? = body.trim().takeIf { NONCE.matches(it) }

    /**
     * The cookies of a response's header fields (`HttpURLConnection.headerFields`: the status line has a null key, the name's case is the
     * server's). A cookie with no name, no value, or Max-Age 0 or less (a deletion) is dropped.
     */
    fun parseSetCookies(headers: Map<String?, List<String>>?): List<SessionCookie> =
        headers.orEmpty().entries
            .filter { it.key.equals("Set-Cookie", ignoreCase = true) }
            .flatMap { it.value }
            .mapNotNull { header ->
                val segments = header.split(';').map { it.trim() }
                val name = segments.first().substringBefore('=').trim()
                val value = if (segments.first().contains('=')) segments.first().substringAfter('=') else ""
                val maxAge = segments.drop(1).firstOrNull { it.startsWith("max-age=", ignoreCase = true) }
                    ?.substringAfter('=')?.trim()?.toLongOrNull()
                if (name.isEmpty() || value.isEmpty() || (maxAge != null && maxAge <= 0)) null else SessionCookie(name, header)
            }

    // ---- the two calls (run them off the main thread)

    fun fetchNonce(site: String = SalaLogic.HOME_URL): Reply = post(site + "/app-signin/nonce", null) { code, body, _ ->
        if (code != 200) return@post Reply.Failed(fromStatus(code))
        parseNonce(body)?.let { Reply.Nonce(it) } ?: Reply.Failed(Failure(Kind.UNEXPECTED, "unexpected nonce answer from the server"))
    }

    fun exchange(idToken: String, nonce: String, site: String = SalaLogic.HOME_URL): Reply =
        post(site + "/app-signin/google", formBody(idToken, nonce)) { code, _, headers ->
            if (code != 204) return@post Reply.Failed(fromStatus(code))
            val cookies = parseSetCookies(headers)
            if (cookies.none { it.name == COOKIE_NAME }) {
                Reply.Failed(Failure(Kind.UNEXPECTED, "the server answered 204 but sent no session cookie"))
            } else {
                Reply.Session(cookies)
            }
        }

    internal fun post(url: String, form: String?, read: (Int, String, Map<String?, List<String>>) -> Reply): Reply {
        val connection = try { URL(url).openConnection() as HttpURLConnection } catch (e: IOException) { return Reply.Failed(fromNetwork(e)) }
        return try {
            connection.requestMethod = "POST"
            connection.connectTimeout = TIMEOUT_MS
            connection.readTimeout = TIMEOUT_MS
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            if (form == null) {
                connection.setFixedLengthStreamingMode(0)
                connection.doOutput = true
                connection.outputStream.close()
            } else {
                val bytes = form.toByteArray(Charsets.UTF_8)
                connection.doOutput = true
                connection.setFixedLengthStreamingMode(bytes.size)
                connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
                connection.outputStream.use { it.write(bytes) }
            }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val body = stream?.use { String(SalaLogic.readCapped(it, MAX_BODY) ?: ByteArray(0), Charsets.UTF_8) } ?: ""
            read(code, body, connection.headerFields)
        } catch (e: IOException) {
            Reply.Failed(fromNetwork(e))
        } finally {
            connection.disconnect()
        }
    }

    /** The probe-bar and logcat lines of the flow. They take no token, nonce or cookie value, so none can leak. */
    object Log {
        fun nonceRequested() = "sign-in: asking the server for a nonce"
        fun chooserOpened() = "sign-in: Google account chooser opened"
        fun tokenReceived() = "sign-in: Google answered, sending the ID token to the server"
        fun cookiesSet(cookies: List<SessionCookie>) = "sign-in: server accepted, session cookie set (${cookies.joinToString(", ") { it.name }})"
        fun failed(failure: Failure) = "sign-in ${if (failure.quiet) "stopped" else "failed"}: ${failure.message}"
        fun notTaken() = "sign-in did not take: the server still sends the WebView to sign in"
    }
}

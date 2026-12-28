package ai.salamander.app.signin

import ai.salamander.app.screen.Hosts
import ai.salamander.app.screen.SalaLogic
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * The browser sign-in, the fallback when the native one cannot start (off the tailnet, Cloudflare Access answers the nonce call with a redirect):
 * a Chrome Auth Tab (a Custom Tab where the browser has no Auth Tab) opens the server's `/app-signin/start`, the person signs in there (Access's page, Google), the server answers with a redirect to
 * the app's verified link `https://<app host>/app-signin/done#code=..&state=..`, and the app trades the one-time code and its PKCE verifier for the session cookies at
 * `POST /app-signin/pickup` (RFC 8252, RFC 7636). No Android classes, so the JVM tests run it. Server side: salamander web/src/sala_web/appsignin.py.
 *
 * Android ties that link to this app's signing certificate (the host's `/.well-known/assetlinks.json`), so no other app can claim it, and there is no other
 * way back: where the link is not verified the sign-in fails with a plain line. A code lives 60 s and works once, and only with the verifier kept here; a redirect with
 * another state, or while no sign-in is open, is ignored. No function puts a code, verifier, state or cookie value into a message.
 */
object BrowserSignIn {
    /** The link the answer comes back on. The manifest's filter names the same host and path, and the server's link address must be this host. */
    const val REDIRECT_HOST = Hosts.APP_HOST
    const val REDIRECT_PATH = "/app-signin/done"

    /** A sign-in left open longer than this is dead: its verifier is dropped and a new one may start. */
    const val PENDING_TTL_MS = 300_000L

    private val encoder = Base64.getUrlEncoder().withoutPadding()

    /** The sign-in in flight. [verifier] and [state] stay in memory only. */
    class Pending(val verifier: String, val state: String, val startedAt: Long) {
        override fun toString() = "Pending" // never the verifier or state
    }

    /** Why a redirect with another state is ignored: it belongs to an older sign-in (two starts in a row); the newer one stays open. */
    const val STATE_MISMATCH = "state mismatch (older sign-in)"

    /** Where the pending sign-in survives a process death: app-private storage on Android, a map in the tests. [write] null clears it. */
    interface KeyValue {
        fun read(key: String): String?
        fun write(values: Map<String, String>?)
    }

    private const val K_VERIFIER = "verifier"
    private const val K_STATE = "state"
    private const val K_STARTED = "startedAt"

    fun save(store: KeyValue, pending: Pending) =
        store.write(mapOf(K_VERIFIER to pending.verifier, K_STATE to pending.state, K_STARTED to pending.startedAt.toString()))

    fun clear(store: KeyValue) = store.write(null)

    /** The stored sign-in as it was left (expired or not: [onRedirect] answers an expired one with its End), or null. */
    fun load(store: KeyValue): Pending? {
        val verifier = store.read(K_VERIFIER) ?: return null
        val state = store.read(K_STATE) ?: return null
        val startedAt = store.read(K_STARTED)?.toLongOrNull() ?: return null
        return Pending(verifier, state, startedAt)
    }

    /** The stored sign-in if it is still open; an expired one is removed and null comes back. */
    fun loadOpen(store: KeyValue, now: Long): Pending? {
        val pending = load(store) ?: return null
        if (isOpen(pending, now)) return pending
        clear(store)
        return null
    }

    fun isOpen(pending: Pending?, now: Long): Boolean = pending != null && now >= pending.startedAt && now - pending.startedAt < PENDING_TTL_MS

    // ---- which flow

    /** The native sign-in starts with the nonce call; anything but 200 with a nonce (Access's 302, no route, no network) hands over to the browser; a 404 (board switch off) or a 502, 503 or 504 (the board cannot reach sala) does not: the error is shown. */
    /** An answer from the board itself (switched off: 404; sala away: 502/503/504): the browser sign-in would end on the same board, so it only shows the error. */
    private val NO_BROWSER_FALLBACK = setOf(NativeSignIn.Kind.UNAVAILABLE, NativeSignIn.Kind.OFF)

    fun fallsBackToBrowser(nonceReply: NativeSignIn.Reply): Boolean =
        nonceReply !is NativeSignIn.Reply.Nonce && !(nonceReply is NativeSignIn.Reply.Failed && nonceReply.failure.kind in NO_BROWSER_FALLBACK)

    // ---- PKCE, state and the start address

    private fun randomToken(random: SecureRandom, bytes: Int): String = ByteArray(bytes).also(random::nextBytes).let(encoder::encodeToString)

    /** A verifier (32 random bytes, 43 base64url characters), a state (16 bytes, 22 characters), and now. */
    fun newPending(now: Long, random: SecureRandom = SecureRandom()) = Pending(randomToken(random, 32), randomToken(random, 16), now)

    /** base64url without padding of SHA-256 of the verifier's ASCII bytes (RFC 7636, method S256). */
    fun challenge(verifier: String): String =
        encoder.encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))

    /** The address the Custom Tab opens. The challenge and state are url-safe already. */
    fun startUrl(pending: Pending, site: String = SalaLogic.HOME_URL): String =
        // r=link: answer on the app link
        "$site/app-signin/start?c=${challenge(pending.verifier)}&s=${pending.state}&r=link"

    fun pickupBody(code: String, verifier: String): String =
        "code=" + URLEncoder.encode(code, "UTF-8") + "&verifier=" + URLEncoder.encode(verifier, "UTF-8")

    // ---- the redirect

    /** True when [url] is the sign-in's link: https, exactly the app's host (no port or user) and the path. */
    fun isRedirect(url: String?): Boolean = redirectUri(url) != null

    private fun redirectUri(url: String?): URI? {
        val uri = try {
            URI(url.orEmpty())
        } catch (_: Exception) {
            null
        }
        return uri?.takeIf {
            it.scheme == "https" && it.rawAuthority == REDIRECT_HOST &&
                it.rawPath == REDIRECT_PATH
        }
    }

    sealed class Step {
        /** Trade [code] and [verifier] at the pickup. */
        class Pickup(val code: String, val verifier: String) : Step() { override fun toString() = "Pickup" }

        /** Not ours: no sign-in open, an expired one, or another state. The pending sign-in stays as it was. */
        class Ignore(val why: String) : Step()

        /** The state matched but there is no usable code, or the sign-in expired: it ends. */
        class End(val failure: NativeSignIn.Failure) : Step()
    }

    /** What the redirect [url] means for the [pending] sign-in. The state is compared in constant time; a stranger's redirect cannot end the real sign-in. */
    fun onRedirect(url: String?, pending: Pending?, now: Long): Step {
        if (pending == null) return Step.Ignore("no sign-in open")
        if (!isOpen(pending, now)) return Step.End(NativeSignIn.Failure(NativeSignIn.Kind.UNEXPECTED, "the browser sign-in took too long, tap sign in again"))
        val params = redirectParams(url) ?: return Step.Ignore("not the sign-in redirect")
        val state = params["state"] ?: return Step.Ignore(STATE_MISMATCH)
        if (!MessageDigest.isEqual(state.toByteArray(Charsets.UTF_8), pending.state.toByteArray(Charsets.UTF_8))) return Step.Ignore(STATE_MISMATCH)
        val code = params["code"]
        return if (code.isNullOrEmpty()) {
            Step.End(NativeSignIn.Failure(NativeSignIn.Kind.UNEXPECTED, "the browser sign-in came back without a code"))
        } else {
            Step.Pickup(code, pending.verifier)
        }
    }

    // ---- the Auth Tab's answer

    /** `AuthTabIntent`'s result codes (the unit tests check they are the library's values; this file takes no Android class). */
    const val AUTH_RESULT_OK = -1
    const val AUTH_RESULT_CANCELED = 0
    const val AUTH_RESULT_VERIFICATION_FAILED = 2
    const val AUTH_RESULT_VERIFICATION_TIMED_OUT = 3

    const val LINK_NOT_VERIFIED =
        "this phone has not verified the app's sign-in link, so the browser sign-in cannot finish"

    /**
     * What the Auth Tab's answer means for the [pending] sign-in. [url] is the redirect the tab returned (null unless [resultCode] is OK); an OK answer goes
     * through [onRedirect], so the state, code, verifier and expiry checks are the ones the intent-filter path runs. A closed tab or any other code ends the
     * open sign-in with a plain line; with none open there is nothing to end.
     */
    fun onAuthResult(resultCode: Int, url: String?, pending: Pending?, now: Long): Step = when {
        resultCode == AUTH_RESULT_OK -> onRedirect(url, pending, now)
        pending == null -> Step.Ignore("no sign-in open")

        resultCode == AUTH_RESULT_CANCELED -> Step.End(
            NativeSignIn.Failure(
                NativeSignIn.Kind.UNEXPECTED,
                "the browser sign-in was closed, tap sign in again",
            ),
        )

        resultCode == AUTH_RESULT_VERIFICATION_FAILED ||
            resultCode == AUTH_RESULT_VERIFICATION_TIMED_OUT ->
            Step.End(NativeSignIn.Failure(NativeSignIn.Kind.UNEXPECTED, LINK_NOT_VERIFIED))
        else -> Step.End(NativeSignIn.Failure(NativeSignIn.Kind.UNEXPECTED, "the browser sign-in could not finish (result $resultCode), tap sign in again"))
    }

    private fun redirectParams(url: String?): Map<String, String>? {
        // after "#": the values never reach a server
        val fragment = redirectUri(url)?.rawFragment ?: return null
        return fragment.split('&').mapNotNull { part ->
            val eq = part.indexOf('=')
            if (eq <= 0) null else part.substring(0, eq) to (try { URLDecoder.decode(part.substring(eq + 1), "UTF-8") } catch (_: Exception) { return null })
        }.toMap()
    }

    /** `DomainVerificationUserState.DOMAIN_STATE_SELECTED` and `DOMAIN_STATE_VERIFIED`. */
    const val DOMAIN_STATE_SELECTED = 1
    const val DOMAIN_STATE_VERIFIED = 2

    /** Whether Android (12 and later) hands the link to this app: link handling is on for it and the host is verified, or picked by hand. */
    fun linkHandled(allowed: Boolean, hostState: Int?): Boolean =
        allowed && (hostState == DOMAIN_STATE_VERIFIED || hostState == DOMAIN_STATE_SELECTED)

    /** Thrown before a tab opens whose answer could not come back. */
    class LinkNotVerified : Exception()

    fun openFailure(e: Exception): NativeSignIn.Failure = NativeSignIn.Failure(
        NativeSignIn.Kind.UNEXPECTED,
        if (e is LinkNotVerified) {
            LINK_NOT_VERIFIED
        } else {
            "could not open the browser (${e.javaClass.simpleName})"
        },
    )

    // ---- the pickup (run it off the main thread)

    fun pickupFailure(status: Int): NativeSignIn.Failure = when (status) {
        400 -> NativeSignIn.Failure(NativeSignIn.Kind.REFUSED, "the server refused the browser sign-in code (HTTP 400), tap sign in again")
        else -> NativeSignIn.fromStatus(status)
    }

    /** `POST /app-signin/pickup`: 303 with the session cookies (the gate's: `CF_Authorization` off the tailnet). Redirects are not followed. */
    fun pickup(code: String, verifier: String, site: String = SalaLogic.HOME_URL): NativeSignIn.Reply =
        NativeSignIn.post(site + "/app-signin/pickup", pickupBody(code, verifier)) { status, _, headers ->
            if (status != 303) return@post NativeSignIn.Reply.Failed(pickupFailure(status))
            val cookies = NativeSignIn.parseSetCookies(headers)
            if (cookies.isEmpty()) {
                NativeSignIn.Reply.Failed(NativeSignIn.Failure(NativeSignIn.Kind.UNEXPECTED, "the server answered the pickup but sent no session cookie"))
            } else {
                NativeSignIn.Reply.Session(cookies)
            }
        }

    /** The probe-bar and logcat lines. They take no code, verifier, state or cookie value. */
    object Log {
        /** Which browser takes the sign-in and why: the package, whether the default provider was another one, the Auth Tab support flag, the path. */
        fun browserChoice(choice: SalaLogic.AuthChoice, defaultProvider: String?) =
            "sign-in: browser choice: package " + (choice.pkg ?: "none") + ", default provider " + (defaultProvider ?: "none") +
                (if (defaultProvider != null && defaultProvider != choice.pkg) " (a different one)" else " (the same)") +
                ", auth tab supported: " + (if (choice.authTab) "yes" else "no") + ", path: " + (if (choice.authTab) "auth tab" else "custom tab")

        fun opened(why: String, authTab: Boolean = false, ephemeral: Boolean = false) =
            "sign-in: opening the browser sign-in ($why)" + (if (authTab) " in an auth tab" else "") + (if (ephemeral) ", ephemeral tab: yes" else ", ephemeral tab: no")
        fun redirectIgnored(why: String) = "sign-in: browser redirect ignored ($why)"
        fun pickupSent() = "sign-in: browser redirect accepted, picking up the session"
    }
}

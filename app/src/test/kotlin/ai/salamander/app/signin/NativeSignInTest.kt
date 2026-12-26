package ai.salamander.app.signin

import ai.salamander.app.core.Logs
import ai.salamander.app.core.WithWords
import ai.salamander.app.screen.SalaLogic
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialUnknownException
import androidx.credentials.exceptions.NoCredentialException
import com.sun.net.httpserver.HttpServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress

class NativeSignInTest : WithWords() {
    private val cookieValue = "COOKIEVALUE0123456789abcdef"
    private val token = "eyJTOKEN.PAYLOAD.SIGNATURE0123"
    private val nonce = "NONCE_0123456789-abcdefghij"

    // ---- Set-Cookie parsing

    @Test
    fun parsesTheSessionCookieWhateverTheHeaderCase() {
        val headers = mapOf<String?, List<String>>(
            null to listOf("HTTP/1.1 204 No Content"),
            "set-cookie" to listOf("__Host-sala_app=$cookieValue; Path=/; Secure; HttpOnly; SameSite=Lax; Max-Age=2592000"),
            "Content-Length" to listOf("0"),
        )
        val cookies = NativeSignIn.parseSetCookies(headers)
        assertEquals(1, cookies.size)
        assertEquals("__Host-sala_app", cookies[0].name)
        assertTrue(cookies[0].header.startsWith("__Host-sala_app=$cookieValue;"))
    }

    @Test
    fun parsesSeveralCookiesAndDropsEmptyOrDeletedOnes() {
        val headers = mapOf<String?, List<String>>(
            "Set-Cookie" to listOf(
                "__Host-sala_app=$cookieValue; Path=/; Secure",
                "other=1; Path=/",
                "gone=; Path=/; Max-Age=0",
                "old=x; Path=/; max-age=-1",
                "=novalue",
                "justaword",
            ),
        )
        assertEquals(listOf("__Host-sala_app", "other"), NativeSignIn.parseSetCookies(headers).map { it.name })
        assertTrue(NativeSignIn.parseSetCookies(null).isEmpty())
        assertTrue(NativeSignIn.parseSetCookies(emptyMap()).isEmpty())
    }

    @Test
    fun aCookieValueWithAnEqualsSignKeepsItsWholeValue() {
        val cookies = NativeSignIn.parseSetCookies(mapOf<String?, List<String>>("Set-Cookie" to listOf("__Host-sala_app=abc==; Path=/; Secure")))
        assertEquals("__Host-sala_app=abc==; Path=/; Secure", cookies.single().header)
    }

    @Test
    fun aCookieObjectNeverPrintsItsValue() {
        val cookie = NativeSignIn.parseSetCookies(mapOf<String?, List<String>>("Set-Cookie" to listOf("__Host-sala_app=$cookieValue; Path=/"))).single()
        assertFalse(cookieValue in cookie.toString())
    }

    // ---- session and expired-session decisions

    @Test
    fun sessionPresenceReadsTheWebViewCookieHeader() {
        assertTrue(NativeSignIn.hasSession("a=1; __Host-sala_app=$cookieValue; b=2"))
        assertTrue(NativeSignIn.hasSession("__Host-sala_app=x"))
        assertFalse(NativeSignIn.hasSession(null))
        assertFalse(NativeSignIn.hasSession(""))
        assertFalse(NativeSignIn.hasSession("__Host-sala_app="))
        assertFalse(NativeSignIn.hasSession("__Host-sala_app"))
        assertFalse(NativeSignIn.hasSession("x__Host-sala_app=1; _oauth2_proxy=abc"))
        assertTrue(NativeSignIn.needsSignIn("_oauth2_proxy=abc"))
        assertFalse(NativeSignIn.needsSignIn("__Host-sala_app=1"))
    }

    @Test
    fun anExpiredSessionStartsTheNativeSignInOnceAndNeverLoops() {
        val now = 1_000_000L
        assertEquals(NativeSignIn.NavDecision.START, NativeSignIn.decideOnSignInPage(false, null, now))
        assertEquals(NativeSignIn.NavDecision.START, NativeSignIn.decideOnSignInPage(false, now - NativeSignIn.DID_NOT_TAKE_MS, now))
        assertEquals(NativeSignIn.NavDecision.ALREADY_RUNNING, NativeSignIn.decideOnSignInPage(true, null, now))
        assertEquals(NativeSignIn.NavDecision.ALREADY_RUNNING, NativeSignIn.decideOnSignInPage(true, now - 1000, now))
        // signed in 5 s ago and the server still redirects to sign-in: stop, do not ask Google again
        assertEquals(NativeSignIn.NavDecision.DID_NOT_TAKE, NativeSignIn.decideOnSignInPage(false, now - 5000, now))
        // a clock that went back must not block a sign-in
        assertEquals(NativeSignIn.NavDecision.START, NativeSignIn.decideOnSignInPage(false, now + 5000, now))
    }

    @Test
    fun theWebSignInPagesStayBlocked() {
        assertTrue(SalaLogic.isSignInNavigation("https://sala-app.example.test/oauth2/start?rd=%2F"))
        assertTrue(SalaLogic.isSignInNavigation("https://accounts.google.com/o/oauth2/v2/auth"))
        assertFalse(SalaLogic.isSignInNavigation("https://sala-app.example.test/app-signin/google"))
    }

    // ---- error mapping

    @Test
    fun serverStatusesMapToOnePlainMessageEach() {
        assertEquals(NativeSignIn.Kind.REFUSED, NativeSignIn.fromStatus(400).kind)
        assertEquals(NativeSignIn.Kind.RATE_LIMITED, NativeSignIn.fromStatus(429).kind)
        assertEquals(NativeSignIn.Kind.OFF, NativeSignIn.fromStatus(404).kind)
        assertEquals(NativeSignIn.Kind.UNEXPECTED, NativeSignIn.fromStatus(418).kind)
        assertTrue("429" in NativeSignIn.fromStatus(429).message)
        assertTrue("418" in NativeSignIn.fromStatus(418).message)
        assertEquals(4, listOf(400, 429, 404, 418).map { NativeSignIn.fromStatus(it).message }.toSet().size)
        assertFalse(NativeSignIn.fromStatus(400).quiet)
    }

    @Test
    fun credentialErrorsMapToTheMessagesTheBriefAsks() {
        val cancelled = NativeSignIn.fromCredentialError(GetCredentialCancellationException("dismissed"))
        assertEquals(NativeSignIn.Kind.CANCELLED, cancelled.kind)
        assertTrue(cancelled.quiet)

        val none = NativeSignIn.fromCredentialError(NoCredentialException("none"))
        assertEquals(NativeSignIn.Kind.NO_ACCOUNT, none.kind)
        assertEquals("no Google account on this phone", none.message)
        assertFalse(none.quiet)

        val other = NativeSignIn.fromCredentialError(GetCredentialUnknownException("it broke"))
        assertEquals(NativeSignIn.Kind.CREDENTIAL, other.kind)
        assertTrue(GetCredentialUnknownException("x").type in other.message)
        assertTrue("it broke" in other.message)

        val plain = NativeSignIn.fromCredentialError(IllegalStateException("boom"))
        assertTrue("IllegalStateException" in plain.message && "boom" in plain.message)
    }

    @Test
    fun theMissingClientIdMessageIsTheOneTheBriefNames() {
        assertEquals("sign-in is not set up (web client id missing)", NativeSignIn.NOT_SET_UP)
    }

    @Test
    fun networkFailureNamesOnlyTheExceptionClass() {
        val failure = NativeSignIn.fromNetwork(IOException("connect to https://x/?id_token=$token failed"))
        assertEquals(NativeSignIn.Kind.NETWORK, failure.kind)
        assertFalse(token in failure.message)
    }

    // ---- request text and nonce

    @Test
    fun theFormBodyIsUrlEncoded() {
        assertEquals("id_token=a.b-c_d&nonce=n%2B1%3D", NativeSignIn.formBody("a.b-c_d", "n+1="))
    }

    @Test
    fun aNonceMustBeBase64urlText() {
        assertEquals(nonce, NativeSignIn.parseNonce("$nonce\n"))
        assertNull(NativeSignIn.parseNonce(""))
        assertNull(NativeSignIn.parseNonce("short"))
        assertNull(NativeSignIn.parseNonce("<html>not a nonce at all, sorry</html>"))
    }

    // ---- no log line holds a secret

    @Test
    fun noLogLineBuilderTakesOrPrintsASecret() {
        val cookies = NativeSignIn.parseSetCookies(mapOf<String?, List<String>>("Set-Cookie" to listOf("__Host-sala_app=$cookieValue; Path=/; Secure")))
        val failures = listOf(
            NativeSignIn.fromStatus(400), NativeSignIn.fromStatus(429), NativeSignIn.fromStatus(404), NativeSignIn.fromStatus(500),
            NativeSignIn.fromCredentialError(GetCredentialCancellationException("x")), NativeSignIn.fromCredentialError(NoCredentialException("x")),
            NativeSignIn.fromNetwork(IOException("x")),
        )
        val lines = listOf(
            NativeSignIn.Log.nonceRequested(), NativeSignIn.Log.chooserOpened(), NativeSignIn.Log.tokenReceived(),
            NativeSignIn.Log.cookiesSet(cookies), NativeSignIn.Log.notTaken(),
        ) + failures.map { NativeSignIn.Log.failed(it) } + Logs.redact("https://sala-app.example.test/app-signin/google?id_token=$token&nonce=$nonce")
        for (line in lines) for (secret in listOf(cookieValue, token, nonce)) assertFalse("$line holds a secret", secret in line)
        assertEquals("sign-in: server accepted, session cookie set (__Host-sala_app)", NativeSignIn.Log.cookiesSet(cookies))
    }

    // ---- the two calls against a local server

    private fun withServer(handle: (com.sun.net.httpserver.HttpExchange) -> Unit, run: (String) -> Unit) {
        val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        server.createContext("/") { exchange ->
            try { handle(exchange) } finally { exchange.close() }
        }
        server.start()
        try {
            run("http://127.0.0.1:${server.address.port}")
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun fetchNonceAndExchangeFollowTheContract() {
        var seenBody = ""
        var seenType: String? = null
        withServer({ ex ->
            when (ex.requestURI.path) {
                "/app-signin/nonce" -> {
                    val body = nonce.toByteArray()
                    ex.sendResponseHeaders(200, body.size.toLong())
                    ex.responseBody.write(body)
                }
                "/app-signin/google" -> {
                    seenBody = String(ex.requestBody.readBytes())
                    seenType = ex.requestHeaders.getFirst("Content-Type")
                    ex.responseHeaders.add("Set-Cookie", "__Host-sala_app=$cookieValue; Path=/; Secure; HttpOnly")
                    ex.sendResponseHeaders(204, -1)
                }
                else -> ex.sendResponseHeaders(404, -1)
            }
        }) { site ->
            val n = NativeSignIn.fetchNonce(site) as NativeSignIn.Reply.Nonce
            assertEquals(nonce, n.value)
            val session = NativeSignIn.exchange(token, n.value, site) as NativeSignIn.Reply.Session
            assertEquals("__Host-sala_app", session.cookies.single().name)
            assertEquals("id_token=" + token + "&nonce=" + nonce, seenBody)
            assertEquals("application/x-www-form-urlencoded", seenType)
        }
    }

    @Test
    fun serverFailuresBecomeFailures() {
        for ((status, kind) in listOf(400 to NativeSignIn.Kind.REFUSED, 429 to NativeSignIn.Kind.RATE_LIMITED, 404 to NativeSignIn.Kind.OFF)) {
            withServer({ ex ->
                val text = "refused".toByteArray()
                ex.sendResponseHeaders(status, text.size.toLong())
                ex.responseBody.write(text)
            }) { site ->
                assertEquals(kind, ((NativeSignIn.exchange(token, nonce, site)) as NativeSignIn.Reply.Failed).failure.kind)
                assertEquals(kind, ((NativeSignIn.fetchNonce(site)) as NativeSignIn.Reply.Failed).failure.kind)
            }
        }
    }

    @Test
    fun a204WithoutTheSessionCookieIsAFailureAndAnUnreachableServerIsANetworkFailure() {
        withServer({ ex -> ex.sendResponseHeaders(204, -1) }) { site ->
            assertEquals(NativeSignIn.Kind.UNEXPECTED, (NativeSignIn.exchange(token, nonce, site) as NativeSignIn.Reply.Failed).failure.kind)
        }
        // a closed port on the loopback
        val port = java.net.ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort }
        val site = "http://127.0.0.1:" + port
        assertEquals(NativeSignIn.Kind.NETWORK, (NativeSignIn.fetchNonce(site) as NativeSignIn.Reply.Failed).failure.kind)
    }
}

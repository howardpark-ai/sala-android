package ai.salamander.app.signin

import ai.salamander.app.core.WithWords
import ai.salamander.app.screen.SalaLogic
import android.content.pm.verify.domain.DomainVerificationUserState
import androidx.browser.auth.AuthTabIntent
import com.sun.net.httpserver.HttpServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.InetSocketAddress
import java.security.SecureRandom

class BrowserSignInTest : WithWords() {
    private val now = 1_000_000L
    private val verifier = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk" // the example of RFC 7636, appendix B
    private val challenge = "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM"
    private val state = "STATE_0123456789abcdef"
    private val code = "CODE0123456789_abcdefghijklmnopqrstuvwxyzAB"
    private val cookieValue = "ACCESSJWT0123456789"
    private val pending = BrowserSignIn.Pending(verifier, state, now)

    // ---- which flow

    private fun failed(status: Int, headers: Map<String, String> = emptyMap()): NativeSignIn.Reply {
        var reply: NativeSignIn.Reply? = null
        withServer({ ex ->
            headers.forEach { (k, v) -> ex.responseHeaders.add(k, v) }
            ex.sendResponseHeaders(status, -1)
        }) { site -> reply = NativeSignIn.fetchNonce(site) }
        return reply!!
    }

    @Test
    fun aNonceAnswersTheNativeFlowAndEveryOtherNonceAnswerFallsBackToTheBrowser() {
        assertFalse(BrowserSignIn.fallsBackToBrowser(NativeSignIn.Reply.Nonce("NONCE_0123456789-abcdefghij")))
        // off the tailnet Cloudflare Access answers the nonce call with a redirect to its login page
        assertTrue(BrowserSignIn.fallsBackToBrowser(failed(302, mapOf("Location" to "https://team.cloudflareaccess.com/cdn-cgi/access/login/sala.example.test"))))
        assertFalse(BrowserSignIn.fallsBackToBrowser(failed(404)))
        assertTrue(BrowserSignIn.fallsBackToBrowser(failed(429)))
        assertTrue(BrowserSignIn.fallsBackToBrowser(failed(500)))
        val port = java.net.ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort }
        assertTrue(BrowserSignIn.fallsBackToBrowser(NativeSignIn.fetchNonce("http://127.0.0.1:$port")))
    }

    @Test
    fun anOffTailnetAccessCookieCountsAsASessionSoTheBrowserSignInDoesNotRunAtEveryStart() {
        assertTrue(NativeSignIn.hasSession("CF_Authorization=$cookieValue"))
        assertFalse(NativeSignIn.hasSession("CF_Authorization="))
        assertFalse(NativeSignIn.hasSession("xCF_Authorization=1"))
        assertFalse(NativeSignIn.needsSignIn("a=1; CF_Authorization=$cookieValue"))
    }

    @Test
    fun aBrowserThatDoesNotOpenNamesTheErrorAndKeepsItsMessageOut() {
        val failure = BrowserSignIn.openFailure(SecurityException("$code $state"))
        assertEquals(NativeSignIn.Kind.UNEXPECTED, failure.kind)
        assertEquals("could not open the browser (SecurityException)", failure.message)
    }

    // ---- PKCE, state, start address

    @Test
    fun theChallengeIsTheS256HashOfTheVerifier() {
        assertEquals(challenge, BrowserSignIn.challenge(verifier))
    }

    @Test
    fun aNewSignInHasRandomValuesTheServerAccepts() {
        val a = BrowserSignIn.newPending(now, SecureRandom())
        val b = BrowserSignIn.newPending(now, SecureRandom())
        assertTrue(Regex("[A-Za-z0-9._~-]{43,128}").matches(a.verifier)) // the server's VERIFIER_RE
        assertTrue(Regex("[A-Za-z0-9_-]{16,64}").matches(a.state)) // STATE_RE
        assertTrue(Regex("[A-Za-z0-9_-]{43}").matches(BrowserSignIn.challenge(a.verifier))) // CHALLENGE_RE
        assertNotEquals(a.verifier, b.verifier)
        assertNotEquals(a.state, b.state)
        assertEquals(now, a.startedAt)
    }

    @Test
    fun theStartAddressCarriesTheChallengeAndTheStateAndNeverTheVerifier() {
        val url = BrowserSignIn.startUrl(pending)
        assertEquals(
            "https://board-app.example.test/app-signin/start?c=$challenge&s=$state&r=link",
            url,
        )
        assertFalse(verifier in url)
        assertEquals(
            "http://x/app-signin/start?c=$challenge&s=$state&r=link",
            BrowserSignIn.startUrl(pending, "http://x"),
        )
    }

    @Test
    fun theFormBodyIsUrlEncoded() {
        assertEquals("code=a%2Bb&verifier=$verifier", BrowserSignIn.pickupBody("a+b", verifier))
    }

    @Test
    fun noObjectOrLogLinePrintsASecret() {
        val text = pending.toString() + BrowserSignIn.Step.Pickup(code, verifier) + BrowserSignIn.Log.opened("x") + BrowserSignIn.Log.pickupSent() +
            BrowserSignIn.Log.redirectIgnored("state mismatch")
        for (secret in listOf(verifier, state, code)) assertFalse(secret in text)
    }

    // ---- the redirect

    private fun redirect(c: String? = code, s: String? = state) =
        "https://board-app.example.test/app-signin/done#" +
            listOfNotNull(c?.let { "code=$it" }, s?.let { "state=$it" }).joinToString("&")

    @Test
    fun theRightRedirectGivesTheCodeAndTheVerifier() {
        val step = BrowserSignIn.onRedirect(redirect(), pending, now + 5000) as BrowserSignIn.Step.Pickup
        assertEquals(code, step.code)
        assertEquals(verifier, step.verifier)
        assertTrue(BrowserSignIn.isRedirect(redirect()))
        assertFalse(BrowserSignIn.isRedirect("https://sala-app.example.test/"))
        assertFalse(BrowserSignIn.isRedirect(null))
    }

    @Test
    fun aStrangersRedirectIsIgnoredAndLeavesTheSignInOpen() {
        fun why(url: String?, p: BrowserSignIn.Pending? = pending) = (BrowserSignIn.onRedirect(url, p, now) as BrowserSignIn.Step.Ignore).why
        assertEquals("state mismatch (older sign-in)", why(redirect(s = "OTHER_0123456789abcdef")))
        assertEquals("state mismatch (older sign-in)", why(redirect(s = null)))
        assertEquals("state mismatch (older sign-in)", why(redirect(s = state + "x")))
        for (address in listOf(
            // the old scheme: any app can claim it
            "hp.ops.calltest.trial://signin?code=$code&state=$state",
            "http://board-app.example.test/app-signin/done#code=$code&state=$state",
            "https://evil.example.test/app-signin/done#code=$code&state=$state",
            "https://board-app.example.test.evil.test/app-signin/done#code=$code&state=$state",
            "https://someone@board-app.example.test/app-signin/done#code=$code&state=$state",
            "https://board-app.example.test:8443/app-signin/done#code=$code&state=$state",
            "https://board-app.example.test/app-signin/done/x#code=$code&state=$state",
            "https://board-app.example.test/app-signin/done?code=$code&state=$state",
            "https://board-app.example.test/app-signin/done",
        )) {
            assertEquals(address, "not the sign-in redirect", why(address))
        }
        assertFalse(
            BrowserSignIn.isRedirect("hp.ops.calltest.trial://signin?code=$code&state=$state"),
        )
        assertEquals("not the sign-in redirect", why("not a url ::"))
        assertEquals("not the sign-in redirect", why(null))
        // nothing was started by this app (a fresh process, a link from a web page): the code is of no use and nothing happens
        assertEquals("no sign-in open", why(redirect(), null))
    }

    @Test
    fun aMatchingRedirectWithoutACodeEndsTheSignIn() {
        val end = BrowserSignIn.onRedirect(redirect(c = null), pending, now) as BrowserSignIn.Step.End
        assertEquals(NativeSignIn.Kind.UNEXPECTED, end.failure.kind)
        assertTrue(BrowserSignIn.onRedirect(redirect(c = ""), pending, now) is BrowserSignIn.Step.End)
    }

    @Test
    fun aSignInOpenForTooLongExpires() {
        assertTrue(BrowserSignIn.isOpen(pending, now))
        assertTrue(BrowserSignIn.isOpen(pending, now + BrowserSignIn.PENDING_TTL_MS - 1))
        assertFalse(BrowserSignIn.isOpen(pending, now + BrowserSignIn.PENDING_TTL_MS))
        assertFalse(BrowserSignIn.isOpen(pending, now - 1)) // a clock that went back counts as expired
        assertFalse(BrowserSignIn.isOpen(null, now))
        assertTrue(BrowserSignIn.onRedirect(redirect(), pending, now + BrowserSignIn.PENDING_TTL_MS) is BrowserSignIn.Step.End)
    }

    // ---- the Auth Tab's answer (the same checks as the intent-filter path, plus the tab being closed)

    @Test
    fun theAuthTabsRedirectGoesThroughTheSameChecksAsTheIntentFilterPath() {
        val ok = AuthTabIntent.RESULT_OK
        val step = BrowserSignIn.onAuthResult(ok, redirect(), pending, now + 5000) as BrowserSignIn.Step.Pickup
        assertEquals(code, step.code)
        assertEquals(verifier, step.verifier)
        // a foreign state, a foreign address, no address, no sign-in open: ignored as on the other path
        assertEquals("state mismatch (older sign-in)", (BrowserSignIn.onAuthResult(ok, redirect(s = "OTHER_0123456789abcdef"), pending, now) as BrowserSignIn.Step.Ignore).why)
        assertEquals("not the sign-in redirect", (BrowserSignIn.onAuthResult(ok, null, pending, now) as BrowserSignIn.Step.Ignore).why)
        assertEquals("no sign-in open", (BrowserSignIn.onAuthResult(ok, redirect(), null, now) as BrowserSignIn.Step.Ignore).why)
        assertTrue(BrowserSignIn.onAuthResult(ok, redirect(c = null), pending, now) is BrowserSignIn.Step.End)
        assertTrue(BrowserSignIn.onAuthResult(ok, redirect(), pending, now + BrowserSignIn.PENDING_TTL_MS) is BrowserSignIn.Step.End)
    }

    @Test
    fun aClosedTabEndsTheOpenSignInWithAPlainLine() {
        val end = BrowserSignIn.onAuthResult(AuthTabIntent.RESULT_CANCELED, null, pending, now) as BrowserSignIn.Step.End
        assertEquals(NativeSignIn.Kind.UNEXPECTED, end.failure.kind)
        assertEquals("the browser sign-in was closed, tap sign in again", end.failure.message)
        // a close that comes after the sign-in ended (the redirect took the other path, or a new start replaced it) changes nothing
        assertEquals("no sign-in open", (BrowserSignIn.onAuthResult(AuthTabIntent.RESULT_CANCELED, null, null, now) as BrowserSignIn.Step.Ignore).why)
        // a cancel never carries a code, even if an address is handed along
        assertTrue(BrowserSignIn.onAuthResult(AuthTabIntent.RESULT_CANCELED, redirect(), pending, now) is BrowserSignIn.Step.End)
    }

    @Test
    fun anyOtherAuthTabResultEndsTheSignInAndNamesNoCodeOrAddress() {
        for (result in listOf(AuthTabIntent.RESULT_UNKNOWN_CODE, 77)) {
            val end = BrowserSignIn.onAuthResult(result, redirect(), pending, now) as BrowserSignIn.Step.End
            assertEquals("the browser sign-in could not finish (result $result), tap sign in again", end.failure.message)
            assertFalse(code in end.failure.message)
        }
        assertTrue(BrowserSignIn.onAuthResult(AuthTabIntent.RESULT_UNKNOWN_CODE, null, null, now) is BrowserSignIn.Step.Ignore)
    }

    @Test
    fun theAuthResultConstantsAreTheLibrarys() {
        assertEquals(AuthTabIntent.RESULT_OK, BrowserSignIn.AUTH_RESULT_OK)
        assertEquals(AuthTabIntent.RESULT_CANCELED, BrowserSignIn.AUTH_RESULT_CANCELED)
        assertEquals(
            AuthTabIntent.RESULT_VERIFICATION_FAILED,
            BrowserSignIn.AUTH_RESULT_VERIFICATION_FAILED,
        )
        assertEquals(
            AuthTabIntent.RESULT_VERIFICATION_TIMED_OUT,
            BrowserSignIn.AUTH_RESULT_VERIFICATION_TIMED_OUT,
        )
    }

    // ---- an app link Android has not verified: a plain line and no other way back

    @Test
    fun anUnverifiedLinkEndsTheSignInWithAPlainLine() {
        for (result in listOf(
            AuthTabIntent.RESULT_VERIFICATION_FAILED,
            AuthTabIntent.RESULT_VERIFICATION_TIMED_OUT,
        )) {
            val end = BrowserSignIn.onAuthResult(
                result,
                redirect(),
                pending,
                now,
            ) as BrowserSignIn.Step.End
            assertEquals(BrowserSignIn.LINK_NOT_VERIFIED, end.failure.message)
        }
        assertEquals(
            BrowserSignIn.LINK_NOT_VERIFIED,
            BrowserSignIn.openFailure(BrowserSignIn.LinkNotVerified()).message,
        )
        assertEquals(
            "could not open the browser (IllegalStateException)",
            BrowserSignIn.openFailure(IllegalStateException()).message,
        )
    }

    @Test
    fun onlyAVerifiedOrHandPickedHostWithLinkHandlingOnCounts() {
        assertTrue(
            BrowserSignIn.linkHandled(true, DomainVerificationUserState.DOMAIN_STATE_VERIFIED),
        )
        assertTrue(
            BrowserSignIn.linkHandled(true, DomainVerificationUserState.DOMAIN_STATE_SELECTED),
        )
        assertFalse(BrowserSignIn.linkHandled(true, DomainVerificationUserState.DOMAIN_STATE_NONE))
        assertFalse(BrowserSignIn.linkHandled(true, null))
        assertFalse(
            BrowserSignIn.linkHandled(false, DomainVerificationUserState.DOMAIN_STATE_VERIFIED),
        )
    }

    @Test
    fun theOpenedLineSaysWhichTabOpened() {
        assertEquals("sign-in: opening the browser sign-in (why) in an auth tab, ephemeral tab: no", BrowserSignIn.Log.opened("why", authTab = true))
        assertEquals("sign-in: opening the browser sign-in (why) in an auth tab, ephemeral tab: yes", BrowserSignIn.Log.opened("why", authTab = true, ephemeral = true))
        assertEquals("sign-in: opening the browser sign-in (why), ephemeral tab: no", BrowserSignIn.Log.opened("why"))
    }

    // ---- the pickup against a local server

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
    fun thePickupFollowsTheServersContractAndKeepsTheAccessCookie() {
        var seenBody = ""
        var seenType: String? = null
        var seenPath = ""
        withServer({ ex ->
            seenPath = ex.requestURI.path
            seenBody = String(ex.requestBody.readBytes())
            seenType = ex.requestHeaders.getFirst("Content-Type")
            ex.responseHeaders.add("Location", "/")
            ex.responseHeaders.add("Set-Cookie", "CF_Authorization=$cookieValue; Secure; HttpOnly; Path=/; SameSite=Lax; Max-Age=2592000")
            ex.sendResponseHeaders(303, -1)
        }) { site ->
            val session = BrowserSignIn.pickup(code, verifier, site) as NativeSignIn.Reply.Session
            assertEquals(listOf("CF_Authorization"), session.cookies.map { it.name })
            assertTrue(session.cookies.single().header.startsWith("CF_Authorization=$cookieValue;"))
            assertEquals("/app-signin/pickup", seenPath)
            assertEquals("code=$code&verifier=$verifier", seenBody)
            assertEquals("application/x-www-form-urlencoded", seenType)
        }
    }

    @Test
    fun aFailedPickupBecomesAPlainFailureAndSetsNoCookie() {
        for ((status, kind) in listOf(400 to NativeSignIn.Kind.REFUSED, 429 to NativeSignIn.Kind.RATE_LIMITED, 404 to NativeSignIn.Kind.OFF, 302 to NativeSignIn.Kind.UNEXPECTED)) {
            withServer({ ex ->
                ex.responseHeaders.add("Set-Cookie", "CF_Authorization=$cookieValue; Path=/")
                ex.sendResponseHeaders(status, -1)
            }) { site ->
                val reply = BrowserSignIn.pickup(code, verifier, site) as NativeSignIn.Reply.Failed
                assertEquals(kind, reply.failure.kind)
                assertFalse(cookieValue in reply.failure.message || code in reply.failure.message || verifier in reply.failure.message)
            }
        }
        assertTrue("sign in again" in BrowserSignIn.pickupFailure(400).message)
    }

    @Test
    fun aPickupWithoutACookieAndAnUnreachableServerAreFailures() {
        withServer({ ex -> ex.sendResponseHeaders(303, -1) }) { site ->
            assertEquals(NativeSignIn.Kind.UNEXPECTED, (BrowserSignIn.pickup(code, verifier, site) as NativeSignIn.Reply.Failed).failure.kind)
        }
        val port = java.net.ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort }
        assertEquals(NativeSignIn.Kind.NETWORK, (BrowserSignIn.pickup(code, verifier, "http://127.0.0.1:$port") as NativeSignIn.Reply.Failed).failure.kind)
    }

    private class MapStore(val map: MutableMap<String, String> = mutableMapOf()) : BrowserSignIn.KeyValue {
        override fun read(key: String): String? = map[key]
        override fun write(values: Map<String, String>?) { map.clear(); if (values != null) map.putAll(values) }
    }

    @Test
    fun aPendingSignInSurvivesAProcessRestart() {
        val disk = mutableMapOf<String, String>()
        BrowserSignIn.save(MapStore(disk), pending)
        val afterRestart = BrowserSignIn.loadOpen(MapStore(disk), now + 5000) // a new store object over the same storage
        assertTrue(afterRestart != null)
        val step = BrowserSignIn.onRedirect(redirect(), afterRestart, now + 5000) as BrowserSignIn.Step.Pickup
        assertEquals(code, step.code)
        assertEquals(verifier, step.verifier)
    }

    @Test
    fun anExpiredStoredSignInIsRemovedAndEndsOnItsRedirect() {
        val store = MapStore()
        BrowserSignIn.save(store, pending)
        assertTrue(BrowserSignIn.onRedirect(redirect(), BrowserSignIn.load(store), now + BrowserSignIn.PENDING_TTL_MS) is BrowserSignIn.Step.End)
        assertNull(BrowserSignIn.loadOpen(store, now + BrowserSignIn.PENDING_TTL_MS))
        assertTrue(store.map.isEmpty())
        assertNull(BrowserSignIn.load(store))
    }

    @Test
    fun aStoredSignInWorksOnceAndClearIsFinal() {
        val store = MapStore()
        BrowserSignIn.save(store, pending)
        assertTrue(BrowserSignIn.onRedirect(redirect(), BrowserSignIn.load(store), now) is BrowserSignIn.Step.Pickup)
        BrowserSignIn.clear(store) // what the app does when it takes the pickup
        assertTrue(store.map.isEmpty())
        assertEquals("no sign-in open", (BrowserSignIn.onRedirect(redirect(), BrowserSignIn.load(store), now) as BrowserSignIn.Step.Ignore).why)
    }

    @Test
    fun aHalfWrittenStoreIsNoSignIn() {
        assertNull(BrowserSignIn.load(MapStore(mutableMapOf("verifier" to verifier, "state" to state))))
        assertNull(BrowserSignIn.load(MapStore(mutableMapOf("verifier" to verifier, "state" to state, "startedAt" to "x"))))
    }

    @Test
    fun theOlderSignInsRedirectLeavesTheNewerOneOpen() {
        val store = MapStore()
        val older = BrowserSignIn.Pending("o".repeat(43), "OLDERSTATE_0123456789ab", now)
        BrowserSignIn.save(store, older)
        val newer = BrowserSignIn.Pending(verifier, state, now + 1000) // the second tap replaces the first
        BrowserSignIn.save(store, newer)
        val step = BrowserSignIn.onRedirect(
            redirect(s = "OLDERSTATE_0123456789ab"),
            BrowserSignIn.load(store),
            now + 2000,
        )
        assertEquals(BrowserSignIn.STATE_MISMATCH, (step as BrowserSignIn.Step.Ignore).why)
        assertEquals("sign-in: browser redirect ignored (state mismatch (older sign-in))", BrowserSignIn.Log.redirectIgnored(step.why))
        assertEquals(state, BrowserSignIn.load(store)?.state) // still the newer one
        assertTrue(BrowserSignIn.onRedirect(redirect(), BrowserSignIn.load(store), now + 3000) is BrowserSignIn.Step.Pickup)
    }

    @Test
    fun theBrowserChoiceLineNamesPackageDefaultSupportAndPath() {
        assertEquals(
            "sign-in: browser choice: package com.android.chrome, default provider com.sec.android.app.sbrowser (a different one), auth tab supported: yes, path: auth tab",
            BrowserSignIn.Log.browserChoice(SalaLogic.AuthChoice("com.android.chrome", true), "com.sec.android.app.sbrowser"),
        )
        assertEquals(
            "sign-in: browser choice: package none, default provider none (the same), auth tab supported: no, path: custom tab",
            BrowserSignIn.Log.browserChoice(SalaLogic.AuthChoice(null, false), null),
        )
    }
}

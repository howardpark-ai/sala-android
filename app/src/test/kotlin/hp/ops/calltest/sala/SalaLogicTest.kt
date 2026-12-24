package hp.ops.calltest.sala

import hp.ops.calltest.core.WithWords
import java.io.ByteArrayInputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SalaLogicTest : WithWords() {
    @Test
    fun mimeListIsTheFourImageTypes() {
        assertEquals(listOf("image/png", "image/jpeg", "image/gif", "image/webp"), SalaLogic.MIME_TYPES.toList())
    }

    @Test
    fun signInPagesAreRecognizedByAddressOrTitle() {
        assertTrue(SalaLogic.isSignInPage("https://accounts.google.com/o/oauth2/auth?x=1", null))
        assertTrue(SalaLogic.isSignInPage("https://team.cloudflareaccess.com/cdn-cgi/access/login/sala.example.test", ""))
        assertTrue(SalaLogic.isSignInPage("https://example.org/x", "Error 403: disallowed_useragent"))
        assertTrue(SalaLogic.isSignInPage("https://example.org/oauth2/start", null))
        assertTrue(SalaLogic.isSignInPage("https://ACCOUNTS.GOOGLE.COM/signin", null))
        assertFalse(SalaLogic.isSignInPage("https://sala-app.example.test/", "sala"))
        assertFalse(SalaLogic.isSignInPage(null, null))
        assertEquals("/oauth2/", SalaLogic.signInMarker("https://example.org/oauth2/start", null))
    }

    @Test
    fun base64SizeCapRule() {
        assertEquals(SalaLogic.Handoff.INLINE, SalaLogic.handoff(0))
        assertEquals(SalaLogic.Handoff.INLINE, SalaLogic.handoff(1024 * 1024))
        assertEquals(SalaLogic.Handoff.SERVED, SalaLogic.handoff(1024 * 1024 + 1))
        assertEquals(SalaLogic.Handoff.SERVED, SalaLogic.handoff(8 * 1024 * 1024))
        assertEquals(SalaLogic.Handoff.TOO_LARGE, SalaLogic.handoff(8 * 1024 * 1024 + 1))
    }

    @Test
    fun allowedOriginRule() {
        assertTrue(SalaLogic.staysInApp("https://sala-app.example.test"))
        assertTrue(SalaLogic.staysInApp("https://sala-app.example.test/chat?x=1"))
        assertFalse(SalaLogic.staysInApp("https://accounts.google.com/v3/signin"))
        assertFalse(SalaLogic.staysInApp("https://alpha.cloudflareaccess.com/cdn-cgi/access/login"))
        assertFalse(SalaLogic.staysInApp("http://sala-app.example.test/"))
        assertFalse(SalaLogic.staysInApp("https://evil.com/?https://sala-app.example.test"))
        assertFalse(SalaLogic.staysInApp("https://sala-app.example.test.evil.com/"))
        assertFalse(SalaLogic.staysInApp("https://evilcloudflareaccess.com/"))
        assertFalse(SalaLogic.staysInApp("https://example.org/"))
        assertFalse(SalaLogic.staysInApp("intent://x#Intent;end"))
        assertFalse(SalaLogic.staysInApp("not a url"))
        assertFalse(SalaLogic.staysInApp(null))
        assertTrue(SalaLogic.isSalaOrigin("https://sala-app.example.test/__sala_image/1"))
        assertFalse(SalaLogic.isSalaOrigin("https://accounts.google.com/"))
    }

    @Test
    fun redactDropsQueryAndFragment() {
        assertEquals("https://sala-app.example.test/a/b?…", SalaLogic.redact("https://sala-app.example.test/a/b?x=1"))
        assertEquals("https://sala-app.example.test/a/b", SalaLogic.redact("https://sala-app.example.test/a/b#frag=secret"))
        assertEquals("https://sala-app.example.test/a?…", SalaLogic.redact("https://sala-app.example.test/a?x=1#frag"))
        assertEquals("https://sala-app.example.test/a", SalaLogic.redact("https://sala-app.example.test/a#frag?code=1"))
        assertEquals("https://sala-app.example.test", SalaLogic.redact("https://sala-app.example.test"))
    }

    @Test
    fun redactKeepsNonDefaultPortOnly() {
        assertEquals("https://host.example:8443/p?…", SalaLogic.redact("https://host.example:8443/p?q=1"))
        assertEquals("https://host.example/p", SalaLogic.redact("https://host.example:443/p"))
        assertEquals("http://host.example:8080", SalaLogic.redact("http://host.example:8080"))
    }

    @Test
    fun redactDropsUserInfo() {
        assertEquals("https://host.example/p", SalaLogic.redact("https://user:pw@host.example/p"))
    }

    @Test
    fun redactNeverThrowsOnMalformedText() {
        assertEquals("", SalaLogic.redact(""))
        assertEquals("not a url ?…", SalaLogic.redact("not a url ?code=1"))
        assertEquals("ht tp:// bad", SalaLogic.redact("ht tp:// bad#x"))
        assertEquals("https://[::1", SalaLogic.redact("https://[::1"))
        assertEquals("?…", SalaLogic.redact("?code=1"))
    }

    @Test
    fun redactHidesAnOAuthQuery() {
        val url = "https://accounts.google.com/o/oauth2/v2/auth?client_id=abc&response_type=code&code=4%2F0AfJohXkSECRET&state=STATEVALUE123&scope=openid#access_token=tok"
        val out = SalaLogic.redact(url)
        assertEquals("https://accounts.google.com/o/oauth2/v2/auth?…", out)
        assertFalse("code=" in out)
        assertFalse("state=" in out)
        assertFalse("SECRET" in out)
        assertFalse("access_token" in out)
        // the sign-in test still reads the raw address
        assertEquals("accounts.google.com", SalaLogic.signInMarker(url, null))
    }

    @Test
    fun pasteScriptStopsOnAnotherOriginBeforeItTouchesTheImage() {
        val script = SalaLogic.pasteScript(SalaLogic.inlineSource("QUJD"), "\"a.png\"", "\"image/png\"")
        val guard = script.indexOf("if([\"https://board-app.example.test\",\"https://sala-app.example.test\"].indexOf(location.origin)<0)return;")
        assertTrue(guard >= 0)
        assertTrue(guard < script.indexOf("QUJD"))
        assertTrue(guard < script.indexOf("dispatchEvent"))
    }

    @Test
    fun pasteScriptCarriesTheImageAsAPastedFile() {
        val script = SalaLogic.pasteScript(SalaLogic.servedSource(7), "\"a.png\"", "\"image/png\"")
        assertTrue("fetch(\"/__sala_image/7\")" in script)
        assertTrue("new File([data],\"a.png\",{type:\"image/png\"})" in script)
        assertTrue("new ClipboardEvent('paste',{clipboardData:dt" in script)
    }

    @Test
    fun onlyTheSalaOriginIsPastedInto() {
        assertTrue(SalaLogic.isSalaOrigin("https://sala-app.example.test/#s/x"))
        assertFalse(SalaLogic.isSalaOrigin("http://sala-app.example.test/"))
        assertFalse(SalaLogic.isSalaOrigin("https://sala-app.example.test:8443/"))
        assertFalse(SalaLogic.isSalaOrigin("https://sala-app.example.test.evil.com/"))
        assertFalse(SalaLogic.isSalaOrigin("about:blank"))
        assertFalse(SalaLogic.isSalaOrigin("data:text/html,x"))
        assertFalse(SalaLogic.isSalaOrigin(null))
    }

    @Test
    fun readCappedStopsAtTheCap() {
        val data = ByteArray(100) { it.toByte() }
        assertArrayEquals(data, SalaLogic.readCapped(ByteArrayInputStream(data), 100))
        assertNull(SalaLogic.readCapped(ByteArrayInputStream(data), 99))
    }

    @Test
    fun appTokenIsAppendedLastAndKeepsChromeVersion() {
        val ua = "Mozilla/5.0 (Linux; Android 14; SM-S911N; wv) AppleWebKit/537.36 Chrome/131.0.6778.39 Mobile Safari/537.36"
        val with = SalaLogic.withAppToken(ua, "0.5.2")
        assertEquals("$ua salaapp/0.5.2", with)
        assertTrue(with.endsWith(" salaapp/0.5.2"))
        assertEquals("131.0.6778.39", SalaLogic.chromeVersion(with))
    }

    @Test
    fun appTokenBlankOrNullAddsNothing() {
        assertEquals("UA", SalaLogic.withAppToken("UA", null))
        assertEquals("UA", SalaLogic.withAppToken("UA", ""))
        assertEquals("UA", SalaLogic.withAppToken("UA", "  "))
    }

    @Test
    fun appTokenIsNotAddedTwice() {
        val once = SalaLogic.withAppToken("UA", "0.5.2")
        assertEquals(once, SalaLogic.withAppToken(once, "0.5.2"))
        assertEquals(once, SalaLogic.withAppToken(once, "0.6.0"))
    }

    @Test
    fun chromeVersionAndImageName() {
        assertEquals(
            "131.0.6778.39",
            SalaLogic.chromeVersion("Mozilla/5.0 (Linux; Android 14; SM-S911N; wv) AppleWebKit/537.36 Chrome/131.0.6778.39 Mobile Safari/537.36"),
        )
        assertNull(SalaLogic.chromeVersion("curl/8"))
        assertEquals("keyboard-image.jpg", SalaLogic.imageName("image/jpeg"))
        assertEquals("keyboard-image.bin", SalaLogic.imageName("text/plain"))
    }

    @Test
    fun signInNavigationsAreRecognized() {
        assertTrue(SalaLogic.isSignInNavigation("https://accounts.google.com/o/oauth2/v2/auth?x=1"))
        assertTrue(SalaLogic.isSignInNavigation("http://accounts.google.com/"))
        assertTrue(SalaLogic.isSignInNavigation("https://ACCOUNTS.GOOGLE.COM/signin"))
        assertTrue(SalaLogic.isSignInNavigation("https://alpha.cloudflareaccess.com/cdn-cgi/access/login/sala.example.test"))
        assertTrue(SalaLogic.isSignInNavigation("https://sala-app.example.test/oauth2/start?rd=%2F"))
        assertTrue(SalaLogic.isSignInNavigation("https://sala-app.example.test/oauth2/callback?code=1"))
        assertFalse(SalaLogic.isSignInNavigation("https://sala-app.example.test/"))
        assertFalse(SalaLogic.isSignInNavigation("https://sala-app.example.test/oauth2"))
        assertFalse(SalaLogic.isSignInNavigation("https://sala-app.example.test/app-signin/google"))
        assertFalse(SalaLogic.isSignInNavigation("https://example.org/oauth2/start"))
        assertFalse(SalaLogic.isSignInNavigation("https://evilcloudflareaccess.com/"))
        assertFalse(SalaLogic.isSignInNavigation("https://accounts.google.com.evil.com/"))
        assertFalse(SalaLogic.isSignInNavigation(null))
        // characters java.net.URI refuses must not turn a sign-in address into one that opens in another app
        assertTrue(SalaLogic.isSignInNavigation("https://accounts.google.com/o/oauth2/v2/auth?scope=a|b&x={1}"))
        assertTrue(SalaLogic.isSignInNavigation("https://User@Team.CloudflareAccess.com:443/cdn-cgi/access?a|b"))
        assertTrue(SalaLogic.isSignInNavigation("https://sala-app.example.test/oauth2/start?rd=%2F&x={y}|z"))
        assertFalse(SalaLogic.isSignInNavigation("https://sala-app.example.test/other?x={y}|z"))
        assertFalse(SalaLogic.isSignInNavigation("https://example.org/oauth2/start?x={y}|z"))
        assertFalse(SalaLogic.isSignInNavigation("https://accounts.google.com.evil.com/?x|y"))
        assertFalse(SalaLogic.isSignInNavigation("https://evil.com/?next=accounts.google.com|{x}"))
        assertFalse(SalaLogic.isSignInNavigation("not a url"))
    }

    @Test
    fun redactHidesAppSignInParameters() {
        assertEquals(
            "https://sala-app.example.test/app-signin/google?…",
            SalaLogic.redact("https://sala-app.example.test/app-signin/google?id_token=TOKEN0123&nonce=NONCE0123"),
        )
        assertEquals("https://sala-app.example.test/app-signin/google", SalaLogic.redact("https://sala-app.example.test/app-signin/google#id_token=TOKEN0123"))
        // malformed text with no query start: the values still go
        val odd = SalaLogic.redact("https://sala-app.example.test/app-signin/google&id_token=TOKEN0123&nonce=NONCE0123&code=SECRETCODE&state=STATE0123")
        for (secret in listOf("TOKEN0123", "NONCE0123", "SECRETCODE", "STATE0123")) assertFalse(secret in odd)
    }

    @Test
    fun panelIsHiddenAtStartTogglesAndBackClosesIt() {
        var open = SalaLogic.PANEL_OPEN_AT_START
        assertFalse(open)
        assertFalse(SalaLogic.panelBackConsumed(open)) // hidden: Back goes to the page history
        open = SalaLogic.panelToggled(open)
        assertTrue(open)
        assertTrue(SalaLogic.panelBackConsumed(open)) // open: Back only closes it
        open = false
        assertFalse(SalaLogic.panelBackConsumed(open))
        assertFalse(SalaLogic.panelToggled(SalaLogic.panelToggled(false)))
    }

    @Test
    fun authBrowserIsChromeWhenTheDefaultProviderDoesNotTakeAuthTab() {
        val choice = SalaLogic.chooseAuthBrowser(listOf("com.sec.android.app.sbrowser", "com.android.chrome", "com.chrome.beta")) { it.startsWith("com.android.chrome") || it == "com.chrome.beta" }
        assertEquals("com.android.chrome", choice.pkg)
        assertTrue(choice.authTab)
    }

    @Test
    fun authBrowserKeepsTheGivenOrderAndSkipsDuplicates() {
        val calls = mutableListOf<String>()
        val choice = SalaLogic.chooseAuthBrowser(listOf("a", "a", "b", "c")) { calls.add(it); it == "b" }
        assertEquals("b", choice.pkg)
        assertEquals(listOf("a", "b"), calls)
    }

    @Test
    fun noProviderTakingAuthTabMeansTheCustomTab() {
        val choice = SalaLogic.chooseAuthBrowser(listOf("com.sec.android.app.sbrowser")) { false }
        assertNull(choice.pkg)
        assertFalse(choice.authTab)
    }

    @Test
    fun noProviderInstalledMeansTheCustomTab() {
        val choice = SalaLogic.chooseAuthBrowser(emptyList()) { true }
        assertNull(choice.pkg)
        assertFalse(choice.authTab)
    }

    @Test
    fun authTabIsEphemeralWhenItsProviderTakesIt() {
        val asked = mutableListOf<String>()
        val choice = SalaLogic.AuthChoice("com.android.chrome", true)
        assertTrue(SalaLogic.ephemeralBrowsing(choice, "com.sec.android.app.sbrowser", enabled = true) { asked.add(it); true })
        assertEquals(listOf("com.android.chrome"), asked) // the Auth Tab's package is asked, not the default provider
        assertFalse(SalaLogic.ephemeralBrowsing(choice, "com.sec.android.app.sbrowser", enabled = true) { false })
    }

    @Test
    fun customTabFallbackAsksTheDefaultProvider() {
        val asked = mutableListOf<String>()
        val choice = SalaLogic.AuthChoice(null, false)
        assertTrue(SalaLogic.ephemeralBrowsing(choice, "com.android.chrome", enabled = true) { asked.add(it); it == "com.android.chrome" })
        assertEquals(listOf("com.android.chrome"), asked)
        assertFalse(SalaLogic.ephemeralBrowsing(choice, "com.sec.android.app.sbrowser", enabled = true) { it == "com.android.chrome" })
    }

    @Test
    fun ephemeralBrowsingIsOffByDefaultAndAsksNothing() {
        assertFalse(SalaLogic.EPHEMERAL_DEFAULT)
        val chrome = SalaLogic.AuthChoice("com.android.chrome", true)
        assertFalse(SalaLogic.ephemeralBrowsing(chrome, "com.android.chrome") { error("must not be asked") })
        assertFalse(SalaLogic.ephemeralBrowsing(SalaLogic.AuthChoice(null, false), "com.android.chrome") { error("must not be asked") })
    }

    @Test
    fun noProviderMeansNoEphemeralTabAndNoQuestion() {
        assertFalse(SalaLogic.ephemeralBrowsing(SalaLogic.AuthChoice(null, false), null, enabled = true) { error("must not be asked") })
        assertFalse(SalaLogic.ephemeralBrowsing(SalaLogic.AuthChoice("com.android.chrome", true), null, enabled = true) { false })
    }

    @Test
    fun signInButtonShowsOnlyWithoutASessionAndWithoutARunningSignIn() {
        assertTrue(SalaLogic.signInButtonAllowed(hasSession = false, signInRunning = false))
        assertFalse(SalaLogic.signInButtonAllowed(hasSession = true, signInRunning = false))
        assertFalse(SalaLogic.signInButtonAllowed(hasSession = false, signInRunning = true))
        assertFalse(SalaLogic.signInButtonAllowed(hasSession = true, signInRunning = true))
    }

    @Test
    fun anIgnoredRedirectNeverShowsTheSignInButtonDuringAPickupOrASwitch() {
        assertTrue(SalaLogic.ignoredRedirectShowsSignIn(hasSession = false, signInRunning = false, browserOpen = false))
        assertFalse(SalaLogic.ignoredRedirectShowsSignIn(hasSession = false, signInRunning = true, browserOpen = false)) // a pickup is running
        assertFalse(SalaLogic.ignoredRedirectShowsSignIn(hasSession = true, signInRunning = false, browserOpen = false))
        assertFalse(SalaLogic.ignoredRedirectShowsSignIn(hasSession = false, signInRunning = false, browserOpen = true))
    }

    @Test
    fun authTabRequestCodesAlternate() {
        assertEquals(0x5a17, SalaLogic.nextAuthTabCode(0))
        assertEquals(0x5a18, SalaLogic.nextAuthTabCode(0x5a17))
        assertEquals(0x5a17, SalaLogic.nextAuthTabCode(0x5a18))
        assertTrue(SalaLogic.isAuthTabCode(0x5a17))
        assertTrue(SalaLogic.isAuthTabCode(0x5a18))
        assertFalse(SalaLogic.isAuthTabCode(1)) // a file chooser's code
        assertFalse(SalaLogic.isAuthTabCode(0x5a19))
    }

    @Test
    fun anAuthTabResultOfAnOlderTabIsStale() {
        assertFalse(SalaLogic.isStaleAuthTabResult(0x5a17, 0x5a17))
        assertTrue(SalaLogic.isStaleAuthTabResult(0x5a17, 0x5a18))
        assertTrue(SalaLogic.isStaleAuthTabResult(0x5a18, 0x5a17))
        // a recreated screen knows no latest: the stored sign-in decides, so either code is taken
        assertFalse(SalaLogic.isStaleAuthTabResult(0x5a17, 0))
        assertFalse(SalaLogic.isStaleAuthTabResult(0x5a18, 0))
    }

    // ---- signed out: the logout stays a logout

    private class Disk(val map: MutableMap<String, String> = mutableMapOf()) : BrowserSignIn.KeyValue {
        override fun read(key: String) = map[key]
        override fun write(values: Map<String, String>?) { map.clear(); values?.let(map::putAll) }
    }

    @Test
    fun theLogoutRequestIsTheServersSignOutPathOnTheSalaOrigin() {
        assertTrue(SalaLogic.isLogoutRequest("https://sala-app.example.test/app-signin/signout"))
        assertFalse(SalaLogic.isLogoutRequest("https://sala-app.example.test/app-signin/start?c=x&s=y"))
        assertFalse(SalaLogic.isLogoutRequest("https://sala-app.example.test/app-signin/signout/x"))
        assertFalse(SalaLogic.isLogoutRequest("https://example.org/app-signin/signout"))
        assertFalse(SalaLogic.isLogoutRequest("http://sala-app.example.test/app-signin/signout"))
        assertFalse(SalaLogic.isLogoutRequest(null))
    }

    @Test
    fun afterTheLogoutTheFlagIsSetAndSurvivesARestart() {
        val disk = Disk()
        assertFalse(SalaLogic.isSignedOut(disk))
        SalaLogic.setSignedOut(disk, true) // logout
        assertTrue(SalaLogic.isSignedOut(Disk(disk.map))) // a new process reads the same file
    }

    @Test
    fun aSuccessfulSignInClearsTheFlag() {
        val disk = Disk()
        SalaLogic.setSignedOut(disk, true)
        SalaLogic.setSignedOut(disk, false)
        assertFalse(SalaLogic.isSignedOut(disk))
    }

    @Test
    fun aColdStartWhileSignedOutShowsTheSignedOutScreenEvenWithCookiesLeft() {
        assertEquals(SalaLogic.Start.SHOW_SIGNED_OUT, SalaLogic.startAction(signedOut = true, hasSession = false))
        assertEquals(SalaLogic.Start.SHOW_SIGNED_OUT, SalaLogic.startAction(signedOut = true, hasSession = true))
    }

    @Test
    fun aColdStartWhileSignedInBehavesAsBefore() {
        assertEquals(SalaLogic.Start.LOAD_PAGE, SalaLogic.startAction(signedOut = false, hasSession = true))
        assertEquals(SalaLogic.Start.SIGN_IN, SalaLogic.startAction(signedOut = false, hasSession = false))
    }

    @Test
    fun aNeedForASessionWhileSignedOutStartsNoSignIn() {
        // a 401, a sign-in page or a notification tap right after the logout
        assertEquals(SalaLogic.Start.SHOW_SIGNED_OUT, SalaLogic.onSignInRequired(signedOut = true))
        assertEquals(SalaLogic.Start.SIGN_IN, SalaLogic.onSignInRequired(signedOut = false))
    }

    @Test
    fun theWholeFlowLogoutThenTapThenSuccess() {
        val disk = Disk()
        SalaLogic.setSignedOut(disk, true) // logout
        assertEquals(SalaLogic.Start.SHOW_SIGNED_OUT, SalaLogic.onSignInRequired(SalaLogic.isSignedOut(disk))) // the 401 after it: nothing starts
        assertTrue(SalaLogic.isSignedOut(disk)) // the tap starts a sign-in on request and does not touch the flag
        SalaLogic.setSignedOut(disk, false) // the sign-in succeeded
        assertEquals(SalaLogic.Start.SIGN_IN, SalaLogic.onSignInRequired(SalaLogic.isSignedOut(disk)))
    }

    @Test
    fun boardAddressStaysInAppButIsNotASalaOrigin() {
        assertTrue(SalaLogic.staysInApp("https://stackshot.example.test/"))
        assertTrue(SalaLogic.staysInApp("https://STACKSHOT.example.test/board/12?x=1"))
        assertFalse(SalaLogic.staysInApp("http://stackshot.example.test/"))
        assertFalse(SalaLogic.staysInApp("https://stackshot.example.test.evil.example/"))
        assertFalse(SalaLogic.staysInApp("https://evil-stackshot.example.test/"))
        assertFalse(SalaLogic.staysInApp("https://stackshot.example.test@evil.example/"))
        assertFalse(SalaLogic.staysInApp("https://example.org/"))
        assertFalse(SalaLogic.isSalaOrigin("https://stackshot.example.test/"))
        assertFalse(SalaBridge.senderAllowed("https://stackshot.example.test", true))
        assertFalse(SalaLogic.isSignInNavigation("https://stackshot.example.test/board"))
    }

    @Test
    fun appAddressStaysInAppAndTheBrowserAddressDoesNot() {
        assertEquals("https://board-app.example.test", SalaLogic.HOME_URL)
        assertTrue(SalaLogic.staysInApp("https://SALA-APP.example.test/chat"))
        assertFalse(SalaLogic.staysInApp("https://sala.example.test/"))
        assertFalse(SalaLogic.staysInApp("https://sala-app.example.test.evil.com/"))
        assertFalse(SalaLogic.staysInApp("https://evil-sala-app.example.test/"))
        assertFalse(SalaLogic.staysInApp("https://sala-app.example.test@evil.com/"))
        assertFalse(SalaLogic.staysInApp("http://sala-app.example.test/"))
        assertFalse(SalaLogic.isSalaOrigin("https://sala.example.test/"))
        assertFalse(SalaLogic.isSalaOrigin("https://sala-app.example.test.evil.com/"))
        assertFalse(SalaLogic.isSalaOrigin("https://sala-app.example.test:8443/"))
        assertTrue(SalaLogic.isSignInNavigation("https://sala.example.test/oauth2/start?rd=%2F"))
        assertFalse(SalaLogic.isSignInNavigation("https://sala-app.example.test.evil.com/oauth2/start"))
    }
}

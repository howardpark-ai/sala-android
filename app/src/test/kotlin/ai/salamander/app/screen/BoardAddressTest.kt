package ai.salamander.app.screen

import ai.salamander.app.core.WithWords
import ai.salamander.app.push.SalaNotice
import ai.salamander.app.signin.BrowserSignIn
import ai.salamander.app.signin.NativeSignIn
import ai.salamander.app.update.AppUpdate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The one-address switch: sign-in, update and the Board tab use the app-only board address. */
class BoardAddressTest : WithWords() {
    private val app = "https://board-app.example.test"

    @Test
    fun theAppTalksToTheAppOnlyBoardAddress() {
        assertEquals(app, SalaLogic.HOME_URL)
        assertTrue(SalaLogic.HOME_URL.endsWith(SalaLogic.APP_HOST))
    }

    @Test
    fun theFirstPageIsSalasChatNotTheBoardsHomePage() {
        assertEquals("$app/chat", SalaLogic.START_URL)
        assertTrue(SalaLogic.START_URL.startsWith(SalaLogic.HOME_URL + "/"))
        assertTrue(SalaLogic.staysInApp(SalaLogic.START_URL))
        assertTrue(SalaLogic.isSalaOrigin(SalaLogic.START_URL))
        assertFalse(SalaLogic.isSignInNavigation(SalaLogic.START_URL))
    }

    @Test
    fun theAppOnlyBoardAddressStaysInTheApp() {
        assertTrue(SalaLogic.staysInApp("$app/"))
        assertTrue(SalaLogic.staysInApp("$app/sessions/chat?x=1"))
        assertTrue(SalaLogic.staysInApp("https://BOARD-APP.example.test/other/31"))
        assertFalse(SalaLogic.staysInApp("http://board-app.example.test/"))
        assertFalse(SalaLogic.staysInApp("https://board-app.example.test.evil.example/"))
        assertFalse(SalaLogic.staysInApp("https://evil-board-app.example.test/"))
        assertFalse(SalaLogic.staysInApp("https://board-app.example.test@evil.example/"))
        // the old addresses keep their rules
        assertTrue(SalaLogic.staysInApp("https://sala-app.example.test/chat"))
        assertTrue(SalaLogic.staysInApp("https://stackshot.example.test/"))
    }

    @Test
    fun theAppOnlyBoardAddressIsASalaOrigin() {
        assertTrue(SalaLogic.isSalaOrigin("$app/sessions/"))
        assertTrue(SalaLogic.isSalaOrigin("$app:443/"))
        assertFalse(SalaLogic.isSalaOrigin("$app:8443/"))
        assertFalse(SalaLogic.isSalaOrigin("http://board-app.example.test/"))
        assertFalse(SalaLogic.isSalaOrigin("https://board-app.example.test.evil.example/"))
        assertEquals(setOf(app, "https://sala-app.example.test"), SalaBridge.ALLOWED_ORIGINS)
        assertTrue(SalaBridge.senderAllowed(app, true))
        assertFalse(SalaBridge.senderAllowed(app, false))
        assertFalse(SalaBridge.senderAllowed("https://board-app.example.test:8443", true))
    }

    @Test
    fun theBoardsOwnLoginIsNeverTheAppsSignIn() {
        // the board's Google login is a page on the board's own address, not a sign-in the app cancels
        assertFalse(SalaLogic.isSignInNavigation("$app/ui/login?next=/"))
        assertFalse(SalaLogic.isSignInNavigation("$app/app-signin/start?c=x"))
    }

    @Test
    fun theLogoutOnTheBoardAddressIsALogout() {
        assertTrue(SalaLogic.isLogoutRequest("$app/app-signin/signout"))
        assertFalse(SalaLogic.isLogoutRequest("$app/app-signin/start?c=x"))
        assertFalse(SalaLogic.isLogoutRequest("https://evil.example/app-signin/signout"))
    }

    @Test
    fun aPushAddressResolvesAgainstTheBoardAddress() {
        assertEquals("$app/chat", SalaNotice.target("chat"))
        assertEquals("$app/items/31", SalaNotice.target("/items/31"))
    }

    @Test
    fun theImagePasteRunsOnTheBoardAddressOnly() {
        val script = SalaLogic.pasteScript(SalaLogic.inlineSource("QUJD"), "\"a.png\"", "\"image/png\"")
        assertTrue(script.contains("\"$app\""))
        assertFalse(script.contains("location.origin!==\"https://sala-app.example.test\""))
        assertTrue(script.indexOf("location.origin") < script.indexOf("QUJD"))
    }

    @Test
    fun aServerThatCannotReachSalaIsARetryNotASignOutNorABrowserSignIn() {
        for (status in listOf(502, 503, 504)) {
            val failure = NativeSignIn.fromStatus(status)
            assertEquals(NativeSignIn.Kind.UNAVAILABLE, failure.kind)
            assertFalse(failure.quiet)
            assertFalse(BrowserSignIn.fallsBackToBrowser(NativeSignIn.Reply.Failed(failure)))
        }
        assertFalse(BrowserSignIn.fallsBackToBrowser(NativeSignIn.Reply.Failed(NativeSignIn.fromStatus(404))))
        assertTrue(BrowserSignIn.fallsBackToBrowser(NativeSignIn.Reply.Failed(NativeSignIn.fromStatus(302))))
        assertFalse(BrowserSignIn.fallsBackToBrowser(NativeSignIn.Reply.Nonce("n")))
        assertEquals(AppUpdate.Check.Incomplete, AppUpdate.parseCheck(503, ""))
    }
}

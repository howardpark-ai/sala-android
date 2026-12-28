package ai.salamander.app.signin

import ai.salamander.app.screen.Rig
import ai.salamander.app.screen.SalaLogic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SignInControllerTest {
    private fun failure(kind: NativeSignIn.Kind) =
        NativeSignIn.Reply.Failed(NativeSignIn.Failure(kind, "why"))

    @Test
    fun theNativeSignInSetsTheSessionAndOpensTheChat() {
        val rig = Rig()
        rig.signIn.start(deliberate = false)
        assertEquals("signing in", rig.status)
        assertTrue(rig.signIn.busy())
        rig.device.work()
        assertEquals(listOf("chooseGoogle n-1"), rig.device.calls)
        rig.device.token!!("id-token")
        rig.device.work()
        assertEquals("signed in", rig.status)
        assertEquals(SignInState.Idle, rig.signIn.state)
        assertEquals(listOf(SalaLogic.START_URL), rig.page.loads)
        assertFalse(rig.screens.signInButtonShown)
    }

    @Test
    fun noNonceFallsBackToTheBrowser() {
        val rig = Rig()
        rig.nonce = failure(NativeSignIn.Kind.NETWORK)
        rig.signIn.start(deliberate = false)
        rig.device.work()
        assertEquals(listOf("openBrowser"), rig.device.calls)
        assertEquals("signing in in the browser", rig.status)
        assertTrue("the button starts it again", rig.screens.signInButtonShown)
        assertTrue(rig.signIn.busy())
    }

    @Test
    fun aBoardThatIsAwayShowsTheErrorAndNoBrowser() {
        val rig = Rig()
        rig.nonce = failure(NativeSignIn.Kind.UNAVAILABLE)
        rig.signIn.start(deliberate = false)
        rig.device.work()
        assertEquals(emptyList<String>(), rig.device.calls)
        assertEquals("why", rig.status)
        assertTrue(rig.screens.signInButtonShown)
        assertFalse(rig.signIn.busy())
    }

    @Test
    fun noBrowserToOpenEndsTheSignIn() {
        val rig = Rig()
        rig.nonce = failure(NativeSignIn.Kind.NETWORK)
        rig.device.browserError = IllegalStateException("none")
        rig.signIn.start(deliberate = false)
        rig.device.work()
        assertFalse(rig.signIn.busy())
        assertTrue(rig.signInStore.map.isEmpty())
        assertTrue(rig.screens.signInButtonShown)
    }

    @Test
    fun anUnverifiedLinkIsSaidOnTheSignInScreenUntilTheNextTry() {
        val rig = Rig()
        rig.nonce = failure(NativeSignIn.Kind.NETWORK)
        rig.device.browserError = BrowserSignIn.LinkNotVerified()
        rig.signIn.start(deliberate = true)
        rig.device.work()
        assertTrue(rig.screens.signInButtonShown)
        assertTrue(rig.screens.linkNoteShown)
        rig.device.browserError = null
        rig.signIn.start(deliberate = true)
        assertFalse(rig.screens.linkNoteShown)
    }

    @Test
    fun anAuthTabThatCouldNotVerifyTheLinkSaysItOnTheSignedOutScreenToo() {
        val rig = Rig()
        rig.signIn.logout()
        rig.nonce = failure(NativeSignIn.Kind.NETWORK)
        rig.signIn.start(deliberate = true)
        rig.device.work()
        rig.signIn.onAuthResult(BrowserSignIn.AUTH_RESULT_VERIFICATION_FAILED, null)
        assertTrue(rig.screens.signedOutShown)
        assertTrue(rig.screens.linkNoteShown)
    }

    @Test
    fun anotherFailureDoesNotBlameTheLink() {
        val rig = Rig()
        rig.nonce = failure(NativeSignIn.Kind.NETWORK)
        rig.device.browserError = IllegalStateException("none")
        rig.signIn.start(deliberate = true)
        rig.device.work()
        assertFalse(rig.screens.linkNoteShown)
    }

    @Test
    fun theRedirectPicksTheSessionUp() {
        val rig = Rig()
        rig.nonce = failure(NativeSignIn.Kind.NETWORK)
        rig.signIn.start(deliberate = false)
        rig.device.work()
        val state = BrowserSignIn.load(rig.signInStore)!!.state
        rig.signIn.onRedirect(
            "https://board-app.example.test/app-signin/done#code=abc&state=$state",
        )
        assertNull(BrowserSignIn.load(rig.signInStore))
        rig.device.work()
        assertEquals("signed in", rig.status)
        assertFalse(rig.signIn.busy())
    }

    @Test
    fun logoutClearsTheSessionAndStaysSignedOut() {
        val rig = Rig()
        rig.signedIn()
        val cookie = rig.device.session
        rig.router.keep("${SalaLogic.HOME_URL}/?item=b/1")
        rig.signIn.logout()
        assertEquals(listOf("endPush $cookie", "clearCookies"), rig.device.calls)
        assertTrue(rig.signIn.signedOut())
        assertTrue(rig.screens.signedOutShown)
        assertNull(rig.router.keptPage)
        rig.signIn.start(deliberate = false)
        assertTrue("nothing starts by itself", rig.device.tasks.isEmpty())
        rig.signIn.start(deliberate = true)
        assertEquals(1, rig.device.tasks.size)
    }

    @Test
    fun switchAccountForgetsAndThenSignsInOnce() {
        val rig = Rig()
        rig.signedIn()
        rig.signIn.switchAccount()
        assertEquals(listOf("clearCookies", "forgetGoogleChoice"), rig.device.calls)
        assertTrue(rig.signIn.state == SignInState.Switching)
        rig.device.forgotten!!(null)
        assertEquals(1, rig.device.tasks.size)
        rig.later.fire(3000)
        assertEquals("the time limit starts nothing more", 1, rig.device.tasks.size)
    }

    @Test
    fun switchAccountGoesOnWhenGoogleDoesNotAnswer() {
        val rig = Rig()
        rig.signIn.switchAccount()
        rig.later.fire(3000)
        assertTrue("switch account: a step did not answer, continuing" in rig.log)
        assertEquals(1, rig.device.tasks.size)
    }

    @Test
    fun aWebSignInPageStartsTheAppsSignInAndALoopIsStopped() {
        val rig = Rig()
        rig.signIn.onSignInPage("https://accounts.google.com/o/oauth2/x?secret=1")
        rig.device.work()
        rig.device.token!!("id-token")
        rig.device.work()
        rig.now += 1000
        rig.signIn.onSignInPage("https://accounts.google.com/o/oauth2/x")
        assertEquals("the server did not accept the session", rig.status)
        assertTrue(rig.device.tasks.isEmpty())
        assertTrue(rig.log.none { "secret" in it })
    }
}

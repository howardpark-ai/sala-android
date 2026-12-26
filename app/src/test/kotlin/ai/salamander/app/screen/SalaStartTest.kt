package ai.salamander.app.screen

import ai.salamander.app.core.WithWords
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Where the app opens its first page, and when the failed-start screen shows (0.5.10). */
class SalaStartTest : WithWords() {
    private val chat = "https://board-app.example.test/chat"
    private val signIn = "https://accounts.google.com/o/oauth2/v2/auth?x=1"

    @Test
    fun startUrlIsChatOnTheAppHostAndHomeUrlStaysTheHostRoot() {
        assertEquals(chat, SalaLogic.START_URL)
        assertEquals("https://board-app.example.test", SalaLogic.HOME_URL)
    }

    @Test
    fun aStartOpensTheTappedPageElseTheStartUrl() {
        assertEquals(chat, SalaLogic.startPage(null))
        assertEquals("https://board-app.example.test/other/32", SalaLogic.startPage("https://board-app.example.test/other/32"))
    }

    @Test
    fun aFreshScreenAlwaysLoadsARestoredOneOnlyWithoutAPage() {
        assertTrue(SalaLogic.needsFirstLoad(true, null))
        assertTrue(SalaLogic.needsFirstLoad(true, "https://board-app.example.test/chat"))
        assertTrue(SalaLogic.needsFirstLoad(false, null))
        assertTrue(SalaLogic.needsFirstLoad(false, ""))
        assertFalse(SalaLogic.needsFirstLoad(false, "https://board-app.example.test/s/x"))
    }

    @Test
    fun aNetworkErrorOnTheMainFrameShowsTheScreen() {
        assertTrue(SalaLogic.failedLoadShows(true, chat, null, signedOutShown = false, signInBusy = false))
    }

    @Test
    fun aSubResourceErrorDoesNot() {
        assertFalse(SalaLogic.failedLoadShows(false, "https://board-app.example.test/app.js", null, signedOutShown = false, signInBusy = false))
        assertFalse(SalaLogic.failedLoadShows(false, "https://board-app.example.test/app.js", 503, signedOutShown = false, signInBusy = false))
    }

    @Test
    fun aServerErrorOnTheMainFrameShowsItAndAClientErrorDoesNot() {
        for (status in listOf(500, 502, 503, 504, 599)) assertTrue("$status", SalaLogic.failedLoadShows(true, chat, status, signedOutShown = false, signInBusy = false))
        // a 404 is a page the server chose to answer (sala's own not-found page): it is shown, and retry would only load it again
        for (status in listOf(301, 302, 400, 401, 403, 404, 429, 499)) assertFalse("$status", SalaLogic.failedLoadShows(true, chat, status, signedOutShown = false, signInBusy = false))
    }

    @Test
    fun theSignInFlowAndTheSignedOutScreenAreNeverCovered() {
        assertFalse(SalaLogic.failedLoadShows(true, signIn, null, signedOutShown = false, signInBusy = false))
        assertFalse(SalaLogic.failedLoadShows(true, "https://x.cloudflareaccess.com/cdn-cgi/access/login", 503, signedOutShown = false, signInBusy = false))
        assertFalse(SalaLogic.failedLoadShows(true, chat, null, signedOutShown = true, signInBusy = false))
        assertFalse(SalaLogic.failedLoadShows(true, chat, null, signedOutShown = false, signInBusy = true))
    }

    @Test
    fun aFirstPageThatDoesNotFinishShowsTheScreenAfterTheTimeout() {
        assertEquals(20_000L, SalaLogic.START_TIMEOUT_MS)
        assertTrue(SalaLogic.startTimedOutShows(pageFinished = false, loadFailedShown = false, signedOutShown = false, signInBusy = false))
        assertFalse(SalaLogic.startTimedOutShows(pageFinished = true, loadFailedShown = false, signedOutShown = false, signInBusy = false))
        assertFalse(SalaLogic.startTimedOutShows(pageFinished = false, loadFailedShown = true, signedOutShown = false, signInBusy = false))
        assertFalse(SalaLogic.startTimedOutShows(pageFinished = false, loadFailedShown = false, signedOutShown = true, signInBusy = false))
        assertFalse(SalaLogic.startTimedOutShows(pageFinished = false, loadFailedShown = false, signedOutShown = false, signInBusy = true))
    }

    @Test
    fun retryLoadsThePageThatFailedElseTheStartUrl() {
        assertEquals("https://board-app.example.test/s/x", SalaLogic.retryTarget("https://board-app.example.test/s/x"))
        assertEquals(chat, SalaLogic.retryTarget(null))
        assertEquals(chat, SalaLogic.retryTarget(""))
        assertEquals(chat, SalaLogic.retryTarget(signIn))
        // a stale or foreign address (an old host, plain http, another site) falls back to the start page; the second app host stays
        assertEquals(chat, SalaLogic.retryTarget("https://old-board.example.test/s/x"))
        assertEquals(chat, SalaLogic.retryTarget("http://board-app.example.test/s/x"))
        assertEquals(chat, SalaLogic.retryTarget("https://example.org/"))
        assertEquals("https://sala-app.example.test/s/x", SalaLogic.retryTarget("https://sala-app.example.test/s/x"))
        // the debug build's test server counts only when it is named, and only its own origin
        assertEquals("http://test-host.example.test:5000/chat", SalaLogic.retryTarget("http://test-host.example.test:5000/chat", "http://test-host.example.test:5000"))
        assertEquals(chat, SalaLogic.retryTarget("http://test-host.example.test:5000/chat"))
        assertEquals(chat, SalaLogic.retryTarget("http://test-host.example.test:50001/chat", "http://test-host.example.test:5000"))
    }

    @Test
    fun aStaleStartAddressFallsBackToTheStartUrl() {
        assertEquals(chat, SalaLogic.startPage("https://old-board.example.test/other/1"))
        assertEquals(chat, SalaLogic.startPage("http://board-app.example.test/other/1"))
        assertEquals(chat, SalaLogic.startPage(""))
        assertEquals("https://sala-app.example.test/s/x", SalaLogic.startPage("https://sala-app.example.test/s/x"))
    }
}

package ai.salamander.app.screen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StartRouterTest {
    private val chat = SalaLogic.START_URL
    private val item = "${SalaLogic.HOME_URL}/?item=${Hosts.BOARDS.first()}/5"

    private fun Rig.start(
        fresh: Boolean = true,
        testUrl: String? = null,
        testPage: (() -> Unit)? = null,
        redirect: (() -> Unit)? = null,
        restore: () -> String? = { null },
    ) = router.start(fresh, restore, redirect, testUrl, testPage)

    /** The page a load asked for is on the screen, as PageRules tells the router. */
    private fun Rig.arrive(url: String) {
        page.arrive(url)
        router.loadStarted()
        router.committed(url, page.historyIndex)
        router.finished(url)
    }

    @Test
    fun aStartWithASessionLoadsTheChat() {
        val rig = Rig()
        rig.signedIn()
        rig.start()
        assertEquals(listOf(chat), rig.page.loads)
    }

    @Test
    fun aStartWithoutASessionSignsIn() {
        val rig = Rig()
        rig.start()
        assertEquals(1, rig.device.tasks.size)
        assertEquals(emptyList<String>(), rig.page.loads)
    }

    @Test
    fun aSignedOutStartShowsOnlyItsScreen() {
        val rig = Rig()
        SalaLogic.setSignedOut(rig.signedOutStore, true)
        rig.signedIn()
        rig.start()
        assertTrue(rig.screens.signedOutShown)
        assertEquals(emptyList<String>(), rig.page.loads)
    }

    @Test
    fun theRecreatedTestPageShowsItselfAndNoSignIn() {
        val rig = Rig()
        var shown = 0
        rig.start(fresh = false, testPage = { shown++ }, restore = { "about:blank" })
        assertEquals(1, shown)
        assertTrue(rig.device.tasks.isEmpty())
        assertFalse(rig.screens.signInButtonShown)
    }

    @Test
    fun aRedirectThatStartedTheScreenIsHandledInsteadOfALoad() {
        val rig = Rig()
        rig.signedIn()
        var handled = 0
        rig.start(redirect = { handled++ })
        assertEquals(1, handled)
        assertEquals(emptyList<String>(), rig.page.loads)
    }

    @Test
    fun aRestoredScreenIsNotLoadedAgain() {
        val rig = Rig()
        rig.signedIn()
        rig.start(fresh = false, restore = { chat })
        assertEquals(emptyList<String>(), rig.page.loads)
    }

    @Test
    fun aTapTakesThePlaceOfTheHeldStart() {
        val rig = Rig()
        rig.signedIn()
        var started = 0
        rig.router.hold { started++ }
        rig.router.tapped(item)
        rig.router.runPendingStart()
        assertEquals(0, started)
        assertEquals(listOf(item), rig.page.loads)
    }

    @Test
    fun aTapCoversThePageUntilItShows() {
        val rig = Rig()
        rig.signedIn()
        rig.router.tapped(item)
        assertTrue(rig.screens.coverShown)
        rig.arrive(item)
        assertFalse(rig.screens.coverShown)
        assertNull(rig.router.keptPage)
    }

    @Test
    fun theLoadingScreenComesDownAtItsLimit() {
        val rig = Rig()
        rig.signedIn()
        rig.router.tapped(item)
        rig.later.fire(SalaLogic.COVER_TIMEOUT_MS)
        assertFalse(rig.screens.coverShown)
        assertTrue(rig.log.any { it.endsWith("the loading screen comes down") })
    }

    @Test
    fun backFromATappedPageGoesToTheChatInTheHistory() {
        val rig = Rig()
        rig.signedIn()
        rig.start()
        rig.arrive(chat)
        rig.router.tapped(item)
        rig.arrive(item)
        assertTrue(rig.router.back())
        assertEquals(listOf("stop", "move -1"), rig.page.calls)
    }

    @Test
    fun backWithNoChatInTheHistoryLoadsItAndForgetsTheWayBack() {
        val rig = Rig()
        rig.signedIn()
        rig.router.tapped(item)
        rig.arrive(item)
        assertTrue(rig.router.back())
        assertEquals(chat, rig.page.loads.last())
        rig.arrive(chat)
        assertTrue("clearHistory" in rig.page.calls)
    }

    @Test
    fun anOrdinaryBackIsThePagesAndNothingLeftIsAndroids() {
        val rig = Rig()
        rig.signedIn()
        rig.start()
        rig.arrive(chat)
        assertFalse(rig.router.back())
        rig.arrive("$chat/x")
        assertTrue(rig.router.back())
        assertEquals(listOf("goBack"), rig.page.calls)
    }

    @Test
    fun aFirstPageThatDoesNotFinishShowsTheFailedScreenAndRetryLoadsIt() {
        val rig = Rig()
        rig.signedIn()
        rig.start()
        rig.router.pageAddress(chat)
        rig.later.fire(SalaLogic.START_TIMEOUT_MS)
        assertTrue(rig.screens.failedShown)
        assertEquals(listOf("${AppErrorReport.START_TIMEOUT} 0"), rig.reports)
        rig.router.retry()
        assertEquals(chat, rig.page.loads.last())
        rig.router.finished(chat)
        assertFalse(rig.screens.failedShown)
    }

    @Test
    fun aFailedLoadKeepsItsScreenWhenItsErrorPageFinishes() {
        val rig = Rig()
        rig.signedIn()
        rig.start()
        rig.router.loadFailed()
        rig.router.showIfFailed(chat, null)
        rig.router.finished(chat)
        assertTrue(rig.screens.failedShown)
    }

    @Test
    fun whatIsKeptComesBackAndOnlyTheAppsAddresses() {
        val rig = Rig()
        rig.router.restore("https://example.com/x", item, 2)
        assertNull(rig.router.keptPage)
        assertEquals(item, rig.router.openedPage)
        assertEquals(2, rig.router.openedIndex)
    }
}

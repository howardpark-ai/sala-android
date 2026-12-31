package ai.salamander.app.screen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StartRouterTest {
    private val chat = SalaLogic.START_URL
    private val item = "${SalaLogic.HOME_URL}/?item=${Hosts.BOARDS.first()}/5"

    private val jobs = "${SalaLogic.HOME_URL}/jobs"
    private val list = "${SalaLogic.HOME_URL}/overview"

    private fun Rig.start(
        fresh: Boolean = true,
        testUrl: String? = null,
        testPage: (() -> Unit)? = null,
        redirect: (() -> Unit)? = null,
        restore: () -> String? = { null },
    ) = router.start(fresh, restore, redirect, testUrl, testPage)

    /** The page a load asked for is on the screen. */
    private fun Rig.arrive(url: String) {
        page.arrive(url)
        arrived()
    }

    /** What the page does just after it arrived, with no tap: its parents go under it. */
    private fun Rig.putParentsUnder() {
        val here = page.url.orEmpty()
        page.replace(chat)
        page.push(list, untouched = true)
        page.push(here, untouched = true)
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
        assertTrue(rig.press())
        assertEquals(chat, rig.page.url)
        assertEquals(listOf(chat, item), rig.page.loads) // a step, not a load
    }

    @Test
    fun backWithNoChatInTheHistoryLoadsItAndForgetsTheWayBack() {
        val rig = Rig()
        rig.signedIn()
        rig.router.tapped(item)
        rig.arrive(item)
        assertTrue(rig.press())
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
        assertFalse(rig.press())
        rig.arrive("$chat/x")
        assertTrue(rig.press())
        assertEquals(chat, rig.page.url)
    }

    /** The chat, a tab the person moved to, then a tap on an item while the app runs. */
    private fun Rig.tapOverOlderPages() {
        signedIn()
        router.start(true, { null }, null, null, null)
        arrive(jobs) // under the chat: an earlier visit
        arrive(chat)
        page.push(jobs)
        router.tapped(item)
        arrive(item)
    }

    @Test
    fun backFromATappedPageEndsAtTheChatAndWalksNothingOlder() {
        val rig = Rig()
        rig.tapOverOlderPages()
        assertTrue(rig.press())
        assertEquals(chat, rig.page.url)
        assertFalse(rig.press())
    }

    /** A page that keeps its own Back stack puts the chat and the list at and over the arrival. */
    @Test
    fun backWalksThePagesOwnEntriesAboveTheArrivalThenLeaves() {
        val rig = Rig()
        rig.tapOverOlderPages()
        rig.page.replace(chat)
        rig.page.push(list)
        rig.page.push(item)
        assertTrue(rig.press())
        assertEquals(list, rig.page.url)
        assertTrue(rig.press())
        assertEquals(chat, rig.page.url)
        assertFalse(rig.press())
    }

    /** The page put its parents under itself and was never touched: the view skips them all. */
    @Test
    fun backWalksWhatAnUntouchedPageAddedThenLeaves() {
        for (older in listOf(false, true)) {
            val rig = Rig()
            rig.signedIn()
            if (older) {
                rig.tapOverOlderPages()
            } else {
                rig.router.tapped(item)
                rig.arrive(item)
            }
            rig.putParentsUnder()
            val loads = rig.page.loads.toList()
            assertTrue(rig.press())
            assertEquals(list, rig.page.url)
            assertTrue(rig.press())
            assertEquals(chat, rig.page.url)
            assertFalse(rig.press())
            assertEquals(loads, rig.page.loads) // no page was loaded again
        }
    }

    /** A launch from the icon on a tab the page puts the chat under, never touched. */
    @Test
    fun backAfterAnIconLaunchGoesToTheChatAnUntouchedPagePutUnderIt() {
        val rig = Rig()
        rig.signedIn()
        rig.start()
        rig.arrive(chat)
        rig.page.push(jobs, untouched = true)
        assertTrue(rig.press())
        assertEquals(chat, rig.page.url)
        assertFalse(rig.press())
    }

    /** An image of a reply or a note's file: no script of the app's runs there. */
    @Test
    fun backLeavesADocumentWhoseScriptsAreOff() {
        val rig = Rig()
        rig.tapOverOlderPages()
        rig.putParentsUnder()
        rig.router.tapped("$item&second")
        rig.arrive("$item&second")
        rig.page.arrive("$list/file")
        rig.page.scripts = false
        assertTrue(rig.press())
        assertEquals("$item&second", rig.page.url)
        rig.page.scripts = true
        assertTrue(rig.press())
        assertEquals(chat, rig.page.url)
        assertFalse(rig.press())
    }

    /** Its script would bring the person back to where the page sent itself on from. */
    @Test
    fun backPassesOverAPageThatSentItselfOn() {
        val rig = Rig()
        rig.tapOverOlderPages()
        rig.page.arrive("$list/moved")
        rig.page.entries.last().untouched = true
        rig.page.arrive(list)
        assertTrue(rig.press())
        assertEquals(item, rig.page.url)
    }

    @Test
    fun everyPressCountsWhileASlowBackIsUnderWay() {
        val rig = Rig()
        rig.tapOverOlderPages()
        rig.page.arrive(list) // a link followed on the tapped page
        rig.page.slow = true
        assertTrue(rig.press())
        assertEquals(item, rig.page.historyUrl(rig.page.historyIndex))
        assertTrue(rig.press())
        assertEquals(chat, rig.page.historyUrl(rig.page.historyIndex))
        assertFalse(rig.press())
    }

    /** The app's own load makes Chromium drop a step the page's script asks for. */
    @Test
    fun backWhileTheAppsOwnLoadIsUnderWayGoesToTheChat() {
        val rig = Rig()
        rig.tapOverOlderPages()
        rig.putParentsUnder()
        rig.router.openLinked("$item&second")
        assertTrue(rig.press())
        assertEquals(chat, rig.page.loading)
        rig.arrive(chat)
        assertFalse(rig.press())
    }

    @Test
    fun aPageThatDoesNotAnswerCostsOnePress() {
        val rig = Rig()
        rig.tapOverOlderPages()
        rig.putParentsUnder()
        rig.page.hangs = true
        assertTrue(rig.press())
        assertTrue(rig.press())
        assertEquals(chat, rig.page.loading)
        assertFalse(rig.press())
    }

    /** The chat and three more entries, each after a tap on the page, then it hangs for good. */
    @Test
    fun theThirdBackLeavesATouchedPageThatHangs() {
        val rig = Rig()
        rig.signedIn()
        rig.start()
        rig.arrive(chat)
        repeat(3) { rig.page.push("$list/$it") }
        rig.page.hangs = true
        assertTrue(rig.press())
        assertTrue(rig.press())
        assertEquals(chat, rig.page.historyUrl(rig.page.historyIndex)) // asked for
        assertEquals("$list/2", rig.page.url) // and not drawn
        assertFalse(rig.press())
        rig.router.tapped(item) // no sign that the page is back
        assertTrue(rig.press()) // the chat is asked for once more
        assertFalse(rig.press())
        rig.router.tapped(item)
        rig.arrive(item)
        rig.page.hangs = false
        assertTrue(rig.press())
        assertEquals(chat, rig.page.url)
    }

    @Test
    fun aTapTakesThePlaceOfAStepThePageHasNotAnswered() {
        val rig = Rig()
        rig.tapOverOlderPages()
        rig.putParentsUnder()
        rig.router.back { rig.left++ }
        rig.router.tapped("$item&second")
        rig.page.answer()
        assertEquals("$item&second", rig.page.loading)
    }

    /** The page is the chat, over an entry of its own that the view skips. */
    @Test
    fun aLateAnswerDoesNotLeaveTheAppASecondTime() {
        val rig = Rig()
        rig.signedIn()
        rig.arrive(list)
        rig.page.push(chat, untouched = true)
        rig.page.hangs = true
        assertTrue(rig.press())
        assertTrue(rig.press())
        assertEquals(chat, rig.page.loading)
        assertFalse(rig.press())
        rig.page.hangs = false
        rig.page.scripts = false
        rig.page.answer()
        assertEquals(1, rig.left)
    }

    /** The first step was made and the page has not answered the second, so it is a link's. */
    @Test
    fun aSignInWhileThePageHasNotAnsweredDoesNotEndTheWalk() {
        val rig = Rig()
        rig.tapOverOlderPages()
        rig.putParentsUnder()
        assertTrue(rig.press())
        rig.page.hangs = true
        assertTrue(rig.press())
        rig.refused()
        assertTrue(rig.press())
        assertEquals(chat, rig.page.loading)
    }

    /** Nothing is in the history yet. */
    @Test
    fun backWhileTheFirstTappedPageLoadsGoesToTheChat() {
        val rig = Rig()
        rig.signedIn()
        rig.router.tapped(item)
        assertTrue(rig.press())
        assertEquals(chat, rig.page.loading)
        assertFalse(rig.screens.coverShown)
        assertFalse(rig.press())
    }

    @Test
    fun backWhileItsChatIsLoadingLeaves() {
        val rig = Rig()
        rig.signedIn()
        rig.page.arrive(jobs)
        rig.router.tapped(item)
        rig.arrive(item)
        assertTrue(rig.press())
        assertEquals(chat, rig.page.loading)
        assertFalse(rig.press())
    }

    /** Nothing under the tapped page can be reached, and the session has ended. */
    @Test
    fun aChatThatLeadsToASignInIsAskedForOnce() {
        val rig = Rig()
        rig.signedIn()
        rig.page.arrive(jobs)
        rig.router.tapped(item)
        rig.arrive(item)
        assertTrue(rig.press { rig.refused() })
        repeat(3) { assertFalse(rig.press { rig.refused() }) }
        assertEquals(1, rig.page.loads.count { it == chat })
        assertEquals(item, rig.page.url)
    }

    /** The chat is in the history, and Back's step to it loads it again. */
    @Test
    fun aStepToAChatThatLeadsToASignInIsMadeOnce() {
        val rig = Rig()
        rig.tapOverOlderPages()
        assertTrue(rig.press { rig.refused() })
        assertEquals(item, rig.page.url)
        repeat(3) { assertFalse(rig.press { rig.refused() }) }
    }

    @Test
    fun backLeavesAChatThatFailedHoweverItWasAskedFor() {
        for (older in listOf(false, true)) {
            val rig = Rig()
            rig.signedIn()
            if (older) {
                rig.tapOverOlderPages()
            } else {
                rig.router.tapped(item)
                rig.arrive(item)
            }
            assertTrue(rig.press { rig.failed() })
            assertTrue(rig.screens.failedShown)
            assertFalse(rig.press())
        }
    }

    /** Back walked to it, and the failed-start screen does not come for either. */
    @Test
    fun backLeavesAChatThatAnsweredWithAnErrorPageOfItsOwn() {
        for (signingIn in listOf(false, true)) {
            val rig = Rig()
            rig.signedIn()
            rig.arrive(list)
            rig.arrive(chat)
            rig.arrive(item)
            if (signingIn) rig.signIn.start(deliberate = true)
            assertTrue(rig.press { rig.failed(if (signingIn) 502 else 404) })
            assertFalse(rig.screens.failedShown)
            assertFalse(rig.press())
        }
    }

    @Test
    fun aSignInAfterARefusedChatOpensItWithNothingUnderIt() {
        val rig = Rig()
        rig.tapOverOlderPages()
        rig.press { rig.refused() }
        rig.router.openStartPage() // as the sign-in does when it has a session
        assertEquals(chat, rig.page.loading)
        rig.arrive(chat)
        assertFalse(rig.press())
    }

    /** The page is still there under the sign-in, and the person goes on in it. */
    @Test
    fun backAfterARefusedChatStillWalksWhatThePersonOpened() {
        val rig = Rig()
        rig.tapOverOlderPages()
        rig.press { rig.refused() }
        rig.page.push(list)
        assertTrue(rig.press())
        assertEquals(item, rig.page.url)
        assertFalse(rig.press())
    }

    /** The page moves on by itself, so the view skips it, and no chat can be reached. */
    @Test
    fun aRefusedChatIsNotAskedForFromAPageThatOpenedByItself() {
        val rig = Rig()
        rig.signedIn()
        rig.router.tapped(item)
        rig.arrive(item)
        rig.press { rig.refused() }
        rig.page.entries.last().untouched = true
        rig.arrive(list)
        assertFalse(rig.press())
        assertEquals(1, rig.page.loads.count { it == chat })
    }

    @Test
    fun backLeavesThePageTheChatWasSentOnTo() {
        val rig = Rig()
        rig.signedIn()
        rig.router.tapped(item)
        rig.arrive(item)
        assertTrue(rig.press())
        rig.router.redirected(jobs)
        rig.arrive(jobs)
        assertFalse(rig.press())
    }

    /** The step has long ended, so the sign-in is a link's, not Back's. */
    @Test
    fun aSignInAfterAStepThatWasMadeDoesNotEndTheWalk() {
        for (within in listOf(true, false)) {
            val rig = Rig()
            rig.signedIn()
            rig.start()
            rig.arrive(chat)
            if (within) rig.page.push(item) else rig.arrive(item)
            assertTrue(rig.press())
            rig.page.push(list)
            rig.refused()
            assertTrue(rig.press())
            assertEquals(chat, rig.page.url)
        }
    }

    /** The redirect is a link's, not that of the chat Back asked for. */
    @Test
    fun aRedirectAfterARefusedChatDoesNotEndTheWalk() {
        val rig = Rig()
        rig.signedIn()
        rig.router.tapped(item)
        rig.arrive(item)
        rig.press { rig.refused() }
        rig.router.redirected(jobs)
        rig.arrive(jobs)
        assertTrue(rig.press())
        assertEquals(item, rig.page.url)
        assertFalse(rig.press())
    }

    @Test
    fun aNewTapAfterARefusedChatMayAskForItAgain() {
        val rig = Rig()
        rig.tapOverOlderPages()
        rig.press { rig.refused() }
        rig.router.tapped("$item&second")
        rig.arrive("$item&second")
        assertTrue(rig.press())
        assertEquals(chat, rig.page.url)
    }

    @Test
    fun aBoardLinkTakesThePlaceOfTheChatBackAskedFor() {
        val rig = Rig()
        rig.signedIn()
        rig.router.tapped(item)
        rig.arrive(item)
        assertTrue(rig.press())
        rig.router.openLinked("$item&second")
        rig.arrive("$item&second")
        rig.arrive(chat) // a link the person followed: its history is not Back's to clear
        assertTrue(rig.press())
        assertEquals("$item&second", rig.page.url)
    }

    @Test
    fun backOnTheSignedOutScreenLeavesAndMovesNoPageUnderIt() {
        val rig = Rig()
        rig.tapOverOlderPages()
        rig.signIn.logout()
        assertFalse(rig.press())
        assertEquals(item, rig.page.url)
    }

    @Test
    fun aBoardLinkFromATappedPageComesBackToItAndThenTheChat() {
        val rig = Rig()
        rig.tapOverOlderPages()
        rig.router.openLinked(list)
        rig.arrive(list)
        assertTrue(rig.press())
        assertEquals(item, rig.page.url)
        assertTrue(rig.press())
        assertEquals(chat, rig.page.url)
        assertFalse(rig.press())
    }

    @Test
    fun aChatNoticeOnTheChatWalksNothingOlder() {
        val rig = Rig()
        rig.signedIn()
        rig.start()
        rig.arrive(chat)
        rig.page.push(jobs)
        rig.page.push(chat)
        rig.router.tapped("$chat#m=1")
        assertFalse(rig.press())
    }

    @Test
    fun aChatNoticeOnTheChatMovesAnEarlierFloorUp() {
        val rig = Rig()
        rig.tapOverOlderPages()
        assertTrue(rig.press())
        rig.router.finished(chat)
        rig.page.push(jobs)
        rig.page.push(chat)
        rig.router.tapped("$chat#m=1")
        assertFalse(rig.press())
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

    /** The start loads over a page that is still there, and Back moves within that page. */
    @Test
    fun backFromAStartGivenUpShowsThePage() {
        for (timedOut in listOf(true, false)) {
            val rig = Rig()
            rig.signedIn()
            rig.arrive(list)
            rig.page.push(jobs)
            rig.router.retry()
            if (timedOut) rig.later.fire(SalaLogic.START_TIMEOUT_MS)
            assertEquals(timedOut, rig.screens.failedShown)
            assertTrue(rig.press())
            assertEquals(list, rig.page.url)
            rig.later.fire(SalaLogic.START_TIMEOUT_MS)
            assertFalse(rig.screens.failedShown)
        }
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

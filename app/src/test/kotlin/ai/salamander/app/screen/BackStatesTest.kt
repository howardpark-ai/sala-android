package ai.salamander.app.screen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Back in every state of a short history, judged by what is drawn. A page that answers loses no
 * press, one that hangs loses two at most, a chat or sign-in that came in vain is the last thing
 * asked for, and no press walks what it must not.
 */
class BackStatesTest {
    private val chat = SalaLogic.START_URL
    private val other = "${SalaLogic.HOME_URL}/overview"
    private val item = "${SalaLogic.HOME_URL}/?item=${Hosts.BOARDS.first()}/5"
    private val jobs = "${SalaLogic.HOME_URL}/jobs"

    /** What the page does. It hangs for good from the start, or at a step within its document. */
    private enum class Script { RUNS, OFF, FROZEN, HANGS_ON_STEP, HANGS_AFTER_STEP }

    /**
     * What is under way or over the page. [SLOW]: no other page arrives while Back is pressed, and
     * the one on the screen lives on.
     */
    private enum class State { IDLE, SLOW, APP_LOAD, FAILED, TIMED_OUT, NO_PAGE, COVERED }

    /**
     * One bit per entry: is it the chat, does the view skip it, is it the last of its document, and
     * did only a frame of the page go on from it to the next.
     */
    private data class History(
        val size: Int,
        val chats: Int,
        val untouched: Int,
        val ends: Int,
        val frames: Int = 0,
    ) {
        private fun newest(at: Int) = at == size - 1 || ends has at

        /**
         * Chromium marks and clears all entries of a document together, except that the newest may
         * be unmarked over marked ones: the page added it, and added nothing after it.
         */
        fun possible() = !(untouched has size - 1) && (1 until size).all { at ->
            val same = (untouched has at) == (untouched has at - 1)
            newest(at - 1) || same || (newest(at) && !(untouched has at))
        }

        fun endsAlone() = size == 1 || newest(size - 2)

        /** With each choice of frame entries: they have their page's address. */
        fun withFrames() = (0 until (1 shl size - 1)).asSequence().filter { frames ->
            (0 until size - 1).none { frames has it && (ends has it || !oneAddress(it, it + 1)) }
        }.map { copy(frames = it) }

        private fun oneAddress(a: Int, b: Int) = (chats has a) == (chats has b)

        /** True when two pages in a row, each a document of its own, have one address. */
        fun repeatsAddress() = (0 until size - 1).any { ends has it && oneAddress(it, it + 1) }
    }

    private data class Case(
        val history: History,
        val floor: Int?,
        val script: Script,
        val state: State,
    ) {
        /** A failed load is an error page: a document of its own that runs no script. */
        fun possible() = state != State.FAILED || (script == Script.OFF && history.endsAlone())
    }

    private fun histories(sizes: IntRange) = sizes.asSequence().flatMap { size ->
        val bits = (0 until (1 shl size)).asSequence()
        bits.flatMap { untouched ->
            (0 until (1 shl size - 1)).asSequence().map { History(size, 0, untouched, it) }
        }.filter { it.possible() }.flatMap { history ->
            // in a long one the chat is nowhere, first or in the middle, and no frame went on
            val chats = if (size > MOST) sequenceOf(0, 1, 1 shl size / 2) else bits
            chats.map { history.copy(chats = it) }
        }.flatMap { if (size > MOST) sequenceOf(it) else it.withFrames() }
    }

    private fun cases(
        sizes: IntRange,
        scripts: List<Script> = Script.entries,
        states: List<State> = State.entries,
    ) = histories(sizes).flatMap { history ->
        (listOf(null) + (0 until history.size)).asSequence().flatMap { floor ->
            scripts.flatMap { script -> states.map { Case(history, floor, script, it) } }
        }
    }.filter { it.possible() }

    private fun Case.rig() = Rig().also { rig ->
        rig.signedIn()
        var document = 0
        repeat(history.size) {
            val url = if (history.chats has it) chat else other
            val frameOf = rig.page.entries.lastOrNull().takeIf { _ -> history.frames has it - 1 }
            rig.page.entries.add(FakeEntry(url, document, history.untouched has it, frameOf))
            if (history.ends has it) document++
        }
        rig.page.shown = history.size - 1
        rig.page.scripts = script != Script.OFF
        rig.page.hangs = script == Script.FROZEN
        rig.page.popstate = when (script) {
            Script.HANGS_ON_STEP -> FakePage.Popstate.HANGS
            Script.HANGS_AFTER_STEP -> FakePage.Popstate.HANGS_AFTER
            else -> FakePage.Popstate.DRAWS
        }
        if (floor != null) rig.router.restore(null, rig.page.historyUrl(floor), floor)
        rig.enter(state)
    }

    private fun Rig.enter(state: State) {
        when (state) {
            State.IDLE -> {}

            State.SLOW -> page.slow = true

            State.APP_LOAD -> page.load(item)

            State.FAILED -> router.showIfFailed(other, null)

            State.TIMED_OUT, State.NO_PAGE -> {
                router.openStart(item)
                later.fire(SalaLogic.START_TIMEOUT_MS)
                // the late answer had no page in it, a download for one
                if (state == State.NO_PAGE) page.loading = null
            }

            State.COVERED -> router.tapped(item)
        }
    }

    /** What the person sees. */
    private fun Rig.drawn(): Any = when {
        screens.coverShown -> "the loading screen"
        screens.failedShown -> "the failed-start screen"
        else -> page.drawn ?: "nothing"
    }

    /** What a press brought: something new to see, a way further, a page or load asked for. */
    private class Pressed(
        val drew: Boolean,
        val moved: Boolean,
        val asked: String?,
        val hangs: Boolean, // from this press on
    )

    /** Presses until the app is left. What Back asks for, a load or another page, ends as [end]. */
    private fun Case.presses(end: Rig.() -> Unit): List<Pressed> {
        val rig = rig()
        val all = ArrayList<Pressed>()
        do {
            val before = rig.drawn()
            val at = rig.page.historyIndex
            val loads = rig.page.loads.size
            var asked: String? = null
            val stays = rig.press {
                val load = rig.page.loading.takeIf { rig.page.loads.size > loads }
                asked = load ?: rig.page.leaving?.let { rig.page.historyUrl(it) }
                if (asked != null) rig.end()
            }
            val moved = rig.page.historyIndex != at || rig.page.loads.size > loads
            all.add(Pressed(!stays || rig.drawn() !== before, moved, asked, rig.page.hangs))
            assertTrue("$this: not left after ${all.size}", all.size <= 2 * history.size + 2)
        } while (stays)
        assertTrue("$this: the chat again", rig.page.loads.count { it == chat } <= 1)
        return all
    }

    /** The page Back asked for opens, where the network and the pages' one process let it. */
    private fun Rig.opens() {
        val load = page.loading?.takeUnless { page.slow || page.hangs }
        load?.let { page.arrive(it) }
        if (load != null || page.land()) arrived()
    }

    private val alive = listOf(Script.RUNS, Script.OFF)

    @Test
    fun aPageThatAnswersLosesNoPress() = cases(
        1..MOST,
        alive,
        State.entries - State.SLOW,
    ).forEach {
        val lost = it.presses { opens() }.indexOfFirst { press -> !press.drew }
        assertEquals("$it", -1, lost)
    }

    /** Nothing new can be drawn, but each press goes one page further, not to the chat at once. */
    @Test
    fun aSlowNetworkLosesNoPress() = cases(1..MOST, alive, listOf(State.SLOW)).forEach {
        val lost = it.presses { opens() }.indexOfFirst { press -> !press.drew && !press.moved }
        assertEquals("$it", -1, lost)
    }

    /**
     * However often the page was touched and however many entries it has, and also where the view
     * gives up what was asked for and says nothing, as for an answer with no page in it.
     */
    @Test
    fun theThirdPressLeavesAPageThatHangsForGood() {
        cases(1..LONG, listOf(Script.FROZEN)).forEach {
            assertTrue("$it", it.presses { opens() }.size <= 3)
            assertTrue("$it, given up", it.presses { page.refuse() }.size <= 3)
        }
        cases(1..LONG, listOf(Script.HANGS_ON_STEP, Script.HANGS_AFTER_STEP)).forEach {
            val fromTheHang = it.presses { opens() }.dropWhile { press -> !press.hangs }
            assertTrue("$it", fromTheHang.size <= 3)
        }
    }

    /**
     * The known bound, one more than anywhere else: the page answered after the Back that leaves
     * it, so that one counts as answered, and hung then, before the page Back asked for came.
     */
    @Test
    fun theFourthPressLeavesAPageThatHangsWhileItIsLeft() {
        cases(1..MOST, alive).forEach {
            val fromTheHang = it.presses { page.hangs = true }.dropWhile { p -> p.asked == null }
            assertTrue("$it", fromTheHang.size <= 4)
        }
        val rig = opened(chat, other, jobs, item)
        assertTrue(rig.press { rig.page.hangs = true })
        repeat(2) { assertTrue(rig.press()) }
        assertFalse(rig.press())
    }

    @Test
    fun aSignInInPlaceOfWhatBackAskedForIsTheLast() = cases(1..MOST).forEach { case ->
        val presses = case.presses { refused() }
        assertTrue("$case", presses.dropLast(2).none { it.asked != null })
    }

    /** A download, which the app hears nothing of. */
    @Test
    fun aPageThatNeverComesIsAskedForOnce() = cases(1..MOST, alive).filterNot {
        // between two pages with one address this cannot be told from a panel that Back closed
        it.history.repeatsAddress()
    }.forEach { case ->
        val presses = case.presses { page.refuse() }
        assertTrue("$case", presses.dropLast(2).none { it.asked != null })
    }

    /** Broken off by a link that opens nothing here: the next press does the same once more. */
    @Test
    fun aStepThatIsBrokenOffIsAsIfNeverMade() = cases(1..MOST, alive).forEach {
        val rig = it.rig()
        var from: Int
        do {
            from = rig.page.historyIndex
            val stays = rig.press { }
        } while (stays && rig.page.leaving == null)
        val to = rig.page.leaving ?: return@forEach
        rig.brokenOff()
        // not where a frame's step before it was still to be made, which is Back's again, nor where
        // a load that is gone now had kept the page's script from its step
        val same = rig.page.historyIndex == from && it.state in listOf(State.IDLE, State.SLOW)
        assertTrue("$it", rig.press { })
        if (same) assertEquals("$it", to, rig.page.historyIndex)
    }

    @Test
    fun aChatThatFailsIsTheLast() = listOf(null, NOT_FOUND).forEach { status ->
        // the second of two chats in a row could be the first one, loading itself again
        cases(1..MOST, alive).filterNot { it.history.repeatsAddress() }.forEach { case ->
            val presses = case.presses { failed(status) }
            assertTrue("$case $status", presses.dropLast(2).none { it.asked == chat })
        }
    }

    @Test
    fun nothingUnderTheArrivalIsShownButTheChat() = cases(1..MOST).forEach {
        val floor = it.floor ?: return@forEach
        it.presses {
            val at = page.historyIndex
            val allowed = at >= floor || page.historyUrl(at) == chat || page.loading == chat
            assertTrue("$it: at $at", allowed)
            opens()
        }
    }

    /** The view can step to it, or the page's script can. */
    private fun Rig.reachable(at: Int) = !page.entries[at].untouched || page.scriptSteps(at + 1)

    @Test
    fun everyPressGoesToTheEntryBeforeWhereOneOfTheTwoStepsReachesIt() = cases(
        1..MOST,
        alive,
        listOf(State.IDLE, State.SLOW, State.APP_LOAD),
    ).forEach {
        val rig = it.rig()
        do {
            val before = rig.page.historyIndex - 1
            val under = before < (rig.router.openedIndex ?: 0) || rig.page.loading == chat
            val reached = !under && rig.reachable(before)
            val stays = rig.press { rig.opens() }
            if (reached) assertEquals("$it", before, rig.page.historyIndex)
        } while (stays)
    }

    // ---- single cases

    /** A signed-in start whose pages, each a document of its own, have come one after the other. */
    private fun opened(vararg pages: String) = Rig().also { rig ->
        rig.signedIn()
        for (page in pages) {
            rig.page.arrive(page)
            rig.arrived()
        }
    }

    /** The page hangs at the first step it makes, or in what that left for later. */
    @Test
    fun theThirdBackLeavesAPageThatHangsAtItsOwnStep() {
        for (popstate in listOf(FakePage.Popstate.HANGS, FakePage.Popstate.HANGS_AFTER)) {
            val rig = opened(chat)
            repeat(3) { rig.page.push("$other/$it") }
            rig.page.popstate = popstate
            assertTrue(rig.press())
            assertTrue(rig.press())
            assertEquals(chat, rig.page.historyUrl(rig.page.historyIndex))
            assertFalse(rig.press())
        }
    }

    /** A canvas or a board in the page went on by itself: each of its steps is one Back. */
    @Test
    fun backWalksTheStepsOfAFrameAndThenThePages() {
        val rig = opened(chat)
        rig.page.push(other)
        rig.page.push(item)
        repeat(3) { rig.page.pushFrame() }
        for (at in 4 downTo 0) {
            assertTrue(rig.press())
            assertEquals(at, rig.page.shown)
        }
        assertFalse(rig.press())
    }

    @Test
    fun aSlowNetworkIsWalkedPageByPage() {
        val rig = opened(chat, other, jobs, item)
        rig.page.slow = true
        for (at in 2 downTo 0) {
            assertTrue(rig.press())
            assertEquals(at, rig.page.historyIndex)
        }
        assertFalse(rig.press())
    }

    /** The first step is still on its way when the second is taken, so neither page has come. */
    @Test
    fun aSignInAfterTwoStepsOnASlowNetworkIsTheLast() {
        val rig = opened(chat, other, jobs, item)
        rig.page.slow = true
        assertTrue(rig.press())
        assertTrue(rig.press())
        rig.refused()
        assertEquals(item, rig.page.url)
        assertFalse(rig.press())
    }

    /** Both chats have one address, but the two steps together lead past another page. */
    @Test
    fun aChatThatFailsAfterTwoStepsOnASlowNetworkIsTheLast() {
        val rig = opened(jobs, chat, other, chat)
        rig.page.slow = true
        assertTrue(rig.press())
        assertTrue(rig.press())
        rig.failed(NOT_FOUND)
        assertEquals(chat, rig.page.url)
        assertFalse(rig.press())
    }

    /** The page before was gone before it answered. */
    @Test
    fun aPageThatCameInPlaceOfTheAnswerIsOneToo() {
        val rig = opened(chat, other, jobs, item)
        rig.router.back { rig.left++ }
        assertTrue(rig.page.land())
        rig.arrived()
        assertTrue(rig.press())
        assertEquals(other, rig.page.url)
    }

    /** The app was left, and the page comes back to itself behind it. */
    @Test
    fun backWalksAgainOnceAPageThatHungAnswers() {
        val rig = opened(chat)
        rig.page.push(other)
        rig.page.push(item)
        rig.page.hangs = true
        repeat(3) { rig.press() }
        assertEquals(1, rig.left)
        rig.page.hangs = false
        rig.page.answer()
        rig.page.push(other)
        rig.page.push(item)
        assertTrue(rig.press())
        assertEquals(other, rig.page.url)
    }

    /** Back moved only a frame of the page, so what a link leads to next is not Back's. */
    @Test
    fun whatFailsAfterAStepOfAFrameDoesNotEndTheWalk() {
        for (chatFails in listOf(true, false)) {
            val rig = opened(other, item)
            rig.page.pushFrame()
            assertTrue(rig.press())
            if (chatFails) {
                rig.router.loadFailed()
                rig.router.showIfFailed(chat, NOT_FOUND)
                rig.page.arrive(chat)
                rig.arrived()
            } else {
                rig.refused()
            }
            assertTrue(rig.press())
            assertEquals(if (chatFails) item else other, rig.page.url)
        }
    }

    /** It was only busy: the chat that the second Back asked for is refused, and it answers. */
    @Test
    fun backWalksAgainOnceAPageThatWasBusyStaysOnTheScreen() {
        val rig = opened(other, item)
        rig.page.hangs = true
        assertTrue(rig.press())
        assertTrue(rig.press())
        assertEquals(chat, rig.page.loading)
        rig.page.hangs = false
        rig.refused()
        rig.page.answer()
        rig.page.push(jobs)
        assertTrue(rig.press())
        assertEquals(item, rig.page.url)
    }

    /** The list Back asked for was slow, and a link on the item took its place. */
    @Test
    fun aLinkFollowedDuringASlowBackDoesNotEndTheWalk() {
        val rig = opened(chat, other, item)
        rig.page.slow = true
        assertTrue(rig.press())
        rig.brokenOff()
        rig.page.slow = false
        rig.page.arrive(jobs)
        rig.arrived()
        for (url in listOf(item, other, chat)) {
            assertTrue(rig.press())
            assertEquals(url, rig.page.url)
        }
        assertFalse(rig.press())
    }

    /** Back at the arrival of a tap goes to the chat, and not to a page from before the tap. */
    @Test
    fun aStepToTheChatThatIsBrokenOffLeavesTheArrivalTheFloor() {
        val rig = opened(chat, other, item)
        rig.router.restore(null, item, 2)
        rig.page.slow = true
        assertTrue(rig.press())
        rig.brokenOff()
        rig.page.slow = false
        assertTrue(rig.press())
        assertEquals(chat, rig.page.url)
    }

    /** Two presses had no answer, and then the app loads another page over the one that hangs. */
    @Test
    fun aLoadOfTheAppsStartsTheCountAgain() {
        for (tapped in listOf(true, false)) {
            val rig = opened(chat, other, jobs)
            rig.page.hangs = true
            repeat(2) { assertTrue(rig.press()) }
            if (tapped) rig.router.tapped(item) else rig.router.openLinked(item)
            assertTrue(rig.press())
            assertEquals(if (tapped) 0 else 1, rig.page.historyIndex)
        }
    }

    /** The page was still there, and the person went on in it, which ended Back's step. */
    @Test
    fun backWalksWhatWasOpenedDuringASlowBack() {
        val rig = opened(chat, item)
        rig.page.slow = true
        assertTrue(rig.press())
        rig.page.refuse()
        rig.page.push(other)
        assertTrue(rig.press())
        assertEquals(item, rig.page.url)
    }

    /** Back closed the panel or moved the frame, and the person opened or moved it again. */
    @Test
    fun aPanelOrFrameThatIsOpenAgainIsClosedByBackAgain() {
        for (frame in listOf(true, false)) {
            val rig = opened(chat, item)
            repeat(2) {
                if (frame) rig.page.pushFrame() else rig.page.push(item)
                assertTrue(rig.press())
                assertEquals(1, rig.page.shown)
            }
        }
    }

    /**
     * The view says that such a load finished, with the chat's address, and shows no chat. A chat
     * asked for on the item was refused before, and the view passes over the item now.
     */
    @Test
    fun aStepToTheChatThatIsBrokenOffIsNoChatThatOpened() {
        val rig = opened(chat, item)
        rig.page.slow = true
        assertTrue(rig.press())
        rig.refused()
        rig.page.arrive(other)
        rig.arrived()
        rig.page.entries[1].untouched = true
        assertTrue(rig.press())
        rig.brokenOff()
        assertEquals(listOf(chat, item, other), rig.page.entries.map { it.url }) // all is kept
        assertTrue(rig.press())
    }

    /** The page was still there, and a link followed in it took the place of Back's step. */
    @Test
    fun aLinksChatThatFailsDuringASlowBackDoesNotEndTheWalk() {
        val rig = opened(other, jobs, item)
        rig.page.slow = true
        assertTrue(rig.press())
        rig.page.refuse() // and the failure is told before the end of the step
        rig.router.loadFailed()
        rig.router.showIfFailed(chat, NOT_FOUND)
        rig.page.arrive(chat)
        rig.arrived()
        rig.page.slow = false
        assertTrue(rig.press())
        assertEquals(item, rig.page.url)
    }

    /** The chat has a frame too, and loads itself again when its server is a newer one. */
    @Test
    fun aChatThatFailsToLoadItselfAgainDoesNotEndTheWalk() {
        for (status in listOf(null, NOT_FOUND)) {
            val rig = opened(other, chat)
            rig.page.pushFrame()
            assertTrue(rig.press())
            rig.failed(status)
            assertTrue(rig.press())
            assertEquals(other, rig.page.url)
        }
    }

    private companion object {
        const val MOST = 4
        const val LONG = 6
        const val NOT_FOUND = 404

        infix fun Int.has(bit: Int) = this shr bit and 1 == 1
    }
}

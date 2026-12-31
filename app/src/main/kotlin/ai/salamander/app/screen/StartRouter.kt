package ai.salamander.app.screen

import ai.salamander.app.core.Logs
import ai.salamander.app.signin.SignInController

/**
 * What the screen loads and shows: the start of a screen, a tapped notification or link, the loading
 * screen over it, the failed-start screen and where Back goes. No Android classes.
 */
class StartRouter(
    private val page: PageView,
    private val screens: Screens,
    private val later: Later,
    private val log: (String) -> Unit,
    private val report: (kind: String, code: Int, url: String?) -> Unit,
    private val alive: () -> Boolean,
    private val signIn: () -> SignInController,
) {
    /** The debug build's test server (TestPage), null in the release build. */
    var testOrigin: String? = null

    /** The main frame's address, for the bridge's thread (WebView.getUrl is main-thread only). */
    @Volatile var pageUrl: String? = null
        private set

    private val target = KeptTarget() // the page a tapped notification or link asked for
    private val cover = TapCover()
    private var opened: OpenedPage? = null // where a tap or link arrived: Back's floor
    private var question: Any? = null // the last one to the page, whose answer still counts
    private var unanswered = 0 // Backs in a row that the page has not answered
    private var step: Step? = null // Back's last one, until the page is seen to have made it
    private var notOpened: NotOpened? = null // what Back asked for, and did not get so far
    private var pendingStart: (() -> Unit)? = null // held until a tap that came with it is known
    private var firstPageFinished = true // false from a start's load until its page finishes
    private var loadFailed = false // the page-finished after a failure must not hide the screen
    private var failedUrl: String? = null

    private val coverTimeout = Runnable {
        val waited = SalaLogic.COVER_TIMEOUT_MS / MILLIS
        log(
            "tap: ${Logs.redact(cover.awaits ?: "")} did not show in $waited s, " +
                "the loading screen comes down",
        )
        // still waited for: when it shows it is the tapped page, and Back still goes to the chat
        screens.coverShown = false
    }

    private val startTimeout = Runnable {
        if (!alive()) return@Runnable
        val timedOut = SalaLogic.startTimedOutShows(
            firstPageFinished,
            screens.failedShown,
            screens.signedOutShown,
            signIn().busy(),
        )
        if (!timedOut) return@Runnable
        log("start: the first page did not finish in ${SalaLogic.START_TIMEOUT_MS / MILLIS} s")
        report(AppErrorReport.START_TIMEOUT, 0, pageUrl)
        showFailed(pageUrl, failure = false)
    }

    // ---- what is kept across a recreated screen

    val keptPage: String? get() = target.kept
    val openedPage: String? get() = opened?.page
    val openedIndex: Int? get() = opened?.index

    fun restore(kept: String?, openedPage: String?, openedAt: Int) {
        target.keep(SalaLogic.tappedPage(kept, testOrigin))
        opened = SalaLogic.tappedPage(openedPage, testOrigin)?.let { from ->
            OpenedPage(from).apply { if (openedAt >= 0) shown(from, openedAt) }
        }
    }

    // ---- the start

    /** The address the page's view shows, null before the first load. */
    fun pageShown(): String? = page.url

    fun keep(asked: String?) = target.keep(asked)

    fun dropTarget() = target.drop()

    /** A recreated screen's start waits: a tap that brought the app back arrives after it. */
    fun hold(start: () -> Unit) {
        pendingStart = start
    }

    fun runPendingStart() {
        val start = pendingStart ?: return
        pendingStart = null
        if (alive()) start()
    }

    /**
     * What the screen shows first. [restore] brings back the saved page and returns its address,
     * [redirect] is set when the browser sign-in's redirect started the screen, [testUrl] and
     * [testPage] are the debug build's (TestPage).
     */
    fun start(
        fresh: Boolean,
        restore: () -> String?,
        redirect: (() -> Unit)?,
        testUrl: String?,
        testPage: (() -> Unit)?,
    ) {
        // a page asked for is loaded by itself: the page on the screen is not restored first
        val restored = if (!fresh && target.kept == null) restore() else null
        if (fresh && redirect != null) {
            redirect()
        } else if (testUrl != null && fresh && target.kept == null) {
            page.load(testUrl)
        } else if (testPage != null) {
            testPage()
        } else {
            val canLoad = canLoad(target.kept ?: restored ?: testUrl)
            when (SalaLogic.startAction(signIn().signedOut(), canLoad)) {
                SalaLogic.Start.SHOW_SIGNED_OUT -> signIn().showSignedOut()

                SalaLogic.Start.LOAD_PAGE ->
                    if (target.kept != null || SalaLogic.needsFirstLoad(fresh, restored)) {
                        openStartPage()
                    }

                SalaLogic.Start.SIGN_IN -> signIn().start(deliberate = false)
            }
        }
    }

    /** True when [asked] can be loaded now: a session, or the debug build's test server. */
    private fun canLoad(asked: String?) = signIn().hasSession() ||
        (testOrigin != null && asked?.startsWith("$testOrigin/") == true)

    // ---- a tapped notification or link

    /**
     * The page an intent asks for: a notification's [extra], or an https link to the board. The
     * screen is exported, so both are untrusted: only the addresses SalaLogic takes count.
     */
    fun askedPage(extra: String?, isView: Boolean, data: String?): String? =
        SalaLogic.tappedPage(extra, testOrigin)
            ?: if (isView) SalaLogic.outsidePage(data) else null

    fun tapped(asked: String) {
        target.keep(asked)
        pendingStart = null // the tapped page takes the place of the page to restore
        log("notification or link tapped")
        if (signIn().signedOut()) return signIn().showSignedOut()
        if (!canLoad(target.kept)) return signIn().start(deliberate = false)
        openTarget()
    }

    /** The first load of a start: the page asked for, or the chat. */
    fun openStartPage() {
        if (target.kept != null) openTarget() else openStart(target.next(testOrigin))
    }

    /** Opens the page asked for under the loading screen. */
    private fun openTarget() {
        val asked = target.next(testOrigin)
        notOpened = null
        if (showsDocument(asked)) return moveWithinDocument(asked)
        opened = OpenedPage(asked)
        raiseCover(asked)
        openStart(asked)
    }

    /** True when the document [asked] is in is on the screen, with no other load under way. */
    private fun showsDocument(asked: String): Boolean = cover.awaits == null &&
        firstPageFinished && !loadFailed && !screens.failedShown &&
        SalaLogic.sameDocument(page.url, asked)

    /** A chat notice over the chat: the page moves to the message, with no load or cover. */
    private fun moveWithinDocument(asked: String) {
        log("tap: the page is on the screen, moving within it")
        forgetPage()
        // a tap arrives here too: the pages seen before it are not walked
        opened = page.url?.let { OpenedPage.shownAt(it, page.historyIndex) }
        target.drop()
        page.replaceLocation(asked)
    }

    private fun raiseCover(asked: String) {
        cover.raise(asked)
        screens.coverShown = true
        later.cancel(coverTimeout)
        later.post(SalaLogic.COVER_TIMEOUT_MS, coverTimeout)
    }

    fun lowerCover() {
        cover.lower()
        screens.coverShown = false
        later.cancel(coverTimeout)
    }

    // ---- Back

    /**
     * One press of Back; [leave] leaves the app when nothing is left to go back to. A press goes
     * one entry back. When the page has not answered since the last one, it goes to the chat, or
     * on from a chat page, and the one after that leaves, so a page that hangs holds nobody
     * (docs/sala-screen.md, "Back").
     */
    fun back(leave: () -> Unit) {
        stepInVain(null)
        val index = page.historyIndex
        val moved = when {
            // that screen hides the page, and what Back asked for is asked for only once
            screens.signedOutShown || awaitsOpening(index) || unanswered > 1 -> false

            // the page a tap asked for is not on the screen
            opened != null && (cover.awaits != null || screens.failedShown) -> toChat(true, index)

            unanswered == 1 -> toChat(false, index) || onWithoutScript(index)

            else -> backInHistory(leave)
        }
        if (moved) return
        ask(page::ping) // a late answer to an earlier press must not move the page now
        leave()
    }

    /**
     * A second press with no answer, where [toChat] does not go: on a chat page, a detail or a
     * layer over the chat. The page may only be busy, so the app is not left while something is
     * over the floor. The view's own step, as a second script's could go under the floor after
     * the first's; where it cannot, the chat is loaded. False when nothing is over the floor.
     */
    private fun onWithoutScript(index: Int): Boolean {
        val floor = opened?.index?.takeIf { it <= index } ?: 0
        if (index <= floor) return false
        if (!passedOver(floor)) {
            log("back: no answer, to the chat")
            hideFailed()
            loadChat()
        }
        return true
    }

    /**
     * Asks the page something. Until it answers, or another page is on the screen, this counts as
     * a Back without an answer. Only the last question's answer counts.
     */
    private fun ask(put: (() -> Unit) -> Unit, answered: () -> Unit = {}) {
        val mine = Any()
        question = mine
        unanswered++
        put {
            if (question === mine && alive()) {
                pageIsThere()
                answered()
            }
        }
    }

    private fun pageIsThere() {
        unanswered = 0
        if (page.url != step?.url) step = null
    }

    /** The app loads another page: what Back asked of the one before no longer counts. */
    private fun forgetPage() {
        question = null
        unanswered = 0
        step = null
    }

    /**
     * True when Back's step ended with no page and the view is above it again. [url] is the load
     * that ended, null when the view told of none. A sign-in, which is not opened here, and a
     * download, of which the view tells nothing, came in the page's place. Any other load was only
     * broken off, by a link followed on the page for one: the press is then as if never made.
     */
    private fun stepInVain(url: String?): Boolean {
        val last = step ?: return false
        val asBefore = page.historyIndex > last.to && page.url == last.url
        val refused = SalaLogic.isSignInNavigation(url)
        // with one address before and after it may be a panel or frame that is open again
        val sure = last.toAnother || refused
        if (asBefore && sure) {
            step = null
            if (url == null || refused) {
                notOpened = NotOpened(url.orEmpty(), page.historyIndex, nothingCame = true)
            } else {
                opened = last.floor
            }
        }
        return asBefore && sure
    }

    /**
     * True while the page Back asked for is loading, and when a sign-in, an error or another page
     * came in its place: at the page it was asked from, and at the one that came. Not at a page
     * the person went on to from there, where Back walks until it is at the first again. Where
     * nothing came, every entry added since is such a page, a chat detail too.
     */
    private fun awaitsOpening(index: Int): Boolean {
        val asked = notOpened ?: return false
        return index <= asked.from ||
            (!asked.nothingCame && (isChat(page.url) || SalaLogic.samePage(page.url, asked.page)))
    }

    private fun backInHistory(leave: () -> Unit): Boolean {
        val from = opened
        val floor = from?.index
        val index = page.historyIndex
        return when {
            from == null -> stepBack(0, leave)

            floor == null && from.movedOn(page.url, index > 0) -> stepBack(0, leave)

            floor == null || index == floor -> toChat(false, index)

            // above the floor are the page's own entries
            index > floor -> stepBack(floor, leave)

            else -> {
                opened = null // the page went under the floor by itself
                stepBack(0, leave)
            }
        }
    }

    /** One entry back, not under [floor]. False when nothing is left. */
    private fun stepBack(floor: Int, leave: () -> Unit): Boolean {
        val from = page.historyIndex
        fun withoutThePage() = passedOver(floor) || toChat(false, from)
        if (from <= 0 || !page.skipsEntries) return from > 0 && withoutThePage()
        // the entry before may be one the page added with no tap, where only its script can go
        ask(page::askStepBack) {
            val moved = page.historyIndex != from
            if (moved) stepTaken(from)
            if (!moved && !withoutThePage()) leave()
        }
        return true
    }

    /** The WebView's own step, over what it skips. False when nothing is left from [floor] up. */
    private fun passedOver(floor: Int): Boolean {
        val from = page.historyIndex
        page.move(-1)
        val at = page.historyIndex
        val taken = at in floor until from
        if (taken) stepTaken(from)
        if (at < floor) page.stop() // on its way under the floor
        return taken
    }

    /**
     * A start still loading was given up with the step, so it has not failed. A step within the
     * page finishes no load, so nothing else would take that start's failed screen away.
     */
    private fun stepTaken(from: Int) {
        val to = page.historyIndex
        val unmade = step?.toAnother == true // then this one goes on from there
        val past = (to until from).any { page.historyUrl(it) != page.url }
        step = Step(page.url, to, unmade || past, opened)
        if (!loadFailed) hideFailed() // under a failed load is its error page
        // twice: the second is behind what the step's popstate left for later, drawing for one
        ask(page::ping) { ask(page::ping) }
    }

    private fun isChat(url: String?) = SalaLogic.isChatPage(url, testOrigin)

    /**
     * Back at the arrival of a tap or link, or while it is still loading or failed: to the chat,
     * which becomes the floor. False on the chat: what was on the screen before the arrival is not
     * walked, so Back leaves the app. False too when Back asked for a page before, in vain.
     */
    private fun toChat(over: Boolean, index: Int): Boolean {
        val chat = (index downTo 0).firstOrNull { isChat(page.historyUrl(it)) }
        if (notOpened != null || (!over && chat == index)) return false
        log("back: to the chat")
        target.drop()
        lowerCover()
        hideFailed()
        page.stop() // the load is given up, the page under the screen is still the page
        val from = page.historyIndex // the stop also ends a slow step on its way to index
        if (chat != null && chat != from) page.move(chat - from)
        if (chat != null && chat == page.historyIndex) {
            stepTaken(from)
            opened = page.historyUrl(chat)?.let { OpenedPage.shownAt(it, chat) }
        } else {
            // no chat in the history, or one the WebView skips
            loadChat()
        }
        return true
    }

    /** The chat, loaded for Back: nothing is under it once it is on the screen. */
    private fun loadChat() {
        opened = null
        val fresh = SalaLogic.chatPage(testOrigin)
        openStart(fresh)
        notOpened = NotOpened(fresh, page.historyIndex)
        ask(page::ping)
    }

    // ---- the failed-start screen: a failed or endless first page must not be a blank dark page

    /** Loads the page of a start and starts the clock for it. */
    fun openStart(url: String) {
        forgetPage()
        notOpened?.nothingCame = false // this load may bring an entry of its own
        firstPageFinished = false
        later.cancel(startTimeout)
        later.post(SalaLogic.START_TIMEOUT_MS, startTimeout)
        page.load(url)
    }

    /** The retry button. */
    fun retry() = openStart(SalaLogic.retryTarget(failedUrl, testOrigin))

    private fun showFailed(url: String?, failure: Boolean) {
        lowerCover()
        loadFailed = failure
        failedUrl = url
        later.cancel(startTimeout)
        screens.failedShown = true
    }

    fun hideFailed() {
        later.cancel(startTimeout)
        firstPageFinished = true
        screens.failedShown = false
    }

    // ---- what the page's loads report (PageRules)

    /** A server redirect of the load: the page to wait for is where it leads. */
    fun redirected(url: String) {
        cover.redirected(url)
        // only the app's own load shows its address before the history has it: not a link's
        if (page.url != page.historyUrl(page.historyIndex)) notOpened?.page = url
    }

    /** A link inside the app: Back returns to the page it was on. */
    fun openLinked(url: String) {
        target.keep(url)
        forgetPage()
        notOpened = null // the load takes the place of the one Back asked for
        if (opened?.index == null) opened = null // above a floor, a link is one more entry
        log("board link tapped")
        page.load(url)
    }

    fun pageAddress(url: String?) {
        pageUrl = url
    }

    fun loadStarted() {
        loadFailed = false
        target.loadStarted()
    }

    /** Only a page that is really on the screen: a load the sign-in cancelled never gets here. */
    fun committed(url: String?, historyIndex: Int) {
        pageIsThere()
        // after a server redirect the tapped page is on the screen under where it led
        val tapped = cover.reached(url)
        target.shown(if (tapped) target.kept else url)
        if (tapped) {
            opened = url?.let { OpenedPage(it) }
            lowerCover()
        }
        opened?.shown(url, historyIndex) // also after the tap's limit or a retry
    }

    fun finished(url: String?) {
        if (!loadFailed) hideFailed() // a page that finished with an error keeps the screen
        if (!stepInVain(url) && notOpened != null && isChat(url)) {
            notOpened = null
            opened = null
            page.clearHistory()
        }
    }

    fun loadFailed() = target.loadFailed()

    /** After [loadFailed]; [status] is the HTTP status, null for a network error. */
    fun showIfFailed(url: String, status: Int?) {
        val shows = SalaLogic.failedLoadShows(
            true,
            url,
            status,
            screens.signedOutShown,
            signIn().busy(),
        )
        if (shows) showFailed(url, failure = true)
        // the chat Back stepped to: its error page is no chat to go on from. A link's chat is not
        // in the history yet, and one that loads itself again was on the screen before.
        val stepped = step?.toAnother == true
        if (stepped && isChat(url) && isChat(page.historyUrl(page.historyIndex))) {
            notOpened = NotOpened(url, page.historyIndex)
        }
    }

    /**
     * From a page at [url] to the entry [to]. [toAnother] is false for a step of a frame or a
     * panel, which leaves the page's address as it was. [floor] is [opened] before it.
     */
    private class Step(
        val url: String?,
        val to: Int,
        val toAnother: Boolean,
        val floor: OpenedPage?,
    )

    /**
     * [page], or where the server sent it, that Back asked for on the page at [from].
     * [nothingCame]: a download or a sign-in that is not opened here, so the history got no entry.
     */
    private class NotOpened(var page: String, val from: Int, var nothingCame: Boolean = false)

    private companion object {
        const val MILLIS = 1000
    }
}

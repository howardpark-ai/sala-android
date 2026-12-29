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
    private var clearHistoryOnChat = false // Back loaded the chat fresh: nothing to go back to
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

    /** False when the screen has nothing to go back to. */
    fun back(): Boolean {
        val from = opened?.takeUnless { screens.signedOutShown } ?: return pageBack()
        val over = cover.awaits != null || screens.failedShown // the page is not on the screen
        val index = page.historyIndex
        val floor = from.index
        if (!over && floor == null && from.movedOn(page.url, page.canGoBack())) return pageBack()
        if (!over && floor != null && index != floor) {
            // above the floor are the page's own entries. By position, not goBack(): the WebView's
            // may skip an entry the page added before the person touched it
            if (index > floor) {
                page.move(-1)
                return true
            }
            opened = null // the page went under the floor by itself
            return pageBack()
        }
        return toChat(over, index)
    }

    private fun pageBack(): Boolean {
        if (!page.canGoBack()) return false
        page.goBack()
        return true
    }

    /**
     * Back at the arrival of a tap or link, or while it is still loading or failed: to the chat,
     * which becomes the floor. False on the chat: what was on the screen before the arrival is not
     * walked, so Back leaves the app.
     */
    private fun toChat(over: Boolean, index: Int): Boolean {
        val chat = (index downTo 0).firstOrNull {
            SalaLogic.isChatPage(page.historyUrl(it), testOrigin)
        }
        if (!over && chat == index) return false
        log("back: to the chat")
        opened = chat?.let { at -> page.historyUrl(at)?.let { OpenedPage.shownAt(it, at) } }
        target.drop()
        lowerCover()
        hideFailed()
        page.stop()
        later.cancel(startTimeout) // the load given up here is not a start that failed
        firstPageFinished = true
        when (chat) {
            null -> {
                openStart(SalaLogic.chatPage(testOrigin))
                clearHistoryOnChat = true
            }

            index -> {}

            // the load is given up, the chat under the screen is still the page
            else -> page.move(chat - index)
        }
        return true
    }

    // ---- the failed-start screen: a failed or endless first page must not be a blank dark page

    /** Loads the page of a start and starts the clock for it. */
    fun openStart(url: String) {
        clearHistoryOnChat = false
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
    fun redirected(url: String) = cover.redirected(url)

    /** A link inside the app: Back returns to the page it was on. */
    fun openLinked(url: String) {
        target.keep(url)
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
        if (clearHistoryOnChat && SalaLogic.isChatPage(url, testOrigin)) {
            clearHistoryOnChat = false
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
    }

    private companion object {
        const val MILLIS = 1000
    }
}

package ai.salamander.app.screen

import ai.salamander.app.signin.BrowserSignIn
import ai.salamander.app.signin.NativeSignIn
import ai.salamander.app.signin.SignInCalls
import ai.salamander.app.signin.SignInController
import ai.salamander.app.signin.SignInDevice

internal class FakeScreens : Screens {
    override var coverShown = false
    override var failedShown = false
    override var signedOutShown = false
    override var signInButtonShown = false
    override var linkNoteShown = false
}

/**
 * [untouched]: the page added an entry over this one with no tap on it, so the view skips it.
 * [frameOf]: only a frame of the page went on from that entry, the page itself is the same.
 */
internal class FakeEntry(
    var url: String,
    val document: Int,
    var untouched: Boolean = false,
    private val frameOf: FakeEntry? = null,
) {
    val main: FakeEntry get() = frameOf?.main ?: this
}

/**
 * A page view with a history that answers a step as Chromium does (docs/sala-screen.md, "Back"):
 * the view's own step passes over untouched entries, a script's goes only to an entry of its own
 * document and is dropped while a load or a step to another one is under way. The index shows a
 * step at once. The page makes it, and answers what it was asked, one after the other in [answer].
 */
internal class FakePage : PageView {
    /** What the page does at a step within its document: draw it, hang, or hang just after. */
    enum class Popstate { DRAWS, HANGS, HANGS_AFTER }

    val entries = ArrayList<FakeEntry>()
    val loads = ArrayList<String>()
    val calls = ArrayList<String>()
    var shown = -1 // the entry the page is at
        set(value) {
            field = value
            drawn = entries.getOrNull(value)
        }
    var drawn: FakeEntry? = null // what the person sees
        private set
    var under: Int? = null // the entry a step is on its way to
    var loading: String? = null // the page a load is on its way to
    var slow = false // a step to another document, a frame's too, stays under way: a slow network
    var scripts = true // false on a page served with `sandbox`
    var hangs = false // the page answers nothing and makes no step
    var popstate = Popstate.DRAWS
    private val asks = ArrayList<() -> Unit>()

    override val url: String? get() = loading ?: entries.getOrNull(shown)?.url
    override val historyIndex: Int get() = under ?: shown
    override val skipsEntries: Boolean
        get() = (0 until historyIndex).any { entries[it].untouched }

    override fun historyUrl(index: Int): String? = entries.getOrNull(index)?.url
    override fun load(url: String) {
        loads.add(url)
        under = null
        loading = url
    }

    /** Another document is on the screen: a load, or a link followed. */
    fun arrive(url: String) {
        asks.clear() // gone with the page before
        add(url, (entries.maxOfOrNull { it.document } ?: 0) + 1)
        loading = null
        under = null
    }

    /** The entry a step to another document is on its way to. */
    val leaving: Int? get() = under?.takeIf { entries[it].document != entries[shown].document }

    /** The page on the screen adds an entry, after a tap on it or [untouched]. */
    fun push(url: String, untouched: Boolean = false) {
        val document = entries[shown].document
        entries.filter { it.document == document }.forEach { it.untouched = untouched }
        add(url, document)
    }

    /** A frame of the page went to another document of its own, after a tap in it. */
    fun pushFrame() {
        val here = entries[shown]
        add(here.url, here.document, here)
    }

    fun replace(url: String) {
        entries[shown].url = url
    }

    private fun add(url: String, document: Int, frameOf: FakeEntry? = null) {
        while (entries.size > shown + 1) entries.removeAt(entries.size - 1)
        entries.add(FakeEntry(url, document, frameOf = frameOf))
        shown++
    }

    override fun stop() {
        calls.add("stop")
        under = null
        loading = null
    }

    override fun move(steps: Int) {
        calls.add("move $steps")
        var to = historyIndex
        repeat(-steps) {
            to = (to - 1 downTo 0).firstOrNull { !entries[it].untouched } ?: return
        }
        loading = null
        under = to
    }

    /** The step under way is made. True when it was to another document, now on the screen. */
    fun land(): Boolean {
        val from = entries.getOrNull(shown)
        val to = under?.let { entries[it] }
        val another = to?.document != from?.document
        val frame = to?.main === from?.main
        val loads = another || frame
        val waits = slow && loads
        if (to == null || hangs || waits) return false
        shown = historyIndex
        under = null
        if (another) asks.clear()
        if (!loads && popstate != Popstate.DRAWS) {
            drawn = from
            if (popstate == Popstate.HANGS) hangs = true else asks.add { hangs = true }
        }
        return another
    }

    /** The load or step ends with no page: at a sign-in, which is not opened here, for one. */
    fun refuse() {
        loading = null
        under = null
    }

    /** The load or step ends in an error page, a document of its own. */
    fun fail() {
        loading?.let { return arrive(it) }
        val url = historyUrl(historyIndex).orEmpty()
        asks.clear()
        entries[historyIndex] = FakeEntry(url, entries.maxOf { it.document } + 1)
        shown = historyIndex
        under = null
    }

    /** True when its script may step back from [at]: its own list leaves out a frame's entries. */
    fun scriptSteps(at: Int): Boolean {
        val before = entries.take(at).lastOrNull { it.main !== entries[at].main }
        val idle = loading == null && under == null
        return scripts && idle && before?.document == entries[at].document
    }

    override fun askStepBack(answered: () -> Unit) {
        asks.add {
            if (scriptSteps(shown)) under = shown - 1
            answered()
        }
    }

    override fun ping(answered: () -> Unit) {
        asks.add(answered)
    }

    /** The page's turn: a step within it first, which was on its way before what is asked next. */
    fun answer() {
        do {
            if (leaving == null) land()
            val next = if (hangs) null else asks.removeFirstOrNull()
            next?.invoke()
        } while (next != null)
    }

    override fun replaceLocation(page: String) {
        calls.add("replace $page")
    }

    override fun clearHistory() {
        calls.add("clearHistory")
        entries.retainAll(listOf(entries[shown]))
        shown = 0
    }
}

/** Timers that run only when the test says so. */
internal class FakeLater : Later {
    val waiting = ArrayList<Pair<Long, Runnable>>()
    override fun post(delayMillis: Long, task: Runnable) {
        waiting.add(delayMillis to task)
    }

    override fun cancel(task: Runnable) {
        waiting.removeAll { it.second === task }
    }

    fun fire(delayMillis: Long) {
        val due = waiting.filter { it.first == delayMillis }
        waiting.removeAll(due.toSet())
        due.forEach { it.second.run() }
    }
}

internal class MapStore : BrowserSignIn.KeyValue {
    val map = HashMap<String, String>()
    override fun read(key: String) = map[key]
    override fun write(values: Map<String, String>?) {
        map.clear()
        if (values != null) map.putAll(values)
    }
}

internal class FakeDevice : SignInDevice {
    override var clientId = "client"
    override var alive = true
    var session: String? = null
    val tasks = ArrayList<() -> Unit>()
    val calls = ArrayList<String>()
    var token: ((String) -> Unit)? = null
    var failed: ((NativeSignIn.Failure) -> Unit)? = null
    var forgotten: ((String?) -> Unit)? = null
    var browserError: Exception? = null

    override fun cookie() = session
    override fun keepCookies(cookies: List<NativeSignIn.SessionCookie>) {
        session = "${NativeSignIn.COOKIE_NAME}=1"
    }

    override fun clearCookies(then: () -> Unit) {
        session = null
        calls.add("clearCookies")
        then()
    }

    override fun background(task: () -> Unit): Boolean {
        tasks.add(task)
        return true
    }

    override fun onMain(task: () -> Unit) = task()

    override fun chooseGoogle(
        nonce: String,
        token: (String) -> Unit,
        failed: (NativeSignIn.Failure) -> Unit,
    ) {
        calls.add("chooseGoogle $nonce")
        this.token = token
        this.failed = failed
    }

    override fun openBrowser(start: String, why: String) {
        browserError?.let { throw it }
        calls.add("openBrowser")
    }

    override fun forgetGoogleChoice(done: (String?) -> Unit) {
        calls.add("forgetGoogleChoice")
        forgotten = done
    }

    override fun endPush(cookie: String?) {
        calls.add("endPush $cookie")
    }

    fun work() {
        while (tasks.isNotEmpty()) tasks.removeAt(0)()
    }
}

/** The router and the sign-in wired as the activity wires them, over fakes. */
internal class Rig {
    val screens = FakeScreens()
    val page = FakePage()
    val later = FakeLater()
    val device = FakeDevice()
    val signInStore = MapStore()
    val signedOutStore = MapStore()
    val log = ArrayList<String>()
    val reports = ArrayList<String>()
    var left = 0 // how often Back left the app
    var now = 1_000_000L
    var status = ""
    var nonce: NativeSignIn.Reply = NativeSignIn.Reply.Nonce("n-1")
    var session: NativeSignIn.Reply = NativeSignIn.Reply.Session(emptyList())

    var signIn: SignInController
        private set
    val router: StartRouter = StartRouter(
        page,
        screens,
        later,
        { log.add(it) },
        { kind, code, _ -> reports.add("$kind $code") },
        alive = { device.alive },
        signIn = { signIn },
    )

    init {
        signIn = SignInController(
            device, screens, router, later, { log.add(it) }, { status = it },
            signInStore, signedOutStore,
            SignInCalls({ nonce }, { _, _ -> session }, { _, _ -> session }),
            { now },
        )
    }

    /** Back, the page's turn, and [then] for what leads to another page. False: the app is left. */
    fun press(then: () -> Unit = { if (page.land()) arrived() }): Boolean {
        val before = left
        router.back { left++ }
        page.answer()
        then()
        return left == before
    }

    /** What Back asked for came to a sign-in: what PageRules hears of a load that is refused. */
    fun refused() {
        page.refuse()
        router.finished("https://${Hosts.GOOGLE_SIGN_IN_HOST}/signin")
    }

    /** Another load on the page took the place of what Back asked for: the view tells its end. */
    fun brokenOff() {
        val url = page.loading ?: page.historyUrl(page.historyIndex)
        page.refuse()
        router.finished(url)
    }

    /** What Back asked for failed, a network error or [status], and its error page is shown. */
    fun failed(status: Int? = null) {
        val url = page.loading ?: page.historyUrl(page.historyIndex).orEmpty()
        router.loadStarted()
        router.loadFailed()
        router.showIfFailed(url, status)
        page.fail()
        router.committed(url, page.historyIndex)
        router.finished(url)
    }

    /** Another document is on the screen, as PageRules tells the router. */
    fun arrived() {
        router.loadStarted()
        router.committed(page.url, page.historyIndex)
        router.finished(page.url)
    }

    fun signedIn() {
        device.session = "${NativeSignIn.COOKIE_NAME}=1"
    }
}

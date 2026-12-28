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

/** A page view with a history: a load adds an entry, as a WebView does once it commits. */
internal class FakePage : PageView {
    val history = ArrayList<String>()
    val loads = ArrayList<String>()
    val calls = ArrayList<String>()
    override var historyIndex = -1
    override val url: String? get() = history.getOrNull(historyIndex)
    override fun historyUrl(index: Int): String? = history.getOrNull(index)
    override fun canGoBack() = historyIndex > 0
    override fun load(url: String) {
        loads.add(url)
    }

    fun arrive(url: String) {
        while (history.size > historyIndex + 1) history.removeAt(history.size - 1)
        history.add(url)
        historyIndex++
    }

    override fun stop() {
        calls.add("stop")
    }

    override fun goBack() {
        historyIndex--
        calls.add("goBack")
    }

    override fun move(steps: Int) {
        historyIndex += steps
        calls.add("move $steps")
    }

    override fun replaceLocation(page: String) {
        calls.add("replace $page")
    }

    override fun clearHistory() {
        calls.add("clearHistory")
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

    fun signedIn() {
        device.session = "${NativeSignIn.COOKIE_NAME}=1"
    }
}

package ai.salamander.app.signin

import ai.salamander.app.core.Logs
import ai.salamander.app.screen.Later
import ai.salamander.app.screen.SalaLogic
import ai.salamander.app.screen.Screens
import ai.salamander.app.screen.StartRouter
import java.util.concurrent.atomic.AtomicBoolean

/** The phone's half of the sign-ins. [AndroidSignInDevice] is the real one. */
interface SignInDevice {
    val clientId: String

    /** False once the screen is finishing or destroyed. */
    val alive: Boolean
    fun cookie(): String?
    fun keepCookies(cookies: List<NativeSignIn.SessionCookie>)
    fun clearCookies(then: () -> Unit)

    /** False when the worker is closed. */
    fun background(task: () -> Unit): Boolean
    fun onMain(task: () -> Unit)

    /** Google's account chooser: exactly one of the two is called. */
    fun chooseGoogle(
        nonce: String,
        token: (String) -> Unit,
        failed: (NativeSignIn.Failure) -> Unit,
    )

    /** Opens the browser sign-in; throws when no browser opens. */
    fun openBrowser(start: String, why: String)

    /** [done] gets the error's type, or null when the choice was cleared. */
    fun forgetGoogleChoice(done: (String?) -> Unit)

    /** Tells the server to drop this phone's push address while [cookie] still works. */
    fun endPush(cookie: String?)
}

/** The sign-in's HTTP calls (run off the main thread). */
class SignInCalls(
    val nonce: () -> NativeSignIn.Reply = { NativeSignIn.fetchNonce() },
    val exchange: (String, String) -> NativeSignIn.Reply =
        { token, nonce -> NativeSignIn.exchange(token, nonce) },
    val pickup: (String, String) -> NativeSignIn.Reply =
        { code, verifier -> BrowserSignIn.pickup(code, verifier) },
)

/**
 * The native sign-in (nonce, Google account chooser, ID token, session cookie), its browser
 * fallback, "switch account" and logout. All of it runs on the main thread except the HTTP calls.
 */
class SignInController(
    private val device: SignInDevice,
    private val screens: Screens,
    private val router: StartRouter,
    private val later: Later,
    private val log: (String) -> Unit,
    private val status: (String) -> Unit,
    private val signInStore: BrowserSignIn.KeyValue,
    private val signedOutStore: BrowserSignIn.KeyValue,
    private val calls: SignInCalls = SignInCalls(),
    private val now: () -> Long = System::currentTimeMillis,
) {
    var state: SignInState = SignInState.Idle
        private set
    private var lastSignInOkAt: Long? = null

    // the browser sign-in in flight: stored, so a redirect after the process was killed picks up
    private var pending: BrowserSignIn.Pending?
        // an expired one stays until onRedirect ends it (or a new start replaces it)
        get() = BrowserSignIn.load(signInStore)
        set(value) {
            if (value == null) {
                BrowserSignIn.clear(signInStore)
            } else {
                BrowserSignIn.save(signInStore, value)
            }
        }

    private val running get() = state != SignInState.Idle
    private val browserOpen get() = BrowserSignIn.isOpen(pending, now())

    private fun move(event: SignInState.Event) {
        state = state.next(event)
    }

    fun signedOut(): Boolean = SalaLogic.isSignedOut(signedOutStore)

    fun hasSession(): Boolean = !NativeSignIn.needsSignIn(device.cookie())

    fun busy(): Boolean = running || browserOpen

    /** The button never shows with a session or while a sign-in runs; an open browser keeps it. */
    fun hideButtonIfNotAllowed() {
        if (!SalaLogic.signInButtonAllowed(hasSession(), running)) {
            screens.signInButtonShown = false
        }
    }

    fun start(deliberate: Boolean) {
        router.lowerCover() // whatever comes of it (chooser, button, message) must be seen
        if (running || !device.alive) return
        when (SalaLogic.signInGate(deliberate, signedOut(), browserOpen)) {
            SalaLogic.SignInGate.SIGNED_OUT -> return showSignedOut()

            SalaLogic.SignInGate.WAIT_WITH_BUTTON -> {
                status("signing in in the browser")
                screens.signInButtonShown = true
                return
            }

            SalaLogic.SignInGate.START -> {}
        }
        if (device.clientId.isEmpty()) {
            status(NativeSignIn.NOT_SET_UP)
            log(NativeSignIn.NOT_SET_UP)
            screens.signInButtonShown = true
            return
        }
        move(SignInState.Event.STARTED)
        screens.signInButtonShown = false
        screens.linkNoteShown = false
        status("signing in")
        log(NativeSignIn.Log.nonceRequested() + if (deliberate) " (on request)" else "")
        call({ calls.nonce() }, ::onNonce)
    }

    private fun call(request: () -> NativeSignIn.Reply, then: (NativeSignIn.Reply) -> Unit) {
        val sent = device.background {
            val reply = request()
            device.onMain { then(reply) }
        }
        if (!sent) move(SignInState.Event.ENDED)
    }

    private fun onNonce(reply: NativeSignIn.Reply) {
        if (!device.alive) return
        if (reply is NativeSignIn.Reply.Failed) {
            if (!BrowserSignIn.fallsBackToBrowser(reply)) return failed(reply.failure)
            return startBrowser(reply.failure.message)
        }
        if (BrowserSignIn.fallsBackToBrowser(reply)) {
            return startBrowser((reply as NativeSignIn.Reply.Failed).failure.message)
        }
        val nonce = (reply as NativeSignIn.Reply.Nonce).value
        log(NativeSignIn.Log.chooserOpened())
        device.chooseGoogle(
            nonce,
            token = { idToken ->
                log(NativeSignIn.Log.tokenReceived())
                call({ calls.exchange(idToken, nonce) }, ::onSession)
            },
            failed = ::failed,
        )
    }

    private fun onSession(reply: NativeSignIn.Reply) {
        if (!device.alive) return
        if (reply !is NativeSignIn.Reply.Session) {
            return failed((reply as NativeSignIn.Reply.Failed).failure)
        }
        device.keepCookies(reply.cookies)
        SalaLogic.setSignedOut(signedOutStore, false) // the only way out of the signed-out state
        screens.signedOutShown = false
        move(SignInState.Event.ENDED)
        lastSignInOkAt = now()
        status("signed in")
        log(NativeSignIn.Log.cookiesSet(reply.cookies))
        router.openStartPage()
    }

    // ---- browser sign-in, the fallback of the native one (e.g. off the tailnet)

    private fun startBrowser(why: String) {
        val next = BrowserSignIn.newPending(now())
        pending = next
        move(SignInState.Event.ENDED)
        try {
            device.openBrowser(BrowserSignIn.startUrl(next), why)
            status("signing in in the browser")
            // starts it again if the tab was closed (the signed-out screen has its own button)
            if (!signedOut()) screens.signInButtonShown = true
        } catch (e: Exception) {
            pending = null
            failed(BrowserSignIn.openFailure(e))
        }
    }

    fun onRedirect(url: String?) = onStep(BrowserSignIn.onRedirect(url, pending, now()))

    fun onAuthResult(resultCode: Int, url: String?) =
        onStep(BrowserSignIn.onAuthResult(resultCode, url, pending, now()))

    private fun onStep(step: BrowserSignIn.Step) {
        when (step) {
            is BrowserSignIn.Step.Ignore -> {
                log(BrowserSignIn.Log.redirectIgnored(step.why))
                val shows =
                    SalaLogic.ignoredRedirectShowsSignIn(hasSession(), running, browserOpen)
                if (!signedOut() && shows) screens.signInButtonShown = true
                // a cold start by a stray redirect still shows the page
                if (hasSession() && router.pageShown() == null) router.openStartPage()
            }

            is BrowserSignIn.Step.End -> {
                pending = null
                failed(step.failure)
            }

            is BrowserSignIn.Step.Pickup -> {
                pending = null
                move(SignInState.Event.STARTED)
                screens.signInButtonShown = false
                screens.linkNoteShown = false
                status("signing in")
                log(BrowserSignIn.Log.pickupSent())
                call({ calls.pickup(step.code, step.verifier) }, ::onSession)
            }
        }
    }

    private fun failed(failure: NativeSignIn.Failure) {
        move(SignInState.Event.ENDED)
        log(NativeSignIn.Log.failed(failure))
        status(if (failure.quiet) "not signed in" else failure.message)
        // the status line is in the probe panel, which starts closed
        screens.linkNoteShown = failure.message == BrowserSignIn.LINK_NOT_VERIFIED
        // the signed-out screen's own button is the way to try again
        if (signedOut()) return showSignedOut()
        screens.signInButtonShown = true
    }

    // ---- logout, the signed-out screen, switch account

    /**
     * The page's log out (its request to /app-signin/signout): the app ends its own sala session
     * too. It clears the WebView's cookies and keeps the signed-out flag. It does not touch the
     * phone's browser, Credential Manager's account choice, or the server.
     */
    fun logout() {
        if (!device.alive) return
        log("logout: clearing the app's sala session")
        SalaLogic.setSignedOut(signedOutStore, true)
        pending = null // a browser sign-in left open must not come back as a session
        router.dropTarget() // nor may a page asked for before the log out
        lastSignInOkAt = null
        screens.linkNoteShown = false
        // push stops first: the server is told while the cookie is still valid
        device.endPush(device.cookie())
        device.clearCookies {}
        showSignedOut()
    }

    /** The app's own signed-out screen: nothing signs in until its button is tapped. */
    fun showSignedOut() {
        screens.signInButtonShown = false
        router.lowerCover()
        router.hideFailed() // the signed-out screen replaces it, never the other way round
        screens.signedOutShown = true
        status("signed out")
    }

    /** Forgets the Google account and this app's sala session, then signs in again. */
    fun switchAccount() {
        if (running) return
        move(SignInState.Event.SWITCH_ASKED)
        log("switch account: clearing the app's sala session")
        val done = AtomicBoolean(false)
        val proceed = Runnable {
            if (!done.compareAndSet(false, true)) return@Runnable
            move(SignInState.Event.SWITCH_DONE)
            if (!device.alive) return@Runnable
            lastSignInOkAt = null
            start(deliberate = true)
        }
        // either step may fail or never call back: the fallback and the steps share one flag
        later.post(SWITCH_TIMEOUT_MS) {
            if (!done.get()) log("switch account: a step did not answer, continuing")
            proceed.run()
        }
        device.clearCookies {
            device.forgetGoogleChoice { errorType ->
                if (errorType != null) {
                    log("switch account: clearing Google's choice failed ($errorType)")
                }
                proceed.run()
            }
        }
    }

    /** The WebView was sent to a web sign-in page (an expired session). */
    fun onSignInPage(url: String) {
        log("sign-in page blocked: ${Logs.redact(url)}")
        router.lowerCover()
        if (SalaLogic.onSignInRequired(signedOut()) == SalaLogic.Start.SHOW_SIGNED_OUT) {
            return showSignedOut()
        }
        when (NativeSignIn.decideOnSignInPage(busy(), lastSignInOkAt, now())) {
            NativeSignIn.NavDecision.START -> start(deliberate = false)

            NativeSignIn.NavDecision.ALREADY_RUNNING -> {}

            NativeSignIn.NavDecision.DID_NOT_TAKE -> {
                log(NativeSignIn.Log.notTaken())
                status("the server did not accept the session")
                screens.signInButtonShown = true
            }
        }
    }

    private companion object {
        const val SWITCH_TIMEOUT_MS = 3000L
    }
}

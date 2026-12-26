package ai.salamander.app.screen

import ai.salamander.app.core.Logs
import ai.salamander.app.signin.SignInController

/** The answer the app gives to a request of the page itself. */
class Served(val code: Int, val reason: String, val mime: String, val bytes: ByteArray)

/** What the screen does with the page's navigations, loads and requests (SalaWebClient). */
class PageRules(
    private val router: StartRouter,
    private val probe: ProbeLog,
    private val signIn: SignInController,
    private val reporter: ErrorReporter,
    private val paste: ImagePaste,
    private val openOutside: (String) -> Unit,
    private val onMain: (() -> Unit) -> Unit,
) {
    /** True when the WebView must not load [url] itself. */
    fun overrides(url: String, mainFrame: Boolean, redirect: Boolean): Boolean {
        if (SalaLogic.isSignInNavigation(url)) {
            // never loaded in the WebView and never handed to another app
            signIn.onSignInPage(url)
            return true
        }
        if (mainFrame && redirect) router.redirected(url)
        // a board item or canvas on the browser address opens on the app's, where the session is
        val linked = if (mainFrame) SalaLogic.chatLinkPage(url) else null
        if (linked != null) {
            router.openLinked(linked)
            return true
        }
        val testOrigin = router.testOrigin // the debug build's test server redirects too
        if (SalaLogic.staysInApp(url) || testOrigin?.let { url.startsWith("$it/") } == true) {
            return false
        }
        if (redirect) router.lowerCover() // the load ends here, the address goes outside
        try {
            openOutside(url)
            probe.event("opened outside: ${Logs.redact(url)}")
        } catch (e: Exception) {
            // the exception text of a failed VIEW intent carries the full address: class only
            val why = e.javaClass.simpleName
            probe.event("could not open outside: ${Logs.redact(url)} ($why)")
        }
        return true
    }

    /** False when the load must stop: a redirect to sign-in that [overrides] did not see. */
    fun started(url: String?): Boolean {
        router.pageAddress(url)
        if (SalaLogic.isSignInNavigation(url)) return false
        probe.status = ProbeLog.NO_STATUS
        router.loadStarted()
        probe.render()
        return true
    }

    fun committed(url: String?, historyIndex: Int) = router.committed(url, historyIndex)

    fun finished(url: String?, title: String?) {
        router.pageAddress(url)
        probe.address = url ?: ""
        probe.title = title ?: ""
        probe.checkSignIn()
        router.finished(url)
        // a page that loaded without a sign-in redirect
        if (probe.signIn == "no") signIn.hideButtonIfNotAllowed()
        probe.event("loaded ${Logs.redact(probe.address)}")
    }

    fun titled(title: String?) {
        probe.title = title ?: ""
        probe.checkSignIn()
        probe.render()
    }

    fun httpError(url: String, status: Int, reason: String?) {
        router.loadFailed()
        probe.status = "$status ${reason ?: ""}".trim()
        probe.event("http error on the main frame: ${probe.status}")
        reporter.report(AppErrorReport.HTTP_ERROR, status, url)
        router.showIfFailed(url, status)
    }

    fun loadError(url: String, code: Int, description: CharSequence?) {
        router.loadFailed()
        probe.status = "load failed: $description ($code)"
        probe.event(probe.status)
        reporter.report(AppErrorReport.LOAD_ERROR, code, url)
        router.showIfFailed(url, null)
    }

    /** Null lets the request go to the server. [report] is the address's `m` parameter. */
    fun intercept(url: String, path: String?, report: () -> String?): Served? {
        if (!SalaLogic.isSalaOrigin(url)) return null
        if (path == null) return null
        // the logout request itself goes on to the server
        if (SalaLogic.isLogoutRequest(url)) onMain { signIn.logout() }
        if (path.startsWith(IMAGE_PATH)) {
            val image = path.removePrefix(IMAGE_PATH).toIntOrNull()?.let { paste.take(it) }
                ?: return Served(NOT_FOUND, "Not Found", "text/plain", ByteArray(0))
            return Served(OK, "OK", image.first, image.second)
        }
        if (path == "/__sala_report") {
            val message = report() ?: ""
            onMain { paste.reported(message) }
            return Served(OK, "OK", "text/plain", ByteArray(0))
        }
        return null
    }

    private companion object {
        const val IMAGE_PATH = "/__sala_image/"
        const val OK = 200
        const val NOT_FOUND = 404
    }
}

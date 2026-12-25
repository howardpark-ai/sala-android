package hp.ops.calltest.sala

import hp.ops.calltest.BuildConfig
import java.io.InputStream
import java.net.URI
import java.net.URISyntaxException

/** The pure rules of the sala web screen (no Android classes, so the JVM tests run them). */
object SalaLogic {
    /**
     * The app-only board address (one address, one sign-in): no Cloudflare Access in front. The app signs in, updates, uploads and
     * unsubscribes here, so its sala cookie lives on this host; the board answers a visit with that cookie by its own session, so the Board tab needs no
     * Google sign-in of its own.
     */
    const val APP_HOST = "board-app.${BuildConfig.DOMAIN}"
    const val HOME_URL = "https://$APP_HOST"

    /**
     * The page the app opens first (after a launch, after a sign-in, with no tapped notification): sala's chat. The host's root ([HOME_URL]) is the
     * board's own home page, which has no sala shell and no tab bar; the board answers /chat with a 302 to /sessions/chat. [HOME_URL] stays the
     * address for cookies, sign-in, update, upload and unsubscribe calls and origin checks.
     */
    const val START_URL = "$HOME_URL/chat"

    /** True for a page the app opens itself: on a sala origin, or on [testOrigin], the debug build's test server (TestPage), null in the release build. */
    fun isAppPage(url: String?, testOrigin: String?): Boolean = isSalaOrigin(url) || (testOrigin != null && url != null && url.startsWith("$testOrigin/"))

    /** The chat: [START_URL], or the test server's chat in the debug build's test. */
    fun chatPage(testOrigin: String?): String = testOrigin?.let { "$it/chat" } ?: START_URL

    /**
     * True when [url] is the page [page]: the same address (a fragment aside), or two of the board's addresses for one item or canvas ([boardPage]), such
     * as `/<board>/items/<n>` and `/?item=<board>/<n>`, or a canvas as the server answers it, with `?at=board`.
     */
    fun samePage(url: String?, page: String?): Boolean {
        val at = url?.substringBefore('#') ?: return false
        val wanted = page?.substringBefore('#') ?: return false // a chat notice names its message in the fragment
        return at == wanted || boardPage(at)?.let { it == boardPage(wanted) } == true
    }

    /**
     * True when loading [page] over [current] only moves to another fragment of the same document. The WebView then commits no page, so there is nothing
     * for the loading screen to wait for.
     */
    fun sameDocument(current: String?, page: String): Boolean = '#' in page && current?.substringBefore('#') == page.substringBefore('#')

    /** True when [url] is sala's chat: `/chat`, or `/sessions/chat` where the server sends it, on an app page. */
    fun isChatPage(url: String?, testOrigin: String? = null): Boolean {
        if (!isAppPage(url, testOrigin)) return false
        val path = try { URI(url ?: return false).path } catch (_: Exception) { return false }
        return path == "/chat" || path == "/sessions/chat" || path?.startsWith("/sessions/chat/") == true
    }

    /** The page a start opens: the tapped notification's page when it is on one of the app's own hosts, else the chat (a stale or foreign address falls back). */
    fun startPage(openAt: String?, testOrigin: String? = null): String = openAt?.takeIf { isAppPage(it, testOrigin) } ?: chatPage(testOrigin)

    /**
     * The page a tapped notification's intent asks for (its [hp.ops.calltest.sala.SalaActivity.EXTRA_OPEN] extra), null when it asks for none. The activity is exported (it is the
     * launcher), so only an address on a sala origin counts. Cold (onCreate) and warm (onNewIntent) taps both read the extra here.
     */
    fun tappedPage(extra: String?, testOrigin: String? = null): String? = extra?.let { boardPage(it) ?: it }?.takeIf { isAppPage(it, testOrigin) }

    // ---- links to a board item or canvas

    /** The boards whose addresses the app takes from a link; the manifest's https filter lists the same three. */
    private const val BOARDS = BuildConfig.BOARDS
    private const val ITEM = "[a-z]?[1-9][0-9]{0,8}|board-tmp-[a-z0-9](?:[a-z0-9-]*[a-z0-9])?-[1-9][0-9]{0,8}"
    private const val CANVAS = "[1-9][0-9]{0,9}"
    private const val VERSION = "[0-9]{8}T[0-9]{6}\\.[0-9]{6}Z"
    private val ITEM_PATH = Regex("/($BOARDS)/items/($ITEM)(?:/brief)?/?")
    private val CANVAS_PATH = Regex("/($BOARDS)/canvas/($CANVAS)(?:/versions/($VERSION))?/?")
    private val ITEM_VALUE = Regex("($BOARDS)(?:/|%2[Ff])($ITEM)")
    private val BOARD_VALUE = Regex(BOARDS)
    private val CANVAS_VALUE = Regex(CANVAS)
    private val VERSION_VALUE = Regex(VERSION)
    private val UNDER_PATH = Regex("/((?:$BOARDS)/(?:items|canvas)/[^/]+)(?:/.*)?")

    /** [url] read as an https address of the board, on its browser host or its app host, with no user and no other port. */
    private fun boardAddress(url: String?): URI? {
        val uri = try { URI(url ?: return null) } catch (_: URISyntaxException) { return null }
        val host = uri.host?.lowercase()
        val ours = uri.scheme.equals("https", ignoreCase = true) && (host == BOARD_HOST || host == APP_HOST) && uri.rawUserInfo == null
        return uri.takeIf { ours && (it.port == -1 || it.port == 443) }
    }

    /**
     * The app's page for a board item or canvas address, null for anything else. Both link forms are taken (`/<board>/items/<n>` and
     * `/?item=<board>/<n>`, and the two for a canvas), a trailing slash and further query parameters included; the result is always the `/?` form
     * on [APP_HOST], built from the matched parts only.
     */
    fun boardPage(url: String?): String? {
        val uri = boardAddress(url) ?: return null
        val path = uri.rawPath
        if (path == "/") return queryPage(uri.rawQuery)
        ITEM_PATH.matchEntire(path)?.destructured?.let { (board, id) -> return itemAddress(board, id) }
        return CANVAS_PATH.matchEntire(path)?.destructured?.let { (board, number, version) -> canvasAddress(board, number, version) }
    }

    /** The page a `/?` query names: its item, else its canvas on one board. Of a repeated parameter the first counts; others are dropped. */
    private fun queryPage(query: String?): String? {
        val params = query?.split('&') ?: return null
        fun value(name: String) = params.firstOrNull { it.startsWith("$name=") }?.substring(name.length + 1)
        value("item")?.let { item -> return ITEM_VALUE.matchEntire(item)?.destructured?.let { (board, id) -> itemAddress(board, id) } }
        val board = value("board")?.takeIf(BOARD_VALUE::matches) ?: return null
        val number = value("canvas")?.takeIf(CANVAS_VALUE::matches) ?: return null
        val version = value("v") ?: return canvasAddress(board, number, "")
        return if (VERSION_VALUE.matches(version)) canvasAddress(board, number, version) else null
    }

    private fun itemAddress(board: String, id: String) = "$HOME_URL/?item=$board/$id"

    private fun canvasAddress(board: String, number: String, version: String) =
        "$HOME_URL/?board=$board&canvas=$number" + if (version.isEmpty()) "" else "&v=$version"

    private fun onBoardHost(url: String?) = boardAddress(url)?.host.equals(BOARD_HOST, ignoreCase = true)

    /** A link tapped inside the app: only one to the board's browser host, where the app has no session, is opened on the app's address instead. */
    fun chatLinkPage(url: String?): String? = if (onBoardHost(url)) boardPage(url) ?: shellPage(url) else null

    /** The Shell's full-size page (`/sessions/terminal?arg=<session>`, a board step's link) on [APP_HOST]; the server decides who may see it. */
    private fun shellPage(url: String?): String? {
        val uri = boardAddress(url) ?: return null
        if (uri.rawPath != "/sessions/terminal") return null
        return HOME_URL + uri.rawPath + uri.rawQuery?.let { "?$it" }.orEmpty()
    }

    /**
     * A link tapped outside the app. The manifest also hands over what is under an item or canvas path and every query on `/`, so an address of the
     * board's host that [boardPage] does not take still opens something: the item or canvas it is under, else the board's home.
     */
    fun outsidePage(url: String?): String? {
        boardPage(url)?.let { return it }
        if (!onBoardHost(url)) return null
        val under = UNDER_PATH.matchEntire(boardAddress(url)?.rawPath.orEmpty())
        return under?.let { boardPage("https://$BOARD_HOST/${it.groupValues[1]}") } ?: "$HOME_URL/"
    }

    enum class SignInGate { SIGNED_OUT, WAIT_WITH_BUTTON, START }

    /**
     * What a wish to sign in does. Signed out, only the person's tap signs in. While a browser sign-in is open its redirect may still come, so
     * nothing else starts by itself, but the button shows: after the app was stopped in the browser there is nothing else on the screen.
     */
    fun signInGate(deliberate: Boolean, signedOut: Boolean, browserOpen: Boolean): SignInGate = when {
        deliberate -> SignInGate.START
        onSignInRequired(signedOut) == Start.SHOW_SIGNED_OUT -> SignInGate.SIGNED_OUT
        browserOpen -> SignInGate.WAIT_WITH_BUTTON
        else -> SignInGate.START
    }

    private val BOARD_NAME = Regex("[A-Za-z][A-Za-z0-9_-]{0,39}")
    private val ITEM_ID = Regex("[a-z]?[1-9][0-9]{0,8}")

    /**
     * A board item's page in the app: the board address's home page with the item open, `<app board address>/?item=<board>/<id>` (the form the board links an item by), so the item
     * opens in the signed-in session whatever host the board's own link names. Null when [board] or [item] is not a well formed name or id (no item to open).
     */
    fun itemPage(board: String?, item: String?): String? =
        if (board != null && item != null && BOARD_NAME.matches(board) && ITEM_ID.matches(item)) "$HOME_URL/?item=${board.lowercase()}/$item" else null

    /** True when a start must load a page: a fresh screen always, a restored one only when its saved state held no page. */
    fun needsFirstLoad(fresh: Boolean, restoredUrl: String?): Boolean = fresh || restoredUrl.isNullOrEmpty()

    /** How long the first page of a start may take before the failed-start screen shows. */
    const val START_TIMEOUT_MS = 20_000L

    /** How long the loading screen of a tap stays at most; then what is under it shows while the load goes on. */
    const val COVER_TIMEOUT_MS = 6_000L

    /** An HTTP status from this one up on the main frame is a failed load; a 4xx (a 404 included) is a page the server chose to answer, and it is shown. */
    const val SERVER_ERROR_FROM = 500

    /** Sala's own app-only address. Its pages stay in the app and keep the native bridge; nothing is sent to it any more. */
    const val SALA_HOST = "sala-app.${BuildConfig.DOMAIN}"

    /** The hosts whose pages are sala pages: they open in the app and get the native bridge (see [isSalaOrigin]). */
    val SALA_HOSTS: Set<String> = setOf(APP_HOST, SALA_HOST)

    /** The browser address (behind Cloudflare Access). The app never loads it; a link to it is external, its /oauth2/ paths count as sign-in. */
    const val BROWSER_HOST = "sala.${BuildConfig.DOMAIN}"
    /** The board's browser address (behind Google-only Cloudflare Access): its pages open in the app's WebView but get no native bridge (it is not a sala origin, see [isSalaOrigin]). */
    const val BOARD_HOST = "stackshot.${BuildConfig.DOMAIN}"
    const val GOOGLE_SIGN_IN_HOST = "accounts.google.com"
    const val ACCESS_HOST_SUFFIX = ".cloudflareaccess.com"

    /** The image types the keyboard is told this editor accepts. */
    val MIME_TYPES: Array<String> = arrayOf("image/png", "image/jpeg", "image/gif", "image/webp")

    /** Largest image read from a keyboard's content address. */
    const val MAX_IMAGE_BYTES = 8 * 1024 * 1024

    /** Largest image handed to the page as a base64 string in a script; bigger ones are served as a one-time address. */
    const val MAX_INLINE_BYTES = 1024 * 1024

    /** Page address or title containing one of these means a sign-in or blocked-browser page (matched in lower case). */
    val SIGN_IN_MARKERS: List<String> = listOf("disallowed_useragent", "accounts.google.com", "cloudflareaccess.com", "/oauth2/")

    /** The probe panel starts hidden; the handle toggles it; Back closes an open panel before it goes back in the page. */
    const val PANEL_OPEN_AT_START = false

    fun panelToggled(open: Boolean): Boolean = !open

    /** True when Back only closes the open panel (the page history is left alone). */
    fun panelBackConsumed(open: Boolean): Boolean = open

    enum class Handoff { INLINE, SERVED, TOO_LARGE }

    /** How an image of [size] bytes reaches the page. */
    fun handoff(size: Int): Handoff = when {
        size > MAX_IMAGE_BYTES -> Handoff.TOO_LARGE
        size > MAX_INLINE_BYTES -> Handoff.SERVED
        else -> Handoff.INLINE
    }

    /** The first marker found in [url] or [title], or null when the page is not a sign-in page. */
    fun signInMarker(url: String?, title: String?): String? {
        val text = ((url ?: "") + "\n" + (title ?: "")).lowercase()
        return SIGN_IN_MARKERS.firstOrNull { it in text }
    }

    fun isSignInPage(url: String?, title: String?): Boolean = signInMarker(url, title) != null

    /** True when [url] stays in the app's WebView: https on the sala host or the board host. Sign-in hosts never load here (see [isSignInNavigation]). */
    fun staysInApp(url: String?): Boolean {
        val uri = try { URI(url ?: return false) } catch (_: Exception) { return false }
        return uri.scheme == "https" && uri.host?.lowercase().let { it in SALA_HOSTS || it == BOARD_HOST }
    }

    /**
     * True when the WebView would go to a sign-in page: Google's sign-in host, a Cloudflare Access host (any scheme), or a sala path under /oauth2/.
     * The app cancels such a navigation and runs the native sign-in instead; it never loads or opens the page.
     */
    fun isSignInNavigation(url: String?): Boolean {
        if (url == null) return false
        val (scheme, host, path) = try {
            URI(url).let { Triple(it.scheme, it.host?.lowercase(), it.path ?: "") }
        } catch (_: Exception) {
            looseParts(url) // java.net.URI refuses `|`, `{` and the like; such an address must still count as sign-in, never go to ACTION_VIEW
        }
        if (host == null) return false
        if (host == GOOGLE_SIGN_IN_HOST || host.endsWith(ACCESS_HOST_SUFFIX)) return true
        return scheme == "https" && (host == SALA_HOST || host == BROWSER_HOST) && path.startsWith("/oauth2/")
    }

    /** Scheme, lower-case host and path of `scheme://[user@]host[:port]/path?query#fragment` without java.net.URI's character rules; host null when there is no authority. */
    private fun looseParts(url: String): Triple<String?, String?, String> {
        val sep = url.indexOf("://")
        if (sep <= 0) return Triple(null, null, "")
        val rest = url.substring(sep + 3)
        val authorityEnd = rest.indexOfFirst { it == '/' || it == '?' || it == '#' }.let { if (it < 0) rest.length else it }
        val hostPort = rest.substring(0, authorityEnd).substringAfterLast('@')
        val host = (if (hostPort.startsWith("[")) hostPort.substringBefore(']') + "]" else hostPort.substringBefore(':')).lowercase()
        val pathEnd = rest.indexOfFirst { it == '?' || it == '#' }.let { if (it < 0) rest.length else it }
        val path = if (pathEnd > authorityEnd) rest.substring(authorityEnd, pathEnd) else ""
        return Triple(url.substring(0, sep).lowercase(), host.ifEmpty { null }, path)
    }

    private val ORIGINS_JS = SALA_HOSTS.joinToString(",", "[", "]") { "\"https://$it\"" }

    /** True for an address on a sala origin itself (https, one of [SALA_HOSTS], default port). */
    fun isSalaOrigin(url: String?): Boolean {
        val uri = try { URI(url ?: return false) } catch (_: Exception) { return false }
        return uri.scheme == "https" && uri.host?.lowercase() in SALA_HOSTS && (uri.port == -1 || uri.port == 443)
    }

    /**
     * [url] without its query and fragment (and without any user:password part), for the probe text and report.
     * A `?…` marker is appended only when a query existed. Never throws: malformed text is cut at the first `?` or `#`.
     */
    fun redact(url: String): String {
        val cut = url.indexOfFirst { it == '?' || it == '#' }
        if (cut < 0) return hideSignInParams(stripUserInfo(url))
        val hadQuery = url[cut] == '?'
        return hideSignInParams(stripUserInfo(url.substring(0, cut))) + if (hadQuery) "?…" else ""
    }

    /** Sign-in addresses (/app-signin/) also lose id_token, nonce, code and state values that sit where no query starts (malformed text). */
    private fun hideSignInParams(base: String): String =
        if ("/app-signin/" in base) base.replace(Regex("(?i)([&;])(id_token|nonce|code|state)=[^&;]*"), "$1$2=…") else base

    private fun stripUserInfo(base: String): String {
        val start = base.indexOf("://").let { if (it < 0) return base else it + 3 }
        val end = base.indexOf('/', start).let { if (it < 0) base.length else it }
        val at = base.substring(start, end).lastIndexOf('@')
        val rest = if (at < 0) base else base.substring(0, start) + base.substring(start + at + 1)
        return rest.replace(Regex("^(https://[^/]*):443(?=/|$)"), "$1").replace(Regex("^(http://[^/]*):80(?=/|$)"), "$1")
    }

    /** The Chrome version of a WebView user agent string, or null. */
    fun chromeVersion(userAgent: String?): String? = Regex("Chrome/([0-9.]+)").find(userAgent ?: "")?.groupValues?.get(1)

    /** The browser the sign-in opens in: [pkg] with the Auth Tab ([authTab] true), or the Custom Tab of the default provider ([pkg] null). */
    class AuthChoice(val pkg: String?, val authTab: Boolean)

    /**
     * The first of the Custom Tabs [providers] (in the order given) that takes Auth Tab, so a default browser that does not (Samsung Internet, say)
     * does not decide; with none that does, the Custom Tab of the default provider (no package named).
     */
    fun chooseAuthBrowser(providers: List<String>, supportsAuthTab: (String) -> Boolean): AuthChoice {
        val pkg = providers.distinct().firstOrNull(supportsAuthTab)
        return AuthChoice(pkg, pkg != null)
    }

    /**
     * Whether the browser sign-in opens in an ephemeral tab (no cookies shared with Chrome, so Chrome's own Access or Google login neither passes the
     * sign-in silently nor is ever ended by it). The provider asked is the Auth Tab's package, or the default Custom Tabs provider in the fallback;
     * with none, or one that does not take ephemeral browsing, the tab opens as before. Off by default since 0.5.6 ([EPHEMERAL_DEFAULT]): off the tailnet
     * the ephemeral tab started with no Google or Access session, so the sign-in ended in "Invalid login session"; the shared Chrome session of 0.5.4 worked.
     */
    const val EPHEMERAL_DEFAULT = false

    fun ephemeralBrowsing(
        choice: AuthChoice, defaultProvider: String?, enabled: Boolean = EPHEMERAL_DEFAULT, supportsEphemeral: (String) -> Boolean,
    ): Boolean {
        if (!enabled) return false
        val pkg = if (choice.authTab) choice.pkg else defaultProvider
        return pkg != null && supportsEphemeral(pkg)
    }

    /** The sign-in button may show only while the app holds no session and no native sign-in or pickup is running. */
    fun signInButtonAllowed(hasSession: Boolean, signInRunning: Boolean): Boolean = !hasSession && !signInRunning

    /** A redirect that changed nothing (Ignore) shows the button only where [signInButtonAllowed] does, and not while the browser sign-in is open. */
    fun ignoredRedirectShowsSignIn(hasSession: Boolean, signInRunning: Boolean, browserOpen: Boolean): Boolean =
        signInButtonAllowed(hasSession, signInRunning) && !browserOpen

    /**
     * The Auth Tab's request codes alternate, so that a result of an older tab (one the user left and started again) is told from the newest
     * one's. [latest] is the code of the last tab opened, 0 before any (a recreated screen).
     */
    const val AUTH_TAB_CODE_A = 0x5a17
    const val AUTH_TAB_CODE_B = 0x5a18

    fun nextAuthTabCode(latest: Int): Int = if (latest == AUTH_TAB_CODE_A) AUTH_TAB_CODE_B else AUTH_TAB_CODE_A

    fun isAuthTabCode(code: Int): Boolean = code == AUTH_TAB_CODE_A || code == AUTH_TAB_CODE_B

    /** True when a result belongs to an older tab. With no latest known (0: the process was recreated) the result is taken: the stored sign-in decides. */
    fun isStaleAuthTabResult(code: Int, latest: Int): Boolean = latest != 0 && code != latest

    // ---- signed out (a logout must stay a logout: no sign-in starts by itself until the person taps "sign in")

    /** The page's "log out" goes to this path (GET): the server expires the app's cookies and answers 303 to "/". The app sees the request and signs out itself. */
    const val SIGN_OUT_PATH = "/app-signin/signout"

    /** True when [url] is the page's logout request: https, the sala origin, the sign-out path. */
    fun isLogoutRequest(url: String?): Boolean {
        val uri = try { URI(url ?: return false) } catch (_: Exception) { return false }
        return isSalaOrigin(url) && uri.path == SIGN_OUT_PATH
    }

    enum class Start { SHOW_SIGNED_OUT, LOAD_PAGE, SIGN_IN }

    /** What the app does when it needs a session and none is there (a 401, a sign-in page, a notification tap): signed out, it shows its own screen and starts nothing. */
    fun onSignInRequired(signedOut: Boolean): Start = if (signedOut) Start.SHOW_SIGNED_OUT else Start.SIGN_IN

    /** What a cold start does. The signed-out flag wins over leftover cookies. */
    fun startAction(signedOut: Boolean, hasSession: Boolean): Start = when {
        signedOut -> Start.SHOW_SIGNED_OUT
        hasSession -> Start.LOAD_PAGE
        else -> Start.SIGN_IN
    }

    /**
     * True when the failed-start screen shows for a load that failed. [status] is the HTTP status for an HTTP error and null for a network error (no
     * connection, DNS, TLS, refused, timed out). Only the main frame counts, never a sign-in page (the native sign-in owns those), and never over the
     * signed-out screen or while a sign-in runs.
     */
    fun failedLoadShows(mainFrame: Boolean, url: String?, status: Int?, signedOutShown: Boolean, signInBusy: Boolean): Boolean = when {
        !mainFrame || signedOutShown || signInBusy || isSignInNavigation(url) -> false
        status == null -> true
        else -> status >= SERVER_ERROR_FROM
    }

    /** True when the failed-start screen shows because the first page of a start has not finished in [START_TIMEOUT_MS] (the timer fired). */
    fun startTimedOutShows(pageFinished: Boolean, loadFailedShown: Boolean, signedOutShown: Boolean, signInBusy: Boolean): Boolean =
        !pageFinished && !loadFailedShown && !signedOutShown && !signInBusy

    /**
     * What the retry button loads: the page that failed when it is on one of the app's own hosts (or on [testOrigin], the debug build's test server, null
     * in the release build), else [START_URL] (none known, a sign-in page, a stale or foreign address).
     */
    fun retryTarget(failedUrl: String?, testOrigin: String? = null): String = failedUrl?.takeIf { isAppPage(it, testOrigin) && !isSignInNavigation(it) } ?: START_URL

    private const val K_SIGNED_OUT = "signedOut"

    /** The signed-out flag lives in app-private storage ([store]: a file of its own, a map in the tests), so a swiped-away app starts signed out as well. */
    fun isSignedOut(store: BrowserSignIn.KeyValue): Boolean = store.read(K_SIGNED_OUT) == "1"

    /** Set by the logout; cleared by a successful sign-in (and only by that). */
    fun setSignedOut(store: BrowserSignIn.KeyValue, signedOut: Boolean) = store.write(if (signedOut) mapOf(K_SIGNED_OUT to "1") else null)

    /** The token the sala page reads to learn the installed app version (the contract with the web page). */
    const val UA_TOKEN = "salaapp/"

    /**
     * [userAgent] with ` salaapp/<version>` appended last, so [chromeVersion] and other parsers still find their parts.
     * A blank or null [version] adds nothing; a user agent that already carries the token is returned unchanged.
     */
    fun withAppToken(userAgent: String, version: String?): String {
        val v = version?.trim().orEmpty()
        if (v.isEmpty() || userAgent.contains(" $UA_TOKEN")) return userAgent
        return "$userAgent $UA_TOKEN$v"
    }

    /** Reads [input] to its end, or returns null when it holds more than [cap] bytes. */
    fun readCapped(input: InputStream, cap: Int = MAX_IMAGE_BYTES): ByteArray? {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            if (out.size() + n > cap) return null
            out.write(buffer, 0, n)
        }
        return out.toByteArray()
    }

    /** A script expression that resolves to the bytes of an image carried inside the script. */
    fun inlineSource(base64: String): String = "Promise.resolve(Uint8Array.from(atob(\"$base64\"), function(c){return c.charCodeAt(0)}))"

    /** A script expression that fetches image number [id] from the address the app answers once. */
    fun servedSource(id: Int): String = "fetch(\"/__sala_image/$id\").then(function(r){return r.blob()})"

    /**
     * The script that hands an image to the page as a paste on the focused element, which is how sala's composer takes a pasted image.
     * [source] resolves to the image's data; [name] and [type] are JavaScript string literals. On any origin but sala's it does nothing:
     * the app checks the address first, and this check runs in the page that actually receives the script.
     */
    fun pasteScript(source: String, name: String, type: String): String = """
        (function(){
          if(${ORIGINS_JS}.indexOf(location.origin)<0)return;
          var rep=function(m){try{fetch('/__sala_report?m='+encodeURIComponent(m),{cache:'no-store'})}catch(e){}};
          try{
            $source.then(function(data){
              var f=new File([data],$name,{type:$type});
              var dt=new DataTransfer(); dt.items.add(f);
              var el=document.activeElement||document.body;
              var ev=new ClipboardEvent('paste',{clipboardData:dt,bubbles:true,cancelable:true});
              el.dispatchEvent(ev);
              rep('paste dispatched on '+el.tagName.toLowerCase()+(el.id?'#'+el.id:'')+' defaultPrevented='+ev.defaultPrevented+' files='+dt.files.length);
            }).catch(function(e){rep('error '+e)});
          }catch(e){rep('error '+e)}
        })();
    """.trimIndent()

    /** A file name for a pasted image, with the extension its type implies. */
    fun imageName(mime: String): String = "keyboard-image." + when (mime.lowercase()) {
        "image/jpeg" -> "jpg"
        "image/png" -> "png"
        "image/gif" -> "gif"
        "image/webp" -> "webp"
        else -> "bin"
    }
}

/**
 * The page a tap or a link asked for, kept until it shows. The board answers a page it has no session for with its sign-in, which the app cancels
 * and replaces with its own: the page is still here to load afterwards.
 */
class KeptTarget {
    var kept: String? = null
        private set

    fun keep(page: String?) { kept = page }

    /** What to load now: the kept page, else the start page. */
    fun next(testOrigin: String? = null): String = SalaLogic.startPage(kept, testOrigin)

    private var failed = false // the load under way failed: what commits then is an error page under the address, not the page

    fun loadStarted() { failed = false }

    fun loadFailed() { failed = true }

    /** A page is on the screen. The server answers a canvas address with `/<board>/canvas/<n>?at=board`, which counts too. */
    fun shown(url: String?) {
        val page = kept ?: return
        if (failed) return
        if (SalaLogic.samePage(url, page)) kept = null
    }

    fun drop() { kept = null }
}

/**
 * The loading screen over the page, from a tapped notification or link until its page is on the screen: which page it waits for, null when it is down.
 * The screen takes it down as well whenever something else takes the load's place (the retry screen, a sign-in, Back). After COVER_TIMEOUT_MS the screen is hidden while the page is still waited for.
 */
class TapCover {
    var awaits: String? = null
        private set

    fun raise(page: String) { awaits = page.substringBefore('#') }

    /** A server redirect of the load: the page to wait for is where it leads. */
    fun redirected(url: String) { if (awaits != null) awaits = url }

    /** True when [url], now on the screen, is the page waited for; the page that was there before is not. */
    fun reached(url: String?): Boolean = SalaLogic.samePage(url, awaits)

    fun lower() { awaits = null }
}

/** The page a tap or link opened, and where Back goes from it. */
class OpenedPage(val page: String) {
    /** The history index [page] loaded at, null until it is on the screen. */
    var index: Int? = null
        private set

    /** [url] is on the screen at [at] in the history. The first time it is [page] counts. */
    fun shown(url: String?, at: Int) {
        if (index == null && SalaLogic.samePage(url, page)) index = at
    }

    /**
     * True when Back is the WebView's own, so it does not go to the chat: the person moved on from the page, or something was opened on it that added
     * an entry above [index], such as a side panel or a board item, which keeps the page's address.
     */
    fun ordinaryBack(url: String?, at: Int, canGoBack: Boolean): Boolean =
        canGoBack && (!SalaLogic.samePage(url, page) || index?.let { at > it } == true)
}

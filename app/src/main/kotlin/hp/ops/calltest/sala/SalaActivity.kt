package hp.ops.calltest.sala

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Base64
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.browser.auth.AuthTabIntent
import androidx.browser.customtabs.CustomTabsClient
import androidx.browser.customtabs.CustomTabsIntent
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.inputmethod.InputConnectionCompat
import androidx.core.view.inputmethod.InputContentInfoCompat
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.CredentialManagerCallback
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.GetCredentialResponse
import androidx.credentials.exceptions.ClearCredentialException
import androidx.credentials.exceptions.GetCredentialException
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.android.libraries.identity.googleid.GoogleIdTokenParsingException
import hp.ops.calltest.BuildConfig
import hp.ops.calltest.MainActivity
import hp.ops.calltest.R
import hp.ops.calltest.core.Words
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import org.json.JSONObject

/**
 * The launcher screen: sala in a full-screen WebView, a hidden probe panel, native Google sign-in,
 * keyboard images pasted into the page, and the `salaApp` bridge through which the page can ask for a call and control the app's notifications
 * (see [SalaBridge]). The call itself is [MainActivity] and the call classes; this package is the only part of the app that uses the network.
 */
class SalaActivity : Activity() {
    companion object {
        /** A tapped notification's page, an address on the sala origin ([SalaNotifications]). */
        const val EXTRA_OPEN = "hp.ops.calltest.sala.OPEN"
        private const val STATE_TARGET = "hp.ops.calltest.sala.TARGET"
        private const val STATE_OPENED = "hp.ops.calltest.sala.OPENED"
        private const val STATE_OPENED_AT = "hp.ops.calltest.sala.OPENED_AT"
        private const val REQUEST_NOTIFICATIONS = 1
        private const val HANDLE_DP = 16 // the bare pill at the top edge: the way in to the probe panel (no text since 0.5.3, the update lives in sala's sidebar)
    }

    private lateinit var web: KeyboardWebView
    private val target = KeptTarget() // the page a tapped notification or link asked for, until it shows
    private var awaitingPermission: (() -> Unit)? = null // runs when Android's question about notifications is answered
    private lateinit var probeText: TextView
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val clock = SimpleDateFormat("HH:mm:ss", Locale.US)

    // the probe's fields, then its event lines
    private var address = "(loading)"
    private var title = "(none yet)"
    private var status = "none reported (no HTTP error seen)"
    private var version = "(unknown)"
    private var signIn = "no"
    private val lines = ArrayList<String>()

    // the probe panel: hidden by default, opened over the page from the handle at the top edge (rules in SalaLogic)
    private lateinit var panel: View
    private var panelOpen = SalaLogic.PANEL_OPEN_AT_START

    // the app's own update: driven by sala's sidebar through UpdateBridge (window.SalaAppBridge), no view of its own
    private lateinit var updater: AppUpdater
    @Volatile private var onScreen = false // between onStart and onStop; Android's install question is a window over this one
    // paused since the last resume. Set one main-loop turn late: the pause Android makes only to hand a resumed screen an intent must not count
    private var covered = false
    private val noteCovered = Runnable { covered = true }
    private lateinit var updateBanner: UpdateBanner
    @Volatile private var pageUrl: String? = null // the main frame's address, for the bridge's thread (WebView.getUrl is main-thread only)
    private var authTabCode = 0 // the request code of the newest Auth Tab; 0 before one was opened

    // images too big for a script string, served once from a same-origin address
    private val served = ConcurrentHashMap<Int, Pair<String, ByteArray>>()
    private var serial = 0
    private var awaitingReport = 0

    private val fileChooser = PendingChooser<Array<Uri>>()
    private class Photo(val file: File, val uri: Uri)
    private var pendingPhoto: Photo? = null // where the camera of the latest chooser writes

    // The native sign-in (Credential Manager). All of it runs on the main thread except the two HTTP calls, which run on [worker].
    private lateinit var signInButton: Button
    private var signInRunning = false
    private var switching = false
    private var lastSignInOkAt: Long? = null
    private var signInStatus = "(not needed yet)"
    // the browser sign-in in flight: kept in app-private storage so a redirect that arrives after the process was killed still picks up
    private val signInStore = object : BrowserSignIn.KeyValue {
        private val prefs by lazy { getSharedPreferences("browser_signin", MODE_PRIVATE) }
        override fun read(key: String): String? = prefs.getString(key, null)
        override fun write(values: Map<String, String>?) {
            val edit = prefs.edit().clear()
            values?.forEach { (k, v) -> edit.putString(k, v) }
            edit.commit() // synchronous: the process may die right after the tab opens
        }
    }
    private var pending: BrowserSignIn.Pending?
        get() = BrowserSignIn.load(signInStore) // an expired one stays until onRedirect ends it (or a new start replaces it)
        set(value) { if (value == null) BrowserSignIn.clear(signInStore) else BrowserSignIn.save(signInStore, value) }

    // the signed-out flag (set by the logout, cleared by a successful sign-in): its own file, so a swiped-away app starts signed out as well
    private val signedOutStore = object : BrowserSignIn.KeyValue {
        private val prefs by lazy { getSharedPreferences("app_state", MODE_PRIVATE) }
        override fun read(key: String): String? = prefs.getString(key, null)
        override fun write(values: Map<String, String>?) {
            val edit = prefs.edit().clear()
            values?.forEach { (k, v) -> edit.putString(k, v) }
            edit.commit() // synchronous: the person may swipe the app away right after the logout
        }
    }
    private fun signedOut() = SalaLogic.isSignedOut(signedOutStore)
    private lateinit var signedOutScreen: View // the app's own "signed out" screen with the sign-in button and the update button
    // the update button and its status line, one pair on the signed-out screen and one on the sign-in bar (the same AppUpdater as the sidebar's): both follow the updater's state
    private val updateButtons = ArrayList<Button>()
    private val updateNotes = ArrayList<TextView>()
    private var signInUpdateBar: View? = null // shown and hidden together with [signInButton]

    /** One update button with its status line under it, added to [updateButtons] and [updateNotes]; a tap is the updater's own. */
    private fun updateControls(topMarginDp: Int, noteGravity: Int): View {
        val button = Button(this).apply {
            setText(R.string.signed_out_update)
            setOnClickListener { updater.tap() }
        }
        val note = TextView(this).apply {
            setTextColor(Color.parseColor("#E8E8E8"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            gravity = noteGravity
            setPadding(dp(24), dp(8), dp(24), 0)
        }
        updateButtons.add(button)
        updateNotes.add(note)
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            addView(button, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(topMarginDp) })
            addView(note)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        web = KeyboardWebView(this)
        web.log = { text -> main.post { event(text) } }
        web.onImage = ::onCommit
        probeText = TextView(this).apply {
            typeface = Typeface.MONOSPACE
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            setTextColor(Color.parseColor("#E8E8E8"))
            setTextIsSelectable(true)
            setPadding(dp(6), dp(2), dp(6), dp(2))
        }
        val scroll = ScrollView(this).apply { addView(probeText) }
        val copy = Button(this).apply {
            setText(R.string.copy_report)
            isAllCaps = false
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            minHeight = 0
            minimumHeight = 0
            setPadding(dp(8), 0, dp(8), 0)
            setOnClickListener { copyReport() }
        }
        val switch = Button(this).apply {
            setText(R.string.switch_account)
            isAllCaps = false
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            minHeight = 0
            minimumHeight = 0
            setPadding(dp(8), 0, dp(8), 0)
            setOnClickListener { switchAccount() }
        }
        signInButton = object : Button(this) {
            // the update controls under it show and hide with it, whichever of the places sets the visibility
            override fun setVisibility(visibility: Int) {
                super.setVisibility(visibility)
                signInUpdateBar?.visibility = visibility
            }
        }.apply {
            setText(R.string.sign_in)
            isAllCaps = false
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            minHeight = 0
            minimumHeight = 0
            setPadding(dp(8), 0, dp(8), 0)
            visibility = View.GONE
            setOnClickListener { startSignIn(deliberate = true) }
        }
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#1E1E1E")) // dark with light text: readable whatever the system theme
            addView(scroll, LinearLayout.LayoutParams(0, dp(120), 1f))
            addView(switch, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(48)).apply { marginEnd = dp(4) })
            addView(copy, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(48)).apply { marginEnd = dp(4) })
        }
        val menu = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        panel = menu
        menu.visibility = View.GONE
        // the handle: a bare 16 dp pill at the top edge; a tap or a long press opens or closes the panel
        val handle = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#1E1E1E"))
            contentDescription = "menu: probe panel"
            setOnClickListener { setPanel(SalaLogic.panelToggled(panelOpen)) }
            setOnLongClickListener { setPanel(SalaLogic.panelToggled(panelOpen)); true }
        }
        coverScreen = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#1E1E1E"))
            isClickable = true // takes the touches: the page under it is the one being left
            visibility = View.GONE
            addView(ProgressBar(this@SalaActivity))
            addView(TextView(this@SalaActivity).apply {
                setText(R.string.tap_opening)
                setTextColor(Color.parseColor("#E8E8E8"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                gravity = Gravity.CENTER
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(16) })
        }
        val stage = FrameLayout(this).apply {
            addView(web, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            addView(coverScreen, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            addView(menu, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP))
        }
        signedOutScreen = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#1E1E1E"))
            isClickable = true // takes the touches: the page under it is not usable
            visibility = View.GONE
            addView(TextView(this@SalaActivity).apply {
                setText(R.string.signed_out_title)
                setTextColor(Color.parseColor("#E8E8E8"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
                gravity = Gravity.CENTER
            })
            addView(Button(this@SalaActivity).apply {
                setText(R.string.signed_out_sign_in)
                setOnClickListener { startSignIn(deliberate = true) }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(24) })
            addView(updateControls(12, Gravity.CENTER))
        }
        failedScreen = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#1E1E1E"))
            isClickable = true // takes the touches: the page under it is blank or broken
            visibility = View.GONE
            addView(TextView(this@SalaActivity).apply {
                setText(R.string.load_failed_title)
                setTextColor(Color.parseColor("#E8E8E8"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
                gravity = Gravity.CENTER
            })
            addView(Button(this@SalaActivity).apply {
                setText(R.string.load_failed_retry)
                setOnClickListener {
                    event("retry: the person tapped retry")
                    retried = true
                    errorReported = false
                    openStart(SalaLogic.retryTarget(failedUrl, testOrigin))
                }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(24) })
        }
        stage.addView(failedScreen, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        val signInBarUpdate = updateControls(0, Gravity.END).apply { visibility = View.GONE }
        signInUpdateBar = signInBarUpdate
        updateBanner = UpdateBanner(this) { action ->
            if (action == AppUpdate.BannerAction.CANCEL) updater.cancelDownload() else updater.tap()
        }
        stage.addView(signedOutScreen, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#1E1E1E"))
            addView(handle, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(HANDLE_DP)))
            addView(signInButton, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(48)).apply { gravity = Gravity.END; marginEnd = dp(4) })
            addView(signInBarUpdate, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(updateBanner.view, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(stage, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        }
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val inset = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            view.setPadding(inset.left, inset.top, inset.right, inset.bottom)
            WindowInsetsCompat.CONSUMED
        }
        setContentView(root)

        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            allowFileAccess = false
            allowContentAccess = false
        }
        // the page reads the app version from the user agent's last token; set once, before the first page load
        val appVersion = try { packageManager.getPackageInfo(packageName, 0).versionName } catch (_: PackageManager.NameNotFoundException) { null }
        web.settings.userAgentString = SalaLogic.withAppToken(web.settings.userAgentString, appVersion)
        CookieManager.getInstance().apply {
            setAcceptCookie(true)
            setAcceptThirdPartyCookies(web, true)
        }
        val ua = web.settings.userAgentString
        val pack = WebView.getCurrentWebViewPackage()
        version = "Chrome/" + (SalaLogic.chromeVersion(ua) ?: "?") + " (" + (pack?.packageName ?: "?") + " " + (pack?.versionName ?: "?") + ")"
        web.webChromeClient = object : WebChromeClient() {
            override fun onReceivedTitle(view: WebView, t: String?) {
                title = t ?: ""
                checkSignIn()
                render()
            }

            // without this override WebView cancels every file request, so the page's attach button does nothing
            override fun onShowFileChooser(view: WebView, callback: ValueCallback<Array<Uri>>, params: FileChooserParams): Boolean {
                openFileChooser(callback, params)
                return true
            }
        }
        web.webViewClient = client()
        val testUrl = TestPage.url(intent) // always null in the release build; a recreated debug screen keeps its test page
        testOrigin = testUrl?.let(TestPage::originOf)
        installBridge(testUrl)
        val testSite = TestPage.updateSite(intent) // always null in the release build
        updater = AppUpdater(
            this, ::onUpdateState, ::noticeUpdate,
            anonymous = { testSite != null || AppUpdate.goesAnonymous(hasSession(), signedOut(), signInButton.visibility == View.VISIBLE) },
            visible = { onScreen },
            site = testSite ?: SalaLogic.HOME_URL,
        )
        onUpdateState(updater.state) // a download kept from before shows at once
        if (testSite != null) signInUpdateBar?.visibility = View.VISIBLE // the check build's way to tap Update without a session
        web.addJavascriptInterface(updateBridge(), UpdateBridge.NAME)
        render()
        deleteSharedPreferences("signin_pending") // 0.0.5's browser sign-in kept a verifier here; nothing reads it now
        CameraPhotos.deleteStale(photoFolder(), System.currentTimeMillis())
        sendPendingError()
        event("created (${if (savedInstanceState == null) "fresh" else "restored"}), session cookie: ${if (hasSession()) "yes" else "no"}")
        // a restored screen gets a new tap through onNewIntent (what it kept comes back here), and a launch from the recent apps replays an old one
        if (savedInstanceState != null) {
            target.keep(SalaLogic.tappedPage(savedInstanceState.getString(STATE_TARGET), testOrigin))
            opened = SalaLogic.tappedPage(savedInstanceState.getString(STATE_OPENED), testOrigin)?.let { page ->
                val at = savedInstanceState.getInt(STATE_OPENED_AT, -1)
                OpenedPage(page).apply { if (at >= 0) shown(page, at) }
            }
        } else if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0) target.keep(intentPage(intent))
        val testPage = TestPage.html(intent) // always null in the release build
        if (savedInstanceState == null) startScreen(null, testUrl, testPage)
        else {
            // a tap that brought a stopped app back arrives in onNewIntent, after this: the start waits for it, so the old page is not loaded first
            pendingStart = { startScreen(savedInstanceState, testUrl, testPage) }
            main.post { runPendingStart() }
        }
    }

    private fun runPendingStart() {
        val start = pendingStart ?: return
        pendingStart = null
        if (!isFinishing && !isDestroyed) start()
    }

    /** What the screen shows first. [saved] is null on a fresh start; [testUrl] and [testPage] are the debug build's (TestPage). */
    private fun startScreen(saved: Bundle?, testUrl: String?, testPage: String?) {
        // a page asked for is loaded by itself: the page that was on the screen is not restored first
        val restored = if (saved != null && target.kept == null) web.restoreState(saved) else null
        if (saved == null && BrowserSignIn.isRedirect(intent.dataString)) {
            onRedirectIntent(intent) // the browser sign-in's redirect started this screen
        } else if (testUrl != null && saved == null && target.kept == null) {
            web.loadUrl(testUrl)
        } else if (testPage != null) {
            web.loadDataWithBaseURL("https://sala-test-page.invalid/", testPage, "text/html", "utf-8", null)
        } else when (SalaLogic.startAction(signedOut(), canLoad(target.kept ?: restored?.currentItem?.url ?: testUrl))) {
            SalaLogic.Start.SHOW_SIGNED_OUT -> showSignedOut()
            SalaLogic.Start.LOAD_PAGE -> if (target.kept != null || SalaLogic.needsFirstLoad(saved == null, restored?.currentItem?.url)) openStartPage()
            SalaLogic.Start.SIGN_IN -> startSignIn(deliberate = false)
        }
    }

    // ---- the app's own update (AppUpdater): a quiet check when the screen comes up, never an install without the tap

    override fun onStart() {
        super.onStart()
        onScreen = true
        if (::updater.isInitialized) updater.onReturn()
    }

    override fun onStop() {
        onScreen = false
        super.onStop()
    }

    override fun onPause() {
        main.post(noteCovered)
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        main.removeCallbacks(noteCovered)
        covered = false
        if (hasSession() && !isFinishing) updater.check(manual = false)
        hideSignInButtonIfNotAllowed()
        closeHandledNotices()
    }

    /** A withdrawal can be missed (a phone that was off, a push the service dropped): each time the app comes up it asks what was handled. */
    private fun closeHandledNotices() {
        if (!hasSession() || !SalaNotifications.anyShown(this)) return
        val cookieHeader = CookieManager.getInstance().getCookie(SalaLogic.HOME_URL) ?: return
        val app = applicationContext
        runCatching { worker.execute { PushGone.fetch(cookieHeader).forEach { SalaNotifications.close(app, it) } } }
    }

    /** The button never shows with a session or while a native sign-in or pickup runs. The browser sign-in being open keeps it (to start again if the tab was closed). */
    private fun hideSignInButtonIfNotAllowed() {
        if (!SalaLogic.signInButtonAllowed(hasSession(), signInRunning || switching)) signInButton.visibility = View.GONE
    }

    private fun updateBridge() = UpdateBridge(
        pageUrl = { pageUrl },
        snapshot = { UpdateBridge.Snapshot(updater.state, updater.installedName, updater.installedCode) },
        runOnMain = { work -> main.post { if (!isDestroyed) work() } },
        onCheck = { updater.check(manual = true) },
        onInstall = { updater.tap() },
    )

    /** The update's state: a line in the probe log and, for the sign-in screen, its update button and the line under it. */
    private fun onUpdateState(state: AppUpdate.State) {
        event("update: ${state.javaClass.simpleName}")
        val label = AppUpdate.signedOutLabel(state)
        val note = AppUpdate.signedOutNote(state, updater.installedName)
        for (button in updateButtons) {
            button.text = label ?: getString(R.string.signed_out_update)
            button.isEnabled = label != null
        }
        updateBanner.show(AppUpdate.banner(state, updater.installedName), state.javaClass)
        for (line in updateNotes) line.text = if (updateBanner.showing) "" else note // the strip already says it
    }

    /** Shown once per version, when a check finds one: a toast (the update itself is in sala's sidebar). */
    private fun noticeUpdate(note: AppUpdate.Note) {
        if (isDestroyed) return
        Toast.makeText(this, Words.of(R.string.update_toast, note.versionName), Toast.LENGTH_LONG).show()
    }

    // ---- a tapped notification or link

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // A notification, a link or the icon puts this screen over Android's install question without stopping it, so no onStart follows.
        // A screen that was not covered is left alone: there the question was answered and the install may be running.
        if (covered) updater.onReturn()
        if (BrowserSignIn.isRedirect(intent.dataString)) {
            runPendingStart()
            return onRedirectIntent(intent)
        }
        target.keep(intentPage(intent) ?: return)
        pendingStart = null // the tapped page takes the place of the page a recreated screen would restore
        event("notification or link tapped")
        if (signedOut()) return showSignedOut()
        if (!canLoad(target.kept)) return startSignIn(deliberate = false)
        openTarget()
    }

    /** The first load of a start: the page asked for, or the chat. */
    private fun openStartPage() {
        if (target.kept != null) openTarget() else openStart(target.next(testOrigin))
    }

    /** Opens the page asked for under the loading screen. */
    private fun openTarget() {
        val page = target.next(testOrigin)
        if (showsDocument(page)) return moveWithinDocument(page)
        opened = OpenedPage(page)
        raiseCover(page)
        openStart(page)
    }

    /** True when the document [page] is in is loaded and on the screen, with no other load under way. */
    private fun showsDocument(page: String): Boolean = cover.awaits == null && firstPageFinished && !loadFailed &&
        failedScreen.visibility != View.VISIBLE && SalaLogic.sameDocument(web.url, page)

    /** A chat notice over the chat: the page moves to the message itself (its hashchange), with no load, loading screen or history entry. */
    private fun moveWithinDocument(page: String) {
        event("tap: the page is on the screen, moving within it")
        opened = null
        target.drop()
        web.evaluateJavascript("location.replace(${JSONObject.quote(page)})", null)
    }

    private fun raiseCover(page: String) {
        cover.raise(page)
        coverScreen.visibility = View.VISIBLE
        main.removeCallbacks(coverTimeout)
        main.postDelayed(coverTimeout, SalaLogic.COVER_TIMEOUT_MS)
    }

    private fun lowerCover() {
        cover.lower()
        coverScreen.visibility = View.GONE
        main.removeCallbacks(coverTimeout)
    }

    /**
     * Back from a page a tap or link opened: to the chat, whatever was there before it, also while it is still loading or failed. False when this is an
     * ordinary Back: nothing was opened that way, the person moved on inside it or opened a panel on it (OpenedPage), or the chat is already on the screen.
     */
    private fun backToChat(): Boolean {
        val from = opened ?: return false
        if (signedOutScreen.visibility == View.VISIBLE) return false
        val over = cover.awaits != null || failedScreen.visibility == View.VISIBLE // the page is not what is on the screen
        val history = web.copyBackForwardList()
        if (!over && from.ordinaryBack(web.url, history.currentIndex, web.canGoBack())) return false
        val chat = (history.currentIndex downTo 0).firstOrNull { SalaLogic.isChatPage(history.getItemAtIndex(it).url, testOrigin) }
        if (!over && chat != null && chat == history.currentIndex) return false
        event("back: to the chat")
        opened = null
        target.drop()
        lowerCover()
        hideFailed()
        web.stopLoading()
        main.removeCallbacks(startTimeout) // the load given up here is not a start that failed
        firstPageFinished = true
        when (chat) {
            null -> {
                openStart(SalaLogic.chatPage(testOrigin))
                clearHistoryOnChat = true
            }
            history.currentIndex -> {} // the load is given up, the chat under the screen is still the page
            else -> web.goBackOrForward(chat - history.currentIndex)
        }
        return true
    }

    /**
     * The page an intent asks for: a notification's extra, or an https link to the board. This screen is exported (it is the launcher), so both are
     * untrusted: only the addresses SalaLogic takes count.
     */
    private fun intentPage(intent: Intent): String? = SalaLogic.tappedPage(intent.getStringExtra(EXTRA_OPEN), testOrigin)
        ?: if (intent.action == Intent.ACTION_VIEW) SalaLogic.outsidePage(intent.dataString) else null

    // ---- the loading screen of a tap or link, and where Back goes from the page it opened

    private lateinit var coverScreen: View // over the old page from a tap until the tapped page is on the screen
    private val cover = TapCover()
    private val coverTimeout = Runnable {
        event("tap: ${SalaLogic.redact(cover.awaits ?: "")} did not show in ${SalaLogic.COVER_TIMEOUT_MS / 1000} s, the loading screen comes down")
        coverScreen.visibility = View.GONE // still waited for: when it shows it counts as the tapped page, and Back still goes to the chat
    }
    private var opened: OpenedPage? = null // the page a tap or link opened: Back from it goes to the chat
    private var clearHistoryOnChat = false // Back loaded the chat fresh: what was before it is not a place to go back to
    private var pendingStart: (() -> Unit)? = null // a recreated screen's start, held until a tap that came with it is known

    // ---- the failed-start screen: a failed or never-finishing first page must not be a blank dark page

    private lateinit var failedScreen: View
    private var firstPageFinished = true // false from a start's load until its page finishes; the timer reads it
    private var loadFailed = false // the current main-frame load had a failure (the page-finished that follows it must not hide the screen)
    private var failedUrl: String? = null
    private var testOrigin: String? = null // the debug build's test server (TestPage), null in the release build: its pages may be retried
    private val startTimeout = Runnable {
        if (isFinishing || isDestroyed) return@Runnable
        if (SalaLogic.startTimedOutShows(firstPageFinished, failedScreen.visibility == View.VISIBLE, signedOutScreen.visibility == View.VISIBLE, signInBusy())) {
            event("start: the first page did not finish in ${SalaLogic.START_TIMEOUT_MS / 1000} s")
            reportError(AppErrorReport.START_TIMEOUT, 0, pageUrl)
            showFailed(pageUrl, failure = false)
        }
    }

    // ---- the error report: the first failed load of a start goes to the server (AppErrorReport), off the main thread; showing the failed screen sends nothing

    private val errorStore by lazy { AppErrorReport.Store(filesDir) }
    private val startedAt = System.currentTimeMillis()
    private var errorReported = false // one report per start; the retry button opens a new start
    private var retried = false

    private fun reportError(kind: String, code: Int, url: String?) {
        if (errorReported) return
        errorReported = true
        val json = AppErrorReport.json(kind, code, AppErrorReport.shape(url), appVersionName(), android.os.Build.VERSION.SDK_INT, retried, System.currentTimeMillis() - startedAt)
        val cookieHeader = CookieManager.getInstance().getCookie(SalaLogic.HOME_URL)
        runCatching { worker.execute { AppErrorReport.submit(errorStore, json, cookieHeader) } }
    }

    /** A report kept from an earlier start (offline, signed out) goes out once a session cookie exists. */
    private fun sendPendingError() {
        if (!hasSession()) return
        val cookieHeader = CookieManager.getInstance().getCookie(SalaLogic.HOME_URL)
        runCatching { worker.execute { AppErrorReport.flush(errorStore, cookieHeader) } }
    }

    private fun appVersionName(): String = runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull() ?: ""

    private fun signInBusy() = signInRunning || switching || BrowserSignIn.isOpen(pending, System.currentTimeMillis())

    /** Loads the page of a start (a launch, a sign-in that finished, a tapped notification) and starts the clock for it. */
    private fun openStart(url: String) {
        clearHistoryOnChat = false
        firstPageFinished = false
        main.removeCallbacks(startTimeout)
        main.postDelayed(startTimeout, SalaLogic.START_TIMEOUT_MS)
        web.loadUrl(url)
    }

    private fun showFailed(url: String?, failure: Boolean) {
        lowerCover()
        loadFailed = failure
        failedUrl = url
        main.removeCallbacks(startTimeout)
        failedScreen.visibility = View.VISIBLE
    }

    private fun hideFailed() {
        main.removeCallbacks(startTimeout)
        firstPageFinished = true
        failedScreen.visibility = View.GONE
    }

    // ---- the page's bridge: `window.salaApp.postMessage(string)`, sala origin only (the messages and rules are in SalaBridge)

    private fun installBridge(testUrl: String? = null) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            event("bridge: this WebView cannot take page messages, so the page cannot ask for a call or notifications")
            return
        }
        // the debug build's test server (TestPage.url) gets the same bridge, so the page enters its app mode the way it does in sala; null in the release build
        val origins = SalaBridge.ALLOWED_ORIGINS + listOfNotNull(testUrl?.let(TestPage::originOf))
        WebViewCompat.addWebMessageListener(web, SalaBridge.NAME, origins) { _, message, sourceOrigin, isMainFrame, page ->
            onBridgeMessage(message.data, sourceOrigin.toString(), isMainFrame) { answer -> page.postMessage(answer) }
        }
    }

    private fun onBridgeMessage(data: String?, origin: String, isMainFrame: Boolean, answer: (String) -> Unit) {
        if (!SalaBridge.senderAllowed(origin, isMainFrame)) {
            event("bridge: ignored a message from ${SalaLogic.redact(origin)} (main frame: $isMainFrame)")
            return
        }
        fun tell(id: Int, error: SalaBridge.PushError? = null) {
            if (!isDestroyed) answer(SalaBridge.pushReply(id, SalaPush.isOn(this), SalaPush.subscription(this), error))
        }
        when (val request = SalaBridge.parse(data)) {
            SalaBridge.Request.Call -> {
                event("bridge: the page asked for a call")
                startActivity(Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_CALL_REQUEST, true))
            }
            is SalaBridge.Request.PushStatus -> tell(request.id)
            is SalaBridge.Request.PushOn -> {
                event("bridge: the page asked for notifications")
                withNotificationPermission {
                    if (!SalaNotifications.allowed(this)) {
                        event("push: Android blocks this app's notifications")
                        tell(request.id, SalaBridge.PushError.BLOCKED)
                    } else {
                        SalaPush.register(this, request.key) { ok ->
                            if (!isDestroyed) event(if (ok) "push: registered" else "push: could not register")
                            tell(request.id, if (ok) null else SalaBridge.PushError.FAILED)
                        }
                    }
                }
            }
            is SalaBridge.Request.PushOff -> {
                SalaPush.turnOff(this)
                event("push: turned off")
                tell(request.id)
            }
            null -> event("bridge: ignored a message (${data?.length ?: 0} characters)") // its text is not logged: only the known messages are trusted
        }
    }

    /** Runs [then] at once when the notification permission is granted (or Android is too old to have it); otherwise asks first. */
    private fun withNotificationPermission(then: () -> Unit) {
        if (Build.VERSION.SDK_INT < 33 || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return then()
        awaitingPermission = then
        requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQUEST_NOTIFICATIONS)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQUEST_NOTIFICATIONS) return
        val then = awaitingPermission ?: return
        awaitingPermission = null
        then() // it looks again at whether notifications are allowed
    }

    // ---- native sign-in: nonce, Google account chooser, ID token, session cookie

    private fun hasSession() = !NativeSignIn.needsSignIn(CookieManager.getInstance().getCookie(SalaLogic.HOME_URL))

    /** True when [page] can be loaded now: there is a session, or it is a page of the debug build's test server, which has no sign-in (never in the release build). */
    private fun canLoad(page: String?) = hasSession() || (testOrigin != null && page?.startsWith("$testOrigin/") == true)

    private fun setSignInStatus(text: String) {
        signInStatus = text
        render()
    }

    private fun startSignIn(deliberate: Boolean) {
        lowerCover() // whatever comes of it (the account chooser, a button, a message) must be seen
        if (signInRunning || switching || isFinishing || isDestroyed) return
        when (SalaLogic.signInGate(deliberate, signedOut(), BrowserSignIn.isOpen(pending, System.currentTimeMillis()))) {
            SalaLogic.SignInGate.SIGNED_OUT -> return showSignedOut()
            SalaLogic.SignInGate.WAIT_WITH_BUTTON -> {
                setSignInStatus("signing in in the browser")
                signInButton.visibility = View.VISIBLE
                return
            }
            SalaLogic.SignInGate.START -> {}
        }
        if (BuildConfig.WEB_CLIENT_ID.isEmpty()) {
            setSignInStatus(NativeSignIn.NOT_SET_UP)
            event(NativeSignIn.NOT_SET_UP)
            signInButton.visibility = View.VISIBLE
            return
        }
        signInRunning = true
        signInButton.visibility = View.GONE
        setSignInStatus("signing in")
        event(NativeSignIn.Log.nonceRequested() + if (deliberate) " (on request)" else "")
        try {
            worker.execute {
                val reply = NativeSignIn.fetchNonce()
                main.post { onNonce(reply) }
            }
        } catch (_: RejectedExecutionException) {
            signInRunning = false
        }
    }

    private fun onNonce(reply: NativeSignIn.Reply) {
        if (isFinishing || isDestroyed) return
        if (reply is NativeSignIn.Reply.Failed && !BrowserSignIn.fallsBackToBrowser(reply)) return signInFailed(reply.failure)
        if (BrowserSignIn.fallsBackToBrowser(reply)) return startBrowserSignIn((reply as NativeSignIn.Reply.Failed).failure.message)
        reply as NativeSignIn.Reply.Nonce
        val nonce = reply.value
        val request = GetCredentialRequest.Builder()
            .addCredentialOption(GetSignInWithGoogleOption.Builder(BuildConfig.WEB_CLIENT_ID).setNonce(nonce).build())
            .build()
        event(NativeSignIn.Log.chooserOpened())
        CredentialManager.create(this).getCredentialAsync(
            this, request, CancellationSignal(), ContextCompat.getMainExecutor(this),
            object : CredentialManagerCallback<GetCredentialResponse, GetCredentialException> {
                override fun onResult(result: GetCredentialResponse) = onGoogleCredential(result, nonce)
                override fun onError(e: GetCredentialException) = signInFailed(NativeSignIn.fromCredentialError(e))
            },
        )
    }

    private fun onGoogleCredential(result: GetCredentialResponse, nonce: String) {
        val credential = result.credential
        val idToken = try {
            if (credential is CustomCredential && credential.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
                GoogleIdTokenCredential.createFrom(credential.data).idToken
            } else {
                null
            }
        } catch (e: GoogleIdTokenParsingException) {
            null
        }
        if (idToken == null) {
            return signInFailed(NativeSignIn.Failure(NativeSignIn.Kind.CREDENTIAL, "Google sign-in failed: the answer held no Google ID token (${credential.type})"))
        }
        event(NativeSignIn.Log.tokenReceived())
        try {
            worker.execute {
                val reply = NativeSignIn.exchange(idToken, nonce)
                main.post { onSession(reply) }
            }
        } catch (_: RejectedExecutionException) {
            signInRunning = false
        }
    }

    private fun onSession(reply: NativeSignIn.Reply) {
        if (isFinishing || isDestroyed) return
        if (reply !is NativeSignIn.Reply.Session) return signInFailed((reply as NativeSignIn.Reply.Failed).failure)
        val cookies = CookieManager.getInstance()
        for (cookie in reply.cookies) cookies.setCookie(SalaLogic.HOME_URL, cookie.header)
        cookies.flush()
        SalaLogic.setSignedOut(signedOutStore, false) // the only way out of the signed-out state
        signedOutScreen.visibility = View.GONE
        signInRunning = false
        lastSignInOkAt = System.currentTimeMillis()
        setSignInStatus("signed in")
        event(NativeSignIn.Log.cookiesSet(reply.cookies))
        openStartPage()
    }

    // ---- browser sign-in (the fallback of the native one, e.g. off the tailnet): Custom Tab, redirect, one-time code, pickup

    private fun startBrowserSignIn(why: String) {
        val next = BrowserSignIn.newPending(System.currentTimeMillis())
        pending = next
        signInRunning = false
        try {
            val start = Uri.parse(BrowserSignIn.startUrl(next))
            val defaultProvider = CustomTabsClient.getPackageName(this, null)
            val choice = SalaLogic.chooseAuthBrowser(customTabsProviders(defaultProvider)) { CustomTabsClient.isAuthTabSupported(this, it) }
            val authTab = choice.authTab
            event(BrowserSignIn.Log.browserChoice(choice, defaultProvider))
            // An ephemeral tab shares no cookies with Chrome: Chrome's Access login does not pass the sign-in silently, and nothing here ends it.
            val ephemeral = SalaLogic.ephemeralBrowsing(choice, defaultProvider) { CustomTabsClient.isEphemeralBrowsingSupported(this, it) }
            event(BrowserSignIn.Log.opened(why, authTab, ephemeral))
            if (authTab) {
                // Chrome's Auth Tab: a tab over this app, and the redirect comes back to onActivityResult with no "open in app" prompt. This is what
                // AuthTabIntent.launch does (data, redirect scheme, start); the activity is a plain Activity, so startActivityForResult stands in for the launcher.
                val tab = AuthTabIntent.Builder().setEphemeralBrowsingEnabled(ephemeral).build()
                tab.intent.setData(start)
                tab.intent.setPackage(choice.pkg)
                tab.intent.putExtra(AuthTabIntent.EXTRA_REDIRECT_SCHEME, BrowserSignIn.REDIRECT_SCHEME)
                @Suppress("DEPRECATION")
                authTabCode = SalaLogic.nextAuthTabCode(authTabCode) // alternates, so an older tab's result is told from this one's
                startActivityForResult(tab.intent, authTabCode)
            } else {
                CustomTabsIntent.Builder().setEphemeralBrowsingEnabled(ephemeral).build().launchUrl(this, start) // the redirect returns through the VIEW intent filter (onNewIntent)
            }
            setSignInStatus("signing in in the browser")
            if (!signedOut()) signInButton.visibility = View.VISIBLE // starts it again if the tab was closed (the signed-out screen has its own button)
        } catch (e: Exception) {
            pending = null
            signInFailed(NativeSignIn.Failure(NativeSignIn.Kind.UNEXPECTED, "could not open the browser ()"))
        }
    }

    /** The installed Custom Tabs providers (the manifest's `queries` shows them), Chrome and Chrome Beta named too in case a listing misses them. */
    private fun customTabsProviders(defaultProvider: String?): List<String> {
        val listed = packageManager.queryIntentServices(Intent("android.support.customtabs.action.CustomTabsService"), 0).mapNotNull { it.serviceInfo?.packageName }
        return (listOfNotNull(defaultProvider) + listed + listOf("com.android.chrome", "com.chrome.beta")).distinct()
    }

    private fun onRedirectIntent(intent: Intent) {
        val url = intent.dataString
        intent.data = null // a recreated screen must not read the same address twice
        onSignInStep(BrowserSignIn.onRedirect(url, pending, System.currentTimeMillis()))
    }

    private fun onAuthTabResult(resultCode: Int, data: Intent?) {
        val result = AuthTabIntent.AuthenticateUserResultContract().parseResult(resultCode, data)
        if (result.resultCode == AuthTabIntent.RESULT_CANCELED) event("sign-in: the auth tab was closed")
        onSignInStep(BrowserSignIn.onAuthResult(result.resultCode, result.resultUri?.toString(), pending, System.currentTimeMillis()))
    }

    private fun onSignInStep(step: BrowserSignIn.Step) {
        when (step) {
            is BrowserSignIn.Step.Ignore -> {
                event(BrowserSignIn.Log.redirectIgnored(step.why))
                if (!signedOut() && SalaLogic.ignoredRedirectShowsSignIn(hasSession(), signInRunning || switching, BrowserSignIn.isOpen(pending, System.currentTimeMillis()))) signInButton.visibility = View.VISIBLE
                if (hasSession() && web.url == null) openStartPage() // a cold start by a stray redirect still shows the page
            }
            is BrowserSignIn.Step.End -> {
                pending = null
                signInFailed(step.failure)
            }
            is BrowserSignIn.Step.Pickup -> {
                pending = null
                signInRunning = true
                signInButton.visibility = View.GONE
                setSignInStatus("signing in")
                event(BrowserSignIn.Log.pickupSent())
                try {
                    worker.execute {
                        val reply = BrowserSignIn.pickup(step.code, step.verifier)
                        main.post { onSession(reply) }
                    }
                } catch (_: RejectedExecutionException) {
                    signInRunning = false
                }
            }
        }
    }

    private fun signInFailed(failure: NativeSignIn.Failure) {
        signInRunning = false
        event(NativeSignIn.Log.failed(failure))
        setSignInStatus(if (failure.quiet) "not signed in" else failure.message)
        if (signedOut()) return showSignedOut() // the signed-out screen's own button is the way to try again
        signInButton.visibility = View.VISIBLE
    }

    /**
     * The page's log out (its request to /app-signin/signout, which expires the server's cookies): the app ends its own sala session too. It clears the WebView's
     * cookies (the sala cookies, gate cookies the browser sign-in left there included) and keeps the signed-out flag. It does not touch the phone's browser
     * (Chrome's Google and Cloudflare sessions), Credential Manager's account choice, or the server.
     */
    private fun onLogout() {
        if (isFinishing || isDestroyed) return
        event("logout: clearing the app's sala session")
        SalaLogic.setSignedOut(signedOutStore, true)
        pending = null // a browser sign-in left open must not come back as a session
        target.drop() // nor may a page asked for before the log out
        lastSignInOkAt = null
        // push stops first: the server is told while the cookie is still valid, then the phone's registration goes (the endpoint is never logged)
        val cookies = CookieManager.getInstance()
        val endpoint = SalaPush.subscription(this)?.endpoint
        val cookieHeader = cookies.getCookie(SalaLogic.HOME_URL)
        if (PushUnsubscribe.canSend(endpoint, cookieHeader)) {
            worker.execute {
                val result = PushUnsubscribe.post(endpoint!!, cookieHeader!!)
                runOnUiThread { event("logout: push unsubscribe $result") }
            }
        }
        SalaPush.suspend(this) // the owner did not turn notifications off: the wish stays and the next sign-in turns them back on
        cookies.removeAllCookies { cookies.flush() }
        showSignedOut()
    }

    /** The app's own signed-out screen: nothing signs in until its button is tapped. */
    private fun showSignedOut() {
        signInButton.visibility = View.GONE
        lowerCover()
        hideFailed() // the signed-out screen replaces it, never the other way round
        signedOutScreen.visibility = View.VISIBLE
        setSignInStatus("signed out")
    }

    /** "switch account": forget the chosen Google account, drop this app's sala session (the WebView's cookies only), and sign in again so the chooser shows. */
    private fun switchAccount() {
        if (signInRunning || switching) return
        switching = true
        event("switch account: clearing the app's sala session")
        val done = java.util.concurrent.atomic.AtomicBoolean(false)
        val proceed = Runnable {
            if (!done.compareAndSet(false, true)) return@Runnable
            switching = false
            if (isFinishing || isDestroyed) return@Runnable
            lastSignInOkAt = null
            startSignIn(deliberate = true)
        }
        // either step may fail or never call back: the 3 s fallback and the steps share one once-only flag
        main.postDelayed({
            if (!done.get()) event("switch account: a step did not answer, continuing")
            proceed.run()
        }, 3000)
        val cookies = CookieManager.getInstance()
        cookies.removeAllCookies {
            try {
                cookies.flush()
            } finally {
                CredentialManager.create(this).clearCredentialStateAsync(
                    ClearCredentialStateRequest(), CancellationSignal(), ContextCompat.getMainExecutor(this),
                    object : CredentialManagerCallback<Void?, ClearCredentialException> {
                        override fun onResult(result: Void?) = proceed.run()
                        override fun onError(e: ClearCredentialException) {
                            event("switch account: clearing Google's choice failed (${e.type})")
                            proceed.run()
                        }
                    },
                )
            }
        }
    }

    /** The WebView was sent to a web sign-in page (an expired session): the native sign-in runs instead of Google's blocked page. */
    private fun onSignInPage(url: String) {
        event("sign-in page blocked: ${SalaLogic.redact(url)}")
        lowerCover()
        if (SalaLogic.onSignInRequired(signedOut()) == SalaLogic.Start.SHOW_SIGNED_OUT) return showSignedOut()
        when (NativeSignIn.decideOnSignInPage(signInRunning || switching || BrowserSignIn.isOpen(pending, System.currentTimeMillis()), lastSignInOkAt, System.currentTimeMillis())) {
            NativeSignIn.NavDecision.START -> startSignIn(deliberate = false)
            NativeSignIn.NavDecision.ALREADY_RUNNING -> {}
            NativeSignIn.NavDecision.DID_NOT_TAKE -> {
                event(NativeSignIn.Log.notTaken())
                setSignInStatus("the server did not accept the session")
                signInButton.visibility = View.VISIBLE
            }
        }
    }

    private fun client() = object : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val url = request.url.toString()
            if (SalaLogic.isSignInNavigation(url)) {
                // never loaded in the WebView and never handed to another app: the Chrome tab signs in instead
                onSignInPage(url)
                return true
            }
            if (request.isForMainFrame && request.isRedirect) cover.redirected(url)
            // a link to an item or canvas on the board's browser address: the app's session is on the app's address, so it opens there
            val linked = if (request.isForMainFrame) SalaLogic.chatLinkPage(url) else null
            if (linked != null) {
                target.keep(linked)
                opened = null // a link inside the app: Back returns to the page it was on
                event("board link tapped")
                view.loadUrl(linked)
                return true
            }
            if (SalaLogic.staysInApp(url) || testOrigin?.let { url.startsWith("$it/") } == true) return false // the debug build's test server redirects too
            if (request.isRedirect) lowerCover() // the load ends here, the address goes outside
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                event("opened outside: ${SalaLogic.redact(url)}")
            } catch (e: Exception) {
                // the exception text of a failed VIEW intent carries the full address, so only its class is printed
                event("could not open outside: ${SalaLogic.redact(url)} (${e.javaClass.simpleName})")
            }
            return true
        }

        override fun onPageStarted(view: WebView, url: String?, favicon: android.graphics.Bitmap?) {
            pageUrl = url
            if (SalaLogic.isSignInNavigation(url)) {
                // a redirect that shouldOverrideUrlLoading did not see
                view.stopLoading()
                onSignInPage(url ?: "")
                return
            }
            status = "none reported (no HTTP error seen)"
            loadFailed = false
            target.loadStarted()
            render()
        }

        // only a page that is really on the screen: a load the sign-in cancelled never gets here
        override fun onPageCommitVisible(view: WebView, url: String?) {
            // after a server redirect (cover.redirected) the tapped page is on the screen under where it led: that is the address Back is asked of
            val tapped = cover.reached(url)
            target.shown(if (tapped) target.kept else url)
            val at = view.copyBackForwardList().currentIndex
            if (tapped) {
                opened = url?.let { OpenedPage(it) }
                lowerCover()
            }
            opened?.shown(url, at) // after the tap's limit or a retry the page shows with no cover to take down
        }

        override fun onPageFinished(view: WebView, url: String?) {
            pageUrl = url
            address = url ?: ""
            title = view.title ?: ""
            checkSignIn()
            if (!loadFailed) hideFailed() // a page that finished with an error keeps the screen
            if (clearHistoryOnChat && SalaLogic.isChatPage(url, testOrigin)) {
                clearHistoryOnChat = false
                view.clearHistory()
            }
            if (signIn == "no") hideSignInButtonIfNotAllowed() // a page that loaded without a sign-in redirect
            event("loaded ${SalaLogic.redact(address)}")
        }

        override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, errorResponse: WebResourceResponse) {
            if (!request.isForMainFrame) return
            target.loadFailed()
            status = "${errorResponse.statusCode} ${errorResponse.reasonPhrase ?: ""}".trim()
            event("http error on the main frame: $status")
            reportError(AppErrorReport.HTTP_ERROR, errorResponse.statusCode, request.url.toString())
            if (SalaLogic.failedLoadShows(true, request.url.toString(), errorResponse.statusCode, signedOutScreen.visibility == View.VISIBLE, signInBusy())) showFailed(request.url.toString(), failure = true)
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
            if (!request.isForMainFrame) return
            target.loadFailed()
            status = "load failed: ${error.description} (${error.errorCode})"
            event(status)
            reportError(AppErrorReport.LOAD_ERROR, error.errorCode, request.url.toString())
            if (SalaLogic.failedLoadShows(true, request.url.toString(), null, signedOutScreen.visibility == View.VISIBLE, signInBusy())) showFailed(request.url.toString(), failure = true)
        }

        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
            val url = request.url.toString()
            if (!SalaLogic.isSalaOrigin(url)) return null
            val path = request.url.path ?: return null
            if (SalaLogic.isLogoutRequest(url)) main.post { onLogout() } // the request itself goes on to the server
            if (path.startsWith("/__sala_image/")) {
                val image = path.removePrefix("/__sala_image/").toIntOrNull()?.let { served.remove(it) }
                    ?: return reply(404, "Not Found", "text/plain", ByteArray(0))
                return reply(200, "OK", image.first, image.second)
            }
            if (path == "/__sala_report") {
                val message = request.url.getQueryParameter("m") ?: ""
                main.post { reported(message) }
                return reply(200, "OK", "text/plain", ByteArray(0))
            }
            return null
        }
    }

    private fun reply(code: Int, reason: String, mime: String, bytes: ByteArray) =
        WebResourceResponse(mime, null, code, reason, mapOf("Cache-Control" to "no-store"), ByteArrayInputStream(bytes))

    private fun checkSignIn() {
        val marker = SalaLogic.signInMarker(address, title)
        signIn = if (marker == null) "no" else "YES ($marker)"
    }

    // ---- the page's file chooser

    private fun openFileChooser(callback: ValueCallback<Array<Uri>>, params: WebChromeClient.FileChooserParams) {
        CameraPhotos.deleteStale(photoFolder(), System.currentTimeMillis())
        val multiple = params.mode == WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE
        val media = FileChooserLogic.photoPickerMedia(params.acceptTypes)
        if (media != null && openPhotoPicker(callback, media, multiple)) return
        val photo = if (FileChooserLogic.offersCamera(params.acceptTypes)) newPhoto() else null
        val request = fileChooser.open { uris ->
            if (photo != null && uris?.contains(photo.uri) != true) photo.file.delete()
            callback.onReceiveValue(uris)
        }
        pendingPhoto = photo
        try {
            val intent = params.createIntent()
            // set here because createIntent may carry only the first accept type and no multiple selection
            val types = FileChooserLogic.mimeTypes(params.acceptTypes)
            intent.type = types.singleOrNull() ?: "*/*"
            if (types.size > 1) intent.putExtra(Intent.EXTRA_MIME_TYPES, types.toTypedArray()) else intent.removeExtra(Intent.EXTRA_MIME_TYPES)
            intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, multiple)
            val start = if (photo == null) intent else Intent.createChooser(intent, null).putExtra(Intent.EXTRA_INITIAL_INTENTS, arrayOf(cameraIntent(photo.uri)))
            @Suppress("DEPRECATION")
            startActivityForResult(start, request)
            event("file chooser: opened (${types.joinToString().ifEmpty { "any file" }}${if (photo != null) ", with camera" else ""})")
        } catch (e: Exception) {
            event("file chooser: could not open (${e.javaClass.simpleName})")
            fileChooser.finish(request, null)
        }
    }

    /**
     * Android's photo picker (a grid of the phone's photos and videos, Google Photos among its sources) for an input that takes only images and/or
     * videos. No camera here. False when it could not be opened: the caller then opens the documents chooser, and the page's callback is still unanswered.
     */
    private fun openPhotoPicker(callback: ValueCallback<Array<Uri>>, media: PhotoMedia, multiple: Boolean): Boolean {
        var abandoned = false
        val request = fileChooser.open { uris -> if (!abandoned) callback.onReceiveValue(uris) }
        pendingPhoto = null
        val type = when (media) {
            PhotoMedia.IMAGE -> ActivityResultContracts.PickVisualMedia.ImageOnly
            PhotoMedia.VIDEO -> ActivityResultContracts.PickVisualMedia.VideoOnly
            PhotoMedia.IMAGE_AND_VIDEO -> ActivityResultContracts.PickVisualMedia.ImageAndVideo
        }
        val what = "${media.name.lowercase().replace("_and_", "+")}, ${if (multiple) "multiple" else "single"}"
        return try {
            val picker = PickVisualMediaRequest(type)
            val intent = if (multiple) ActivityResultContracts.PickMultipleVisualMedia().createIntent(this, picker)
            else ActivityResultContracts.PickVisualMedia().createIntent(this, picker)
            @Suppress("DEPRECATION")
            startActivityForResult(intent, request)
            event("file chooser: opened (photo picker, $what)")
            true
        } catch (e: Exception) {
            event("file chooser: photo picker could not open (${e.javaClass.simpleName}), using the documents chooser")
            abandoned = true
            fileChooser.cancel()
            false
        }
    }

    private fun photoFolder() = File(cacheDir, CameraPhotos.FOLDER)

    /** Null when the file cannot be made (a full disk): the chooser then opens without the camera. */
    private fun newPhoto(): Photo? = try {
        val file = CameraPhotos.create(photoFolder())
        Photo(file, FileProvider.getUriForFile(this, "$packageName.files", file))
    } catch (e: IOException) {
        event("file chooser: no camera (${e.javaClass.simpleName})")
        null
    }

    // No CAMERA permission: the camera app takes the picture. An app that declares it must hold it before it may send this intent.
    private fun cameraIntent(output: Uri) = Intent(MediaStore.ACTION_IMAGE_CAPTURE)
        .putExtra(MediaStore.EXTRA_OUTPUT, output)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        .apply { clipData = ClipData.newRawUri("photo", output) }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (SalaLogic.isAuthTabCode(requestCode)) {
            if (SalaLogic.isStaleAuthTabResult(requestCode, authTabCode)) return event("sign-in: ignored the result of an older auth tab")
            return onAuthTabResult(resultCode, data)
        }
        val clip = data?.clipData
        val clipUris = if (clip == null) emptyList() else List(clip.itemCount) { clip.getItemAt(it).uri?.toString() }
        val photo = pendingPhoto
        val picked = FileChooserLogic.answer(resultCode == RESULT_OK, photo?.uri?.toString(), photo?.file?.length() ?: 0, data?.dataString, clipUris, packageName)
        val uris = if (picked.isEmpty()) null else picked.map(Uri::parse).toTypedArray()
        if (fileChooser.finish(requestCode, uris)) event("file chooser: ${picked.size} file(s) picked")
    }

    // ---- keyboard images

    /** Runs on the keyboard's thread, not the main one (WebView gives its input connection a thread of its own), so every log line is posted. */
    private fun onCommit(info: InputContentInfoCompat, flags: Int): Boolean {
        val mime = if (info.description.mimeTypeCount > 0) info.description.getMimeType(0) else "unknown"
        fun note(text: String) = main.post { event(text) }
        fun release() {
            try { info.releasePermission() } catch (_: Exception) {}
        }
        try {
            if (flags and InputConnectionCompat.INPUT_CONTENT_GRANT_READ_URI_PERMISSION != 0) info.requestPermission()
        } catch (e: Exception) {
            note("ime: error requestPermission failed: $e")
            return false
        }
        try {
            worker.execute {
                try {
                    val bytes = contentResolver.openInputStream(info.contentUri)?.use { SalaLogic.readCapped(it) }
                    main.post {
                        if (bytes == null) {
                            event("ime: error image over ${SalaLogic.MAX_IMAGE_BYTES} bytes or unreadable, mime=$mime")
                        } else {
                            event("ime: commitContent mime=$mime size=${bytes.size}")
                            deliver(bytes, mime)
                        }
                    }
                } catch (e: Exception) {
                    note("ime: error $e")
                } finally {
                    release()
                }
            }
        } catch (_: RejectedExecutionException) {
            release()
            note("ime: error executor closed")
            return false
        }
        return true
    }

    private fun deliver(bytes: ByteArray, mime: String) {
        if (!SalaLogic.isSalaOrigin(web.url)) {
            event("ime: error not pasted, the page is not on the sala origin")
            return
        }
        val source = when (SalaLogic.handoff(bytes.size)) {
            SalaLogic.Handoff.TOO_LARGE -> { event("ime: error image too large (${bytes.size} bytes)"); return }
            SalaLogic.Handoff.INLINE -> SalaLogic.inlineSource(Base64.encodeToString(bytes, Base64.NO_WRAP))
            SalaLogic.Handoff.SERVED -> {
                val id = ++serial
                served[id] = mime to bytes
                SalaLogic.servedSource(id)
            }
        }
        val script = SalaLogic.pasteScript(source, JSONObject.quote(SalaLogic.imageName(mime)), JSONObject.quote(mime))
        awaitingReport++
        web.evaluateJavascript(script, null)
        main.postDelayed({
            if (awaitingReport > 0) {
                awaitingReport = 0
                event("ime: error no report from the page after 8 s (script blocked or page not on the sala origin?)")
            }
        }, 8000)
    }

    private fun reported(message: String) {
        if (awaitingReport > 0) awaitingReport--
        event("ime: $message")
    }

    // ---- probe bar

    private fun event(text: String) {
        // same text as the probe bar, which never holds an ID token, nonce or cookie value: `adb logcat -s SalaApp` shows the whole trail
        Log.i("SalaApp", text)
        lines.add(clock.format(Date()) + " " + text)
        while (lines.size > 200) lines.removeAt(0)
        render()
    }

    private fun report(all: Boolean): String {
        val head = "address: ${SalaLogic.redact(address)}\ntitle: $title\nmain-frame HTTP status: $status\nwebview: $version\nsign-in or blocked page: $signIn\nnative sign-in: $signInStatus\n"
        return head + (if (all) lines else lines.takeLast(8)).joinToString("\n")
    }

    private fun render() {
        probeText.text = report(false)
    }

    private fun copyReport() {
        val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("probe report", report(true)))
        event("report copied (${lines.size} lines)")
    }

    private fun setPanel(open: Boolean) {
        panelOpen = open
        panel.visibility = if (open) View.VISIBLE else View.GONE
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (SalaLogic.panelBackConsumed(panelOpen)) setPanel(false)
        else if (backToChat()) return
        else if (web.canGoBack()) web.goBack() else @Suppress("DEPRECATION") super.onBackPressed()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        runPendingStart() // what is saved must be the page, not a screen still waiting to restore it
        super.onSaveInstanceState(outState)
        web.saveState(outState)
        target.kept?.let { outState.putString(STATE_TARGET, it) }
        opened?.let { from ->
            outState.putString(STATE_OPENED, from.page)
            from.index?.let { outState.putInt(STATE_OPENED_AT, it) }
        }
    }

    override fun onDestroy() {
        updater.close()
        worker.shutdownNow()
        main.removeCallbacksAndMessages(null)
        fileChooser.cancel() // before the WebView goes: its callback must still be answered
        web.destroy()
        super.onDestroy()
    }
}

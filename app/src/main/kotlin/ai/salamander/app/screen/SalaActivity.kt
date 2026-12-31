package ai.salamander.app.screen

import ai.salamander.app.Prefs
import ai.salamander.app.PrefsKeyValue
import ai.salamander.app.R
import ai.salamander.app.core.Logs
import ai.salamander.app.files.AndroidChooser
import ai.salamander.app.push.closeHandledNotices
import ai.salamander.app.signin.AndroidSignInDevice
import ai.salamander.app.signin.BrowserSignIn
import ai.salamander.app.signin.ForgettingDevice
import ai.salamander.app.signin.SignInController
import ai.salamander.app.update.AppUpdate
import ai.salamander.app.update.ScreenUpdates
import ai.salamander.app.update.UpdateBridge
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.WindowManager
import android.webkit.CookieManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import java.util.concurrent.Executors

/**
 * The launcher screen: sala in a full-screen WebView, a hidden probe panel, native Google sign-in,
 * keyboard images pasted into the page, and the `salaApp` bridge through which the page can ask for
 * a call and control the app's notifications (see [SalaBridge]). The call itself is [MainActivity]
 * and the call classes; this package is the only part of the app that uses the network.
 * This class builds the parts and forwards the lifecycle to them.
 */
class SalaActivity :
    ComponentActivity(),
    SalaViews.Actions {
    companion object {
        /** A tapped notification's page, an address on the sala origin (SalaNotifications). */
        const val EXTRA_OPEN = "hp.ops.calltest.sala.OPEN"
    }

    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val later = HandlerLater(main)
    private val signInStore = PrefsKeyValue(this, Prefs.BROWSER_SIGNIN)

    // the signed-out flag has its own file, so a swiped-away app starts signed out as well
    private val signedOutStore = PrefsKeyValue(this, Prefs.APP_STATE)

    private lateinit var web: KeyboardWebView
    private lateinit var views: SalaViews
    private lateinit var probe: ProbeLog
    private lateinit var router: StartRouter
    private lateinit var signIn: SignInController
    private lateinit var reporter: ErrorReporter
    private lateinit var bridge: AndroidBridgeHost
    private lateinit var chooser: AndroidChooser
    private lateinit var photos: PhotoDelivery
    private val chooserStore = PrefsKeyValue(this, Prefs.FILE_CHOOSER)
    private lateinit var updates: ScreenUpdates

    @Volatile private var onScreen = false // Android's install question is a window over this one

    // paused since the last resume. Set one main-loop turn late: the pause Android makes only to
    // hand a resumed screen an intent must not count
    private var covered = false
    private val noteCovered = Runnable { covered = true }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        web = KeyboardWebView(this)
        build()
        setContentView(views.root)
        onBackPressedDispatcher.addCallback(this, back)
        configureWeb()

        val testUrl = TestPage.url(intent) // always null in the release build
        router.testOrigin = testUrl?.let(TestPage::originOf)
        bridge.install(web, testUrl)
        val testSite = TestPage.updateSite(intent) // always null in the release build
        updates = ScreenUpdates(
            this,
            main,
            anonymous = {
                testSite != null || AppUpdate.goesAnonymous(
                    signIn.hasSession(),
                    signIn.signedOut(),
                    views.signInButtonShown,
                )
            },
            visible = { onScreen },
            site = testSite ?: SalaLogic.HOME_URL,
            onState = ::onUpdateState,
        )
        // a download kept from before shows at once
        onUpdateState(updates.updater.state, updates.updater.installedName)
        if (testSite != null) views.showSignInUpdate()
        web.addJavascriptInterface(updates.bridge { router.pageUrl }, UpdateBridge.NAME)
        probe.render()
        deleteSharedPreferences(Prefs.RETIRED_SIGNIN_PENDING)
        reporter.sendPending(signIn.hasSession())
        val how = if (savedInstanceState == null) "fresh" else "restored"
        val cookie = if (signIn.hasSession()) "yes" else "no"
        probe.event("created ($how), session cookie: $cookie")
        chooser.resume(savedInstanceState != null)
        router.begin(savedInstanceState, intent, web, main, testUrl) { onRedirectIntent(intent) }
    }

    private fun build() {
        probe = ProbeLog({ Log.i(Logs.SALA, it) }) { views.showProbe(it) }
        val log = probe::event
        views = SalaViews(this, web, this)
        reporter = ErrorReporter(
            store = { errorStore },
            cookie = { CookieManager.getInstance().getCookie(SalaLogic.HOME_URL) },
            background = { task -> runCatching { worker.execute(task) } },
            appVersion = { appVersionName() ?: "" },
            sdk = Build.VERSION.SDK_INT,
        )
        router = StartRouter(
            WebPageView(web),
            views,
            later,
            log,
            reporter::report,
            alive = { !isFinishing && !isDestroyed },
            signIn = { signIn },
        )
        val device = AndroidSignInDevice(this, worker, main, log) { code, url ->
            signIn.onAuthResult(code, url)
        }
        signIn = SignInController(
            ForgettingDevice(device) { chooser.record.forget() },
            views,
            router,
            later,
            log,
            { probe.signInStatus = it },
            signInStore,
            signedOutStore,
        )
        bridge = AndroidBridgeHost(this, log)
        photos = PhotoDelivery(
            page = ComposerPage(
                url = { web.url },
                testOrigin = { router.testOrigin },
                evaluate = { script, answer -> web.evaluateJavascript(script) { answer(it) } },
            ),
            later = later,
            words = PhotoWords(
                notAttached = getString(R.string.not_attached),
                attaching = getString(R.string.attaching_photo),
                waiting = getString(R.string.photo_waiting),
            ),
            aloud = { Toast.makeText(this, it, Toast.LENGTH_LONG).show() },
            log = log,
        )
        chooser = AndroidChooser(this, log, chooserStore, photos)
    }

    private val errorStore by lazy { AppErrorReport.Store(filesDir) }

    private fun configureWeb() {
        val log = probe::event
        val paste = ImagePaste({ web.url }, { web.evaluateJavascript(it, null) }, later, log)
        val images = KeyboardImages(contentResolver, worker, main, paste, log)
        web.log = { text -> main.post { log(text) } }
        web.onImage = images::onCommit
        val rules = PageRules(
            router,
            probe,
            signIn,
            reporter,
            paste,
            openOutside = { url ->
                val view = Intent(Intent.ACTION_VIEW, Uri.parse(url))
                startActivity(view.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            },
            onMain = { task -> main.post(task) },
        )
        probe.version = configureSalaWeb(web, appVersionName(), rules, chooser, photos)
    }

    private fun appVersionName(): String? =
        runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull()

    private fun onRedirectIntent(intent: Intent) {
        val url = intent.dataString
        intent.data = null // a recreated screen must not read the same address twice
        signIn.onRedirect(url)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // A notification, a link or the icon puts this screen over Android's install question
        // without stopping it, so no onStart follows. A screen that was not covered is left alone:
        // there the question was answered and the install may be running.
        if (covered) updates.updater.onReturn()
        if (BrowserSignIn.isRedirect(intent.dataString)) {
            router.runPendingStart()
            onRedirectIntent(intent)
        } else {
            router.askedPage(intent)?.let(router::tapped)
        }
    }

    // ---- the lifecycle

    override fun onStart() {
        super.onStart()
        onScreen = true
        if (::updates.isInitialized) updates.updater.onReturn()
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
        // a quiet check when the screen comes up, never an install without the tap
        if (signIn.hasSession() && !isFinishing) updates.updater.check(manual = false)
        signIn.hideButtonIfNotAllowed()
        if (signIn.hasSession()) {
            closeHandledNotices(this, worker) {
                CookieManager.getInstance().getCookie(SalaLogic.HOME_URL)
            }
        }
    }

    private val back = object : OnBackPressedCallback(true) {
        override fun handleOnBackPressed() {
            if (SalaLogic.panelBackConsumed(views.menuOpen)) {
                views.menuOpen = false
            } else {
                router.back(::leave)
            }
        }
    }

    /** Nothing of the screen's own to go back to: what Android does with Back without this. */
    private fun leave() {
        back.isEnabled = false
        onBackPressedDispatcher.onBackPressed()
        back.isEnabled = true
    }

    override fun onSaveInstanceState(outState: Bundle) {
        router.runPendingStart() // what is saved must be the page, not a screen waiting for it
        super.onSaveInstanceState(outState)
        web.saveState(outState)
        router.save(outState)
    }

    override fun onDestroy() {
        updates.updater.close()
        worker.shutdownNow()
        main.removeCallbacksAndMessages(null)
        chooser.inputGone() // before the WebView goes: its callback must still be answered
        web.destroy()
        super.onDestroy()
    }

    private fun onUpdateState(state: AppUpdate.State, installedName: String) {
        probe.event("update: ${state.javaClass.simpleName}")
        views.showUpdate(state, installedName)
    }

    // ---- what the views ask (SalaViews.Actions)

    override fun copyReport() {
        val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("probe report", probe.report(true)))
        probe.event("report copied (${probe.size} lines)")
    }

    override fun switchAccount() = signIn.switchAccount()

    override fun signIn() = signIn.start(deliberate = true)

    override fun toggleMenu() {
        views.menuOpen = SalaLogic.panelToggled(views.menuOpen)
    }

    override fun retry() {
        probe.event("retry: the person tapped retry")
        reporter.retry()
        router.retry()
    }

    override fun update() = updates.updater.tap()

    override fun cancelUpdate() = updates.updater.cancelDownload()
}

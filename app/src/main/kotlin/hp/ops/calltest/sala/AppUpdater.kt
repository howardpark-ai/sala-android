package hp.ops.calltest.sala

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.webkit.CookieManager
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

/**
 * The Android half of the app's own update (rules and transfers: [AppUpdate]). One per [SalaActivity]. It never installs by itself: the check only
 * says what exists, the download starts on a tap on the menu's button, and the system's own Install screen is the last tap. No service, no timer.
 * A download that ends while the app is not on the screen is kept (also across a restart) and waits for a tap on Install, since Android does not let
 * an app open its question from the background.
 *
 *  1. check: GET /app-update/latest with the WebView's session cookie (on the sign-in screen: with no cookie at all).
 *  2. tap Update: when Android does not yet allow this app to install packages, the Settings page for that opens (the tap after it goes on).
 *  3. download into cache/app-update, size and sha256 against the note.
 *  4. the downloaded APK's signing certificate must be the installed app's, and it must be this package at the published version code.
 *  5. PackageInstaller session (full install), committed with a PendingIntent to [UpdateResultReceiver]; the system asks for the user's confirmation.
 * Every step logs one line under the tag [AppUpdate.TAG]; no cookie, URL query or key is ever logged.
 */
class AppUpdater(
    private val context: Context,
    private val onState: (AppUpdate.State) -> Unit,
    private val onNotice: (AppUpdate.Note) -> Unit,
    /** True on the sign-in screen (no session): the two update GETs then go without any cookie. With a session nothing changes. */
    private val anonymous: () -> Boolean = { false },
    /** Whether the screen is at least partly visible: only then may Android's question be opened. */
    private val visible: () -> Boolean = { true },
    /** The check build's own test server (TestPage), else sala. The session cookie only ever goes to sala. */
    private val site: String = SalaLogic.HOME_URL,
) {
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    @Volatile // read by the page bridge's thread
    var state: AppUpdate.State = AppUpdate.State.Idle
        private set

    val installedName: String get() = installed()?.versionName ?: "?"
    val installedCode: Int get() = installed()?.longVersionCode?.toInt() ?: 0

    init {
        active = this
        restore()
    }

    /** A kept download of a version still above the installed one comes back as ready; anything else left by an earlier process is deleted. */
    private fun restore() {
        val name = prefs.getString(KEPT_NAME, null)
        val file = keptFile()
        val note = if (name == null) null else AppUpdate.Note(prefs.getInt(KEPT_CODE, 0), name, prefs.getLong(KEPT_SIZE, 0), prefs.getString(KEPT_SHA, "") ?: "")
        if (note != null && file != null && AppUpdate.isNewer(note, installedCode) && file.length() == note.size) {
            file.parentFile?.listFiles()?.filter { it != file }?.forEach { it.delete() }
            runs.set(maxOf(runs.get(), file.name.filter(Char::isDigit).toLongOrNull() ?: 0))
            state = AppUpdate.State.ReadyToInstall(note) // the activity reads it once it is built: no callback from a constructor
        } else deleteDownload()
    }

    private fun keep(file: File, note: AppUpdate.Note) {
        prefs.edit().putString(KEPT_FILE, file.name).putInt(KEPT_CODE, note.versionCode).putString(KEPT_NAME, note.versionName)
            .putLong(KEPT_SIZE, note.size).putString(KEPT_SHA, note.sha256).apply()
    }

    private fun keptFile(): File? = prefs.getString(KEPT_FILE, null)?.let { File(File(context.cacheDir, FOLDER), it) }

    @Volatile private var closed = false
    @Volatile private var session = -1 // the committed session whose answer is awaited
    private var cancel = AppUpdate.Cancel()

    fun close() {
        closed = true
        cancel.cancel() // ends a download that is blocked in a read; the worker deletes its own file
        if (active === this) active = null
        worker.shutdownNow()
        main.removeCallbacksAndMessages(null)
    }

    private fun busy() = state is AppUpdate.State.Checking || state is AppUpdate.State.Downloading || state is AppUpdate.State.Verifying

    private fun set(next: AppUpdate.State) {
        main.post {
            if (!closed) setNow(next)
        }
    }

    /** On the main thread only: the state is the new one before the next tap can arrive (a second tap on Update must see Downloading). */
    private fun setNow(next: AppUpdate.State) {
        state = next
        onState(next)
    }

    /** A step of a download: dropped once that download was canceled. */
    private fun set(token: AppUpdate.Cancel, next: AppUpdate.State) {
        main.post {
            if (!closed && !token.cancelled) setNow(next)
        }
    }

    private fun log(text: String) {
        Log.i(AppUpdate.TAG, text)
    }

    private fun cookies(): String? = if (site == SalaLogic.HOME_URL) CookieManager.getInstance().getCookie(site) else null

    private fun installed(): PackageInfo? = try {
        context.packageManager.getPackageInfo(context.packageName, 0)
    } catch (_: PackageManager.NameNotFoundException) {
        null
    }

    private fun run(task: () -> Unit) {
        try {
            worker.execute {
                try {
                    task()
                } catch (e: Exception) {
                    log("stopped: ${e.javaClass.simpleName}") // the class only: a message could quote an address
                    main.post {
                        // a step of an update that threw says so with the button again; a canceled one stays canceled
                        val note = AppUpdate.noteOf(state)
                        if (!closed && state !is AppUpdate.State.Canceled) {
                            setNow(AppUpdate.State.Error(if (note == null) AppUpdate.Problem.CHECK_FAILED else AppUpdate.Problem.DOWNLOAD_FAILED, note))
                        }
                    }
                }
            }
        } catch (_: RejectedExecutionException) {
            // the screen is gone
        }
    }

    // ---- 1. check

    /** The menu's own check ([manual]: tapped, the answer is always shown) or the quiet one when the screen opens or resumes (an error stays out of sight). */
    fun check(manual: Boolean) {
        // Installing stays: the sidebar asks for a check each time it opens, and that must not replace what is under way. A kept download stays
        // too, unless the server offers a newer version than it
        if (busy() || state is AppUpdate.State.Installing) return
        val kept = (state as? AppUpdate.State.ReadyToInstall)?.note
        val now = System.currentTimeMillis()
        if (!manual && !AppUpdate.autoCheckDue(now, prefs.getLong(LAST_CHECK, 0))) return
        log("check start (${if (manual) "tapped" else "automatic"}, installed $installedName code $installedCode)")
        if (manual && kept == null) setNow(AppUpdate.State.Checking)
        val started = state
        val unsigned = anonymous()
        run {
            val answer = AppUpdate.fetchLatest(site = site, cookies = if (unsigned) null else cookies(), log = ::log, anonymous = unsigned)
            if (answer is AppUpdate.Check.Latest) log("latest: ${answer.note.versionName} code ${answer.note.versionCode}, ${answer.note.size} bytes")
            val outcome = AppUpdate.checkOutcome(answer, manual, installedCode)
            // the time is kept only for a check the server answered: an offline or signed out try must not hold back the next automatic one
            if (outcome.answered && !unsigned) prefs.edit().putLong(LAST_CHECK, now).apply()
            val next = outcome.state
            log("decision: ${next?.javaClass?.simpleName ?: "unchanged"}")
            main.post {
                if (closed) return@post
                val applied = when {
                    next == null -> null
                    kept == null -> AppUpdate.applyCheckResult(state, started, next)
                    state === started && AppUpdate.supersedes(kept, next) -> next.also {
                        log("newer than the kept file: the file is dropped")
                        deleteDownload()
                    }
                    else -> null
                }
                if (next != null && applied == null) log("decision dropped: the menu is at ${state.javaClass.simpleName}")
                if (applied != null) setNow(applied)
                // the toast points at sala's sidebar: the sign-in screen has none, and a version noticed there must still be told once signed in
                if (!unsigned && applied is AppUpdate.State.Available && AppUpdate.noticeDue(applied.note.versionCode, installedCode, prefs.getInt(LAST_NOTICED, 0))) {
                    onNotice(applied.note)
                    prefs.edit().putInt(LAST_NOTICED, applied.note.versionCode).apply() // after the toast: a notice that never showed is tried again
                }
            }
        }
    }

    // ---- 2. the button: Check, or Update

    fun tap() {
        when (val now = state) {
            is AppUpdate.State.Installing -> if (now.askable) installKept(now.note) else afterInstall(now.note)
            else -> when (AppUpdate.tapAction(now)) {
                AppUpdate.Tap.UPDATE -> AppUpdate.noteOf(now)?.let(::update)
                AppUpdate.Tap.INSTALL -> AppUpdate.noteOf(now)?.let(::installKept)
                AppUpdate.Tap.CHECK -> check(manual = true)
                AppUpdate.Tap.NONE -> Unit
            }
        }
    }

    /** The system's Install screen was dismissed, or the app was replaced: ask the installed version again, no network. */
    private fun afterInstall(note: AppUpdate.Note) {
        log("check while installing: installed code $installedCode")
        val next = AppUpdate.afterInstallCheck(note, installedCode)
        setNow(if (next is AppUpdate.State.Available && keptFile()?.isFile == true) AppUpdate.State.ReadyToInstall(note) else next)
    }

    /** The screen is back after being left: an install still waiting may have lost Android's question, which gives no answer. */
    fun onReturn() {
        val now = state as? AppUpdate.State.Installing ?: return
        log("back while installing: offering Install again")
        setNow(AppUpdate.State.Installing(now.note, askable = true))
    }

    /** Cancel on the strip, while the download runs. */
    fun cancelDownload() {
        val now = state as? AppUpdate.State.Downloading ?: return
        log("download canceled by the user")
        cancel.cancel()
        setNow(AppUpdate.State.Canceled(now.note))
    }

    private fun installKept(note: AppUpdate.Note) {
        if (!context.packageManager.canRequestPackageInstalls()) return update(note) // opens Settings
        val file = keptFile()
        val token = AppUpdate.Cancel()
        cancel = token
        setNow(AppUpdate.State.Verifying(note))
        run {
            if (file == null || !AppUpdate.fileMatches(file, note)) {
                deleteDownload()
                return@run set(AppUpdate.State.Error(AppUpdate.Problem.DOWNLOAD_CORRUPT, note))
            }
            val refused = verify(file, note)
            if (refused != null) {
                deleteDownload()
                return@run set(AppUpdate.State.Error(refused, note))
            }
            install(file, note, token)
        }
    }

    private fun update(note: AppUpdate.Note) {
        if (!context.packageManager.canRequestPackageInstalls()) {
            log("install permission missing: opening Settings")
            setNow(AppUpdate.State.NeedsInstallPermission(note))
            val settings = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try {
                context.startActivity(settings)
            } catch (e: Exception) {
                log("Settings did not open (${e.javaClass.simpleName})")
            }
            return
        }
        log("update tapped: ${note.versionName}")
        setNow(AppUpdate.State.Downloading(note, 0)) // at once: a second tap must find Downloading, not Available
        val token = AppUpdate.Cancel()
        cancel = token
        deleteDownload() // an older kept file is of no further use
        val file = downloadFile()
        val unsigned = anonymous()
        run {
            var lastPercent = -1L
            val result = AppUpdate.download(site = site, cookies = if (unsigned) null else cookies(), anonymous = unsigned, note = note, target = file, log = ::log, cancel = token, progress = { bytes ->
                val percent = bytes * 100 / note.size
                if (percent != lastPercent) {
                    lastPercent = percent
                    set(token, AppUpdate.State.Downloading(note, bytes))
                }
            })
            val problem = when (result) {
                AppUpdate.Download.Done -> null
                AppUpdate.Download.NotSignedIn -> AppUpdate.Problem.NOT_SIGNED_IN
                AppUpdate.Download.Corrupt -> AppUpdate.Problem.DOWNLOAD_CORRUPT
                is AppUpdate.Download.Failed -> AppUpdate.Problem.DOWNLOAD_FAILED
                AppUpdate.Download.Cancelled -> return@run
            }
            if (problem != null) return@run set(token, AppUpdate.State.Error(problem, note))
            if (closed || token.cancelled) return@run file.delete().let { }
            set(token, AppUpdate.State.Verifying(note))
            val refused = verify(file, note)
            if (refused != null) {
                file.delete()
                return@run set(token, AppUpdate.State.Error(refused, note))
            }
            if (token.cancelled) return@run file.delete().let { }
            keep(file, note)
            if (!visible()) {
                log("downloaded while away: waiting for a tap on Install")
                return@run set(token, AppUpdate.State.ReadyToInstall(note))
            }
            install(file, note, token)
        }
    }

    // ---- 4. the signer

    private fun signerHashes(info: PackageInfo?): Set<String> {
        val signing = info?.signingInfo ?: return emptySet()
        val signers = signing.apkContentsSigners ?: return emptySet()
        return signers.map { AppUpdate.sha256Hex(it.toByteArray()) }.toSet()
    }

    @Suppress("DEPRECATION") // longVersionCode needs API 28, the flag below exists since 28: minSdk is 29
    private fun verify(file: File, note: AppUpdate.Note): AppUpdate.Problem? {
        val pm = context.packageManager
        val flags = PackageManager.GET_SIGNING_CERTIFICATES
        val archive = pm.getPackageArchiveInfo(file.path, flags)
        val own = pm.getPackageInfo(context.packageName, flags)
        val problem = AppUpdate.verifyArchive(
            archivePackage = archive?.packageName,
            archiveCode = archive?.longVersionCode ?: 0,
            ownPackage = context.packageName,
            noteCode = note.versionCode,
            installedCode = own.longVersionCode,
            installedSigners = signerHashes(own),
            archiveSigners = signerHashes(archive),
        )
        log("cert: ${if (problem == null) "ok" else "bad (not this app, not at the published version code above the installed one, or another signer)"}")
        return problem
    }

    // ---- 5. the session

    private fun install(file: File, note: AppUpdate.Note, token: AppUpdate.Cancel) {
        if (closed || token.cancelled) return
        val installer = context.packageManager.packageInstaller
        for (old in installer.mySessions) abandon(context, old.sessionId) // a leftover of an earlier try
        var id = -1
        try {
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
            params.setAppPackageName(context.packageName)
            params.setSize(file.length())
            id = installer.createSession(params)
            installer.openSession(id).use { session ->
                file.inputStream().use { input ->
                    session.openWrite("update.apk", 0, file.length()).use { out ->
                        input.copyTo(out)
                        session.fsync(out)
                    }
                }
                val result = Intent(context, UpdateResultReceiver::class.java).setAction(UpdateResultReceiver.ACTION)
                // mutable: the system adds the status and the confirm intent to it
                val pending = PendingIntent.getBroadcast(context, id, result, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
                if (closed) throw IOException("the screen is gone") // abandoned and deleted below, nothing is committed
                this.session = id
                session.commit(pending.intentSender)
            }
            log("session committed ($id)")
            set(token, AppUpdate.State.Installing(note))
        } catch (e: Exception) {
            // any failure of the session API (IOException, SecurityException, IllegalState/Argument): no session and no file are left behind
            log("install refused: session ${e.javaClass.simpleName}")
            if (id >= 0) abandon(context, id)
            deleteDownload()
            if (!closed) set(AppUpdate.State.Error(AppUpdate.Problem.INSTALL_REFUSED, note))
        }
    }

    /** A name of its own per run: an old run that is still winding down never shares a file with a new one. */
    private fun downloadFile() = File(File(context.cacheDir, FOLDER), "update-${runs.incrementAndGet()}.apk")

    private fun deleteDownload() {
        forget(context)
    }

    private fun onResult(status: Int, message: String? = null) {
        val note = (state as? AppUpdate.State.Installing)?.note
        log("result: status $status ${AppUpdate.logMessage(message)}")
        when {
            status == PackageInstaller.STATUS_SUCCESS -> {
                deleteDownload()
                set(AppUpdate.State.UpToDate)
            }
            !AppUpdate.installRefused(status, message) -> {
                if (note != null) set(AppUpdate.State.ReadyToInstall(note, canceled = true)) // the file stays for the next tap
            }
            else -> {
                deleteDownload()
                set(AppUpdate.State.Error(AppUpdate.Problem.INSTALL_REFUSED, note))
            }
        }
    }

    companion object {
        private const val PREFS = "app_update"
        private const val LAST_CHECK = "last_check_at"
        private const val LAST_NOTICED = "last_noticed_code"
        private const val FOLDER = "app-update"
        private const val KEPT_FILE = "kept_file"
        private const val KEPT_CODE = "kept_code"
        private const val KEPT_NAME = "kept_name"
        private const val KEPT_SIZE = "kept_size"
        private const val KEPT_SHA = "kept_sha256"

        /** Sessions this process gave up: their late answers say nothing about the current one. */
        private val abandoned = java.util.concurrent.ConcurrentHashMap.newKeySet<Int>()

        private fun abandon(context: Context, id: Int) {
            abandoned.add(id)
            try { context.packageManager.packageInstaller.abandonSession(id) } catch (_: Exception) { }
        }

        private fun forget(context: Context) {
            File(context.cacheDir, FOLDER).deleteRecursively()
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .remove(KEPT_FILE).remove(KEPT_CODE).remove(KEPT_NAME).remove(KEPT_SIZE).remove(KEPT_SHA).apply()
        }

        private val runs = java.util.concurrent.atomic.AtomicLong()

        @Volatile
        private var active: AppUpdater? = null

        /** From [UpdateResultReceiver]: the system's answer to the committed session. */
        fun handleResult(context: Context, intent: Intent) {
            val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
            val id = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
            val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
            if (id in abandoned) return
            if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                val screen = active
                if (screen == null || !screen.visible() || screen.state is AppUpdate.State.Canceled) {
                    // Android drops an activity started from the background without a word: keep the file and ask on the next tap instead
                    Log.i(AppUpdate.TAG, "the app is not on the screen: the session is given up and the download kept")
                    abandon(context, id)
                    screen?.main?.post {
                        val note = AppUpdate.noteOf(screen.state)
                        if (note != null && screen.state !is AppUpdate.State.Canceled) screen.setNow(AppUpdate.State.ReadyToInstall(note))
                    }
                    return
                }
                @Suppress("DEPRECATION")
                val confirm = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java) else intent.getParcelableExtra(Intent.EXTRA_INTENT)
                Log.i(AppUpdate.TAG, "the system asks the user to confirm")
                try {
                    if (confirm != null) context.startActivity(confirm.addFlags(AppUpdate.CONFIRM_FLAGS))
                } catch (e: Exception) {
                    Log.w(AppUpdate.TAG, "the confirm screen did not open (${e.javaClass.simpleName})")
                    screen.main.post { screen.onResult(PackageInstaller.STATUS_FAILURE) }
                }
                return
            }
            val updater = active
            if (updater != null) {
                if (updater.session >= 0 && id != updater.session) return
                updater.main.post { updater.onResult(status, message) }
            } else {
                Log.i(AppUpdate.TAG, "result: status $status ${AppUpdate.logMessage(message)} (no screen open)")
                if (status == PackageInstaller.STATUS_SUCCESS || AppUpdate.installRefused(status, message)) forget(context)
            }
        }
    }
}

package hp.ops.calltest.sala

import android.content.Intent
import android.content.pm.PackageInstaller
import hp.ops.calltest.R
import hp.ops.calltest.core.Logs
import hp.ops.calltest.core.Words
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale
import org.json.JSONException
import org.json.JSONObject

/**
 * The app's own update: the rules and the two transfers. No Android classes, so the JVM tests run all of it (the transfers
 * against a local server). [AppUpdater] is the Android half: signing certificate, PackageInstaller, the screen.
 *
 * Server contract (sala-web), both need the signed-in session, sent as the WebView's cookies the way [RecordUpload] sends them. The one exception is
 * the sign-in screen: a signed-out phone asks the same two paths with [anonymous] set, which sends no cookie and no auth header at all (the server
 * opens exactly these two GETs without a session when the request comes through the app address):
 *   GET /app-update/latest -> 200 {"versionCode","versionName","size","sha256"}, 404 {"error":"none published"}, 503 {"error":"the published update is incomplete"}
 *   GET /app-update/apk    -> the APK bytes (Content-Length = size)
 * A 401, a 403 or a redirect (a login page) means signed out: it is said, never retried or followed. Nothing here puts a cookie value into a message.
 */
object AppUpdate {
    /** The logcat tag: `adb logcat -s UpdateCheck` shows one line per step. */
    const val TAG = Logs.UPDATE
    const val LATEST_PATH = "/app-update/latest"
    const val APK_PATH = "/app-update/apk"

    /** An APK larger than this is not taken (the app is a few MB). */
    const val MAX_APK_BYTES = 200L * 1024 * 1024

    /** The automatic check (on open and resume) asks the server at most this often; a tap on the menu always asks. */
    const val AUTO_CHECK_INTERVAL_MS = 30L * 60 * 1000

    private const val CONNECT_MS = 15_000
    private const val READ_MS = 60_000
    private const val MAX_NOTE = 4096
    private val SHA256 = Regex("[0-9a-f]{64}")

    data class Note(val versionCode: Int, val versionName: String, val size: Long, val sha256: String)

    sealed interface Check {
        data class Latest(val note: Note) : Check
        data object NonePublished : Check
        data object Incomplete : Check
        data object NotSignedIn : Check
        data class Failed(val why: String) : Check
    }

    /** What the answer of /app-update/latest means. */
    fun parseCheck(status: Int, body: String): Check = when {
        status in 300..399 || status == 401 || status == 403 -> Check.NotSignedIn
        status == 404 -> Check.NonePublished
        status == 503 -> Check.Incomplete
        status == 200 -> parseNote(body)?.let { Check.Latest(it) } ?: Check.Failed("the note is not a version note")
        else -> Check.Failed("HTTP $status")
    }

    private fun parseNote(body: String): Note? {
        val json = try { JSONObject(body) } catch (_: JSONException) { return null }
        val code = (json.opt("versionCode") as? Number)?.toLong() ?: return null
        val name = json.opt("versionName") as? String ?: return null
        val size = (json.opt("size") as? Number)?.toLong() ?: return null
        val sha = json.opt("sha256") as? String ?: return null
        if (code < 1 || code > Int.MAX_VALUE || name.isBlank() || size < 1 || size > MAX_APK_BYTES || !SHA256.matches(sha)) return null
        return Note(code.toInt(), name, size, sha)
    }

    fun isNewer(note: Note, installedCode: Int): Boolean = note.versionCode > installedCode

    fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }

    fun sha256Hex(bytes: ByteArray): String = hex(MessageDigest.getInstance("SHA-256").digest(bytes))

    /** The update may replace the installed app only when both carry the same signers (SHA-256 of each signer certificate, hex). */
    fun certsMatch(installed: Set<String>, candidate: Set<String>): Boolean = installed.isNotEmpty() && installed == candidate

    /** True when the notice for this version was not shown yet and the version is newer than the installed one. */
    fun noticeDue(latestCode: Int, installedCode: Int, lastNoticedCode: Int): Boolean = latestCode > installedCode && latestCode != lastNoticedCode

    /**
     * Whether the downloaded APK may replace the installed app: the same package, the published version code, a version code higher than the installed
     * one, and the same signers. Null means yes; any other answer is the problem to show. Pure: the Android half reads the values and calls this.
     */
    fun verifyArchive(
        archivePackage: String?,
        archiveCode: Long,
        ownPackage: String,
        noteCode: Int,
        installedCode: Long,
        installedSigners: Set<String>,
        archiveSigners: Set<String>,
    ): Problem? {
        if (archivePackage == null) return Problem.WRONG_SIGNER
        if (archivePackage != ownPackage) return Problem.WRONG_SIGNER // PKG
        if (archiveCode != noteCode.toLong()) return Problem.WRONG_SIGNER
        if (!(archiveCode > installedCode)) return Problem.WRONG_SIGNER // HIGHER
        if (!certsMatch(installedSigners, archiveSigners)) return Problem.WRONG_SIGNER // SIGNER
        return null
    }

    /**
     * What a finished check puts on the menu, or null to leave the menu as it was (an automatic check that did not get an answer). [answered] is
     * false when the server did not answer the question (offline, signed out, 5xx, a page that is no note): the time of the check is then not kept.
     */
    class CheckOutcome(val state: State?, val answered: Boolean)

    fun checkOutcome(answer: Check, manual: Boolean, installedCode: Int): CheckOutcome = when (answer) {
        is Check.Latest -> CheckOutcome(if (isNewer(answer.note, installedCode)) State.Available(answer.note) else State.UpToDate, true)
        Check.NonePublished -> CheckOutcome(if (manual) State.Error(Problem.NONE_PUBLISHED) else State.Idle, true)
        Check.Incomplete -> CheckOutcome(if (manual) State.Error(Problem.INCOMPLETE) else State.Idle, true)
        Check.NotSignedIn -> CheckOutcome(if (manual) State.Error(Problem.NOT_SIGNED_IN) else null, false)
        is Check.Failed -> CheckOutcome(if (manual) State.Error(Problem.CHECK_FAILED) else null, false)
    }

    /** The Check button while the system's Install screen is (or was) up: it asks the installed version again. */
    fun afterInstallCheck(note: Note, installedCode: Int): State = if (installedCode >= note.versionCode) State.UpToDate else State.Available(note)

    enum class Tap { CHECK, UPDATE, INSTALL, NONE }

    /** What a tap on the menu's button does in this state (the same states that show no button do nothing). */
    fun tapAction(state: State): Tap = when (state) {
        is State.Available, is State.NeedsInstallPermission, is State.Canceled -> Tap.UPDATE
        is State.ReadyToInstall -> Tap.INSTALL
        State.Checking, is State.Downloading, is State.Verifying -> Tap.NONE
        is State.Error -> if (state.note != null) Tap.UPDATE else Tap.CHECK
        is State.Installing -> if (state.askable) Tap.INSTALL else Tap.CHECK
        State.Idle, State.UpToDate -> Tap.CHECK
    }

    /**
     * How Android's question is opened. Its installer keeps a task after Home, and NEW_TASK alone only brings that task to the front, still asking
     * about a session since given up: Update there installs nothing and no result comes. CLEAR_TASK starts the question for the new session.
     */
    const val CONFIRM_FLAGS = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK

    /** Whether a check's answer replaces a kept download: the server offers a version above the kept file's. */
    fun supersedes(kept: Note, next: State?): Boolean = next is State.Available && next.note.versionCode > kept.versionCode

    /**
     * Whether Android's answer to a session means it refused this file (which is then dropped), not that the person canceled. A failed verification
     * arrives as ABORTED too, told apart by its message.
     */
    fun installRefused(status: Int, message: String?): Boolean =
        status != PackageInstaller.STATUS_SUCCESS && (status != PackageInstaller.STATUS_FAILURE_ABORTED || message?.contains("VERIFICATION") == true)

    /** Android's status message as it goes into the log: without paths. */
    fun logMessage(message: String?): String = message?.replace(Regex("/\\S+"), "<path>")?.take(200) ?: ""

    fun autoCheckDue(now: Long, lastCheckAt: Long): Boolean = now < lastCheckAt || now - lastCheckAt >= AUTO_CHECK_INTERVAL_MS

    // ---- what the menu shows

    enum class Problem { NOT_SIGNED_IN, NONE_PUBLISHED, INCOMPLETE, CHECK_FAILED, DOWNLOAD_FAILED, DOWNLOAD_CORRUPT, WRONG_SIGNER, INSTALL_REFUSED }

    sealed interface State {
        data object Idle : State
        data object Checking : State
        data object UpToDate : State
        data class Available(val note: Note) : State
        data class Downloading(val note: Note, val bytes: Long) : State
        data class Verifying(val note: Note) : State
        data class NeedsInstallPermission(val note: Note) : State
        /** [askable]: the app was left and came back with no answer yet, so Android's question may be gone and Install asks again. */
        data class Installing(val note: Note, val askable: Boolean = false) : State
        /** The file is downloaded and kept: it waits for a tap on Install ([canceled]: the person canceled Android's question). */
        data class ReadyToInstall(val note: Note, val canceled: Boolean = false) : State
        /** The person canceled the download. */
        data class Canceled(val note: Note) : State
        /** [note] is the version whose download or install failed, so the button can try it again; null for a failed check. */
        data class Error(val problem: Problem, val note: Note? = null) : State
    }

    /** The version a state is about, or null. */
    fun noteOf(state: State): Note? = when (state) {
        is State.Available -> state.note
        is State.Downloading -> state.note
        is State.Verifying -> state.note
        is State.NeedsInstallPermission -> state.note
        is State.Installing -> state.note
        is State.ReadyToInstall -> state.note
        is State.Canceled -> state.note
        is State.Error -> state.note
        State.Idle, State.Checking, State.UpToDate -> null
    }

    /** Whether [file] still holds the published bytes (size and sha256): asked again before a kept download is installed. */
    fun fileMatches(file: File, note: Note): Boolean {
        if (!file.isFile || file.length() != note.size) return false
        val digest = MessageDigest.getInstance("SHA-256")
        return try {
            file.inputStream().use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    digest.update(buffer, 0, n)
                }
            }
            hex(digest.digest()) == note.sha256
        } catch (_: IOException) {
            false
        }
    }

    enum class BannerAction(private val labelId: Int) {
        CANCEL(R.string.cancel), INSTALL(R.string.word_install), UPDATE(R.string.word_update);

        val label: String get() = Words.of(labelId)
    }

    /**
     * The app's own strip above the page, which needs no open sidebar. [percent] is a progress bar (null: none), [spinning] a spinner for a wait
     * that has no measure, [closable] a button that hides the strip until the state changes (never while it is the only way to cancel).
     */
    data class Banner(val text: String, val percent: Int?, val spinning: Boolean, val action: BannerAction?, val closable: Boolean)

    /** Null: no strip (nothing was started, so only the sidebar speaks). */
    fun banner(state: State, installedName: String): Banner? {
        val text = statusText(state, installedName)
        return when (state) {
            State.Idle, State.Checking, State.UpToDate, is State.Available -> null
            is State.Downloading -> Banner(text, (state.bytes * 100 / state.note.size).coerceIn(0, 100).toInt(), false, BannerAction.CANCEL, false)
            is State.Verifying -> Banner(text, null, true, null, false)
            is State.Installing -> Banner(text, null, true, if (state.askable) BannerAction.INSTALL else null, true)
            is State.NeedsInstallPermission, is State.Canceled -> Banner(text, null, false, BannerAction.UPDATE, true)
            is State.ReadyToInstall -> Banner(text, null, false, BannerAction.INSTALL, true)
            is State.Error -> if (state.note == null) null else Banner(text, null, false, BannerAction.UPDATE, true)
        }
    }

    private fun megabytes(size: Long) = String.format(Locale.US, "%.1f", size / 1048576.0)

    fun statusText(state: State, installedName: String): String = when (state) {
        State.Idle -> Words.of(R.string.update_check)
        State.Checking -> Words.of(R.string.update_checking)
        State.UpToDate -> Words.of(R.string.update_up_to_date, installedName)
        is State.Available -> Words.of(R.string.update_available, state.note.versionName, megabytes(state.note.size))
        is State.Downloading -> Words.of(R.string.update_downloading, state.note.versionName, (state.bytes * 100 / state.note.size).coerceIn(0, 100))
        is State.Verifying -> Words.of(R.string.update_verifying)
        is State.NeedsInstallPermission -> Words.of(R.string.update_needs_permission)
        is State.Installing -> if (state.askable) {
            Words.of(R.string.update_confirm_closed, state.note.versionName)
        } else Words.of(R.string.update_installing, state.note.versionName)
        is State.ReadyToInstall -> if (state.canceled) Words.of(R.string.update_install_canceled, state.note.versionName) else Words.of(R.string.update_downloaded, state.note.versionName)
        is State.Canceled -> Words.of(R.string.update_download_canceled)
        is State.Error -> when (state.problem) {
            Problem.NOT_SIGNED_IN -> Words.of(R.string.update_not_signed_in)
            Problem.NONE_PUBLISHED -> Words.of(R.string.update_none_published)
            Problem.INCOMPLETE -> Words.of(R.string.update_incomplete)
            Problem.CHECK_FAILED -> Words.of(R.string.update_check_failed)
            Problem.DOWNLOAD_FAILED -> Words.of(R.string.update_download_failed)
            Problem.DOWNLOAD_CORRUPT -> Words.of(R.string.update_download_corrupt)
            Problem.WRONG_SIGNER -> Words.of(R.string.update_wrong_signer)
            Problem.INSTALL_REFUSED -> Words.of(R.string.update_install_refused)
        }
    }

    /**
     * The sign-in screen's one update button: its label, or null while it has nothing to offer (busy). The check and the install are the same flow
     * as the sidebar's ([AppUpdater.tap]); only the words differ.
     */
    fun signedOutLabel(state: State): String? = when (state) {
        State.Idle, State.UpToDate -> Words.of(R.string.signed_out_update)
        is State.Installing -> if (state.askable) Words.of(R.string.update_install_version, state.note.versionName) else Words.of(R.string.signed_out_update)
        is State.Error -> state.note?.let { Words.of(R.string.update_install_version, it.versionName) } ?: Words.of(R.string.signed_out_update)
        is State.Available -> Words.of(R.string.update_install_version, state.note.versionName)
        is State.NeedsInstallPermission -> Words.of(R.string.update_install_version, state.note.versionName)
        is State.ReadyToInstall -> Words.of(R.string.update_install_version, state.note.versionName)
        is State.Canceled -> Words.of(R.string.update_install_version, state.note.versionName)
        State.Checking, is State.Downloading, is State.Verifying -> null
    }

    /**
     * Whether the update's two GETs go without the session cookie: on any signed-out state. That is no session, the signed-out flag, or the small
     * sign-in bar being up (a session cookie the server did not take is no session either). A signed-in phone keeps sending its cookie.
     */
    fun goesAnonymous(hasSession: Boolean, signedOutFlag: Boolean, signInBarShown: Boolean): Boolean = !hasSession || signedOutFlag || signInBarShown

    /** The line under the sign-in screen's update button: nothing before the first answer, else the same line as the sidebar. */
    fun signedOutNote(state: State, installedName: String): String = if (state == State.Idle) "" else statusText(state, installedName)

    /** The label of the update button (the sala sidebar's, through [UpdateBridge]), or null while it has nothing to offer (busy). */
    fun actionLabel(state: State): String? = when (state) {
        State.Idle, State.UpToDate -> Words.of(R.string.word_check)
        is State.Installing -> if (state.askable) Words.of(R.string.word_install) else Words.of(R.string.word_check)
        is State.Error -> if (state.note != null) Words.of(R.string.word_update) else Words.of(R.string.word_check)
        is State.Available, is State.NeedsInstallPermission, is State.Canceled -> Words.of(R.string.word_update)
        is State.ReadyToInstall -> Words.of(R.string.word_install)
        State.Checking, is State.Downloading, is State.Verifying -> null
    }

    // ---- the transfers (off the main thread)

    /** The headers of a request to the update paths. Anonymous (the sign-in screen) or no cookie: no Cookie and no Authorization header, never any other credential. */
    fun requestHeaders(cookies: String?, anonymous: Boolean): Map<String, String> {
        val headers = linkedMapOf("Accept" to "application/json, application/vnd.android.package-archive")
        if (!anonymous && !cookies.isNullOrBlank()) headers["Cookie"] = cookies
        return headers
    }

    private fun open(site: String, path: String, headers: Map<String, String>): HttpURLConnection {
        val connection = URL(site + path).openConnection() as HttpURLConnection
        connection.requestMethod = "GET"
        connection.connectTimeout = CONNECT_MS
        connection.readTimeout = READ_MS
        connection.instanceFollowRedirects = false // the cookies go to [site] only
        connection.useCaches = false
        headers.forEach { (name, value) -> connection.setRequestProperty(name, value) }
        return connection
    }

    fun fetchLatest(site: String = SalaLogic.HOME_URL, cookies: String?, log: (String) -> Unit, anonymous: Boolean = false): Check {
        if (!anonymous && cookies.isNullOrBlank()) return Check.NotSignedIn.also { log("check: no session cookie") }
        var connection: HttpURLConnection? = null
        return try {
            connection = open(site, LATEST_PATH, requestHeaders(cookies, anonymous))
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val body = stream?.use { SalaLogic.readCapped(it, MAX_NOTE) }?.toString(Charsets.UTF_8) ?: ""
            parseCheck(status, body).also { log("check: HTTP $status -> ${it.javaClass.simpleName}") }
        } catch (e: IOException) {
            log("check: no answer (${e.javaClass.simpleName})")
            Check.Failed("no connection (${e.javaClass.simpleName})")
        } finally {
            connection?.disconnect()
        }
    }

    /** Lets the screen stop a download from another thread: the flag is read in the loop, [cancel] also closes the connection so a blocked read ends. */
    class Cancel {
        @Volatile var cancelled = false
            private set
        @Volatile private var connection: HttpURLConnection? = null
        fun cancel() {
            cancelled = true
            connection?.disconnect()
        }
        internal fun attach(c: HttpURLConnection) {
            connection = c
            if (cancelled) c.disconnect()
        }
    }

    class Copied(val total: Long, val cancelled: Boolean)

    /**
     * The copy loop of [download]: reads [input] chunk by chunk into [out] and [digest], stops at once when [cancel] is set (before the next read), and
     * stops at the first chunk that takes the total past [limit] (the note's size): that chunk is counted but not written, so [Copied.total] is
     * then above [limit] and the caller calls the file corrupt.
     */
    internal fun copyBody(input: java.io.InputStream, out: java.io.OutputStream, digest: MessageDigest, limit: Long, cancel: Cancel, progress: (Long) -> Unit, chunk: Int = 64 * 1024): Copied {
        val buffer = ByteArray(chunk)
        var total = 0L
        while (true) {
            if (cancel.cancelled) return Copied(total, true)
            val n = input.read(buffer)
            if (n < 0) break
            total += n
            if (total > limit) break // more than the note says: stop, it is corrupt
            digest.update(buffer, 0, n)
            out.write(buffer, 0, n)
            progress(total)
        }
        return Copied(total, false)
    }

    /**
     * A finished check's state may be put on the menu only when the menu is still where the check started ([started]): an automatic check does not
     * show Checking, so a tap on Update meanwhile moved the menu on, and the late answer must not replace that. Null: drop the result.
     */
    fun applyCheckResult(current: State, started: State, next: State): State? = if (current == started) next else null

    sealed interface Download {
        data object Done : Download
        data object NotSignedIn : Download
        /** The caller canceled (the screen is gone): the file is deleted. */
        data object Cancelled : Download
        /** The bytes are not the published ones (size or sha256); the file is deleted. */
        data object Corrupt : Download
        data class Failed(val why: String) : Download
    }

    /**
     * Downloads the APK into [target], reporting the bytes so far to [progress], and keeps it only when its size and sha256 equal the note's.
     * On any other result [target] is deleted.
     */
    fun download(site: String = SalaLogic.HOME_URL, cookies: String?, note: Note, target: File, progress: (Long) -> Unit, log: (String) -> Unit, cancel: Cancel = Cancel(), anonymous: Boolean = false): Download {
        if (!anonymous && cookies.isNullOrBlank()) return Download.NotSignedIn.also { log("download: no session cookie") }
        var connection: HttpURLConnection? = null
        var keep = false
        try {
            if (cancel.cancelled) return Download.Cancelled
            connection = open(site, APK_PATH, requestHeaders(cookies, anonymous))
            cancel.attach(connection)
            val status = connection.responseCode
            if (cancel.cancelled) return Download.Cancelled
            if (status in 300..399 || status == 401 || status == 403) return Download.NotSignedIn.also { log("download: HTTP $status, signed out") }
            if (status != 200) return Download.Failed("HTTP $status").also { log("download: HTTP $status") }
            val digest = MessageDigest.getInstance("SHA-256")
            target.parentFile?.mkdirs()
            val copied = connection.inputStream.use { input -> target.outputStream().use { out -> copyBody(input, out, digest, note.size, cancel, progress) } }
            val total = copied.total
            if (cancel.cancelled) return Download.Cancelled
            log("download: $total bytes (note says ${note.size})")
            val sha = hex(digest.digest())
            val sizeOk = total == note.size
            val shaOk = sha == note.sha256
            log("sha: ${if (shaOk) "ok" else "bad"}")
            if (!sizeOk || !shaOk) return Download.Corrupt
            keep = true
            return Download.Done
        } catch (e: IOException) {
            if (cancel.cancelled) return Download.Cancelled
            log("download: broke (${e.javaClass.simpleName})")
            return Download.Failed("the connection broke (${e.javaClass.simpleName})")
        } finally {
            connection?.disconnect()
            if (!keep) target.delete()
        }
    }
}

package ai.salamander.app.update

import ai.salamander.app.screen.SalaLogic
import android.webkit.JavascriptInterface
import org.json.JSONObject

/**
 * `window.SalaAppBridge` (0.5.3): the app's own update, driven from sala's web sidebar instead of a strip in the app. The page polls [state] and
 * calls [check] and [install]; every word the page shows comes back from [AppUpdate] (the same Korean lines the old strip showed).
 *
 * Unlike the `salaApp` message bridge (addWebMessageListener, an origin list) this one is addJavascriptInterface, because the page needs an answer
 * at once, and WebView offers that only there. addJavascriptInterface reaches every page the WebView loads, so each method first asks [pageUrl]
 * (the main frame's address, kept by the activity) whether it is the sala origin, and anywhere else answers "none" and does nothing. The methods run
 * on WebView's own bridge thread: they read, or post to [runOnMain]; none of them blocks or touches a View.
 */
class UpdateBridge(
    private val pageUrl: () -> String?,
    private val snapshot: () -> Snapshot,
    private val runOnMain: (() -> Unit) -> Unit,
    private val onCheck: () -> Unit,
    private val onInstall: () -> Unit,
) {
    /** The updater's state and the installed app's version, read together. */
    class Snapshot(val state: AppUpdate.State, val versionName: String, val versionCode: Int)

    @JavascriptInterface
    fun state(): String = if (allowed()) stateJson(snapshot()) else EMPTY

    /** Starts a check. */
    @JavascriptInterface
    fun check(): String {
        if (!allowed()) return DENIED
        runOnMain(onCheck)
        return OK
    }

    /** The button's action for the state the page last saw: update when one waits, a new check when the state is a result, nothing while busy. */
    @JavascriptInterface
    fun install(): String {
        if (!allowed()) return DENIED
        runOnMain(onInstall)
        return OK
    }

    private fun allowed() = SalaLogic.isSalaOrigin(pageUrl())

    companion object {
        const val NAME = "SalaAppBridge"
        const val OK = "ok"
        const val DENIED = "none"
        private const val NONE = "none"

        /** What a page that is not sala gets: the version fields blank, no update, no text, no action. */
        val EMPTY: String = JSONObject()
            .put("version", "").put("code", 0).put("update", NONE).put("latest", "").put("percent", -1).put("text", "").put("action", "")
            .toString()

        /** The `update` word for a state. Idle and UpToDate are both "none": nothing waits. */
        fun key(state: AppUpdate.State): String = when (state) {
            AppUpdate.State.Idle, AppUpdate.State.UpToDate -> NONE
            AppUpdate.State.Checking -> "checking"
            is AppUpdate.State.Available -> "available"
            is AppUpdate.State.Downloading -> "downloading"
            is AppUpdate.State.Verifying -> "verifying"
            is AppUpdate.State.NeedsInstallPermission -> "permission"
            is AppUpdate.State.Installing -> "installing"
            // no new words: a page that knows only these shows the app's own text and button for them
            is AppUpdate.State.ReadyToInstall, is AppUpdate.State.Canceled -> "available"
            is AppUpdate.State.Error -> "failed"
        }

        private fun latest(state: AppUpdate.State): String = AppUpdate.noteOf(state)?.versionName ?: ""

        /** 0 to 100 while downloading, -1 in every other state. */
        fun percent(state: AppUpdate.State): Int =
            if (state is AppUpdate.State.Downloading) (state.bytes * 100 / state.note.size).coerceIn(0, 100).toInt() else -1

        fun stateJson(s: Snapshot): String = JSONObject()
            .put("version", s.versionName)
            .put("code", s.versionCode)
            .put("update", key(s.state))
            .put("latest", latest(s.state))
            .put("percent", percent(s.state))
            // Idle's own line is the old menu's title, not a status: the page has nothing to say before the first answer
            .put("text", if (s.state == AppUpdate.State.Idle) "" else AppUpdate.statusText(s.state, s.versionName))
            .put("action", AppUpdate.actionLabel(s.state) ?: "")
            .toString()
    }
}

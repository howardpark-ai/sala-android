package ai.salamander.app.update

import ai.salamander.app.R
import ai.salamander.app.core.Words
import android.app.Activity
import android.os.Handler
import android.widget.Toast

/**
 * The app's own update as the screen holds it: the [updater], driven by sala's sidebar through
 * [bridge] (`window.SalaAppBridge`), and the toast when a check finds a version.
 */
class ScreenUpdates(
    private val activity: Activity,
    private val main: Handler,
    anonymous: () -> Boolean,
    visible: () -> Boolean,
    site: String,
    onState: (AppUpdate.State, installedName: String) -> Unit,
) {
    val updater: AppUpdater = AppUpdater(
        activity,
        { state -> onState(state, updater.installedName) },
        ::notice,
        anonymous = anonymous,
        visible = visible,
        site = site,
    )

    fun bridge(pageUrl: () -> String?) = UpdateBridge(
        pageUrl = pageUrl,
        snapshot = {
            UpdateBridge.Snapshot(updater.state, updater.installedName, updater.installedCode)
        },
        runOnMain = { work -> main.post { if (!activity.isDestroyed) work() } },
        onCheck = { updater.check(manual = true) },
        onInstall = { updater.tap() },
    )

    /** Shown once per version, when a check finds one. */
    private fun notice(note: AppUpdate.Note) {
        if (activity.isDestroyed) return
        val text = Words.of(R.string.update_toast, note.versionName)
        Toast.makeText(activity, text, Toast.LENGTH_LONG).show()
    }
}

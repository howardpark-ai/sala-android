package ai.salamander.app.update

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Receives the PackageInstaller's answer to the committed update session (see [AppUpdater]). Not exported: only the system's PendingIntent reaches it. */
class UpdateResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == ACTION) AppUpdater.handleResult(context.applicationContext, intent)
    }

    companion object {
        const val ACTION = "hp.ops.calltest.sala.UPDATE_RESULT"
    }
}

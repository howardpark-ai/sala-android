package ai.salamander.app.push

import android.content.Context
import java.util.concurrent.ExecutorService

/**
 * A withdrawal can be missed (a phone that was off, a push the service dropped): each time the app
 * comes up with a notice on the phone it asks what was handled. [cookie] is the sala session's.
 */
fun closeHandledNotices(context: Context, worker: ExecutorService, cookie: () -> String?) {
    if (!SalaNotifications.anyShown(context)) return
    val cookieHeader = cookie() ?: return
    val app = context.applicationContext
    runCatching {
        worker.execute {
            PushGone.fetch(cookieHeader).forEach { SalaNotifications.close(app, it) }
        }
    }
}

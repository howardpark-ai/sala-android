package ai.salamander.app.screen

import android.os.Handler

/** [Later] on the main loop. */
class HandlerLater(private val main: Handler) : Later {
    override fun post(delayMillis: Long, task: Runnable) {
        main.postDelayed(task, delayMillis)
    }

    override fun cancel(task: Runnable) = main.removeCallbacks(task)
}

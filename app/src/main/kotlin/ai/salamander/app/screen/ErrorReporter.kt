package ai.salamander.app.screen

/**
 * One error report per start for a main frame that failed (AppErrorReport): the first failure is
 * sent, off the main thread. The retry button opens a new start. No Android classes.
 */
class ErrorReporter(
    private val store: () -> AppErrorReport.Store,
    private val cookie: () -> String?,
    private val background: (() -> Unit) -> Unit,
    private val appVersion: () -> String,
    private val sdk: Int,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val startedAt = now()
    private var reported = false
    private var retried = false

    fun report(kind: String, code: Int, url: String?) {
        if (reported) return
        reported = true
        val json = AppErrorReport.json(
            kind,
            code,
            AppErrorReport.shape(url),
            appVersion(),
            sdk,
            retried,
            now() - startedAt,
        )
        val cookieHeader = cookie()
        background { AppErrorReport.submit(store(), json, cookieHeader) }
    }

    fun retry() {
        retried = true
        reported = false
    }

    /** A report kept from an earlier start (offline, signed out) goes out once there is a session. */
    fun sendPending(hasSession: Boolean) {
        if (!hasSession) return
        val cookieHeader = cookie()
        background { AppErrorReport.flush(store(), cookieHeader) }
    }
}

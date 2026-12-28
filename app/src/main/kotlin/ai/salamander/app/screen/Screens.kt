package ai.salamander.app.screen

/** What the rules ask of the views over and around the page. [SalaViews] is the real one. */
interface Screens {
    var coverShown: Boolean
    var failedShown: Boolean
    var signedOutShown: Boolean
    var signInButtonShown: Boolean

    /** The line that says the sign-in link is not verified: beside the sign-in button, and on the signed-out screen. */
    var linkNoteShown: Boolean
}

/** What the rules ask of the page's view. */
interface PageView {
    val url: String?
    val historyIndex: Int
    fun historyUrl(index: Int): String?
    fun canGoBack(): Boolean
    fun load(url: String)
    fun stop()
    fun goBack()
    fun move(steps: Int)
    fun replaceLocation(page: String)
    fun clearHistory()
}

/** The main loop's clock: [task] runs after [delayMillis] unless it is cancelled first. */
interface Later {
    fun post(delayMillis: Long, task: Runnable)
    fun cancel(task: Runnable)
}

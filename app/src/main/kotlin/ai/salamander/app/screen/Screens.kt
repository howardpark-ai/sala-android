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

    /** Where the view is in its history, or on its way to: a step it took shows here at once. */
    val historyIndex: Int

    /** True when [move] passes over an entry below: one a page left with no tap ever on it. */
    val skipsEntries: Boolean
    fun historyUrl(index: Int): String?
    fun load(url: String)
    fun stop()

    /** The view's own step, not counting the entries it skips. It may end further, or not start. */
    fun move(steps: Int)

    /**
     * Asks the page's script for one step back within its own document, which skips nothing.
     * [answered] runs once the script had its turn: whether it stepped is seen in [historyIndex].
     * No step where scripts are off or a load is under way, no answer from a page that hangs.
     */
    fun askStepBack(answered: () -> Unit)

    /**
     * [answered] runs once the page has done what was asked of it before, a step's `popstate`
     * included. It never runs while the page hangs, nor when another page takes its place first.
     */
    fun ping(answered: () -> Unit)
    fun replaceLocation(page: String)
    fun clearHistory()
}

/** The main loop's clock: [task] runs after [delayMillis] unless it is cancelled first. */
interface Later {
    fun post(delayMillis: Long, task: Runnable)
    fun cancel(task: Runnable)
}

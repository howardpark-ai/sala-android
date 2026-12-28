package ai.salamander.app.screen

import ai.salamander.app.signin.BrowserSignIn
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.webkit.WebView

/*
 * [StartRouter] as Android hands things over: the screen's intents and its saved state.
 */

private const val STATE_TARGET = "hp.ops.calltest.sala.TARGET"
private const val STATE_OPENED = "hp.ops.calltest.sala.OPENED"
private const val STATE_OPENED_AT = "hp.ops.calltest.sala.OPENED_AT"
private const val TEST_PAGE_BASE = "https://sala-test-page.invalid/"

/** The page [intent] asks for, null when it asks for none. */
fun StartRouter.askedPage(intent: Intent): String? = askedPage(
    intent.getStringExtra(SalaActivity.EXTRA_OPEN),
    intent.action == Intent.ACTION_VIEW,
    intent.dataString,
)

fun StartRouter.save(outState: Bundle) {
    keptPage?.let { outState.putString(STATE_TARGET, it) }
    openedPage?.let { outState.putString(STATE_OPENED, it) }
    openedIndex?.let { outState.putInt(STATE_OPENED_AT, it) }
}

/** The screen's first load. [saved] is null on a fresh start. */
fun StartRouter.begin(
    saved: Bundle?,
    intent: Intent,
    web: WebView,
    main: Handler,
    testUrl: String?,
    onRedirect: () -> Unit,
) {
    // a restored screen gets a new tap through onNewIntent (what it kept comes back here),
    // and a launch from the recent apps replays an old one
    if (saved != null) {
        restore(
            saved.getString(STATE_TARGET),
            saved.getString(STATE_OPENED),
            saved.getInt(STATE_OPENED_AT, -1),
        )
    } else if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0) {
        keep(askedPage(intent))
    }
    val testPage = TestPage.html(intent) // always null in the release build
    val screen = {
        start(
            fresh = saved == null,
            restore = { saved?.let { web.restoreState(it) }?.currentItem?.url },
            redirect = onRedirect.takeIf { BrowserSignIn.isRedirect(intent.dataString) },
            testUrl = testUrl,
            testPage = testPage?.let { html ->
                { web.loadDataWithBaseURL(TEST_PAGE_BASE, html, "text/html", "utf-8", null) }
            },
        )
    }
    if (saved == null) {
        screen()
    } else {
        // a tap that brought a stopped app back arrives in onNewIntent, after this: the start
        // waits for it, so the old page is not loaded first
        hold(screen)
        main.post { runPendingStart() }
    }
}

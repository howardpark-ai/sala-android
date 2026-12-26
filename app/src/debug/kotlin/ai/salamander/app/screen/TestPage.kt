package ai.salamander.app.screen

import android.content.Intent

/**
 * Debug builds only (this file is in src/debug; src/release holds a copy that always answers null). With the extra [EXTRA] set to true the sala
 * screen loads this local page instead of signing in and loading sala, so scripts/emulator-check.sh can tap the page's two file inputs and
 * watch which chooser the real `onShowFileChooser` code opens. The page holds no script and no address of sala; its two plain links (the board host and example.org) are for the board check (BOARD=off skips it).
 */
object TestPage {
    const val EXTRA = "hp.ops.calltest.sala.TEST_PAGE"

    /**
     * Second debug-only route (scripts/emulator-check.sh, the bar check): the extra [EXTRA_URL] is a page of a throwaway sala-web test server on the
     * emulator's host, `http://10.0.2.2:<port>/...` (nothing else is accepted; cleartext to that host is allowed by src/debug's network security
     * config only). The sala screen loads it and installs the same `window.salaApp` bridge for that origin, so the page enters its app mode as in sala.
     * A tapped notification's page on that origin is taken as a sala page is, with no session (the tap check): the server has no sign-in, and no session
     * of sala is made or used.
     */
    const val EXTRA_URL = "hp.ops.calltest.sala.TEST_URL"
    private val HOST_PAGE = Regex("http://10\\.0\\.2\\.2:[0-9]{2,5}(/[A-Za-z0-9_./?=&%-]*)?")
    private val HOST_ORIGIN = Regex("http://10\\.0\\.2\\.2:[0-9]{2,5}")

    fun url(intent: Intent): String? = intent.getStringExtra(EXTRA_URL)?.takeIf { HOST_PAGE.matches(it) }

    fun originOf(url: String): String? = HOST_ORIGIN.find(url)?.value

    /** Third debug-only route (the update check): the app's own update asks this server on the emulator's host instead of sala, with no cookie. */
    const val EXTRA_UPDATE = "hp.ops.calltest.sala.TEST_UPDATE_SITE"

    fun updateSite(intent: Intent): String? = intent.getStringExtra(EXTRA_UPDATE)?.takeIf { HOST_ORIGIN.matches(it) }

    fun html(intent: Intent): String? = if (intent.getBooleanExtra(EXTRA, false)) PAGE else null

    // the two inputs of sala's paperclip menu: "Photos and videos" (images and videos, several) and "Files and camera" (no accept, several)
    private const val PAGE = """<!doctype html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>calltest-testpage</title></head><body style="font-size:28px;margin:24px">
<p>TESTPAGE two file inputs</p>
<p>PHOTOS:<br><input id="photos" type="file" accept="image/*,video/*" multiple></p>
<p>FILES:<br><input id="files" type="file" multiple></p>
<p><a id="board" href="https://${SalaLogic.BOARD_HOST}/">BOARDLINK stackshot</a></p>
<p><a id="boardapp" href="https://${SalaLogic.APP_HOST}/">BOARDAPPLINK board-app</a></p>
<p><a id="control" href="https://example.org/">CONTROLLINK example</a></p>
</body></html>"""
}

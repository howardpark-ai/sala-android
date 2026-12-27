package ai.salamander.app.screen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PageRulesTest {
    private val rig = Rig()
    private val probe = ProbeLog({ rig.log.add(it) }, {})
    private val outside = ArrayList<String>()
    private val scripts = ArrayList<String>()
    private val background = ArrayList<() -> Unit>() // never run: a report would go to sala
    private val reporter = ErrorReporter(
        store = { error("not sent") },
        cookie = { null },
        background = { background.add(it) },
        appVersion = { "1" },
        sdk = 36,
    )
    private val paste = ImagePaste(
        { SalaLogic.HOME_URL },
        { scripts.add(it) },
        rig.later,
        { rig.log.add(it) },
    )
    private val rules = PageRules(
        rig.router,
        probe,
        rig.signIn,
        reporter,
        paste,
        { outside.add(it) },
        { it() },
    )

    private fun overrides(url: String, mainFrame: Boolean = true, redirect: Boolean = false) =
        rules.overrides(url, mainFrame, redirect)

    @Test
    fun aSignInPageIsNeverLoaded() {
        assertTrue(overrides("https://accounts.google.com/signin"))
        assertFalse(rules.started("https://accounts.google.com/signin"))
        assertTrue(outside.isEmpty())
        assertEquals(1, rig.device.tasks.size)
    }

    @Test
    fun aBoardLinkOpensOnTheAppsAddress() {
        val board = Hosts.BOARDS.first()
        assertTrue(overrides("https://${Hosts.BOARD_HOST}/$board/items/5"))
        assertEquals(listOf("${SalaLogic.HOME_URL}/?item=$board/5"), rig.page.loads)
    }

    @Test
    fun salaStaysAndTheRestGoesOutside() {
        assertFalse(overrides("${SalaLogic.HOME_URL}/sessions/chat"))
        assertTrue(overrides("https://example.com/a?key=1"))
        assertEquals(listOf("https://example.com/a?key=1"), outside)
        assertTrue(rig.log.none { "key=1" in it })
    }

    @Test
    fun theLogoutRequestSignsOutAndGoesOn() {
        rig.signedIn()
        val url = SalaLogic.HOME_URL + SalaLogic.SIGN_OUT_PATH
        assertNull(rules.intercept(url, SalaLogic.SIGN_OUT_PATH) { null })
        assertTrue(rig.signIn.signedOut())
    }

    @Test
    fun aBigImageIsServedOnceAndTheScriptReportsBack() {
        paste.deliver(ByteArray(SalaLogic.MAX_INLINE_BYTES + 1), "image/png")
        val url = "${SalaLogic.HOME_URL}/__sala_image/1"
        val first = rules.intercept(url, "/__sala_image/1") { null }!!
        assertEquals(200, first.code)
        assertEquals("image/png", first.mime)
        assertEquals(404, rules.intercept(url, "/__sala_image/1") { null }!!.code)
        assertNotNull(rules.intercept("$url?m=ok", "/__sala_report") { "ok" })
        assertTrue(rig.log.any { it == "ime: ok" })
        assertNull(rules.intercept("https://example.com/__sala_report", "/__sala_report") { "" })
    }

    @Test
    fun aServerErrorShowsTheFailedScreenAndIsReportedOnce() {
        val url = SalaLogic.START_URL
        rules.httpError(url, 503, "Unavailable")
        rules.loadError(url, -2, "gone")
        assertTrue(rig.screens.failedShown)
        assertEquals(1, background.size)
    }

    @Test
    fun aFinishedPageIsInTheProbeReport() {
        rig.screens.signInButtonShown = true
        rig.signedIn()
        rules.started(SalaLogic.START_URL)
        rules.finished(SalaLogic.START_URL, "Chat")
        assertFalse(rig.screens.signInButtonShown)
        assertEquals(SalaLogic.START_URL, rig.router.pageUrl)
        assertTrue("title: Chat" in probe.report(true))
    }
}

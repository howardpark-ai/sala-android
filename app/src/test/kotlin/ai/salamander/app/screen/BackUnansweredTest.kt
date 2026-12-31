package ai.salamander.app.screen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Back pressed again before the page answered, and what starts that count and a walk again. */
class BackUnansweredTest {
    private val chat = SalaLogic.START_URL
    private val detail = "${SalaLogic.HOME_URL}/sessions/chat"

    /** A signed-in screen on the chat. */
    private fun onChat() = Rig().also { rig ->
        rig.signedIn()
        rig.arrive(chat)
    }

    /** The page a load asked for is on the screen. */
    private fun Rig.arrive(url: String) {
        page.arrive(url)
        arrived()
    }

    /** A busy page: two presses before it has answered, on a detail or on layers over the chat. */
    @Test
    fun aQuickSecondBackOnAChatPageDoesNotLeave() {
        for (layers in listOf(true, false)) {
            val rig = onChat()
            for (name in listOf("a", "b")) {
                if (layers) rig.page.push(chat) else rig.arrive("$detail/$name")
            }
            rig.router.back { rig.left++ }
            rig.router.back { rig.left++ }
            assertEquals(0, rig.left)
            assertEquals(0, rig.page.historyIndex)
            rig.page.answer()
            if (rig.page.land()) rig.arrived()
            assertFalse(rig.press())
        }
    }

    @Test
    fun theThirdBackLeavesAChatDetailThatHangs() {
        val rig = onChat()
        rig.arrive("$detail/a")
        rig.arrive("$detail/b")
        rig.page.hangs = true
        assertTrue(rig.press())
        assertTrue(rig.press())
        assertFalse(rig.press())
    }

    /** The notice moves the page itself, so the presses it had not answered no longer count. */
    @Test
    fun aChatNoticeStartsTheCountAgain() {
        val rig = onChat()
        repeat(2) { rig.page.push(chat) }
        rig.page.hangs = true
        repeat(2) { assertTrue(rig.press()) }
        rig.router.tapped("$chat#m=1")
        rig.page.hangs = false
        rig.page.answer()
        rig.page.push(chat)
        assertTrue(rig.press())
        assertEquals(0, rig.page.historyIndex)
    }

    /** Back's step ended in a download, and the person went on in the page to another detail. */
    @Test
    fun backWalksFromADetailOpenedAfterADownload() {
        val rig = onChat()
        rig.arrive("$detail/a")
        assertTrue(rig.press { rig.page.refuse() })
        assertFalse(rig.press())
        rig.page.push("$detail/b")
        assertTrue(rig.press())
        assertEquals("$detail/a", rig.page.url)
        assertFalse(rig.press()) // what Back asked for there is asked for once
    }
}

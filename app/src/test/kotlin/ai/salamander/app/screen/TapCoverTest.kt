package ai.salamander.app.screen

import ai.salamander.app.core.WithWords
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The loading screen of a tapped notification or link: it comes down for the tapped page and not for the page that was there before it, and Back from
 * the opened page finds the chat. The screen itself (WebView, the order of Android's calls) is scripts/tap-check.sh on the emulator.
 */
class TapCoverTest : WithWords() {
    private val app = "https://board-app.example.test"
    private val item = "$app/?item=alpha/1"

    @Test
    fun itComesDownForTheTappedPageNotForTheOneBeforeIt() {
        val cover = TapCover()
        assertFalse(cover.reached(item)) // down: nothing is waited for
        cover.raise(item)
        assertFalse(cover.reached("$app/chat"))
        assertFalse(cover.reached("$app/sessions/chat"))
        assertFalse(cover.reached("$app/?item=alpha/2"))
        assertFalse(cover.reached(null))
        assertTrue(cover.reached(item))
        assertTrue(cover.reached("$item#note"))
        cover.lower()
        assertNull(cover.awaits)
        assertFalse(cover.reached(item))
    }

    @Test
    fun aTapOrLinkNamingTheItemsPathAddress() = theItemIsOnePageWhicheverAddressNamesIt("items/1")

    @Test
    fun aTapOrLinkNamingTheItemsQueryAddress() = theItemIsOnePageWhicheverAddressNamesIt("?item=alpha/1")

    /** The board has two addresses for an item, and may answer either with the other: the app opens, waits for and knows them the same way. */
    private fun theItemIsOnePageWhicheverAddressNamesIt(form: String) {
        val path = if (form.startsWith("?")) "/$form" else "/alpha/$form"
        val page = SalaLogic.startPage(SalaLogic.tappedPage("$app$path"))
        assertEquals(page, SalaLogic.outsidePage("https://stackshot.example.test$path"))
        for (answered in listOf("$app/alpha/items/1", "$app/alpha/items/1/brief", "$app/?item=alpha/1")) {
            val cover = TapCover()
            cover.raise(page)
            assertTrue(answered, cover.reached(answered))
            for (other in listOf("$app/alpha/items/2", "$app/beta-dev/items/1", "$app/?item=alpha/2", "$app/chat", "$app/")) {
                assertFalse(other, cover.reached(other))
            }
            val kept = KeptTarget()
            kept.keep(page)
            kept.shown(answered)
            assertNull(answered, kept.kept)
            assertFalse(SalaLogic.isChatPage(answered))
        }
    }

    @Test
    fun aSecondTapWaitsForTheSecondPage() {
        val cover = TapCover()
        cover.raise(item)
        cover.raise("$app/?item=alpha/2")
        assertFalse(cover.reached(item))
        assertTrue(cover.reached("$app/?item=alpha/2"))
    }

    @Test
    fun aChatNoticesMessageFragmentDoesNotHideThePageItWaitsFor() {
        val cover = TapCover()
        cover.raise("$app/chat#m=abc")
        assertTrue(cover.reached("$app/chat#m=abc"))
        cover.redirected("$app/sessions/chat#m=abc") // a redirect carries the fragment along
        assertTrue(cover.reached("$app/sessions/chat#m=abc"))
        assertTrue(cover.reached("$app/sessions/chat"))

        val kept = KeptTarget()
        kept.keep("$app/chat#m=abc")
        kept.shown("$app/chat#m=abc")
        assertNull(kept.kept)

        val opened = OpenedPage("$app/sessions/chat#m=abc")
        opened.shown("$app/sessions/chat#m=abc", 2)
        assertEquals(2, opened.index)
    }

    @Test
    fun onlyAnotherFragmentOfTheShownDocumentIsAMoveWithinIt() {
        assertTrue(SalaLogic.sameDocument("$app/chat", "$app/chat#m=abc"))
        assertTrue(SalaLogic.sameDocument("$app/chat#m=old", "$app/chat#m=abc"))
        assertFalse(SalaLogic.sameDocument("$app/chat", "$app/chat")) // an address with no fragment loads again
        assertFalse(SalaLogic.sameDocument("$app/alpha/items/1", "$app/chat#m=abc"))
        assertFalse(SalaLogic.sameDocument("$app/sessions/chat", "$app/chat#m=abc"))
        assertFalse(SalaLogic.sameDocument(null, "$app/chat#m=abc"))
    }

    @Test
    fun aRedirectIsFollowedOnlyWhileUp() {
        val cover = TapCover()
        cover.redirected("$app/elsewhere")
        assertNull(cover.awaits)
        cover.raise(item)
        cover.redirected("$app/items/1")
        assertTrue(cover.reached("$app/items/1"))
    }

    @Test
    fun aCanvasAsTheServerAnswersItAndAPageWithAFragmentCount() {
        val cover = TapCover()
        cover.raise("$app/?board=alpha&canvas=3")
        assertTrue(cover.reached("$app/alpha/canvas/3?at=board"))
        cover.raise("$item#note")
        assertTrue(cover.reached("$item#note"))
    }

    @Test
    fun theChatIsBothOfItsPathsOnAnAppPageOnly() {
        assertTrue(SalaLogic.isChatPage(SalaLogic.START_URL))
        assertTrue(SalaLogic.isChatPage("$app/sessions/chat"))
        assertTrue(SalaLogic.isChatPage("$app/sessions/chat/abc?x=1"))
        assertFalse(SalaLogic.isChatPage(item))
        assertFalse(SalaLogic.isChatPage("$app/"))
        assertFalse(SalaLogic.isChatPage("$app/chatter"))
        assertFalse(SalaLogic.isChatPage("https://example.com/chat"))
        assertFalse(SalaLogic.isChatPage(null))
        // the debug build's test server counts only when named
        assertFalse(SalaLogic.isChatPage("http://test-host.example.test:8000/chat"))
        assertTrue(SalaLogic.isChatPage("http://test-host.example.test:8000/chat", "http://test-host.example.test:8000"))
    }

    @Test
    fun theTestServerIsAnAppPageOnlyWhenNamed() {
        val test = "http://test-host.example.test:8000"
        assertEquals("$test/?item=alpha/1", SalaLogic.startPage(SalaLogic.tappedPage("$test/?item=alpha/1", test), test))
        assertNull(SalaLogic.tappedPage("$test/?item=alpha/1"))
        assertNull(SalaLogic.tappedPage("$test.example.com/", test))
        assertEquals("$test/chat", SalaLogic.startPage(null, test))
        assertEquals(SalaLogic.START_URL, SalaLogic.startPage("$test/x"))
    }
}

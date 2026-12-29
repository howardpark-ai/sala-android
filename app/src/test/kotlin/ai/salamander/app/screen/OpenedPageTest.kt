package ai.salamander.app.screen

import ai.salamander.app.core.WithWords
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Where Back goes from the page a tap or link opened. The WebView's history itself is scripts/tap-check.sh on the emulator. */
class OpenedPageTest : WithWords() {
    private val app = "https://board-app.example.test"
    private val item = "$app/?item=alpha/1"

    private fun openedAt(index: Int) = OpenedPage(item).apply { shown(item, index) }

    @Test
    fun onTheOpenedPageItselfBackIsNotOrdinary() {
        assertFalse(openedAt(1).ordinaryBack(item, at = 1, canGoBack = true))
    }

    /** A side panel or a board item adds a history entry with the page's own address: Back closes it first. */
    @Test
    fun anEntryAboveTheOpenedPageWithItsAddressIsAnOrdinaryBack() {
        assertTrue(openedAt(1).ordinaryBack(item, at = 2, canGoBack = true))
        assertTrue(openedAt(0).ordinaryBack("$item#note", at = 3, canGoBack = true))
    }

    @Test
    fun aPageMovedOnToIsAnOrdinaryBackWhateverItsIndex() {
        assertTrue(openedAt(1).ordinaryBack("$app/?item=alpha/2", at = 2, canGoBack = true))
        assertTrue(openedAt(1).ordinaryBack("$app/overview", at = 1, canGoBack = true))
        assertFalse(openedAt(1).ordinaryBack("$app/overview", at = 0, canGoBack = false))
    }

    @Test
    fun theIndexIsWhereThePageFirstShowed() {
        val opened = OpenedPage(item)
        opened.shown("$app/chat", 0)
        assertNull(opened.index) // the page before it is still on the screen
        // not known yet: as for the opened page
        assertFalse(opened.ordinaryBack(item, at = 2, canGoBack = true))
        opened.shown(item, 1)
        opened.shown(item, 2) // a later load of the same address does not move it
        assertEquals(1, opened.index)
    }
}

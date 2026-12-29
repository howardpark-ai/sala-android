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

    @Test
    fun aPageMovedOnToBeforeTheOpenedOneShowedHasAWayBack() {
        assertTrue(OpenedPage(item).movedOn("$app/overview", canGoBack = true))
        assertFalse(OpenedPage(item).movedOn("$app/overview", canGoBack = false))
        assertFalse(OpenedPage(item).movedOn("$item#note", canGoBack = true))
    }

    @Test
    fun theFloorIsWhereThePageFirstShowed() {
        val opened = OpenedPage(item)
        opened.shown("$app/chat", 0)
        assertNull(opened.index) // the page before it is still on the screen
        opened.shown(item, 1)
        opened.shown(item, 2) // a later load of the same address does not move it
        assertEquals(1, opened.index)
    }
}

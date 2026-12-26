package ai.salamander.app.screen

import ai.salamander.app.core.WithWords
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The board redirects an item's `?item=` address to its path address on the same host, and the app rewrites board links to the `?item=` form
 * ([SalaLogic.boardPage]). The redirect must be followed, not rewritten back: the three questions SalaActivity.shouldOverrideUrlLoading asks of an
 * address, in its order, must answer "let the WebView load it".
 */
class ItemRedirectTest : WithWords() {
    @Test
    fun aRedirectToThePathAddressOnTheAppHostIsFollowedNotRewritten() {
        for (path in listOf("/alpha/items/1", "/alpha/items/1/brief", "/beta-dev/items/b12", "/gamma-team/items/3?x=1")) {
            val url = "https://board-app.example.test$path"
            assertFalse(url, SalaLogic.isSignInNavigation(url))
            assertNull(url, SalaLogic.chatLinkPage(url))
            assertTrue(url, SalaLogic.staysInApp(url))
        }
    }
}

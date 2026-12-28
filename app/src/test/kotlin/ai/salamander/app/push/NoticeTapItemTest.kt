package ai.salamander.app.push

import ai.salamander.app.core.WithWords
import ai.salamander.app.screen.Hosts
import ai.salamander.app.screen.SalaLogic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A tap on a "your move" notification opens that item. The tap carries the notice's address as EXTRA_OPEN; a cold start
 * (onCreate) and a warm one (onNewIntent) both read it with SalaLogic.tappedPage and open SalaLogic.startPage of it, so one chain is checked for both.
 */
class NoticeTapItemTest : WithWords() {
    private val app = "https://board-app.example.test"

    private fun message(board: String, item: String, url: String) =
        """{"title":"Your move","body":"Sign the form","tag":"sala-item:$board#$item","url":"$url","board":"$board","item":"$item"}"""

    /** The page the WebView loads for a tap on [message]: what the notification's extra holds, then what each start path makes of it. */
    private fun opened(message: String): String {
        val extra = SalaNotice.parse(message).url
        val cold = SalaLogic.startPage(SalaLogic.tappedPage(extra))
        val warm = SalaLogic.startPage(SalaLogic.tappedPage(extra))
        assertEquals(cold, warm)
        return cold
    }

    @Test
    fun eachOfThreeBoardsOpensItsItemColdAndWarm() {
        assertEquals("$app/?item=board-a/12", opened(message("board-a", "12", "https://stackshot.example.test/?item=board-a/12")))
        assertEquals("$app/?item=board-b/7", opened(message("board-b", "7", "https://board-b.example.test/?item=board-b/7")))
        assertEquals("$app/?item=board-c/s3", opened(message("board-c", "s3", "")))
    }

    @Test
    fun theItemFieldsWinOverAUrlOnAnotherHost() {
        val notice = SalaNotice.parse(message("board-b", "7", "https://board-b.example.test/?item=board-b/7"))
        assertEquals("$app/?item=board-b/7", notice.url)
        assertTrue(SalaLogic.staysInApp(notice.url))
        assertTrue(SalaLogic.isSalaOrigin(notice.url))
    }

    @Test
    fun anOlderNoticeWithOnlyTheBoardsBrowserAddressOpensTheSamePageOnTheAppAddress() {
        for ((board, id) in listOf("board-a" to "12", "board-b" to "7", "board-c" to "s3")) {
            val url = "https://${Hosts.BOARD_HOST}/?item=$board/$id"
            assertEquals("$app/?item=$board/$id", opened("""{"title":"t","url":"$url"}"""))
        }
        assertEquals("$app/other/9", opened("""{"title":"t","url":"https://stackshot.example.test/other/9"}"""))
    }

    @Test
    fun aPathOnlyUrlResolvesAgainstTheAppAddress() {
        assertEquals("$app/?item=board-a/4", opened("""{"title":"t","url":"/?item=board-a/4"}"""))
    }

    @Test
    fun aNoticeWithNoItemFallsBackToTheChat() {
        assertEquals("$app/chat", opened("""{"title":"t","body":"b"}"""))
        assertEquals("$app/chat", opened("""{"title":"t","url":"chat"}"""))
        assertEquals("$app/chat", opened("not json"))
        assertEquals("$app/chat", opened("""{"title":"t","board":"board-a"}"""))
    }

    @Test
    fun aBadBoardOrItemIsNoItem() {
        for ((board, item) in listOf("" to "1", "board-a" to "", "board a" to "1", "board-a" to "0", "board-a" to "1/2", "board-a" to "S1", "../x" to "1", "1a" to "1")) {
            assertNull("$board/$item", SalaLogic.itemPage(board, item))
        }
        assertEquals("$app/chat", opened(message("board-a", "1/2", "")))
    }

    @Test
    fun anAddressOnAForeignHostIsNeverOpenedByATap() {
        assertNull(SalaLogic.tappedPage("https://evil.example.test/?item=board-a/1"))
        assertNull(SalaLogic.tappedPage("http://board-app.example.test/?item=board-a/1"))
        assertNull(SalaLogic.tappedPage(null))
        assertEquals("$app/chat", SalaLogic.startPage(SalaLogic.tappedPage("https://evil.example.test/")))
        // a user:password or port on the board's browser address is not rewritten
        assertEquals("https://u@stackshot.example.test/?item=board-a/1", SalaNotice.target("https://u@stackshot.example.test/?item=board-a/1"))
    }
}

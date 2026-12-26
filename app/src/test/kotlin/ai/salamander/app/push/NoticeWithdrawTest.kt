package ai.salamander.app.push

import ai.salamander.app.core.WithWords
import ai.salamander.app.screen.SalaBridge
import com.sun.net.httpserver.HttpServer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.InetSocketAddress

/** A notice leaves the phone once its matter is handled on any device. */
class NoticeWithdrawTest : WithWords() {
    /** The tags on the phone after [messages] arrive in order, starting from [shown]. */
    private fun after(shown: List<String>, vararg messages: String): List<String> {
        val on = shown.toMutableList()
        for (message in messages) {
            SalaNotice.parse(message).deliver(close = { on.remove(it) }, show = { on.remove(it.tag); on.add(it.tag) })
        }
        return on
    }

    @Test
    fun aWithdrawalClosesItsNoticeAndShowsNothing() {
        assertEquals(emptyList<String>(), after(listOf("sala-item:a#1"), """{"withdraw":true,"gone":["sala-item:a#1"]}"""))
        assertEquals(emptyList<String>(), after(emptyList(), """{"withdraw":true,"gone":["sala-item:a#1"]}"""))
    }

    @Test
    fun theOtherNoticeStays() {
        assertEquals(listOf("sala-item:a#2"), after(listOf("sala-item:a#1", "sala-item:a#2"), """{"withdraw":true,"gone":["sala-item:a#1"]}"""))
    }

    @Test
    fun aNewNoticeAlsoClosesWhatWasHandledMeanwhile() {
        val message = """{"title":"t","tag":"sala-item:a#3","gone":["sala-item:a#1"]}"""
        assertEquals(listOf("sala-item:a#2", "sala-item:a#3"), after(listOf("sala-item:a#1", "sala-item:a#2"), message))
    }

    @Test
    fun anItemThatComesBackShowsAgain() {
        val back = """{"title":"t","tag":"sala-item:a#1"}"""
        assertEquals(listOf("sala-item:a#1"), after(listOf("sala-item:a#1"), """{"withdraw":true,"gone":["sala-item:a#1"]}""", back))
    }

    @Test
    fun theServerIsToldThisAppTakesWithdrawals() {
        val keys = PushSubscriptionKeys("https://push.example.test/a", "pub", "secret")
        assertTrue(JSONObject(SalaBridge.pushReply(1, true, keys)).getBoolean("withdraw"))
    }

    @Test
    fun whatWasHandledIsAskedWithTheSession() {
        val got = mutableListOf<String>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            got += listOf(exchange.requestMethod, exchange.requestURI.path, exchange.requestHeaders.getFirst("Cookie"))
            val body = """{"gone":["sala-item:a#1"]}""".toByteArray()
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        try {
            assertEquals(listOf("sala-item:a#1"), PushGone.fetch("c=1", "http://127.0.0.1:" + server.address.port))
        } finally {
            server.stop(0)
        }
        assertEquals(listOf("GET", PushGone.PATH, "c=1"), got)
    }

    @Test
    fun theAppAsksTheBoardAtItsSessionsPassThrough() {
        // The literal address: the board passes /sessions/ on to sala, and answers 404 for /api/push/gone.
        var asked = ""
        PushGone.fetch("c=1", open = { asked = it.toString(); throw IOException() })
        assertEquals("https://board-app.example.test/sessions/api/push/gone", asked)
    }

    @Test
    fun aServerThatCannotTellClosesNothing() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange -> exchange.sendResponseHeaders(302, -1); exchange.close() }
        server.start()
        try {
            assertEquals(emptyList<String>(), PushGone.fetch("c=1", "http://127.0.0.1:" + server.address.port))
        } finally {
            server.stop(0)
        }
    }
}

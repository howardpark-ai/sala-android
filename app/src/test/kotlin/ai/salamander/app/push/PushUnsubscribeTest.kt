package ai.salamander.app.push

import ai.salamander.app.core.WithWords
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PushUnsubscribeTest : WithWords() {
    @Test
    fun bodyIsJsonWithTheEndpointEscaped() {
        assertEquals("{\"endpoint\":\"https://p.example/a\"}", PushUnsubscribe.body("https://p.example/a"))
        assertEquals("{\"endpoint\":\"a\\\"b\\\\c\\u000ad\"}", PushUnsubscribe.body("a\"b\\c\nd"))
    }

    @Test
    fun sendsOnlyWithEndpointAndCookie() {
        assertTrue(PushUnsubscribe.canSend("https://p.example/a", "c=1"))
        assertFalse(PushUnsubscribe.canSend(null, "c=1"))
        assertFalse(PushUnsubscribe.canSend("", "c=1"))
        assertFalse(PushUnsubscribe.canSend("https://p.example/a", null))
        assertFalse(PushUnsubscribe.canSend("https://p.example/a", " "))
    }

    @Test
    fun postReallySendsTheRequestWithCookieAndBody() {
        val seen = java.util.concurrent.LinkedBlockingQueue<List<String>>()
        val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex ->
            val body = ex.requestBody.readBytes().toString(Charsets.UTF_8)
            seen.add(listOf(ex.requestMethod, ex.requestURI.path, ex.requestHeaders.getFirst("Cookie") ?: "", body))
            ex.sendResponseHeaders(204, -1)
            ex.close()
        }
        server.start()
        try {
            val result = PushUnsubscribe.post("https://p.example/a", "c=1; d=2", "http://127.0.0.1:" + server.address.port)
            val got = seen.poll(5, java.util.concurrent.TimeUnit.SECONDS)
            assertEquals("status 204", result)
            assertEquals(listOf("POST", PushUnsubscribe.PATH, "c=1; d=2", "{\"endpoint\":\"https://p.example/a\"}"), got)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun postReturnsFailedTextWhenConnectionRefused() {
        val port = java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1")).use { it.localPort }
        val result = PushUnsubscribe.post("https://p.example/a", "c=1", "http://127.0.0.1:$port")
        assertTrue(result, result.startsWith("failed ("))
        assertFalse(result, result.contains("p.example"))
    }

    @Test
    fun pathIsTheServersUnsubscribeRoute() {
        assertEquals("/api/push/unsubscribe", PushUnsubscribe.PATH)
    }
}

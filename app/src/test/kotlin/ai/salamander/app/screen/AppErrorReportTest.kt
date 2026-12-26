package ai.salamander.app.screen

import ai.salamander.app.core.WithWords
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class AppErrorReportTest : WithWords() {
    private lateinit var dir: File
    private var now = 1_000_000_000_000L

    @Before fun setUp() { dir = java.nio.file.Files.createTempDirectory("app-error-test").toFile() }
    @After fun tearDown() { dir.deleteRecursively() }

    private fun store() = AppErrorReport.Store(dir) { now }
    private fun report(code: Int = -2) = AppErrorReport.json(AppErrorReport.LOAD_ERROR, code, "/chat", "0.5.12", 34, false, 1234)

    @Test
    fun shapeDropsHostQueryFragmentAndIds() {
        assertEquals("/chat", AppErrorReport.shape("https://board-app.example.test/chat?x=secret#frag"))
        assertEquals("/sessions/chat", AppErrorReport.shape("https://sala-app.example.test/sessions/chat"))
        assertEquals("/sessions/:id", AppErrorReport.shape("https://sala-app.example.test/sessions/pier-main?token=1"))
        assertEquals("/notes/:id/edit", AppErrorReport.shape("https://b.example/notes/12345/edit"))
        assertEquals("/chat/:id", AppErrorReport.shape("https://b.example/chat/3f2a9c1e-7b1d-4d2a-8f00-aa11bb22cc33"))
        assertEquals("/app-signin/:id", AppErrorReport.shape("https://b.example/app-signin/Ab12Cd"))
        assertEquals("/", AppErrorReport.shape("https://b.example"))
        assertEquals("/", AppErrorReport.shape(null))
        assertFalse(AppErrorReport.shape("http://test-host.example.test:5000/chat").contains("test-host.example.test"))
    }

    @Test
    fun shapeIsAtMost80Chars() {
        val long = "https://b.example/" + (1..60).joinToString("/") { "abc" }
        assertTrue(AppErrorReport.shape(long).length <= 80)
    }

    @Test
    fun jsonHasTheContractFieldsAndStaysSmall() {
        val o = JSONObject(AppErrorReport.json("http-error", 503, "/chat", "0.5.12", 34, true, 99_999_999_999))
        assertEquals("http-error", o.getString("kind"))
        assertEquals(503, o.getInt("code"))
        assertEquals("/chat", o.getString("path"))
        assertEquals("0.5.12", o.getString("app"))
        assertEquals(34, o.getInt("sdk"))
        assertTrue(o.getBoolean("retry"))
        assertEquals(AppErrorReport.MAX_T_CLIENT, o.getLong("t_client"))
        assertEquals(7, o.length())
        assertTrue(report().length < 1024)
    }

    @Test
    fun throttleAllowsOnePer30Seconds() {
        val s = store()
        assertTrue(s.allow())
        now += 29_000
        assertFalse(s.allow())
        now += 1_000
        assertTrue(s.allow())
    }

    @Test
    fun throttleSurvivesARestartAndStopsAt20PerDay() {
        var sent = 0
        repeat(30) {
            if (store().allow()) sent++ // a new Store each time: the numbers live in the file
            now += 31_000
        }
        assertEquals("sent", 20, sent)
        now += 86_400_000L
        assertTrue(store().allow())
    }

    @Test
    fun oneSlotKeepsTheNewestPendingReport() {
        val s = store()
        s.savePending(report(1))
        s.savePending(report(2))
        assertEquals(2, JSONObject(store().pending()!!).getInt("code"))
        s.clearPending()
        assertNull(s.pending())
    }

    private fun server(status: Int, seen: LinkedBlockingQueue<List<String>>): com.sun.net.httpserver.HttpServer {
        val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex ->
            val body = ex.requestBody.readBytes().toString(Charsets.UTF_8)
            seen.add(listOf(ex.requestMethod, ex.requestURI.toString(), ex.requestHeaders.getFirst("Cookie") ?: "", ex.requestHeaders.getFirst("Content-Type") ?: "", body))
            ex.sendResponseHeaders(status, -1)
            ex.close()
        }
        server.start()
        return server
    }

    @Test
    fun postSendsMethodPathHeadersAndBody() {
        val seen = LinkedBlockingQueue<List<String>>()
        val server = server(204, seen)
        try {
            val code = AppErrorReport.post(report(), "c=1; d=2", "http://127.0.0.1:" + server.address.port)
            assertEquals(204, code)
            assertEquals(listOf("POST", "/sessions/api/app-error", "c=1; d=2", "application/json", report()), seen.poll(5, TimeUnit.SECONDS))
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun a204ClearsThePendingReportAndOtherAnswersKeepIt() {
        for ((status, cleared) in listOf(204 to true, 401 to false, 403 to false, 503 to false)) {
            val s = AppErrorReport.Store(File(dir, "s$status").also { it.mkdirs() }) { now }
            val seen = LinkedBlockingQueue<List<String>>()
            val server = server(status, seen)
            try {
                AppErrorReport.submit(s, report(status), "c=1", "http://127.0.0.1:" + server.address.port)
                assertEquals("status $status", cleared, s.pending() == null)
            } finally {
                server.stop(0)
            }
        }
    }

    @Test
    fun offlineKeepsTheReportAndTheNextStartSendsIt() {
        val s = store()
        val dead = java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1")).use { it.localPort }
        AppErrorReport.submit(s, report(7), "c=1", "http://127.0.0.1:$dead")
        assertEquals(7, JSONObject(s.pending()!!).getInt("code"))
        now += 60_000
        val seen = LinkedBlockingQueue<List<String>>()
        val server = server(204, seen)
        try {
            AppErrorReport.flush(store(), "c=1", "http://127.0.0.1:" + server.address.port)
            assertEquals(report(7), seen.poll(5, TimeUnit.SECONDS)!![4])
            assertNull(store().pending())
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun noCookieSendsNothingAndKeepsTheReport() {
        val s = store()
        val seen = LinkedBlockingQueue<List<String>>()
        val server = server(204, seen)
        try {
            AppErrorReport.submit(s, report(), null, "http://127.0.0.1:" + server.address.port)
            AppErrorReport.flush(s, " ", "http://127.0.0.1:" + server.address.port)
            assertNull(seen.poll(300, TimeUnit.MILLISECONDS))
            assertTrue(s.pending() != null)
        } finally {
            server.stop(0)
        }
    }

    /** The JVM drops Origin from a real connection (a restricted header there, not on Android), so a fake one records what the app sets. */
    @Test
    fun postGoesThroughTheBoardsSessionsPassThroughWithItsOwnOrigin() {
        var asked: java.net.URL? = null
        val headers = mutableMapOf<String, String>()
        val code = AppErrorReport.post(report(), "c=1") { url ->
            asked = url
            object : java.net.HttpURLConnection(url) {
                override fun connect() {}
                override fun disconnect() {}
                override fun usingProxy() = false
                override fun setRequestProperty(key: String, value: String) { headers[key] = value }
                override fun getOutputStream() = java.io.ByteArrayOutputStream()
                override fun getInputStream() = java.io.ByteArrayInputStream(ByteArray(0))
                override fun getResponseCode() = 204
            }
        }
        assertEquals(204, code)
        assertEquals("https://board-app.example.test/sessions/api/app-error", asked.toString())
        assertEquals("https://board-app.example.test", headers["Origin"])
        assertEquals("c=1", headers["Cookie"])
    }

    @Test
    fun postReturnsMinusOneWhenConnectionRefused() {
        val port = java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1")).use { it.localPort }
        assertEquals(-1, AppErrorReport.post(report(), "c=1", "http://127.0.0.1:$port"))
    }
}

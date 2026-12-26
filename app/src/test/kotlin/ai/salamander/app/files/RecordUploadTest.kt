package ai.salamander.app.files

import ai.salamander.app.core.RunStore
import ai.salamander.app.core.WithWords
import ai.salamander.app.core.withTempFolder
import com.sun.net.httpserver.HttpServer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.TimeZone
import java.util.zip.ZipFile

class RecordUploadTest : WithWords() {
    private val seoul = TimeZone.getTimeZone("Asia/Seoul")
    private val sent = RecordUpload.Outcome.Sent
    private val offline = RecordUpload.Outcome.Unavailable("offline")
    private val failed = RecordUpload.Outcome.Failed("HTTP 413")

    /** Three finished runs, newest first, as the store lists them. */
    private fun threeRuns(dir: File): List<File> {
        val store = RunStore(File(dir, "runs"))
        repeat(3) {
            val run = store.create(1_795_789_800_000 + it * 60_000L, seoul)
            File(run, RunStore.LOG).writeText("")
        }
        return store.list()
    }

    /** One pass in which the server answers [answer] for each zip; the names of the runs offered to it, in order. */
    private fun pass(dir: File, runs: List<File>, log: MutableList<String> = mutableListOf(), answer: (String) -> RecordUpload.Outcome): List<String> {
        val offered = mutableListOf<String>()
        val work = File(dir, "upload")
        RecordUpload.pass(runs, work, send = { zip ->
            ZipFile(zip).use { z -> assertTrue(z.getEntry("${zip.nameWithoutExtension}/${RunStore.LOG}") != null) }
            offered.add(zip.nameWithoutExtension)
            answer(zip.nameWithoutExtension)
        }, log = { log.add(it) })
        assertEquals("zips left behind", emptyList<String>(), work.list().orEmpty().toList())
        return offered
    }

    @Test
    fun anAcceptedRecordIsMarkedAndNeverSentAgain() = withTempFolder { dir ->
        val runs = threeRuns(dir)
        assertEquals(runs.map { it.name }.sorted(), pass(dir, runs) { sent })
        assertTrue(runs.all(RunStore::isSent))
        assertEquals(emptyList<String>(), pass(dir, runs) { sent })
    }

    @Test
    fun whenNothingCanBeSentThePassStopsAndEveryRecordIsTriedAgainLater() = withTempFolder { dir ->
        val runs = threeRuns(dir)
        val oldestFirst = runs.map { it.name }.sorted()
        val log = mutableListOf<String>()
        assertEquals(oldestFirst.take(1), pass(dir, runs, log) { offline })
        assertTrue(runs.none(RunStore::isSent))
        assertTrue(log.toString(), log.last().startsWith("${oldestFirst[0]}: not sent, offline"))
        assertEquals(oldestFirst, pass(dir, runs) { sent })
        assertTrue(runs.all(RunStore::isSent))
    }

    @Test
    fun aRecordThatFailsDoesNotHoldTheOthersBackAndIsKept() = withTempFolder { dir ->
        val runs = threeRuns(dir)
        val oldestFirst = runs.map { it.name }.sorted()
        assertEquals(oldestFirst, pass(dir, runs) { if (it == oldestFirst[0]) failed else sent })
        assertEquals(listOf(false, true, true), oldestFirst.map { name -> RunStore.isSent(runs.single { it.name == name }) })
        assertEquals(oldestFirst.take(1), pass(dir, runs) { failed })
    }

    @Test
    fun aRunDeletedSinceItWasListedIsSkipped() = withTempFolder { dir ->
        val runs = threeRuns(dir)
        check(runs[1].deleteRecursively())
        assertEquals(listOf(runs[2].name, runs[0].name), pass(dir, runs) { sent })
        assertFalse(runs[1].exists())
    }

    @Test
    fun theMarkIsNotPartOfTheRecord() = withTempFolder { dir ->
        val run = threeRuns(dir)[0]
        RunStore.markSent(run)
        val zip = File(dir, "x.zip")
        RunStore.zip(run, zip, seoul)
        ZipFile(zip).use { z -> assertEquals(listOf("summary.txt", "events.log").map { "${run.name}/$it" }, z.entries().toList().map { it.name }) }
    }

    @Test
    fun onlyTheServersOwnYesCountsAsSent() {
        assertEquals(sent, RecordUpload.outcome(200, """{"ok":true,"name":"call.zip"}"""))
        // a sign-in page, an empty answer and a no are all answers with status 200 that stored nothing
        for (body in listOf("<html>Sign in</html>", "", """{"ok":false}""")) {
            assertTrue(body, RecordUpload.outcome(200, body) is RecordUpload.Outcome.Unavailable)
        }
        for (status in listOf(201, 204, 302, 401, 403, 404, 405, 500, 502, 507)) {
            assertTrue("$status", RecordUpload.outcome(status, """{"ok":true}""") is RecordUpload.Outcome.Unavailable)
        }
        for (status in listOf(400, 413, 415)) assertTrue("$status", RecordUpload.outcome(status, "") is RecordUpload.Outcome.Failed)
    }

    @Test
    fun aConnectionThatBreaksWhileSendingCountsAgainstThatRecordOnly() = withTempFolder { dir ->
        val zip = File(dir, "x.zip").apply { writeBytes(ByteArray(8_000_000)) }
        java.net.ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
            val hangUp = kotlin.concurrent.thread {
                server.accept().use { it.getInputStream().read() } // takes the first byte, then closes
            }
            val outcome = RecordUpload.post(zip, "a=made-up", "http://127.0.0.1:${server.localPort}")
            hangUp.join(10_000)
            assertTrue(outcome.toString(), outcome is RecordUpload.Outcome.Failed)
        }
    }

    private fun withServer(status: Int, body: String, location: String? = null, block: (String, MutableList<Triple<String, Map<String, String?>, ByteArray>>) -> Unit) {
        val requests = mutableListOf<Triple<String, Map<String, String?>, ByteArray>>()
        val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        server.createContext("/") { exchange ->
            val headers = listOf("Cookie", "Content-Type", "Origin").associateWith { exchange.requestHeaders.getFirst(it) }
            requests.add(Triple("${exchange.requestMethod} ${exchange.requestURI}", headers, exchange.requestBody.readBytes()))
            if (location != null) exchange.responseHeaders.add("Location", location)
            val bytes = body.toByteArray()
            exchange.sendResponseHeaders(status, if (bytes.isEmpty()) -1 else bytes.size.toLong())
            if (bytes.isNotEmpty()) exchange.responseBody.write(bytes)
            exchange.close()
        }
        server.start()
        try {
            block("http://${server.address.hostString}:${server.address.port}", requests)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun theZipIsPostedWithTheSessionsCookies() = withTempFolder { dir ->
        val zip = File(dir, "x.zip").apply { writeBytes(ByteArray(100_000) { it.toByte() }) }
        withServer(200, """{"ok":true}""") { site, requests ->
            assertEquals(sent, RecordUpload.post(zip, "__Host-sala_app=made-up", site))
            val (line, headers, bytes) = requests.single()
            assertEquals("POST /api/call-record", line)
            assertEquals("__Host-sala_app=made-up", headers["Cookie"])
            assertEquals("application/zip", headers["Content-Type"])
            assertArrayEquals(zip.readBytes(), bytes)
        }
    }

    @Test
    fun aRedirectIsNotFollowed() = withTempFolder { dir ->
        val zip = File(dir, "x.zip").apply { writeText("zip") }
        withServer(200, """{"ok":true}""") { elsewhere, followed ->
            withServer(302, "", location = "$elsewhere/sign-in") { site, _ ->
                assertTrue(RecordUpload.post(zip, "a=made-up", site) is RecordUpload.Outcome.Unavailable)
            }
            assertEquals(0, followed.size)
        }
    }

    @Test
    fun withNoCookiesNothingIsSent() = withTempFolder { dir ->
        val zip = File(dir, "x.zip").apply { writeText("zip") }
        withServer(200, """{"ok":true}""") { site, requests ->
            for (none in listOf(null, "")) assertTrue(RecordUpload.post(zip, none, site) is RecordUpload.Outcome.Unavailable)
            assertEquals(0, requests.size)
        }
    }

    @Test
    fun noServerIsReportedWithoutTheCookie() = withTempFolder { dir ->
        val zip = File(dir, "x.zip").apply { writeText("zip") }
        val port = java.net.ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort }
        val outcome = RecordUpload.post(zip, "__Host-sala_app=made-up", "http://127.0.0.1:$port")
        assertTrue(outcome is RecordUpload.Outcome.Unavailable)
        assertFalse(outcome.toString().contains("made-up"))
    }
}

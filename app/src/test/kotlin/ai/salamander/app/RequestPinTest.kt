package ai.salamander.app

import ai.salamander.app.core.WithWords
import ai.salamander.app.core.withTempFolder
import ai.salamander.app.files.RecordUpload
import ai.salamander.app.push.PushGone
import ai.salamander.app.push.PushUnsubscribe
import ai.salamander.app.screen.AppErrorReport
import ai.salamander.app.signin.NativeSignIn
import ai.salamander.app.update.AppUpdate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLConnection
import java.net.URLStreamHandler

/**
 * What each of the app's requests sets on its connection: method, address, timeouts, redirects, caches, body mode, headers and body. The `pin:`
 * scheme hands every client a recording connection instead of a socket.
 */
class RequestPinTest : WithWords() {
    private class Recorder(url: URL) : HttpURLConnection(url) {
        val headers = linkedMapOf<String, String>()
        val body = ByteArrayOutputStream()
        var disconnected = false
        override fun connect() {}
        override fun disconnect() { disconnected = true }
        override fun usingProxy() = false
        override fun setRequestProperty(key: String, value: String) { headers[key] = value }
        override fun getOutputStream() = body
        override fun getResponseCode() = answer.status
        override fun getInputStream() = ByteArrayInputStream(answer.body.toByteArray())
        override fun getErrorStream() = ByteArrayInputStream(answer.body.toByteArray())
        override fun getHeaderFields(): Map<String?, List<String>> = answer.headers

        fun settings() = "$requestMethod $url connect=$connectTimeout read=$readTimeout redirects=$instanceFollowRedirects " +
            "caches=$useCaches out=$doOutput fixed=${if (fixedContentLengthLong >= 0) fixedContentLengthLong else fixedContentLength.toLong()}"
    }

    private class Answer(val status: Int, val body: String = "", val headers: Map<String?, List<String>> = emptyMap())

    private companion object {
        var answer = Answer(200)
        val made = ArrayList<Recorder>()

        init {
            // one factory per JVM; null leaves every other scheme to the JDK
            URL.setURLStreamHandlerFactory { protocol ->
                if (protocol != "pin") null else object : URLStreamHandler() {
                    override fun openConnection(u: URL): URLConnection = Recorder(u).also { made.add(it) }
                }
            }
        }

        const val SITE = "pin://h"
        const val COOKIE = "c=1; d=2"
        const val JSON = "application/json"
        const val ACCEPT = "application/json, application/vnd.android.package-archive"
    }

    @Before fun reset() {
        made.clear()
        answer = Answer(200)
    }

    private fun only(settings: String, headers: Map<String, String>, body: String = "") {
        val c = made.single()
        assertEquals(settings, c.settings())
        assertEquals(headers, c.headers)
        assertEquals(body, c.body.toString("UTF-8"))
        assertTrue("disconnected", c.disconnected)
    }

    @Test fun recordUpload() = withTempFolder { dir ->
        val zip = File(dir, "x.zip").apply { writeText("zip") }
        answer = Answer(200, """{"ok":true}""")
        assertEquals(RecordUpload.Outcome.Sent, RecordUpload.post(zip, COOKIE, SITE))
        only(
            "POST pin://h/api/call-record connect=15000 read=60000 redirects=false caches=false out=true fixed=3",
            mapOf("Content-Type" to "application/zip", "Cookie" to COOKIE),
            "zip",
        )
    }

    @Test fun pushGone() {
        answer = Answer(200, """{"gone":["a","b"]}""")
        assertEquals(listOf("a", "b"), PushGone.fetch(COOKIE, SITE))
        only("GET pin://h/sessions/api/push/gone connect=10000 read=10000 redirects=false caches=false out=false fixed=-1", mapOf("Cookie" to COOKIE))
    }

    @Test fun pushUnsubscribe() {
        answer = Answer(404)
        assertEquals("status 404", PushUnsubscribe.post("https://p.example/a", COOKIE, SITE))
        only(
            "POST pin://h/api/push/unsubscribe connect=10000 read=10000 redirects=false caches=false out=true fixed=-1",
            mapOf("Content-Type" to JSON, "Cookie" to COOKIE),
            """{"endpoint":"https://p.example/a"}""",
        )
    }

    @Test fun appErrorReport() {
        answer = Answer(204)
        assertEquals(204, AppErrorReport.post("""{"k":1}""", COOKIE, SITE))
        only(
            "POST pin://h/sessions/api/app-error connect=5000 read=5000 redirects=false caches=false out=true fixed=-1",
            mapOf("Content-Type" to JSON, "Cookie" to COOKIE, "Origin" to SITE),
            """{"k":1}""",
        )
    }

    @Test fun updateCheck() {
        answer = Answer(404)
        assertEquals(AppUpdate.Check.NonePublished, AppUpdate.fetchLatest(SITE, COOKIE, {}))
        only("GET pin://h/app-update/latest connect=15000 read=60000 redirects=false caches=false out=false fixed=-1", mapOf("Accept" to ACCEPT, "Cookie" to COOKIE))
        made.clear()
        AppUpdate.fetchLatest(SITE, COOKIE, {}, anonymous = true)
        only("GET pin://h/app-update/latest connect=15000 read=60000 redirects=false caches=false out=false fixed=-1", mapOf("Accept" to ACCEPT))
    }

    @Test fun updateDownload() = withTempFolder { dir ->
        answer = Answer(500)
        val note = AppUpdate.Note(2, "2", 1, "0".repeat(64))
        AppUpdate.download(SITE, COOKIE, note, File(dir, "a.apk"), {}, {})
        only("GET pin://h/app-update/apk connect=15000 read=60000 redirects=false caches=false out=false fixed=-1", mapOf("Accept" to ACCEPT, "Cookie" to COOKIE))
    }

    @Test fun signInNonce() {
        answer = Answer(200, "n".repeat(20))
        assertEquals("n".repeat(20), (NativeSignIn.fetchNonce(SITE) as NativeSignIn.Reply.Nonce).value)
        only("POST pin://h/app-signin/nonce connect=15000 read=15000 redirects=false caches=false out=true fixed=0", emptyMap())
    }

    @Test fun signInExchange() {
        answer = Answer(204, headers = mapOf<String?, List<String>>("Set-Cookie" to listOf("__Host-sala_app=v; Path=/")))
        assertTrue(NativeSignIn.exchange("t o", "n", SITE) is NativeSignIn.Reply.Session)
        only(
            "POST pin://h/app-signin/google connect=15000 read=15000 redirects=false caches=false out=true fixed=20",
            mapOf("Content-Type" to "application/x-www-form-urlencoded"),
            "id_token=t+o&nonce=n",
        )
    }

    @Test fun anAddressThatCannotBeOpenedIsAFailedSignIn() {
        val reply = NativeSignIn.fetchNonce("nowhere") as NativeSignIn.Reply.Failed
        assertEquals(NativeSignIn.Kind.NETWORK, reply.failure.kind)
    }
}

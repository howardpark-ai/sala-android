package ai.salamander.app.update

import ai.salamander.app.R
import ai.salamander.app.core.WithWords
import ai.salamander.app.core.Words
import ai.salamander.app.core.withTempFolder
import com.sun.net.httpserver.HttpServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress
import java.security.MessageDigest

class AppUpdateTest : WithWords() {
    private val sha = "a".repeat(64)
    private fun note(code: Int = 12, name: String = "0.6.0", size: Long = 5_000_000, hash: String = sha) = AppUpdate.Note(code, name, size, hash)
    private fun body(code: Int = 12, name: String = "0.6.0", size: Long = 5_000_000, hash: String = sha) =
        """{"versionCode":$code,"versionName":"$name","size":$size,"sha256":"$hash"}"""

    // ---- the note

    @Test fun `a 200 note is parsed`() {
        assertEquals(AppUpdate.Check.Latest(note()), AppUpdate.parseCheck(200, body()))
    }

    @Test fun `a 404 means nothing is published`() {
        assertEquals(AppUpdate.Check.NonePublished, AppUpdate.parseCheck(404, """{"error":"none published"}"""))
    }

    @Test fun `a 503 means the published update is incomplete`() {
        assertEquals(AppUpdate.Check.Incomplete, AppUpdate.parseCheck(503, """{"error":"the published update is incomplete"}"""))
    }

    @Test fun `401 403 and a redirect mean not signed in`() {
        for (status in listOf(401, 403, 301, 302, 307)) assertEquals("status $status", AppUpdate.Check.NotSignedIn, AppUpdate.parseCheck(status, ""))
    }

    @Test fun `other statuses and a bad note are a failed check`() {
        assertTrue(AppUpdate.parseCheck(500, "oops") is AppUpdate.Check.Failed)
        assertTrue(AppUpdate.parseCheck(200, "<html>login</html>") is AppUpdate.Check.Failed)
        assertTrue(AppUpdate.parseCheck(200, """{"versionCode":12}""") is AppUpdate.Check.Failed)
        assertTrue(AppUpdate.parseCheck(200, body(hash = "xyz")) is AppUpdate.Check.Failed)
        assertTrue(AppUpdate.parseCheck(200, body(hash = "A".repeat(64))) is AppUpdate.Check.Failed) // the server's digest is lower case hex
        assertTrue(AppUpdate.parseCheck(200, body(size = 0)) is AppUpdate.Check.Failed)
        assertTrue(AppUpdate.parseCheck(200, body(size = AppUpdate.MAX_APK_BYTES + 1)) is AppUpdate.Check.Failed)
        assertTrue(AppUpdate.parseCheck(200, body(code = 0)) is AppUpdate.Check.Failed)
        assertTrue(AppUpdate.parseCheck(200, body(name = "")) is AppUpdate.Check.Failed)
    }

    // ---- versions, hash, signing certificate

    @Test fun `only a higher version code is newer`() {
        assertTrue(AppUpdate.isNewer(note(code = 12), 11))
        assertFalse(AppUpdate.isNewer(note(code = 11), 11))
        assertFalse(AppUpdate.isNewer(note(code = 10), 11))
    }

    @Test fun `the sha256 of bytes is lower case hex`() {
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", AppUpdate.sha256Hex("abc".toByteArray()))
        assertEquals("00ff10", AppUpdate.hex(byteArrayOf(0, -1, 16)))
    }

    @Test fun `certificates match only when the signer sets are equal and not empty`() {
        assertTrue(AppUpdate.certsMatch(setOf("aa"), setOf("aa")))
        assertTrue(AppUpdate.certsMatch(setOf("aa", "bb"), setOf("bb", "aa")))
        assertFalse(AppUpdate.certsMatch(setOf("aa"), setOf("bb")))
        assertFalse(AppUpdate.certsMatch(setOf("aa"), setOf("aa", "bb")))
        assertFalse(AppUpdate.certsMatch(emptySet(), emptySet()))
    }

    // ---- the notice: once per version, never for a version that is not newer

    @Test fun `the notice shows once per version`() {
        assertTrue(AppUpdate.noticeDue(latestCode = 12, installedCode = 11, lastNoticedCode = 0))
        assertFalse(AppUpdate.noticeDue(latestCode = 12, installedCode = 11, lastNoticedCode = 12))
        assertTrue(AppUpdate.noticeDue(latestCode = 13, installedCode = 11, lastNoticedCode = 12))
        assertFalse(AppUpdate.noticeDue(latestCode = 11, installedCode = 11, lastNoticedCode = 0))
        assertFalse(AppUpdate.noticeDue(latestCode = 10, installedCode = 11, lastNoticedCode = 0))
    }

    @Test fun `an automatic check waits for its interval`() {
        assertTrue(AppUpdate.autoCheckDue(now = 10_000_000, lastCheckAt = 0))
        assertFalse(AppUpdate.autoCheckDue(now = 1_000, lastCheckAt = 500))
        assertTrue(AppUpdate.autoCheckDue(now = 500 + AppUpdate.AUTO_CHECK_INTERVAL_MS, lastCheckAt = 500))
        assertTrue(AppUpdate.autoCheckDue(now = 10, lastCheckAt = 5_000)) // the clock went back
    }

    // ---- what the menu shows

    @Test fun `the menu text says what is the case`() {
        fun text(state: AppUpdate.State) = AppUpdate.statusText(state, "0.5.0")
        assertEquals(Words.of(R.string.update_check), text(AppUpdate.State.Idle))
        assertEquals(Words.of(R.string.update_checking), text(AppUpdate.State.Checking))
        assertEquals(Words.of(R.string.update_up_to_date, "0.5.0"), text(AppUpdate.State.UpToDate))
        assertEquals(Words.of(R.string.update_available, "0.6.0", "4.8"), text(AppUpdate.State.Available(note(size = 5_000_000))))
        assertEquals(Words.of(R.string.update_downloading, "0.6.0", "40"), text(AppUpdate.State.Downloading(note(size = 1000), 400)))
        assertEquals(Words.of(R.string.update_verifying), text(AppUpdate.State.Verifying(note())))
        assertEquals(Words.of(R.string.update_needs_permission), text(AppUpdate.State.NeedsInstallPermission(note())))
        assertEquals(Words.of(R.string.update_installing, "0.6.0"), text(AppUpdate.State.Installing(note())))
        assertEquals(Words.of(R.string.update_not_signed_in), text(AppUpdate.State.Error(AppUpdate.Problem.NOT_SIGNED_IN)))
        assertEquals(Words.of(R.string.update_none_published), text(AppUpdate.State.Error(AppUpdate.Problem.NONE_PUBLISHED)))
        assertEquals(Words.of(R.string.update_incomplete), text(AppUpdate.State.Error(AppUpdate.Problem.INCOMPLETE)))
        assertEquals(Words.of(R.string.update_check_failed), text(AppUpdate.State.Error(AppUpdate.Problem.CHECK_FAILED)))
        assertEquals(Words.of(R.string.update_download_failed), text(AppUpdate.State.Error(AppUpdate.Problem.DOWNLOAD_FAILED)))
        assertEquals(Words.of(R.string.update_download_corrupt), text(AppUpdate.State.Error(AppUpdate.Problem.DOWNLOAD_CORRUPT)))
        assertEquals(Words.of(R.string.update_wrong_signer), text(AppUpdate.State.Error(AppUpdate.Problem.WRONG_SIGNER)))
        assertEquals(Words.of(R.string.update_install_refused), text(AppUpdate.State.Error(AppUpdate.Problem.INSTALL_REFUSED)))
    }

    @Test fun `the button follows the state`() {
        assertEquals(Words.of(R.string.word_check), AppUpdate.actionLabel(AppUpdate.State.Idle))
        assertEquals(Words.of(R.string.word_update), AppUpdate.actionLabel(AppUpdate.State.Available(note())))
        assertEquals(Words.of(R.string.word_update), AppUpdate.actionLabel(AppUpdate.State.NeedsInstallPermission(note())))
        assertEquals(Words.of(R.string.word_check), AppUpdate.actionLabel(AppUpdate.State.UpToDate))
        assertEquals(Words.of(R.string.word_check), AppUpdate.actionLabel(AppUpdate.State.Error(AppUpdate.Problem.CHECK_FAILED)))
        assertNull(AppUpdate.actionLabel(AppUpdate.State.Checking))
        assertNull(AppUpdate.actionLabel(AppUpdate.State.Downloading(note(), 0)))
        assertEquals(Words.of(R.string.word_check), AppUpdate.actionLabel(AppUpdate.State.Installing(note()))) // the system's Install screen can be dismissed without an answer
    }

    // ---- what the verify decides (pure)

    private fun verdict(
        pkg: String? = "app.me", code: Long = 12, own: String = "app.me", noteCode: Int = 12, installed: Long = 11,
        mine: Set<String> = setOf("aa"), theirs: Set<String> = setOf("aa"),
    ) = AppUpdate.verifyArchive(pkg, code, own, noteCode, installed, mine, theirs)

    @Test fun `an archive of this app at the published higher version with the same signer is accepted`() {
        assertNull(verdict())
    }

    @Test fun `an archive of another package is refused`() {
        assertEquals(AppUpdate.Problem.WRONG_SIGNER, verdict(pkg = "app.other"))
        assertEquals(AppUpdate.Problem.WRONG_SIGNER, verdict(pkg = null))
    }

    @Test fun `an archive that is not at the published version code is refused`() {
        assertEquals(AppUpdate.Problem.WRONG_SIGNER, verdict(code = 13))
    }

    @Test fun `an archive whose version code is not higher than the installed one is refused`() {
        assertEquals(AppUpdate.Problem.WRONG_SIGNER, verdict(code = 11, noteCode = 11, installed = 11))
        assertEquals(AppUpdate.Problem.WRONG_SIGNER, verdict(code = 10, noteCode = 10, installed = 11))
    }

    @Test fun `an archive with another signer is refused`() {
        assertEquals(AppUpdate.Problem.WRONG_SIGNER, verdict(theirs = setOf("bb")))
        assertEquals(AppUpdate.Problem.WRONG_SIGNER, verdict(theirs = emptySet()))
        assertEquals(AppUpdate.Problem.WRONG_SIGNER, verdict(mine = emptySet(), theirs = emptySet()))
    }

    // ---- what a finished check shows, and what the button does

    @Test fun `a failed or signed out automatic check leaves the menu as it was and does not count as asked`() {
        for (answer in listOf(AppUpdate.Check.Failed("HTTP 500"), AppUpdate.Check.NotSignedIn)) {
            val auto = AppUpdate.checkOutcome(answer, manual = false, installedCode = 11)
            assertNull(auto.state)
            assertFalse(auto.answered)
            val tapped = AppUpdate.checkOutcome(answer, manual = true, installedCode = 11)
            assertTrue(tapped.state is AppUpdate.State.Error)
            assertFalse(tapped.answered)
        }
    }

    @Test fun `an answer from the server counts as asked`() {
        val newer = AppUpdate.checkOutcome(AppUpdate.Check.Latest(note(code = 12)), manual = false, installedCode = 11)
        assertEquals(AppUpdate.State.Available(note(code = 12)), newer.state)
        assertTrue(newer.answered)
        assertEquals(AppUpdate.State.UpToDate, AppUpdate.checkOutcome(AppUpdate.Check.Latest(note(code = 11)), manual = false, installedCode = 11).state)
        for (answer in listOf(AppUpdate.Check.NonePublished, AppUpdate.Check.Incomplete)) {
            assertTrue(AppUpdate.checkOutcome(answer, manual = false, installedCode = 11).answered)
            assertEquals(AppUpdate.State.Idle, AppUpdate.checkOutcome(answer, manual = false, installedCode = 11).state)
            assertTrue(AppUpdate.checkOutcome(answer, manual = true, installedCode = 11).state is AppUpdate.State.Error)
        }
    }

    @Test fun `a check while the install screen is pending reads the installed version`() {
        assertEquals(AppUpdate.State.UpToDate, AppUpdate.afterInstallCheck(note(code = 12), installedCode = 12))
        assertEquals(AppUpdate.State.UpToDate, AppUpdate.afterInstallCheck(note(code = 12), installedCode = 13))
        assertEquals(AppUpdate.State.Available(note(code = 12)), AppUpdate.afterInstallCheck(note(code = 12), installedCode = 11))
    }

    @Test fun `the button does nothing while busy, updates when offered and checks otherwise`() {
        assertEquals(AppUpdate.Tap.UPDATE, AppUpdate.tapAction(AppUpdate.State.Available(note())))
        assertEquals(AppUpdate.Tap.UPDATE, AppUpdate.tapAction(AppUpdate.State.NeedsInstallPermission(note())))
        assertEquals(AppUpdate.Tap.NONE, AppUpdate.tapAction(AppUpdate.State.Downloading(note(), 0))) // a second tap on Update lands here
        assertEquals(AppUpdate.Tap.NONE, AppUpdate.tapAction(AppUpdate.State.Verifying(note())))
        assertEquals(AppUpdate.Tap.NONE, AppUpdate.tapAction(AppUpdate.State.Checking))
        assertEquals(AppUpdate.Tap.CHECK, AppUpdate.tapAction(AppUpdate.State.Installing(note())))
        assertEquals(AppUpdate.Tap.CHECK, AppUpdate.tapAction(AppUpdate.State.UpToDate))
        assertEquals(AppUpdate.Tap.CHECK, AppUpdate.tapAction(AppUpdate.State.Error(AppUpdate.Problem.CHECK_FAILED)))
    }

    // ---- the transfer, against a local server

    private class Fake : AutoCloseable {
        val server: HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val cookies = ArrayList<String?>()
        val auths = ArrayList<String?>()
        val site get() = "http://127.0.0.1:${server.address.port}"
        fun route(path: String, status: Int, bytes: ByteArray, headers: Map<String, String> = emptyMap()) {
            server.createContext(path) { ex ->
                cookies.add(ex.requestHeaders.getFirst("Cookie"))
                auths.add(ex.requestHeaders.getFirst("Authorization"))
                headers.forEach { (k, v) -> ex.responseHeaders.add(k, v) }
                ex.sendResponseHeaders(status, if (bytes.isEmpty()) -1 else bytes.size.toLong())
                if (bytes.isNotEmpty()) ex.responseBody.use { it.write(bytes) }
                ex.close()
            }
        }
        init { server.start() }
        override fun close() = server.stop(0)
    }

    @Test fun `the check sends the cookie and reads the note`() {
        Fake().use { fake ->
            fake.route("/app-update/latest", 200, body().toByteArray())
            val check = AppUpdate.fetchLatest(fake.site, "a=b", log = {})
            assertEquals(AppUpdate.Check.Latest(note()), check)
            assertEquals(listOf<String?>("a=b"), fake.cookies)
        }
    }

    @Test fun `no cookie means not signed in without a request`() {
        Fake().use { fake ->
            fake.route("/app-update/latest", 200, body().toByteArray())
            assertEquals(AppUpdate.Check.NotSignedIn, AppUpdate.fetchLatest(fake.site, null, log = {}))
            assertEquals(AppUpdate.Check.NotSignedIn, AppUpdate.fetchLatest(fake.site, " ", log = {}))
            assertTrue(fake.cookies.isEmpty())
        }
    }

    @Test fun `the unsigned request has no cookie and no auth header, whatever cookie string is at hand`() {
        val signedIn = AppUpdate.requestHeaders("a=b", anonymous = false)
        assertEquals("a=b", signedIn["Cookie"])
        for (headers in listOf(AppUpdate.requestHeaders("a=b", anonymous = true), AppUpdate.requestHeaders(null, anonymous = true), AppUpdate.requestHeaders(null, anonymous = false))) {
            assertEquals(setOf("Accept"), headers.keys)
        }
    }

    @Test fun `an anonymous check asks without any cookie or auth header and reads the note`() {
        Fake().use { fake ->
            fake.route("/app-update/latest", 200, body().toByteArray())
            assertEquals(AppUpdate.Check.Latest(note()), AppUpdate.fetchLatest(fake.site, null, log = {}, anonymous = true))
            assertEquals(AppUpdate.Check.Latest(note()), AppUpdate.fetchLatest(fake.site, "a=b", log = {}, anonymous = true)) // a cookie at hand is still not sent
            assertEquals(listOf<String?>(null, null), fake.cookies)
            assertEquals(listOf<String?>(null, null), fake.auths)
        }
    }

    @Test fun `an anonymous check that the server still refuses says not signed in`() {
        Fake().use { fake ->
            fake.route("/app-update/latest", 401, ByteArray(0))
            assertEquals(AppUpdate.Check.NotSignedIn, AppUpdate.fetchLatest(fake.site, null, log = {}, anonymous = true))
        }
    }

    @Test fun `an anonymous download asks without any cookie or auth header and keeps the good file`() {
        withTempFolder { dir ->
            Fake().use { fake ->
                val bytes = apkBytes()
                fake.route("/app-update/apk", 200, bytes)
                val target = File(dir, "u.apk")
                val result = AppUpdate.download(fake.site, null, note(size = bytes.size.toLong(), hash = hashOf(bytes)), target, {}, log = {}, anonymous = true)
                assertEquals(AppUpdate.Download.Done, result)
                assertTrue(target.readBytes().contentEquals(bytes))
                assertEquals(listOf<String?>(null), fake.cookies)
                assertEquals(listOf<String?>(null), fake.auths)
            }
        }
    }

    @Test fun `the sign-in screen's button says check, or install with the version, and is off while busy`() {
        assertEquals(Words.of(R.string.signed_out_update), AppUpdate.signedOutLabel(AppUpdate.State.Idle))
        assertEquals(Words.of(R.string.signed_out_update), AppUpdate.signedOutLabel(AppUpdate.State.UpToDate))
        assertEquals(Words.of(R.string.signed_out_update), AppUpdate.signedOutLabel(AppUpdate.State.Error(AppUpdate.Problem.CHECK_FAILED)))
        assertEquals(Words.of(R.string.update_install_version, "0.6.0"), AppUpdate.signedOutLabel(AppUpdate.State.Available(note())))
        assertEquals(Words.of(R.string.update_install_version, "0.6.0"), AppUpdate.signedOutLabel(AppUpdate.State.NeedsInstallPermission(note())))
        assertNull(AppUpdate.signedOutLabel(AppUpdate.State.Checking))
        assertNull(AppUpdate.signedOutLabel(AppUpdate.State.Downloading(note(), 0)))
        assertNull(AppUpdate.signedOutLabel(AppUpdate.State.Verifying(note())))
        assertEquals("", AppUpdate.signedOutNote(AppUpdate.State.Idle, "0.5.7"))
        assertEquals(Words.of(R.string.update_up_to_date, "0.5.7"), AppUpdate.signedOutNote(AppUpdate.State.UpToDate, "0.5.7"))
    }

    @Test fun `every signed out state asks without the cookie and a signed in phone keeps sending it`() {
        assertEquals(false, AppUpdate.goesAnonymous(hasSession = true, signedOutFlag = false, signInBarShown = false))
        assertEquals(true, AppUpdate.goesAnonymous(hasSession = false, signedOutFlag = false, signInBarShown = false)) // the first sign-in failed, no cookie
        assertEquals(true, AppUpdate.goesAnonymous(hasSession = true, signedOutFlag = false, signInBarShown = true)) // a cookie the server did not take
        assertEquals(true, AppUpdate.goesAnonymous(hasSession = true, signedOutFlag = true, signInBarShown = false)) // the logged-out screen with a leftover cookie
        assertEquals(true, AppUpdate.goesAnonymous(hasSession = false, signedOutFlag = true, signInBarShown = false))
    }

    @Test fun `a redirect to a login page is not followed`() {
        Fake().use { fake ->
            fake.route("/app-update/latest", 302, ByteArray(0), mapOf("Location" to "${fake.site}/login"))
            fake.route("/login", 200, "login".toByteArray())
            assertEquals(AppUpdate.Check.NotSignedIn, AppUpdate.fetchLatest(fake.site, "a=b", log = {}))
            assertEquals(1, fake.cookies.size) // only the first address was asked
        }
    }

    @Test fun `no connection is a failed check`() {
        val dead = Fake().use { it.site }
        assertTrue(AppUpdate.fetchLatest(dead, "a=b", log = {}) is AppUpdate.Check.Failed)
    }

    private fun apkBytes() = ByteArray(300_000) { (it * 31).toByte() }
    private fun hashOf(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    @Test fun `a good download is written and its hash and size are accepted`() {
        withTempFolder { dir ->
            Fake().use { fake ->
                val bytes = apkBytes()
                fake.route("/app-update/apk", 200, bytes)
                val target = File(dir, "u.apk")
                val seen = ArrayList<Long>()
                val result = AppUpdate.download(fake.site, "a=b", note(size = bytes.size.toLong(), hash = hashOf(bytes)), target, { seen.add(it) }, log = {})
                assertEquals(AppUpdate.Download.Done, result)
                assertTrue(target.readBytes().contentEquals(bytes))
                assertEquals(bytes.size.toLong(), seen.last())
                assertEquals(listOf<String?>("a=b"), fake.cookies)
            }
        }
    }

    @Test fun `a download with another hash is deleted and corrupt`() {
        withTempFolder { dir ->
            Fake().use { fake ->
                val bytes = apkBytes()
                fake.route("/app-update/apk", 200, bytes)
                val target = File(dir, "u.apk")
                assertEquals(AppUpdate.Download.Corrupt, AppUpdate.download(fake.site, "a=b", note(size = bytes.size.toLong(), hash = sha), target, {}, log = {}))
                assertFalse(target.exists())
            }
        }
    }

    @Test fun `a download of another size is deleted and corrupt`() {
        withTempFolder { dir ->
            Fake().use { fake ->
                val bytes = apkBytes()
                fake.route("/app-update/apk", 200, bytes)
                val target = File(dir, "u.apk")
                assertEquals(AppUpdate.Download.Corrupt, AppUpdate.download(fake.site, "a=b", note(size = bytes.size + 5L, hash = hashOf(bytes)), target, {}, log = {}))
                assertFalse(target.exists())
            }
        }
    }

    @Test fun `a download that is refused or redirected is not signed in or failed`() {
        withTempFolder { dir ->
            Fake().use { fake ->
                fake.route("/app-update/apk", 403, ByteArray(0))
                assertEquals(AppUpdate.Download.NotSignedIn, AppUpdate.download(fake.site, "a=b", note(), File(dir, "u.apk"), {}, log = {}))
            }
            Fake().use { fake ->
                fake.route("/app-update/apk", 302, ByteArray(0), mapOf("Location" to "${fake.site}/login"))
                assertEquals(AppUpdate.Download.NotSignedIn, AppUpdate.download(fake.site, "a=b", note(), File(dir, "u.apk"), {}, log = {}))
            }
            Fake().use { fake ->
                fake.route("/app-update/apk", 500, "x".toByteArray())
                assertTrue(AppUpdate.download(fake.site, "a=b", note(), File(dir, "u.apk"), {}, log = {}) is AppUpdate.Download.Failed)
            }
            assertEquals(emptyList<String>(), dir.list()!!.toList())
        }
    }

    @Test fun `a signed out phone does not download`() {
        withTempFolder { dir ->
            assertEquals(AppUpdate.Download.NotSignedIn, AppUpdate.download("http://127.0.0.1:1", null, note(), File(dir, "u.apk"), {}, log = {}))
        }
    }

    @Test fun `a server that sends more than the note says is corrupt and the file is deleted`() {
        withTempFolder { dir ->
            Fake().use { fake ->
                val bytes = apkBytes()
                fake.route("/app-update/apk", 200, bytes)
                val target = File(dir, "u.apk")
                val result = AppUpdate.download(fake.site, "a=b", note(size = bytes.size - 1_000L, hash = hashOf(bytes)), target, {}, log = {})
                assertEquals(AppUpdate.Download.Corrupt, result)
                assertFalse(target.exists())
            }
        }
    }

    @Test fun `a canceled download stops, deletes its file and is not an error`() {
        withTempFolder { dir ->
            Fake().use { fake ->
                val bytes = ByteArray(2_000_000) { (it * 7).toByte() }
                fake.route("/app-update/apk", 200, bytes)
                val target = File(dir, "u.apk")
                val cancel = AppUpdate.Cancel()
                val seen = ArrayList<Long>()
                val result = AppUpdate.download(fake.site, "a=b", note(size = bytes.size.toLong(), hash = hashOf(bytes)), target, { seen.add(it); cancel.cancel() }, log = {}, cancel = cancel)
                assertEquals(AppUpdate.Download.Cancelled, result)
                assertFalse(target.exists())
                assertTrue("stopped after the first chunk, saw $seen", seen.size < 5)
            }
        }
    }

    @Test fun `a download canceled before it starts does not ask the server`() {
        withTempFolder { dir ->
            Fake().use { fake ->
                fake.route("/app-update/apk", 200, apkBytes())
                val cancel = AppUpdate.Cancel().also { it.cancel() }
                assertEquals(AppUpdate.Download.Cancelled, AppUpdate.download(fake.site, "a=b", note(), File(dir, "u.apk"), {}, log = {}, cancel = cancel))
                assertTrue(fake.cookies.isEmpty())
            }
        }
    }
    // ---- a check never overwrites a running update

    @Test fun `a check result is dropped when the state moved on and applied when it did not`() {
        val n = note()
        val result = AppUpdate.State.Available(n)
        for (moved in listOf(AppUpdate.State.Downloading(n, 10), AppUpdate.State.Verifying(n), AppUpdate.State.Installing(n))) {
            assertNull("state $moved", AppUpdate.applyCheckResult(moved, AppUpdate.State.Idle, result))
        }
        assertEquals(result, AppUpdate.applyCheckResult(AppUpdate.State.Idle, AppUpdate.State.Idle, result))
        assertEquals(result, AppUpdate.applyCheckResult(AppUpdate.State.Checking, AppUpdate.State.Checking, result))
    }

    // ---- the cancel and size checks of the copy loop, each pinned alone (a stream whose read never throws)

    private class Endless(private val bytes: Long) : java.io.InputStream() {
        var reads = 0
        var given = 0L
        override fun read() = throw UnsupportedOperationException()
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            reads++
            if (given >= bytes) return -1
            val n = minOf(len.toLong(), bytes - given).toInt()
            given += n
            return n
        }
    }

    @Test fun `the copy loop stops at a cancel even when the read keeps working`() {
        val input = Endless(10_000_000)
        val cancel = AppUpdate.Cancel()
        val out = java.io.ByteArrayOutputStream()
        val result = AppUpdate.copyBody(input, out, MessageDigest.getInstance("SHA-256"), 10_000_000, cancel, { cancel.cancel() })
        assertTrue(result.cancelled)
        assertEquals("one chunk read, then the cancel", 1, input.reads)
        assertEquals(64 * 1024, out.size())
    }

    @Test fun `the copy loop stops one chunk after the note's size`() {
        val input = Endless(10_000_000)
        val out = java.io.ByteArrayOutputStream()
        val result = AppUpdate.copyBody(input, out, MessageDigest.getInstance("SHA-256"), 100_000, AppUpdate.Cancel(), {})
        assertFalse(result.cancelled)
        assertTrue("read ${input.given}", input.given in 100_001..(100_000 + 64 * 1024))
        assertTrue("written ${out.size()}", out.size() <= 100_000)
    }

    @Test fun `a failed or canceled version offers itself again and a kept file offers Install`() {
        val failed = AppUpdate.State.Error(AppUpdate.Problem.DOWNLOAD_FAILED, note())
        assertEquals(AppUpdate.Tap.UPDATE, AppUpdate.tapAction(failed))
        assertEquals(AppUpdate.Tap.UPDATE, AppUpdate.tapAction(AppUpdate.State.Canceled(note())))
        assertEquals(AppUpdate.Tap.INSTALL, AppUpdate.tapAction(AppUpdate.State.ReadyToInstall(note())))
        assertEquals(Words.of(R.string.word_update), AppUpdate.actionLabel(failed))
        assertEquals(Words.of(R.string.update_install_version, "0.6.0"), AppUpdate.signedOutLabel(AppUpdate.State.ReadyToInstall(note())))
        assertEquals(Words.of(R.string.update_install_version, "0.6.0"), AppUpdate.signedOutLabel(failed))
    }

    @Test fun `the strip shows a measured download with Cancel and a spinner where there is no measure`() {
        val downloading = AppUpdate.banner(AppUpdate.State.Downloading(note(size = 200), 50), "0.5.0")!!
        assertEquals(25, downloading.percent)
        assertEquals(AppUpdate.BannerAction.CANCEL, downloading.action)
        assertFalse(downloading.closable)
        for (state in listOf(AppUpdate.State.Verifying(note()), AppUpdate.State.Installing(note()))) {
            val banner = AppUpdate.banner(state, "0.5.0")!!
            assertTrue(banner.spinning)
            assertNull(banner.percent)
            assertNull(banner.action)
        }
        assertTrue(AppUpdate.banner(AppUpdate.State.Installing(note()), "0.5.0")!!.closable) // a spinner the system never answers can be put away
    }

    @Test fun `the strip offers the button again after a cancel, a failure or a refusal and is absent when nothing was started`() {
        assertEquals(AppUpdate.BannerAction.UPDATE, AppUpdate.banner(AppUpdate.State.Canceled(note()), "0.5.0")!!.action)
        assertEquals(AppUpdate.BannerAction.INSTALL, AppUpdate.banner(AppUpdate.State.ReadyToInstall(note(), canceled = true), "0.5.0")!!.action)
        for (problem in listOf(AppUpdate.Problem.DOWNLOAD_FAILED, AppUpdate.Problem.INSTALL_REFUSED))
            assertEquals(AppUpdate.BannerAction.UPDATE, AppUpdate.banner(AppUpdate.State.Error(problem, note()), "0.5.0")!!.action)
        for (state in listOf(AppUpdate.State.Idle, AppUpdate.State.Checking, AppUpdate.State.UpToDate, AppUpdate.State.Available(note()), AppUpdate.State.Error(AppUpdate.Problem.CHECK_FAILED)))
            assertNull(state.toString(), AppUpdate.banner(state, "0.5.0"))
    }

    @Test fun `a newer version on the server replaces a kept download and nothing else does`() {
        val kept = note()
        assertTrue(AppUpdate.supersedes(kept, AppUpdate.State.Available(kept.copy(versionCode = kept.versionCode + 1))))
        assertFalse(AppUpdate.supersedes(kept, AppUpdate.State.Available(kept)))
        assertFalse(AppUpdate.supersedes(kept, AppUpdate.State.UpToDate))
        assertFalse(AppUpdate.supersedes(kept, AppUpdate.State.Error(AppUpdate.Problem.CHECK_FAILED)))
        assertFalse(AppUpdate.supersedes(kept, null))
    }

    @Test fun `a refused install drops the file and a canceled one keeps it`() {
        val aborted = 3 // PackageInstaller.STATUS_FAILURE_ABORTED
        assertFalse(AppUpdate.installRefused(aborted, "INSTALL_FAILED_ABORTED: User rejected permissions"))
        assertFalse(AppUpdate.installRefused(aborted, null))
        assertTrue(AppUpdate.installRefused(aborted, "INSTALL_FAILED_VERIFICATION_FAILURE: not allowed"))
        assertTrue(AppUpdate.installRefused(2, null)) // STATUS_FAILURE_BLOCKED
        assertFalse(AppUpdate.installRefused(0, null)) // STATUS_SUCCESS
        assertEquals("INSTALL_FAILED: <path> gone", AppUpdate.logMessage("INSTALL_FAILED: /data/app/vmdl1.tmp/base.apk gone"))
    }

    @Test fun `back at an install with no answer offers Install again`() {
        val state = AppUpdate.State.Installing(note(), askable = true)
        assertEquals(AppUpdate.Tap.INSTALL, AppUpdate.tapAction(state))
        assertEquals(AppUpdate.BannerAction.INSTALL, AppUpdate.banner(state, "0.5.0")!!.action)
        assertEquals(Words.of(R.string.word_install), AppUpdate.actionLabel(state))
        assertTrue(AppUpdate.statusText(state, "0.5.0").length <= 120)
    }

    @Test fun `Android's question replaces an older one left in the installer's task`() {
        // Without CLEAR_TASK a task left by Home only comes to the front, still asking about the session that was given up
        val both = android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK
        assertEquals(both, AppUpdate.CONFIRM_FLAGS and both)
    }

    @Test fun `a kept download counts only while its bytes are the published ones`() = withTempFolder { folder ->
        val bytes = "kept apk".toByteArray()
        val file = File(folder, "update-1.apk").apply { writeBytes(bytes) }
        val published = note(size = bytes.size.toLong(), hash = AppUpdate.sha256Hex(bytes))
        assertTrue(AppUpdate.fileMatches(file, published))
        file.writeBytes("kept apK".toByteArray()) // same size, other bytes
        assertFalse(AppUpdate.fileMatches(file, published))
        assertFalse(AppUpdate.fileMatches(File(folder, "gone.apk"), published))
    }
}

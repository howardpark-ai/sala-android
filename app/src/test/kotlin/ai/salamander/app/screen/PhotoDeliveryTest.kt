package ai.salamander.app.screen

import ai.salamander.app.core.withTempFolder
import ai.salamander.app.files.CameraPhotos
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class PhotoDeliveryTest {
    private val later = FakeLater()
    private val scripts = ArrayList<String>()
    private val aloud = ArrayList<String>()
    private var url = SalaLogic.START_URL
    private var answer = "\"wait\""
    private var sayAnswer: String? = null // for a script that only writes a line, when it differs
    private var finished = 0
    private var time = 0L
    private val photos = PhotoDelivery(
        page = ComposerPage(
            url = { url },
            testOrigin = { null },
            evaluate = { script, back ->
                scripts.add(script)
                back(if ("fetch(" in script) answer else sayAnswer ?: answer)
            },
        ),
        later = later,
        words = PhotoWords("not attached", "attaching", "waiting"),
        aloud = { aloud.add(it) },
        log = {},
        now = { time },
    )

    private fun retry(times: Int = 1) = repeat(times) { later.fire(500) }

    private fun attach(folder: File): File {
        val photo = File(folder, "photo-1.jpg").apply { writeText("jpeg") }
        photos.attach(photo, "\"chat-a\"", 0) { finished++ }
        return photo
    }

    @Test
    fun itWaitsForThePageAndThenTheComposerOfItsChat() = withTempFolder { folder ->
        url = "https://example.test/"
        photos.loading = true
        attach(folder)
        url = SalaLogic.START_URL
        retry()
        assertTrue("nothing runs in a loading page", scripts.isEmpty())
        photos.loading = false
        retry()
        assertTrue("!==\"chat-a\")return 'other'" in scripts.last())
        answer = "\"done\""
        retry()
        assertEquals(1, finished)
        assertTrue(later.waiting.isEmpty())
        assertTrue(aloud.isEmpty())
    }

    @Test
    fun aFailedOrLateAttachKeepsThePhotoAndTriesOn() = withTempFolder { folder ->
        answer = "\"error\""
        val photo = attach(folder)
        retry(PhotoDelivery.TRIES * 2)
        assertEquals(0, finished)
        assertTrue(photo.exists())
        assertTrue(later.waiting.isNotEmpty())
        assertTrue(scripts.any { "s.textContent=\"waiting\"" in it })
    }

    @Test
    fun anotherChatIsAskedLessOften() = withTempFolder { folder ->
        answer = "\"other\""
        attach(folder)
        assertEquals(listOf(1000L), later.waiting.map { it.first })
        later.fire(1000)
        later.fire(2000)
        assertEquals(listOf(2000L), later.waiting.map { it.first })
    }

    @Test
    fun aWaitingLineIsDroppedOnceThePhotoIsInOrAfterAStop() = withTempFolder { folder ->
        fun waitingLines() = scripts.count { "s.textContent=\"waiting\"" in it }
        answer = "\"error\""
        sayAnswer = "\"wait\""
        attach(folder)
        answer = "\"done\""
        retry()
        assertEquals(1, finished)
        val lines = waitingLines()
        retry(3)
        assertEquals(lines, waitingLines())
        assertTrue(later.waiting.isEmpty())

        sayAnswer = null
        answer = "\"wait\""
        photos.notAttached()
        photos.stop(lost = false)
        val written = scripts.size
        retry(3)
        assertEquals(written, scripts.size)
        assertTrue(aloud.isEmpty())
    }

    @Test
    fun aPhotoTooOldOrGoneIsSaidToBeLost() = withTempFolder { folder ->
        attach(folder).delete()
        retry()
        assertEquals(1, finished)
        assertTrue(scripts.last().contains("not attached"))
        finished = 0
        attach(folder)
        time = CameraPhotos.KEEP_MILLIS + 1
        retry()
        assertEquals(1, finished)
    }

    @Test
    fun aKeptPhotoIsServedToTheAppsOwnPageOnly() = withTempFolder { folder ->
        attach(folder)
        val path = "${PhotoDelivery.PATH}photo-1.jpg"
        val served = photos.serve(SalaLogic.HOME_URL + path, path)!!
        assertEquals("image/jpeg", served.mime)
        assertEquals("jpeg", String(served.bytes))
        assertNull(photos.serve("https://example.com$path", path))
        assertNull(photos.serve("${SalaLogic.HOME_URL}/chat", "/chat"))
        photos.stop(lost = true)
        assertEquals(listOf("not attached"), aloud)
        assertEquals(404, photos.serve(SalaLogic.HOME_URL + path, path)!!.code)
    }

    @Test
    fun wordsTheComposerNeverShowsAreSaidByTheApp() {
        photos.notAttached()
        retry(PhotoDelivery.TRIES)
        assertEquals(listOf("not attached"), aloud)
    }
}

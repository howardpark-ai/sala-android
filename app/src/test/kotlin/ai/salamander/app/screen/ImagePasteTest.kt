package ai.salamander.app.screen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ImagePasteTest {
    private val later = FakeLater()
    private val log = ArrayList<String>()
    private val scripts = ArrayList<String>()
    private var address = SalaLogic.HOME_URL
    private val paste = ImagePaste({ address }, { scripts.add(it) }, later, { log.add(it) })

    @Test
    fun aSmallImageGoesInsideTheScript() {
        paste.deliver(byteArrayOf(1, 2, 3), "image/png")
        assertTrue("atob(\"AQID\")" in scripts.single())
        assertNull(paste.take(1))
    }

    @Test
    fun nothingIsPastedOffSalaOrTooLarge() {
        paste.deliver(ByteArray(SalaLogic.MAX_IMAGE_BYTES + 1), "image/png")
        address = "https://example.com"
        paste.deliver(byteArrayOf(1), "image/png")
        assertTrue(scripts.isEmpty())
        assertEquals(2, log.size)
    }

    @Test
    fun aPageThatDoesNotReportBackIsSaidAfterTheWait() {
        paste.deliver(byteArrayOf(1), "image/png")
        later.fire(8000)
        assertTrue(log.single().startsWith("ime: error no report"))
    }

    @Test
    fun aReportEndsTheWait() {
        paste.deliver(byteArrayOf(1), "image/png")
        paste.reported("pasted")
        later.fire(8000)
        assertEquals(listOf("ime: pasted"), log)
    }
}

package ai.salamander.app.files

import ai.salamander.app.core.withTempFolder
import ai.salamander.app.screen.MapStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class FileAttachControllerTest {
    private class Device(private val folder: File) : ChooserDevice {
        var pickerError: Exception? = null
        var picker: Int? = null
        override fun photoFolder() = folder
        override fun share(file: File) = "content://ours/${file.name}"
        override fun openPicker(request: Int, media: PhotoMedia, multiple: Boolean) {
            pickerError?.let { throw it }
            picker = request
        }

        override fun key(request: Int) = "chooser-$request"
    }

    private class Screen : Stranded {
        val attached = ArrayList<File>()
        val chats = ArrayList<String>()
        var finish: () -> Unit = {}
        var lost = 0
        var stopped = 0
        var shown: String? = "\"chat-a\""

        override fun chat(answer: (String?) -> Unit) = answer(shown)

        override fun attach(photo: File, chat: String, takenAt: Long, finished: () -> Unit) {
            attached.add(photo)
            chats.add(chat)
            finish = finished
        }

        override fun notAttached() {
            lost++
        }

        override fun stop(lost: Boolean) {
            if (lost) this.lost++
            stopped++
        }
    }

    private class Rig(folder: File, val kept: MapStore = MapStore()) {
        val screen = Screen()
        val device = Device(folder)
        val log = ArrayList<String>()
        val replies = ArrayList<List<String>?>()
        var request = 0
        var photo: Photo? = null
        var types: List<String>? = null
        val record = KeptChooser(device, "ours.app", kept, screen, { log.add(it) })
        val files = FileAttachController(device, "ours.app", { log.add(it) }, record, screen)

        fun open(vararg accept: String) =
            files.open(arrayOf(*accept), false, { replies.add(it) }) { request, types, photo ->
                this.request = request
                this.types = types
                this.photo = photo
            }
    }

    @Test
    fun imagesOnlyGoToThePhotoPicker() = withTempFolder { folder ->
        val rig = Rig(folder)
        rig.open("image/*")
        assertNotNull(rig.device.picker)
        assertNull(rig.types)
        rig.files.result(rig.device.picker!!, true, "content://media/1", emptyList())
        assertEquals(listOf(listOf("content://media/1")), rig.replies)
    }

    @Test
    fun anyFileGoesToTheDocumentsChooserWithTheCamera() = withTempFolder { folder ->
        val rig = Rig(folder)
        rig.open()
        assertNull(rig.device.picker)
        assertEquals(emptyList<String>(), rig.types)
        val photo = rig.photo!!
        assertTrue(photo.file.exists())
        rig.files.result(rig.request, false, null, emptyList())
        assertEquals(listOf<List<String>?>(null), rig.replies)
        assertFalse("an unused photo file goes", photo.file.exists())
    }

    @Test
    fun aTakenPhotoIsAnsweredAndKept() = withTempFolder { folder ->
        val rig = Rig(folder)
        rig.open()
        val photo = rig.photo!!
        photo.file.writeText("jpeg")
        rig.files.result(rig.request, true, null, emptyList())
        assertEquals(listOf(listOf(photo.uri)), rig.replies)
        assertTrue(photo.file.exists())
    }

    @Test
    fun aPickerThatDoesNotOpenFallsBackAndAnswersOnce() = withTempFolder { folder ->
        val rig = Rig(folder)
        rig.device.pickerError = IllegalStateException()
        rig.open("image/*")
        assertEquals(listOf("image/*"), rig.types)
        assertTrue(rig.replies.isEmpty())
        rig.files.inputGone()
        assertEquals(listOf<List<String>?>(null), rig.replies)
    }

    // the camera is up: the file is there, the input waits
    private fun cameraUp(folder: File, kept: MapStore = MapStore()) =
        Rig(folder, kept).apply { open() }

    @Test
    fun aPhotoTakenAfterTheScreenWasClosedGoesIntoTheComposer() = withTempFolder { folder ->
        val before = cameraUp(folder)
        val file = before.photo!!.file
        before.files.inputGone()
        assertEquals(listOf<List<String>?>(null), before.replies)
        file.writeText("jpeg")

        val after = Rig(folder, before.kept)
        assertEquals("chooser-${before.request}", after.record.resume(restored = true))
        after.record.restoredResult(true, null, emptyList())
        assertEquals(listOf(file), after.screen.attached)
        assertEquals(0, after.screen.lost)
        assertTrue(file.exists())
        after.screen.finish()
        assertTrue(before.kept.map.isEmpty())
    }

    @Test
    fun aPageThatLoadedAnewGetsThePhotoFromTheScreen() = withTempFolder { folder ->
        val rig = cameraUp(folder)
        rig.photo!!.file.writeText("jpeg")
        rig.files.inputGone()
        rig.files.result(rig.request, true, null, emptyList())
        assertEquals(listOf<List<String>?>(null), rig.replies)
        assertEquals(listOf(rig.photo!!.file), rig.screen.attached)
    }

    @Test
    fun aPhotoNoCameraAnswerConfirmedNeverComesBack() = withTempFolder { folder ->
        val before = cameraUp(folder)
        before.photo!!.file.writeText("half")
        val after = Rig(folder, before.kept)
        assertNull(after.record.resume(restored = false))
        assertTrue(after.screen.attached.isEmpty())
        assertEquals(1, after.screen.lost)
        assertFalse(before.photo!!.file.exists())
        assertTrue(before.kept.map.isEmpty())
    }

    @Test
    fun aRestartWithNothingTakenSaysNothing() = withTempFolder { folder ->
        val camera = cameraUp(folder)
        val afterCamera = Rig(folder, camera.kept)
        afterCamera.record.resume(restored = false)
        assertEquals(0, afterCamera.screen.lost)
        assertTrue(camera.kept.map.isEmpty())

        val picker = Rig(folder)
        picker.open("image/*")
        val afterPicker = Rig(folder, picker.kept)
        afterPicker.record.resume(restored = false)
        assertEquals(0, afterPicker.screen.lost)
        assertTrue(picker.kept.map.isEmpty())
    }

    @Test
    fun thePhotoStaysWithTheChatItWasTakenIn() = withTempFolder { folder ->
        val before = cameraUp(folder)
        before.photo!!.file.writeText("jpeg")
        before.files.inputGone()
        val after = Rig(folder, before.kept)
        after.screen.shown = "\"chat-b\""
        after.record.resume(restored = true)
        after.record.restoredResult(true, null, emptyList())
        assertEquals(listOf("\"chat-a\""), after.screen.chats)
    }

    @Test
    fun aPhotoWhoseChatIsNotKnownGoesIntoNone() = withTempFolder { folder ->
        val rig = Rig(folder)
        rig.screen.shown = null
        rig.open()
        rig.photo!!.file.writeText("jpeg")
        rig.files.inputGone()
        rig.files.result(rig.request, true, null, emptyList())
        assertTrue(rig.screen.attached.isEmpty())
        assertEquals(1, rig.screen.lost)
    }

    @Test
    fun aPhotoNotYetAttachedIsTriedAtEveryStartAndOutlivesANewChooser() = withTempFolder { folder ->
        val first = cameraUp(folder)
        val file = first.photo!!.file.apply { writeText("jpeg") }
        first.files.inputGone()
        first.files.result(first.request, true, null, emptyList())

        val second = Rig(folder, first.kept)
        second.record.resume(restored = false)
        second.open("image/*")
        second.files.result(second.device.picker!!, false, null, emptyList())

        val third = Rig(folder, first.kept)
        third.record.resume(restored = false)
        assertEquals(listOf(file), third.screen.attached)
        assertEquals(0, third.screen.lost)
    }

    @Test
    fun aSignOutDeletesTheWaitingPhotoAndTheRecord() = withTempFolder { folder ->
        val rig = cameraUp(folder)
        val file = rig.photo!!.file.apply { writeText("jpeg") }
        rig.files.inputGone()
        rig.files.result(rig.request, true, null, emptyList())

        rig.record.forget()
        assertFalse(file.exists())
        assertTrue(rig.kept.map.isEmpty())
        assertEquals(1, rig.screen.stopped)
        assertEquals(1, rig.screen.lost)
    }

    @Test
    fun aCancelledCameraAfterARestartSaysNothing() = withTempFolder { folder ->
        val before = cameraUp(folder)
        val after = Rig(folder, before.kept)
        after.record.resume(restored = true)
        after.record.restoredResult(false, null, emptyList())
        assertTrue(after.screen.attached.isEmpty())
        assertEquals(0, after.screen.lost)
        assertFalse(before.photo!!.file.exists())
        assertTrue(before.kept.map.isEmpty())
    }

    @Test
    fun aPickThatCannotReachItsInputIsSaidToBeLost() = withTempFolder { folder ->
        val before = Rig(folder)
        before.open("image/*")
        val after = Rig(folder, before.kept)
        after.record.resume(restored = true)
        after.record.restoredResult(true, "content://media/1", emptyList())
        assertEquals(1, after.screen.lost)
    }

    @Test
    fun aCameraThatWroteNothingIsSaidInWords() = withTempFolder { folder ->
        val rig = cameraUp(folder)
        rig.files.result(rig.request, true, null, emptyList())
        assertEquals(listOf<List<String>?>(null), rig.replies)
        assertEquals(1, rig.screen.lost)
        assertTrue(rig.kept.map.isEmpty())
    }
}

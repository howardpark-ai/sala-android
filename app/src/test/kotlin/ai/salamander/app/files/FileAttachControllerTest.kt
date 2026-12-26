package ai.salamander.app.files

import ai.salamander.app.core.withTempFolder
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
    }

    private class Rig(folder: File) {
        val device = Device(folder)
        val log = ArrayList<String>()
        val replies = ArrayList<List<String>?>()
        var request = 0
        var photo: Photo? = null
        var types: List<String>? = null
        val files = FileAttachController(device, "ours.app", { log.add(it) })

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
        rig.files.cancel()
        assertEquals(listOf<List<String>?>(null), rig.replies)
    }
}

package ai.salamander.app.files

import ai.salamander.app.core.WithWords
import ai.salamander.app.core.withTempFolder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class FileChooserTest : WithWords() {
    private val own = "hp.ops.calltest"
    private val a = "content://media/external/images/media/1"
    private val b = "content://com.android.providers.downloads.documents/document/2"

    private fun picked(ok: Boolean, data: String?, clip: List<String?> = emptyList()) = FileChooserLogic.picked(ok, data, clip, own)

    @Test
    fun oneFileComesFromTheData() {
        assertEquals(listOf(a), picked(true, a))
    }

    @Test
    fun severalFilesComeFromTheClipInOrder() {
        assertEquals(listOf(a, b), picked(true, null, listOf(a, b)))
        assertEquals(listOf(a, b), picked(true, a, listOf(a, b)))
        assertEquals(listOf(b), picked(true, null, listOf(null, b)))
    }

    @Test
    fun cancelOrAnEmptyAnswerPicksNothing() {
        assertEquals(emptyList<String>(), picked(false, a, listOf(a, b)))
        assertEquals(emptyList<String>(), picked(true, null))
    }

    @Test
    fun onlyOtherAppsContentAddressesPass() {
        assertEquals(emptyList<String>(), picked(true, "file:///data/data/$own/shared_prefs/x.xml"))
        assertEquals(emptyList<String>(), picked(true, "content://$own/x"))
        assertEquals(emptyList<String>(), picked(true, "content://$own.androidx-startup/x"))
        assertEquals(emptyList<String>(), picked(true, "content://0@$own.files/x"))
        assertEquals(listOf(a), picked(true, null, listOf("file:///etc/hosts", a, "content:///x")))
    }

    @Test
    fun acceptBecomesAMimeFilter() {
        assertEquals(listOf("image/*", "video/*"), FileChooserLogic.mimeTypes(arrayOf("image/*", "video/*")))
        assertEquals(listOf("image/*", "video/*"), FileChooserLogic.mimeTypes(arrayOf("image/*,video/*")))
        assertEquals(emptyList<String>(), FileChooserLogic.mimeTypes(arrayOf("")))
        assertEquals(emptyList<String>(), FileChooserLogic.mimeTypes(emptyArray()))
        assertEquals(emptyList<String>(), FileChooserLogic.mimeTypes(null))
        assertEquals(emptyList<String>(), FileChooserLogic.mimeTypes(arrayOf("image/*", ".pdf")))
    }

    @Test
    fun theCameraIsOfferedWhenAnyFileOrAnyImageIsAccepted() {
        for (accept in listOf(null, emptyArray(), arrayOf(""), arrayOf("*/*"), arrayOf("image/*"), arrayOf("image/*,video/*"))) {
            assertTrue(accept.contentToString(), FileChooserLogic.offersCamera(accept))
        }
        for (accept in listOf(arrayOf(".pdf"), arrayOf("image/png"), arrayOf("video/*"), arrayOf("application/pdf,text/plain"))) {
            assertFalse(accept.contentToString(), FileChooserLogic.offersCamera(accept))
        }
    }

    @Test
    fun onlyAnyImageOrAnyVideoGoesToThePhotoPicker() {
        val both = PhotoMedia.IMAGE_AND_VIDEO
        assertEquals(both, FileChooserLogic.photoPickerMedia(arrayOf("image/*", "video/*")))
        assertEquals(both, FileChooserLogic.photoPickerMedia(arrayOf("image/*,video/*")))
        assertEquals(both, FileChooserLogic.photoPickerMedia(arrayOf("video/*", " image/* ")))
        assertEquals(PhotoMedia.IMAGE, FileChooserLogic.photoPickerMedia(arrayOf("image/*")))
        assertEquals(PhotoMedia.VIDEO, FileChooserLogic.photoPickerMedia(arrayOf("video/*")))
    }

    @Test
    fun everyOtherAcceptKeepsTheDocumentsChooser() {
        for (accept in listOf(null, emptyArray(), arrayOf(""), arrayOf("*/*"), arrayOf(".pdf"), arrayOf("image/png"), arrayOf("image/*", "video/mp4"),
            arrayOf("image/*,application/pdf"), arrayOf("image/*", ".jpg"), arrayOf("image/*,*/*"))) {
            assertEquals(accept.contentToString(), null, FileChooserLogic.photoPickerMedia(accept))
        }
    }

    private val photo = "content://$own.files/camera/photo-1.jpg"

    private fun answer(ok: Boolean, bytes: Long, data: String? = null) = FileChooserLogic.answer(ok, photo, bytes, data, emptyList(), own)

    @Test
    fun aWrittenPhotoIsTheAnswerEvenWhenTheResultCarriesNoData() {
        assertEquals(listOf(photo), answer(true, 1000))
        assertEquals(listOf(photo), answer(true, 1000, data = a))
    }

    @Test
    fun anUnwrittenPhotoLeavesThePickedFiles() {
        assertEquals(listOf(a), answer(true, 0, data = a))
        assertEquals(emptyList<String>(), answer(true, 0))
    }

    @Test
    fun aCanceledCameraAnswersNothing() {
        assertEquals(emptyList<String>(), answer(false, 1000))
    }

    @Test
    fun onlyStalePhotosAreDeleted() = withTempFolder { root ->
        val folder = File(root, CameraPhotos.FOLDER)
        val now = 1_800_000_000_000L
        CameraPhotos.deleteStale(folder, now) // no folder yet
        val old = CameraPhotos.create(folder)
        val fresh = CameraPhotos.create(folder)
        assertTrue(old.setLastModified(now - CameraPhotos.KEEP_MILLIS - 60_000))
        assertTrue(fresh.setLastModified(now - 60_000))
        CameraPhotos.deleteStale(folder, now)
        assertEquals(listOf(fresh.name), folder.list()?.toList())
    }

    @Test
    fun aResultAnswersTheWaitingChooserOnce() {
        val answers = mutableListOf<String?>()
        val chooser = PendingChooser<String>()
        val code = chooser.open { answers.add(it) }
        assertTrue(chooser.finish(code, "file"))
        assertFalse(chooser.finish(code, "again"))
        chooser.cancel()
        assertEquals(listOf<String?>("file"), answers)
    }

    @Test
    fun aSecondChooserCancelsTheFirstAndIgnoresItsLateResult() {
        val first = mutableListOf<String?>()
        val second = mutableListOf<String?>()
        val chooser = PendingChooser<String>()
        val old = chooser.open { first.add(it) }
        val new = chooser.open { second.add(it) }
        assertFalse(chooser.finish(old, "late"))
        assertEquals(listOf<String?>(null), first)
        assertEquals(emptyList<String?>(), second)
        assertTrue(chooser.finish(new, "file"))
        assertEquals(listOf<String?>("file"), second)
    }

    @Test
    fun cancelAnswersNothingPickedOnce() {
        val answers = mutableListOf<String?>()
        val chooser = PendingChooser<String>()
        chooser.open { answers.add(it) }
        chooser.cancel()
        chooser.cancel()
        assertEquals(listOf<String?>(null), answers)
    }
}

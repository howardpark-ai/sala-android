package ai.salamander.app.files

import java.io.File
import java.io.IOException

/** Where a camera writes one photo. */
class Photo(val file: File, val uri: String)

/** What opens the choosers. [AndroidChooser] is the real one; each call may throw. */
interface ChooserDevice {
    /** Where the cameras write. */
    fun photoFolder(): File

    /** The address another app can write [file] through. */
    fun share(file: File): String

    fun openPicker(request: Int, media: PhotoMedia, multiple: Boolean)

    /** The name the answer to [request] comes back under, also to a later screen. */
    fun key(request: Int): String
}

/** The page's `<input type=file>` (rules in [FileChooserLogic]). Main thread only. */
class FileAttachController(
    private val device: ChooserDevice,
    private val ownPackage: String,
    private val log: (String) -> Unit,
    private val kept: KeptChooser,
    private val stranded: Stranded,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val chooser = PendingChooser<List<String>>()
    private var pendingPhoto: Photo? = null // where the camera of the latest chooser writes
    private var page: ((List<String>?) -> Unit)? = null // the input that waits, while it exists

    fun deleteStale() = CameraPhotos.deleteStale(device.photoFolder(), now())

    /**
     * Opens a chooser for an input with [accept]; [reply] is called exactly once. [documents] opens
     * the documents chooser with these MIME types, offering the camera when there is a photo.
     */
    fun open(
        accept: Array<String>?,
        multiple: Boolean,
        reply: (List<String>?) -> Unit,
        documents: (request: Int, types: List<String>, photo: Photo?) -> Unit,
    ) {
        deleteStale()
        val media = FileChooserLogic.photoPickerMedia(accept)
        if (media != null && openPicker(reply, media, multiple)) return
        val photo = if (FileChooserLogic.offersCamera(accept)) newPhoto() else null
        val request = chooser.open { picked -> settle(photo, picked) }
        page = reply
        pendingPhoto = photo
        kept.keep(request, photo)
        try {
            val types = FileChooserLogic.mimeTypes(accept)
            documents(request, types, photo)
            val camera = if (photo != null) ", with camera" else ""
            log("file chooser: opened (${types.joinToString().ifEmpty { "any file" }}$camera)")
        } catch (e: Exception) {
            log("file chooser: could not open (${e.javaClass.simpleName})")
            chooser.finish(request, null)
        }
    }

    /**
     * Android's photo picker for an input that takes only images and/or videos. False when it could
     * not be opened: the page's callback is then still unanswered.
     */
    private fun openPicker(
        reply: (List<String>?) -> Unit,
        media: PhotoMedia,
        multiple: Boolean,
    ): Boolean {
        val request = chooser.open { picked -> settle(null, picked) }
        page = reply
        pendingPhoto = null
        kept.keep(request, null)
        val count = if (multiple) "multiple" else "single"
        val what = "${media.name.lowercase().replace("_and_", "+")}, $count"
        return try {
            device.openPicker(request, media, multiple)
            log("file chooser: opened (photo picker, $what)")
            true
        } catch (e: Exception) {
            val why = e.javaClass.simpleName
            log("file chooser: photo picker could not open ($why), using the documents chooser")
            page = null // the documents chooser answers this input instead
            chooser.cancel()
            false
        }
    }

    /** Null when the file cannot be made (a full disk): the chooser then has no camera. */
    private fun newPhoto(): Photo? = try {
        val file = CameraPhotos.create(device.photoFolder())
        Photo(file, device.share(file))
    } catch (e: IOException) {
        log("file chooser: no camera (${e.javaClass.simpleName})")
        null
    }

    fun result(request: Int, ok: Boolean, data: String?, clip: List<String?>) {
        val photo = pendingPhoto
        val bytes = photo?.file?.length() ?: 0
        val picked = FileChooserLogic.answer(ok, photo?.uri, bytes, data, clip, ownPackage)
        if (chooser.finish(request, picked.ifEmpty { null })) {
            log("file chooser: ${picked.size} file(s) picked")
            if (ok && picked.isEmpty()) stranded.notAttached()
        }
    }

    /**
     * The input that asked is going, with its page or its screen, while the chooser may still be
     * up: its callback is answered empty, and [KeptChooser] takes the answer.
     */
    fun inputGone() {
        val waiting = page ?: return
        page = null
        waiting(null)
    }

    private fun settle(photo: Photo?, picked: List<String>?) {
        val waiting = page ?: return kept.stray(photo, picked.orEmpty())
        page = null
        if (photo != null && picked?.contains(photo.uri) != true) photo.file.delete()
        kept.clear()
        waiting(picked)
    }
}

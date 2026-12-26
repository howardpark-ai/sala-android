package ai.salamander.app.files

import java.io.File

/** What the photo picker lists: any image, any video, or both (what an input's `accept` asks for). */
enum class PhotoMedia { IMAGE, VIDEO, IMAGE_AND_VIDEO }

/** The rules of the page's file chooser (`<input type=file>`). Plain strings, so the JVM unit tests run them. */
object FileChooserLogic {
    /**
     * What the page gets: the photo when the camera wrote one into [photo] (a camera app's result usually carries no data), else the
     * [picked] files.
     */
    fun answer(ok: Boolean, photo: String?, photoBytes: Long, data: String?, clip: List<String?>, ownPackage: String): List<String> =
        if (ok && photo != null && photoBytes > 0) listOf(photo) else picked(ok, data, clip, ownPackage)

    /**
     * The picked files of a chooser result: the clip list when there is one (a multiple selection), else the single data address.
     * The answer comes from another app, so only `content:` addresses pass, and none of this app's own providers.
     */
    fun picked(ok: Boolean, data: String?, clip: List<String?>, ownPackage: String): List<String> {
        if (!ok) return emptyList()
        return clip.ifEmpty { listOf(data) }.filterNotNull().filter { uri ->
            if (!uri.startsWith("content://")) return@filter false
            val authority = uri.removePrefix("content://").substringBefore('/').substringAfterLast('@')
            authority.isNotEmpty() && authority != ownPackage && !authority.startsWith("$ownPackage.")
        }
    }

    /** The MIME types the input's `accept` asks for. Empty means any file: no `accept`, or one that holds more than MIME types (".pdf"). */
    fun mimeTypes(accept: Array<String>?): List<String> {
        val types = entries(accept)
        return if (types.all { '/' in it }) types else emptyList()
    }

    /** True for an input with no `accept`, or one that takes any file or any image. A narrower one (".pdf", "image/png") gets no camera. */
    fun offersCamera(accept: Array<String>?): Boolean {
        val types = entries(accept)
        return types.isEmpty() || types.any { it == "*/*" || it == "image/*" }
    }

    /** Which media the Android photo picker should show for this `accept`, or null when the input must keep the documents chooser. */
    fun photoPickerMedia(accept: Array<String>?): PhotoMedia? {
        val types = entries(accept).toSet()
        if (types.isEmpty() || !types.all { it == "image/*" || it == "video/*" }) return null
        return when (types.size) {
            2 -> PhotoMedia.IMAGE_AND_VIDEO
            else -> if ("image/*" in types) PhotoMedia.IMAGE else PhotoMedia.VIDEO
        }
    }

    private fun entries(accept: Array<String>?) = accept.orEmpty().flatMap { it.split(',') }.map { it.trim() }.filter { it.isNotEmpty() }
}

/**
 * The files the camera writes into. A photo handed to the page stays, because the page reads it after the chooser has closed, and goes
 * once it is stale; one that was not handed over is deleted at once by the caller.
 */
object CameraPhotos {
    /** The folder under the cache directory; res/xml/file_paths.xml names the same one. */
    const val FOLDER = "camera"
    const val KEEP_MILLIS = 24 * 60 * 60 * 1000L

    fun create(folder: File): File {
        folder.mkdirs()
        return File.createTempFile("photo-", ".jpg", folder)
    }

    fun deleteStale(folder: File, now: Long) {
        folder.listFiles()?.filter { now - it.lastModified() > KEEP_MILLIS }?.forEach { it.delete() }
    }
}

/** The one chooser that is waiting for an answer. Every reply handed to [open] is called exactly once. Main thread only. */
class PendingChooser<T> {
    private var reply: ((T?) -> Unit)? = null
    private var code = 0

    /** Cancels a chooser still waiting, keeps this reply, and returns the request code its result will carry. */
    fun open(reply: (T?) -> Unit): Int {
        cancel()
        this.reply = reply
        return ++code
    }

    /** Answers the waiting chooser. False when [requestCode] is not its code (a replaced chooser's late result) or nothing waits. */
    fun finish(requestCode: Int, value: T?): Boolean {
        val waiting = reply
        if (waiting == null || requestCode != code) return false
        reply = null
        waiting(value)
        return true
    }

    fun cancel() {
        finish(code, null)
    }
}

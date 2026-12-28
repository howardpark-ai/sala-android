package ai.salamander.app.screen

import android.content.ContentResolver
import android.os.Handler
import androidx.core.view.inputmethod.InputConnectionCompat
import androidx.core.view.inputmethod.InputContentInfoCompat
import java.util.concurrent.ExecutorService
import java.util.concurrent.RejectedExecutionException

/** Reads an image the keyboard committed (KeyboardWebView) and hands it to [paste]. */
class KeyboardImages(
    private val resolver: ContentResolver,
    private val worker: ExecutorService,
    private val main: Handler,
    private val paste: ImagePaste,
    private val log: (String) -> Unit,
) {
    /**
     * Runs on the keyboard's thread, not the main one (WebView gives its input connection a thread
     * of its own), so every log line is posted.
     */
    fun onCommit(info: InputContentInfoCompat, flags: Int): Boolean {
        val mime = if (info.description.mimeTypeCount > 0) {
            info.description.getMimeType(0)
        } else {
            "unknown"
        }
        fun note(text: String) = main.post { log(text) }
        fun release() {
            try {
                info.releasePermission()
            } catch (_: Exception) {}
        }
        try {
            if (flags and InputConnectionCompat.INPUT_CONTENT_GRANT_READ_URI_PERMISSION != 0) {
                info.requestPermission()
            }
        } catch (e: Exception) {
            note("ime: error requestPermission failed: $e")
            return false
        }
        try {
            worker.execute {
                try {
                    val bytes = resolver.openInputStream(info.contentUri)
                        ?.use { SalaLogic.readCapped(it) }
                    main.post { read(bytes, mime) }
                } catch (e: Exception) {
                    note("ime: error $e")
                } finally {
                    release()
                }
            }
        } catch (_: RejectedExecutionException) {
            release()
            note("ime: error executor closed")
            return false
        }
        return true
    }

    private fun read(bytes: ByteArray?, mime: String) {
        if (bytes == null) {
            log(
                "ime: error image over ${SalaLogic.MAX_IMAGE_BYTES} bytes or unreadable, " +
                    "mime=$mime",
            )
        } else {
            log("ime: commitContent mime=$mime size=${bytes.size}")
            paste.deliver(bytes, mime)
        }
    }
}

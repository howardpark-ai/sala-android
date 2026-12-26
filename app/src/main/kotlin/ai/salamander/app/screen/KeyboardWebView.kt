package ai.salamander.app.screen

import android.content.Context
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.webkit.WebView
import androidx.core.view.inputmethod.EditorInfoCompat
import androidx.core.view.inputmethod.InputConnectionCompat
import androidx.core.view.inputmethod.InputContentInfoCompat

/**
 * A WebView that tells the keyboard it takes images, and passes a committed image on to [onImage].
 *
 * It wraps the input connection (the keyboard image API) rather than setting an OnReceiveContentListener: only the keyboard needs this,
 * since WebView takes menu paste and drag and drop itself, and the wrapper hands over the InputContentInfo, so the app asks for the
 * read permission and releases it once the bytes are read.
 */
class KeyboardWebView(context: Context) : WebView(context) {
    var log: (String) -> Unit = {}

    /** Called with a committed image and the commit flags, on the input connection's thread (not the main one); returns whether it took the image. */
    var onImage: (InputContentInfoCompat, Int) -> Boolean = { _, _ -> false }

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? {
        val connection = super.onCreateInputConnection(outAttrs)
        if (connection == null) {
            log("ime: onCreateInputConnection returned null")
            return null
        }
        return try {
            EditorInfoCompat.setContentMimeTypes(outAttrs, SalaLogic.MIME_TYPES)
            val wrapped = InputConnectionCompat.createWrapper(connection, outAttrs) { info, flags, _ -> onImage(info, flags) }
            log("ime: wrapper installed, mimeTypes=" + (outAttrs.contentMimeTypes?.joinToString(",") ?: "none"))
            wrapped
        } catch (e: Exception) {
            log("ime: error wrapper refused: " + e)
            connection
        }
    }
}

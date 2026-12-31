package ai.salamander.app.files

import ai.salamander.app.signin.BrowserSignIn
import android.app.Activity
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResult
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.FileProvider
import java.io.File
import java.util.UUID

/** [ChooserDevice] over the activity result registry: the photo picker, documents and camera. */
class AndroidChooser(
    private val activity: ComponentActivity,
    log: (String) -> Unit,
    kept: BrowserSignIn.KeyValue,
    stranded: Stranded,
) : ChooserDevice {
    /** Takes the answers no input does, and drops them at a sign-out. */
    val record = KeptChooser(this, activity.packageName, kept, stranded, log)
    private val controller =
        FileAttachController(this, activity.packageName, log, record, stranded)

    // a key of this screen's own, so a result meets only the chooser it was opened for
    private val session = UUID.randomUUID().toString()

    /** Call once in onCreate: takes up the chooser an earlier screen left open. */
    fun resume(restored: Boolean) {
        controller.deleteStale()
        val key = record.resume(restored) ?: return
        register(key, record::restoredResult)
    }

    fun inputGone() = controller.inputGone()

    override fun key(request: Int) = "file-chooser-$session-$request"

    fun open(callback: ValueCallback<Array<Uri>>, params: WebChromeClient.FileChooserParams) {
        val multiple = params.mode == WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE
        controller.open(
            params.acceptTypes,
            multiple,
            { picked -> callback.onReceiveValue(picked?.map(Uri::parse)?.toTypedArray()) },
        ) { request, types, photo ->
            val intent = params.createIntent()
            // set here because createIntent may carry only the first accept type and no multiple
            intent.type = types.singleOrNull() ?: "*/*"
            if (types.size > 1) {
                intent.putExtra(Intent.EXTRA_MIME_TYPES, types.toTypedArray())
            } else {
                intent.removeExtra(Intent.EXTRA_MIME_TYPES)
            }
            intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, multiple)
            val start = if (photo == null) {
                intent
            } else {
                Intent.createChooser(intent, null)
                    .putExtra(Intent.EXTRA_INITIAL_INTENTS, arrayOf(camera(Uri.parse(photo.uri))))
            }
            launch(request, start)
        }
    }

    override fun photoFolder() = File(activity.cacheDir, CameraPhotos.FOLDER)

    override fun share(file: File): String =
        FileProvider.getUriForFile(activity, "${activity.packageName}.files", file).toString()

    override fun openPicker(request: Int, media: PhotoMedia, multiple: Boolean) {
        val type = when (media) {
            PhotoMedia.IMAGE -> ActivityResultContracts.PickVisualMedia.ImageOnly
            PhotoMedia.VIDEO -> ActivityResultContracts.PickVisualMedia.VideoOnly
            PhotoMedia.IMAGE_AND_VIDEO -> ActivityResultContracts.PickVisualMedia.ImageAndVideo
        }
        val picker = PickVisualMediaRequest(type)
        val intent = if (multiple) {
            ActivityResultContracts.PickMultipleVisualMedia().createIntent(activity, picker)
        } else {
            ActivityResultContracts.PickVisualMedia().createIntent(activity, picker)
        }
        launch(request, intent)
    }

    // one registration per request: its answer carries the request it was opened for
    private fun launch(request: Int, intent: Intent) {
        register(key(request)) { ok, data, clip -> controller.result(request, ok, data, clip) }
            .launch(intent)
    }

    // an answer already waiting under [key] is delivered during the registration itself
    private fun register(
        key: String,
        answer: (ok: Boolean, data: String?, clip: List<String?>) -> Unit,
    ): ActivityResultLauncher<Intent> {
        var launcher: ActivityResultLauncher<Intent>? = null
        val registered = activity.activityResultRegistry.register(
            key,
            ActivityResultContracts.StartActivityForResult(),
        ) { result: ActivityResult ->
            launcher?.unregister()
            val clip = result.data?.clipData
            val uris = if (clip == null) {
                emptyList()
            } else {
                List(clip.itemCount) { clip.getItemAt(it).uri?.toString() }
            }
            val ok = result.resultCode == Activity.RESULT_OK
            answer(ok, result.data?.dataString, uris)
        }
        launcher = registered
        return registered
    }

    // No CAMERA permission: the camera app takes the picture. An app that declares it must hold
    // it before it may send this intent.
    private fun camera(output: Uri) = Intent(MediaStore.ACTION_IMAGE_CAPTURE)
        .putExtra(MediaStore.EXTRA_OUTPUT, output)
        .addFlags(
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
        )
        .apply { clipData = ClipData.newRawUri("photo", output) }
}

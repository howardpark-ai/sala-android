package ai.salamander.app.screen

import org.json.JSONObject
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap

/** Hands an image from the keyboard to the page as a paste, and hears back from the script. */
class ImagePaste(
    private val pageUrl: () -> String?,
    private val evaluate: (String) -> Unit,
    private val later: Later,
    private val log: (String) -> Unit,
) {
    // images too big for a script string, served once from a same-origin address
    private val served = ConcurrentHashMap<Int, Pair<String, ByteArray>>()
    private var serial = 0
    private var awaitingReport = 0

    /** The served image [id] as type and bytes, only the first time it is asked for. */
    fun take(id: Int): Pair<String, ByteArray>? = served.remove(id)

    fun deliver(bytes: ByteArray, mime: String) {
        if (!SalaLogic.isSalaOrigin(pageUrl())) {
            log("ime: error not pasted, the page is not on the sala origin")
            return
        }
        val source = when (SalaLogic.handoff(bytes.size)) {
            SalaLogic.Handoff.TOO_LARGE -> {
                log("ime: error image too large (${bytes.size} bytes)")
                return
            }

            SalaLogic.Handoff.INLINE ->
                SalaLogic.inlineSource(Base64.getEncoder().encodeToString(bytes))

            SalaLogic.Handoff.SERVED -> {
                val id = ++serial
                served[id] = mime to bytes
                SalaLogic.servedSource(id)
            }
        }
        val name = JSONObject.quote(SalaLogic.imageName(mime))
        val script = SalaLogic.pasteScript(source, name, JSONObject.quote(mime))
        awaitingReport++
        evaluate(script)
        later.post(REPORT_TIMEOUT_MS) {
            if (awaitingReport > 0) {
                awaitingReport = 0
                log(
                    "ime: error no report from the page after 8 s " +
                        "(script blocked or page not on the sala origin?)",
                )
            }
        }
    }

    fun reported(message: String) {
        if (awaitingReport > 0) awaitingReport--
        log("ime: $message")
    }

    private companion object {
        const val REPORT_TIMEOUT_MS = 8000L
    }
}

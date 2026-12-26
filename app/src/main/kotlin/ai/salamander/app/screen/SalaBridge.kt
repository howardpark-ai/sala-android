package ai.salamander.app.screen

import ai.salamander.app.push.PushSubscriptionKeys
import org.json.JSONObject

/**
 * The page-to-app bridge (the page side is in the web app). Pure rules, no Android classes (org.json is also a test dependency),
 * so the JVM tests run them.
 *
 * The page sees one object, `window.salaApp`, installed with `addWebMessageListener` for the sala origin only (never `addJavascriptInterface`).
 * It posts strings, and the app acts on exactly these:
 *  - `{"type":"call"}`: open the call screen and start the call. No answer.
 *  - `{"type":"push","do":"status","id":N}`: are the app's notifications on? Answered with [pushReply].
 *  - `{"type":"push","do":"on","id":N,"key":"<the sala server's public push key>"}`: turn them on. Answered once the phone is registered, or not.
 *  - `{"type":"push","do":"off","id":N}`: turn them off. Answered.
 * The push messages come from sala's `static/v3-push.js`, written by `JSON.stringify`, so they are matched with their keys in that order.
 * Anything else (other text, other types, extra keys, a long string, a sender that is not the sala origin or not the main frame) is dropped.
 */
object SalaBridge {
    /** The JavaScript object name the page calls: `window.salaApp.postMessage('{"type":"call"}')`. Fixed; sala's page depends on it. */
    const val NAME = "salaApp"

    /** The origin rules handed to `addWebMessageListener`: the sala origins (the app-only board address and sala's own), exactly. */
    val ALLOWED_ORIGINS: Set<String> = SalaLogic.SALA_HOSTS.map { "https://" + it }.toSet()

    /** A longer message is not even parsed. */
    const val MAX_MESSAGE_CHARS = 256

    sealed interface Request {
        data object Call : Request
        data class PushStatus(val id: Int) : Request
        data class PushOn(val id: Int, val key: String) : Request
        data class PushOff(val id: Int) : Request
    }

    /** Why notifications did not turn on, in the words the page knows. */
    enum class PushError(val word: String) { BLOCKED("blocked"), FAILED("failed") }

    private val CALL_MESSAGE = Regex("""\{\s*"type"\s*:\s*"call"\s*\}""")
    private val PUSH_STATUS_OR_OFF = Regex("""\{"type":"push","do":"(status|off)","id":(\d{1,9})\}""")

    // the key is a P-256 public key: 65 bytes, 87 characters of base64url
    private val PUSH_ON = Regex("""\{"type":"push","do":"on","id":(\d{1,9}),"key":"([A-Za-z0-9_-]{87})"\}""")

    /** The request a message from the page carries, or null when it is not exactly one of the known messages. */
    fun parse(message: String?): Request? {
        if (message == null || message.length > MAX_MESSAGE_CHARS) return null
        val text = message.trim()
        if (CALL_MESSAGE.matches(text)) return Request.Call
        PUSH_ON.matchEntire(text)?.let { return Request.PushOn(it.groupValues[1].toInt(), it.groupValues[2]) }
        val (what, id) = PUSH_STATUS_OR_OFF.matchEntire(text)?.destructured ?: return null
        return if (what == "status") Request.PushStatus(id.toInt()) else Request.PushOff(id.toInt())
    }

    /**
     * The answer to a push request: whether notifications are on, the Web Push subscription the app holds (in the shape of a browser's
     * `PushSubscription.toJSON()`, which the page registers with the server), that this app takes a withdrawal (`withdraw`: the server
     * sends one only to a receiver that says so), and why turning them on failed, if it did.
     */
    fun pushReply(id: Int, on: Boolean, subscription: PushSubscriptionKeys?, error: PushError? = null): String {
        val reply = JSONObject().put("type", "push").put("id", id).put("on", on)
        if (subscription != null) {
            val keys = JSONObject().put("p256dh", subscription.p256dh).put("auth", subscription.auth)
            reply.put("subscription", JSONObject().put("endpoint", subscription.endpoint).put("keys", keys))
            reply.put("withdraw", true)
        }
        if (error != null) reply.put("error", error.word)
        return reply.toString()
    }

    /** True when a message may be acted on at all: it came from the main frame of the sala origin. */
    fun senderAllowed(sourceOrigin: String?, isMainFrame: Boolean): Boolean = isMainFrame && SalaLogic.isSalaOrigin(sourceOrigin)
}

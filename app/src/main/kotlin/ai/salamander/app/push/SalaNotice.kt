package ai.salamander.app.push

import ai.salamander.app.screen.Hosts
import ai.salamander.app.screen.SalaLogic
import org.json.JSONException
import org.json.JSONObject
import java.net.URI

/** What an endpoint and its two keys are to Web Push: what the server needs to send this app a message. */
data class PushSubscriptionKeys(val endpoint: String, val p256dh: String, val auth: String)

/**
 * One notification as the sala server sends it, the same JSON its service worker shows in a browser: `{title, body, tag, url, silent?, board?, item?, gone?}`, or `{withdraw: true, gone}`, which shows nothing.
 * [url] is where a tap goes, made absolute here; a Your move notice's `board` and `item` name the item, whose page on the app's own board address is then the url. A newer notice with the same [tag] replaces the older one.
 * [gone] are the tags of notices whose matter has been handled, on any device.
 */
data class SalaNotice(
    val title: String, val body: String, val tag: String, val url: String, val silent: Boolean,
    val gone: List<String> = emptyList(), val withdraw: Boolean = false,
) {
    /** What a received message does: the handled notices close, and unless the message is only that, this one shows. */
    fun deliver(close: (String) -> Unit, show: (SalaNotice) -> Unit) {
        gone.forEach(close)
        if (!withdraw) show(this)
    }

    companion object {
        private const val APP = "sala"

        /** A message that cannot be read still shows, as plain "sala" that opens the app, as the service worker does. */
        fun parse(message: String): SalaNotice {
            val json = try { JSONObject(message) } catch (_: JSONException) { JSONObject() }
            return SalaNotice(
                title = json.optString("title").ifEmpty { APP },
                body = json.optString("body"),
                tag = json.optString("tag").ifEmpty { APP },
                url = SalaLogic.itemPage(json.optString("board"), json.optString("item")) ?: target(json.optString("url")),
                silent = json.optBoolean("silent"),
                gone = tags(json),
                withdraw = json.optBoolean("withdraw"),
            )
        }

        /** The `gone` list of a message or of `api/push/gone`. */
        fun tags(json: JSONObject): List<String> {
            val list = json.optJSONArray("gone") ?: return emptyList()
            return (0 until list.length()).map { list.optString(it) }.filter { it.isNotEmpty() }
        }

        /**
         * The full https address a notice points at: sala's own paths are relative ("chat", "s/<name>"), a board item may be on another
         * site (the board's browser address is rewritten to the app's). Anything that is not https leads to the start page.
         */
        fun target(url: String): String {
            val full = try { URI(SalaLogic.HOME_URL + "/").resolve(url) } catch (_: IllegalArgumentException) { return SalaLogic.START_URL }
            if (url.isEmpty() || full.scheme != "https" || full.host == null) return SalaLogic.START_URL
            // the board's browser address is behind Cloudflare Access: the same page on the app's board address is served by the app's own session
            val browserBoard = full.host.lowercase() == Hosts.BOARD_HOST &&
                full.userInfo == null && full.port == -1
            if (!browserBoard) return full.toString()
            return URI("https", Hosts.APP_HOST, full.path, full.query, full.fragment).toString()
        }
    }
}

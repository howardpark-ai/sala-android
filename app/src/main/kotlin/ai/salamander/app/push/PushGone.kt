package ai.salamander.app.push

import ai.salamander.app.SalaHttp
import ai.salamander.app.screen.SalaLogic
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Asks the sala server which notices were withdrawn lately (GET api/push/gone: `{"gone": [tag]}`), through the board's `/sessions/` pass-through. */
object PushGone {
    const val PATH = "/sessions/api/push/gone"

    /** Best effort, off the main thread; empty when it cannot be told. Redirects are not followed. */
    fun fetch(
        cookies: String,
        site: String = SalaLogic.HOME_URL,
        open: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection },
    ): List<String> {
        var connection: HttpURLConnection? = null
        return try {
            connection = SalaHttp.request(site + PATH, "GET", 10_000, headers = mapOf("Cookie" to cookies), open = open)
            if (connection.responseCode != 200) emptyList()
            else SalaNotice.tags(JSONObject(connection.inputStream.use { String(it.readBytes(), Charsets.UTF_8) }))
        } catch (_: Exception) {
            emptyList()
        } finally {
            connection?.disconnect()
        }
    }
}

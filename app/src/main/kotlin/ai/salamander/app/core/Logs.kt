package ai.salamander.app.core

/** The app's logcat tags, and what is taken out of an address before it is shown or logged. The device scripts read the log by these tags. */
object Logs {
    const val CALL = "CallTest"
    const val SALA = "SalaApp"
    const val UPLOAD = "SalaUpload"
    const val UPDATE = "UpdateCheck"

    /**
     * [url] without its query and fragment (and without any user:password part), for the probe text and report.
     * A `?…` marker is appended only when a query existed. Never throws: malformed text is cut at the first `?` or `#`.
     */
    fun redact(url: String): String {
        val cut = url.indexOfFirst { it == '?' || it == '#' }
        if (cut < 0) return hideSignInParams(stripUserInfo(url))
        val hadQuery = url[cut] == '?'
        return hideSignInParams(stripUserInfo(url.substring(0, cut))) + if (hadQuery) "?…" else ""
    }

    /** Sign-in addresses (/app-signin/) also lose id_token, nonce, code and state values that sit where no query starts (malformed text). */
    private fun hideSignInParams(base: String): String =
        if ("/app-signin/" in base) base.replace(Regex("(?i)([&;])(id_token|nonce|code|state)=[^&;]*"), "$1$2=…") else base

    private fun stripUserInfo(base: String): String {
        val start = base.indexOf("://").let { if (it < 0) return base else it + 3 }
        val end = base.indexOf('/', start).let { if (it < 0) base.length else it }
        val at = base.substring(start, end).lastIndexOf('@')
        val rest = if (at < 0) base else base.substring(0, start) + base.substring(start + at + 1)
        return rest.replace(Regex("^(https://[^/]*):443(?=/|$)"), "$1").replace(Regex("^(http://[^/]*):80(?=/|$)"), "$1")
    }
}

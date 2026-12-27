package ai.salamander.app.screen

import ai.salamander.app.core.Logs
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The probe's fields and event lines, shown in the panel and copied as a report. [record] gets every
 * event (`adb logcat -s SalaApp`), [show] the panel's text.
 */
class ProbeLog(private val record: (String) -> Unit, private val show: (String) -> Unit) {
    private val clock = SimpleDateFormat("HH:mm:ss", Locale.US)
    private val lines = ArrayList<String>()

    var address = "(loading)"
    var title = "(none yet)"
    var status = NO_STATUS
    var version = "(unknown)"
    var signIn = "no"
        private set
    var signInStatus = "(not needed yet)"
        set(value) {
            field = value
            render()
        }
    val size get() = lines.size

    fun event(text: String) {
        // the same text as the probe bar, which never holds an ID token, nonce or cookie value
        record(text)
        lines.add(clock.format(Date()) + " " + text)
        while (lines.size > MAX_LINES) lines.removeAt(0)
        render()
    }

    fun checkSignIn() {
        val marker = SalaLogic.signInMarker(address, title)
        signIn = if (marker == null) "no" else "YES ($marker)"
    }

    fun report(all: Boolean): String {
        val head = "address: ${Logs.redact(address)}\ntitle: $title\n" +
            "main-frame HTTP status: $status\nwebview: $version\n" +
            "sign-in or blocked page: $signIn\nnative sign-in: $signInStatus\n"
        return head + (if (all) lines else lines.takeLast(SHOWN_LINES)).joinToString("\n")
    }

    fun render() = show(report(false))

    companion object {
        const val NO_STATUS = "none reported (no HTTP error seen)"
        private const val MAX_LINES = 200
        private const val SHOWN_LINES = 8
    }
}

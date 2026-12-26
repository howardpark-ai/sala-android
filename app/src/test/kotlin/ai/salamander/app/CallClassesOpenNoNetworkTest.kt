package ai.salamander.app

import ai.salamander.app.core.WithWords
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The replacement for "this app has no INTERNET permission". The app now asks for INTERNET, for the sala web screen
 * only. This test keeps the call classes (everything under ai/salamander/app except [WEB_PACKAGES] and [WEB_FILES]) from
 * importing or naming anything that opens a network connection: sockets, URL connections, HTTP clients, the platform network and WebView APIs,
 * and the app's own code outside the `call` and `core` packages.
 * It reads the source files, so it fails the build in the same unit-test run that scripts/build.sh does. It does not look inside libraries
 * (core-telecom and the coroutines are the call code's only ones).
 */
class CallClassesOpenNoNetworkTest : WithWords() {
    private val callSources = File("src/main/kotlin/ai/salamander/app")

    private fun callFiles(): List<File> =
        callSources.walkTopDown().filter {
            val path = it.relativeTo(callSources).invariantSeparatorsPath
            val web = path.substringBefore('/') in WEB_PACKAGES || path in WEB_FILES
            it.isFile && it.extension == "kt" && !web
        }.toList()

    @Test
    fun noCallClassUsesTheNetwork() {
        val files = callFiles()
        // a wrong working directory or a moved folder must not turn this into an empty, passing check
        assertTrue("call sources not found under ${callSources.absolutePath}", files.any { it.name == "TestCall.kt" } && files.any { it.name == "CallService.kt" })
        val found = files.flatMap { violations(it.relativeTo(callSources).path, it.readLines()) }
        assertEquals("call classes must not open a network connection:\n" + found.joinToString("\n"), emptyList<String>(), found)
    }

    @Test
    fun theCheckSeesWhatItShould() {
        val bad = listOf(
            "import java.net.HttpURLConnection",
            "import java.net.*",
            "import java.net.Socket",
            "import javax.net.ssl.SSLContext",
            "import okhttp3.OkHttpClient",
            "import android.net.ConnectivityManager",
            "import android.net.*",
            "import android.webkit.WebView",
            "import androidx.webkit.WebViewCompat",
            "import androidx.credentials.CredentialManager",
            "import java.nio.channels.SocketChannel",
            "import ai.salamander.app.screen.SalaLogic",
            "import ai.salamander.app.SalaHttp",
            "import ai.salamander.app.*",
            "val c = java.net.URL(\"x\").openConnection()",
        )
        for (line in bad) assertEquals(line, 1, violations("Bad.kt", listOf(line)).size)
        val fine = listOf(
            "import android.net.Uri",
            "import java.net.URI",
            "import java.io.File",
            "// import java.net.Socket",
            " * mentions java.net.Socket in a comment",
            "import ai.salamander.app.core.Summary",
            "import ai.salamander.app.R",
            "package ai.salamander.app.call",
        )
        for (line in fine) assertEquals(line, 0, violations("Fine.kt", listOf(line)).size)
    }

    private companion object {
        // every other folder and file is a call class, a new one too
        val WEB_PACKAGES = setOf("screen", "signin", "push", "update", "files")
        val WEB_FILES = setOf("SalaApp.kt", "SalaHttp.kt", "Prefs.kt")

        // android.net.Uri and java.net.URI only parse and build addresses; they open nothing
        val FORBIDDEN = Regex(
            """\b(java\.net\.(?!URI\b)|javax\.net\.|java\.nio\.channels\.|okhttp3\.|okio\.|retrofit2\.|io\.ktor\.|org\.apache\.http\.|com\.android\.volley\.""" +
                """|android\.net\.(?!Uri\b)|android\.webkit\.|androidx\.webkit\.|androidx\.credentials\.|com\.google\.|ai\.salamander\.app\.(?!(?:call|core|R|BuildConfig)\b))""",
        )

        fun violations(name: String, lines: List<String>): List<String> {
            var inBlock = false
            val out = ArrayList<String>()
            lines.forEachIndexed { index, raw ->
                val line = raw.trim()
                if (inBlock) {
                    if ("*/" in line) inBlock = false
                    return@forEachIndexed
                }
                if (line.startsWith("//") || line.startsWith("*")) return@forEachIndexed
                if (line.startsWith("/*")) {
                    if ("*/" !in line) inBlock = true
                    return@forEachIndexed
                }
                val hit = FORBIDDEN.find(line)
                if (hit != null) out.add("$name:${index + 1}: ${hit.value} in `$line`")
            }
            return out
        }
    }
}

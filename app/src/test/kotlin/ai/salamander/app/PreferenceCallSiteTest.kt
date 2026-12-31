package ai.salamander.app

import ai.salamander.app.core.WithWords
import ai.salamander.app.screen.SalaLogic
import ai.salamander.app.signin.BrowserSignIn
import android.content.ContextWrapper
import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/**
 * Which record goes into which preference file. The screen and the updater cannot be built in a
 * JVM test, so the call sites are read from the source. All of src/main is read, so a call site may
 * move to another file; a store keeps its variable's name when it moves.
 */
class PreferenceCallSiteTest : WithWords() {
    private class FakeContext : ContextWrapper(null) {
        val files = HashMap<String, MemoryPrefs>()

        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
            files.getOrPut(name) { MemoryPrefs() }
    }

    private val sources = File("src/main/kotlin/ai/salamander/app").walkTopDown()
        .filter { it.isFile && it.extension == "kt" }
        .associate { it.name to it.readText() }

    private fun found(
        pattern: String,
        texts: Collection<String> = sources.values,
    ): List<List<String>> = texts.flatMap { text ->
        Regex(pattern).findAll(text).map { it.groupValues.drop(1) }.toList()
    }

    @Test fun theRecordsKeepTheirKeys() {
        val context = FakeContext()
        BrowserSignIn.save(
            PrefsKeyValue(context, Prefs.BROWSER_SIGNIN),
            BrowserSignIn.Pending("v", "s", 7),
        )
        SalaLogic.setSignedOut(PrefsKeyValue(context, Prefs.APP_STATE), true)
        assertEquals(
            mapOf<String, Any?>("verifier" to "v", "state" to "s", "startedAt" to "7"),
            context.files.getValue("browser_signin").map,
        )
        assertEquals(
            mapOf<String, Any?>("signedOut" to "1"),
            context.files.getValue("app_state").map,
        )
    }

    @Test fun eachStoreOpensItsOwnFile() {
        assertEquals(
            setOf(
                listOf("signInStore", "BROWSER_SIGNIN"),
                listOf("signedOutStore", "APP_STATE"),
                listOf("chooserStore", "FILE_CHOOSER"),
            ),
            found("""va[lr] (\w+) = PrefsKeyValue\([^,]+, Prefs\.(\w+)\)""").toSet(),
        )
        // nothing builds a store in any other shape
        assertEquals(3, found("""(?<!class )PrefsKeyValue\(""").size)
    }

    @Test fun eachRecordIsReadAndWrittenInItsOwnStore() {
        assertEquals(
            setOf(listOf("signInStore")),
            found("""BrowserSignIn\.(?:load|loadOpen|save|clear)\((\w+)""").toSet(),
        )
        assertEquals(
            setOf(listOf("signedOutStore")),
            found("""SalaLogic\.(?:isSignedOut|setSignedOut)\((\w+)""").toSet(),
        )
    }

    @Test fun theUpdaterKeepsItsFileAndKeys() {
        val updater = listOf(sources.getValue("AppUpdater.kt"))
        val opened = found("""Prefs\.open\([^,]+, Prefs\.(\w+)\)""", updater)
        assertEquals(setOf(listOf("APP_UPDATE")), opened.toSet())
        assertEquals(found("""Prefs\.open\(""", updater).size, opened.size)
        assertEquals(
            mapOf(
                "LAST_CHECK" to "last_check_at",
                "LAST_NOTICED" to "last_noticed_code",
                "KEPT_FILE" to "kept_file",
                "KEPT_CODE" to "kept_code",
                "KEPT_NAME" to "kept_name",
                "KEPT_SIZE" to "kept_size",
                "KEPT_SHA" to "kept_sha256",
            ),
            found("""const val ((?:LAST|KEPT)_\w+) = "([^"]*)"""", updater)
                .associate { it[0] to it[1] },
        )
    }

    @Test fun onlyTheRetiredFileIsDeleted() {
        assertEquals(
            listOf(listOf("Prefs.RETIRED_SIGNIN_PENDING")),
            found("""deleteSharedPreferences\(([^)]*)\)"""),
        )
    }
}

package ai.salamander.app.screen

import ai.salamander.app.core.WithWords
import ai.salamander.app.push.PushSubscriptionKeys
import ai.salamander.app.update.AppUpdate
import ai.salamander.app.update.UpdateBridge
import android.webkit.JavascriptInterface
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/** docs/page-bridge.md is what the web side reads: the names and message shapes in it are the code's. */
class PageBridgeDocTest : WithWords() {
    private val doc = File("../docs/page-bridge.md").readText()

    /** The part under the heading [title], up to the next heading of any level. */
    private fun section(title: String) = doc.substringAfter("\n$title\n").substringBefore("\n#")

    /** The lines of the section's one json block. */
    private fun json(title: String) =
        section(title).substringAfter("```json\n").substringBefore("\n```").lines()

    private fun JSONObject.paths(prefix: String = ""): Set<String> = keys().asSequence()
        .flatMap { key ->
            val inner = opt(key)
            if (inner is JSONObject) inner.paths("$prefix$key.") else setOf(prefix + key)
        }
        .toSet()

    private fun captures(pattern: String, text: String) =
        Regex(pattern).findAll(text).map { it.groupValues[1] }.toList()

    private fun ticked(text: String) = captures("`([^`]+)`", text)

    @Test
    fun theTokenAndTheTwoBridgeNamesAreTheCodes() {
        val token = " ${SalaLogic.UA_TOKEN}<version>"
        assertEquals(listOf(token), ticked(section("## The user agent token")))
        val names = captures("""window\.(\w+)""", doc).toSet()
        assertEquals(setOf(SalaBridge.NAME, UpdateBridge.NAME), names)
    }

    @Test
    fun thePagesMessagesAreExactlyTheOnesTheAppTakes() {
        val key = "k".repeat(87)
        val parsed = json("### Page to app").map {
            SalaBridge.parse(it.replace("<key>", key))?.javaClass?.simpleName ?: "refused: $it"
        }
        val taken = SalaBridge.Request::class.java.declaredClasses.map { it.simpleName }
        assertEquals(taken.sorted(), parsed.sorted())
    }

    @Test
    fun thePushAnswerHasTheFieldsAndErrorWordsTheAppSends() {
        val keys = PushSubscriptionKeys("e", "p", "a")
        val sent = JSONObject(SalaBridge.pushReply(2, true, keys, SalaBridge.PushError.FAILED))
        assertEquals(sent.paths(), JSONObject(json("### App to page").single()).paths())
        val line = section("### App to page").lines().single { it.startsWith("- `error`") }
        val sentWords = SalaBridge.PushError.entries.map { it.word }
        assertEquals(listOf("error", "on") + sentWords, ticked(line))
    }

    @Test
    fun theUpdateBridgeHasTheMethodsStateAndWordsListed() {
        val title = "## `window.SalaAppBridge`"
        val methods = UpdateBridge::class.java.declaredMethods
            .filter { it.isAnnotationPresent(JavascriptInterface::class.java) }
            .map { it.name }
        val listed = captures("""(?m)^\| `(\w+)\(\)`""", section(title))
        assertEquals(methods.sorted(), listed.sorted())
        val empty = JSONObject(UpdateBridge.EMPTY).paths()
        assertEquals(empty, JSONObject(json(title).single()).paths())

        val note = AppUpdate.Note(2, "1.2.4", 100, "0")
        val states = listOf(
            AppUpdate.State.Idle,
            AppUpdate.State.Checking,
            AppUpdate.State.UpToDate,
            AppUpdate.State.Available(note),
            AppUpdate.State.Downloading(note, 50),
            AppUpdate.State.Verifying(note),
            AppUpdate.State.NeedsInstallPermission(note),
            AppUpdate.State.Installing(note),
            AppUpdate.State.ReadyToInstall(note),
            AppUpdate.State.Canceled(note),
            AppUpdate.State.Error(AppUpdate.Problem.values().first()),
        )
        // a new state has to be added to the list above, so that its word is checked
        val declared = AppUpdate.State::class.java.declaredClasses.map { it.simpleName }.toSet()
        assertEquals(declared, states.map { it.javaClass.simpleName }.toSet())
        val line = section(title).lines().single { it.startsWith("- `update`") }
        assertEquals(listOf("update") + states.map(UpdateBridge::key).distinct(), ticked(line))
    }
}

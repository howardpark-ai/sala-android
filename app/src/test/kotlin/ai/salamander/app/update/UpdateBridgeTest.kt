package ai.salamander.app.update

import ai.salamander.app.R
import ai.salamander.app.core.WithWords
import ai.salamander.app.core.Words
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateBridgeTest : WithWords() {
    private val note = AppUpdate.Note(15, "0.6.0", 5_000_000, "a".repeat(64))
    private val sala = "https://sala-app.example.test/chat"

    private fun snap(state: AppUpdate.State) = UpdateBridge.Snapshot(state, "0.5.3", 14)
    private fun json(state: AppUpdate.State) = JSONObject(UpdateBridge.stateJson(snap(state)))

    private class Calls {
        var checks = 0
        var installs = 0
        val queued = ArrayList<() -> Unit>() // "the main thread": nothing runs until the test drains it
        fun drain() { queued.toList().also { queued.clear() }.forEach { it() } }
    }

    private fun bridge(url: String?, calls: Calls = Calls(), state: AppUpdate.State = AppUpdate.State.Available(note)) =
        UpdateBridge({ url }, { snap(state) }, { work -> calls.queued.add(work) }, { calls.checks++ }, { calls.installs++ })

    @Test fun `every state maps to its update word`() {
        val expected = mapOf(
            AppUpdate.State.Idle to "none",
            AppUpdate.State.UpToDate to "none",
            AppUpdate.State.Checking to "checking",
            AppUpdate.State.Available(note) to "available",
            AppUpdate.State.Downloading(note, 1) to "downloading",
            AppUpdate.State.Verifying(note) to "verifying",
            AppUpdate.State.NeedsInstallPermission(note) to "permission",
            AppUpdate.State.Installing(note) to "installing",
            AppUpdate.State.Error(AppUpdate.Problem.DOWNLOAD_FAILED) to "failed",
            AppUpdate.State.Error(AppUpdate.Problem.INSTALL_REFUSED, note) to "failed",
            // the words an older page knows: ready to install and canceled both offer the button
            AppUpdate.State.ReadyToInstall(note) to "available",
            AppUpdate.State.ReadyToInstall(note, canceled = true) to "available",
            AppUpdate.State.Canceled(note) to "available",
        )
        for ((state, word) in expected) assertEquals(state.toString(), word, json(state).getString("update"))
        // every Problem is "failed"
        for (p in AppUpdate.Problem.values()) assertEquals("failed", json(AppUpdate.State.Error(p)).getString("update"))
    }

    @Test fun `the version fields are the installed app's`() {
        val j = json(AppUpdate.State.UpToDate)
        assertEquals("0.5.3", j.getString("version"))
        assertEquals(14, j.getInt("code"))
    }

    @Test fun `latest is the published version while one is in play and empty otherwise`() {
        for (s in listOf(AppUpdate.State.Available(note), AppUpdate.State.Downloading(note, 0), AppUpdate.State.Verifying(note), AppUpdate.State.NeedsInstallPermission(note), AppUpdate.State.Installing(note), AppUpdate.State.ReadyToInstall(note), AppUpdate.State.Canceled(note), AppUpdate.State.Error(AppUpdate.Problem.DOWNLOAD_FAILED, note)))
            assertEquals("0.6.0", json(s).getString("latest"))
        for (s in listOf(AppUpdate.State.Idle, AppUpdate.State.Checking, AppUpdate.State.UpToDate, AppUpdate.State.Error(AppUpdate.Problem.CHECK_FAILED)))
            assertEquals("", json(s).getString("latest"))
    }

    @Test fun `percent counts bytes while downloading and is minus one elsewhere`() {
        assertEquals(0, json(AppUpdate.State.Downloading(note, 0)).getInt("percent"))
        assertEquals(50, json(AppUpdate.State.Downloading(note, 2_500_000)).getInt("percent"))
        assertEquals(100, json(AppUpdate.State.Downloading(note, 9_000_000)).getInt("percent"))
        assertEquals(-1, json(AppUpdate.State.Available(note)).getInt("percent"))
        assertEquals(-1, json(AppUpdate.State.UpToDate).getInt("percent"))
    }

    @Test fun `text and action come from the app's own Korean strings`() {
        val states = listOf(
            AppUpdate.State.UpToDate, AppUpdate.State.Checking, AppUpdate.State.Available(note), AppUpdate.State.Downloading(note, 1_000_000),
            AppUpdate.State.Verifying(note), AppUpdate.State.NeedsInstallPermission(note), AppUpdate.State.Installing(note),
        ) + AppUpdate.Problem.values().map { AppUpdate.State.Error(it) }
        for (s in states) {
            val j = json(s)
            assertEquals(AppUpdate.statusText(s, "0.5.3"), j.getString("text"))
            assertTrue(s.toString(), j.getString("text").isNotEmpty())
            assertEquals(AppUpdate.actionLabel(s) ?: "", j.getString("action"))
        }
        // where an action exists it is a label, and only the busy states have none
        assertEquals(Words.of(R.string.word_update), json(AppUpdate.State.Available(note)).getString("action"))
        assertEquals(Words.of(R.string.word_update), json(AppUpdate.State.NeedsInstallPermission(note)).getString("action"))
        assertEquals(Words.of(R.string.word_check), json(AppUpdate.State.UpToDate).getString("action"))
        assertEquals(Words.of(R.string.word_check), json(AppUpdate.State.Error(AppUpdate.Problem.INSTALL_REFUSED)).getString("action"))
        for (s in listOf(AppUpdate.State.Checking, AppUpdate.State.Downloading(note, 0), AppUpdate.State.Verifying(note))) assertEquals("", json(s).getString("action"))
        assertEquals(Words.of(R.string.word_install), json(AppUpdate.State.ReadyToInstall(note)).getString("action"))
        assertEquals(Words.of(R.string.word_update), json(AppUpdate.State.Canceled(note)).getString("action"))
        assertEquals(Words.of(R.string.word_update), json(AppUpdate.State.Error(AppUpdate.Problem.INSTALL_REFUSED, note)).getString("action"))
        // the page cuts a longer line at 120 characters
        for (s in states + AppUpdate.State.ReadyToInstall(note, canceled = true)) assertTrue(json(s).getString("text"), json(s).getString("text").length <= 120)
    }

    @Test fun `before any answer there is nothing to say`() {
        val j = json(AppUpdate.State.Idle)
        assertEquals("none", j.getString("update"))
        assertEquals("", j.getString("text"))
    }

    @Test fun `the sala page gets the state and its calls run on the main thread, later`() {
        val calls = Calls()
        val b = bridge(sala, calls)
        assertEquals("available", JSONObject(b.state()).getString("update"))
        assertEquals("ok", b.check())
        assertEquals("ok", b.install())
        assertEquals(0, calls.checks + calls.installs) // not run on the calling (bridge) thread
        calls.drain()
        assertEquals(1, calls.checks)
        assertEquals(1, calls.installs)
    }

    @Test fun `a page that is not sala gets none and install does nothing`() {
        for (url in listOf(null, "", "https://example.org/", "https://sala-app.example.test.evil.example/", "http://sala-app.example.test/", "https://evil.example/sala.example.test", "https://sala-app.example.test:8443/", "data:text/html,x")) {
            val calls = Calls()
            val b = bridge(url, calls)
            assertEquals(url, UpdateBridge.EMPTY, b.state())
            assertEquals("none", JSONObject(b.state()).getString("update"))
            assertEquals("", JSONObject(b.state()).getString("action"))
            assertEquals("none", b.check())
            assertEquals("none", b.install())
            assertTrue(url, calls.queued.isEmpty())
            calls.drain()
            assertEquals(0, calls.checks)
            assertEquals(0, calls.installs)
        }
    }

    @Test fun `the bridge answers for the page address it sees now`() {
        var url: String? = sala
        val calls = Calls()
        val b = UpdateBridge({ url }, { snap(AppUpdate.State.Available(note)) }, { calls.queued.add(it) }, { calls.checks++ }, { calls.installs++ })
        assertEquals("ok", b.install())
        url = "https://example.org/"
        assertEquals("none", b.install())
        assertFalse(b.state() == UpdateBridge.stateJson(snap(AppUpdate.State.Available(note))))
        calls.drain()
        assertEquals(1, calls.installs)
    }
}

package ai.salamander.app

import ai.salamander.app.core.WithWords
import ai.salamander.app.push.PushSubscriptionKeys
import ai.salamander.app.push.SalaPush
import android.content.ContextWrapper
import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Test

/** The preference files and keys an installed app already holds its push subscription in. */
class PreferencePinTest : WithWords() {
    private class FakeContext : ContextWrapper(null) {
        val files = HashMap<String, MemoryPrefs>()
        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
            assertEquals(MODE_PRIVATE, mode)
            return files.getOrPut(name) { MemoryPrefs() }
        }
    }

    @Test fun pushFilesAndKeys() {
        val context = FakeContext()
        SalaPush.backend = object : SalaPush.Backend {
            override fun distributors(app: android.content.Context) = emptyList<String>()
            override fun saveDistributor(app: android.content.Context, distributor: String) {}
            override fun register(app: android.content.Context, key: String) {}
            override fun unregister(app: android.content.Context) {}
            override fun log(text: String) {}
        }
        SalaPush.registered(context, PushSubscriptionKeys("e", "p", "a"))
        assertEquals(setOf("sala-push", "sala-push-wish"), context.files.keys)
        assertEquals(mapOf<String, Any?>("endpoint" to "e", "p256dh" to "p", "auth" to "a"), context.files.getValue("sala-push").map)
        assertEquals(mapOf<String, Any?>("wanted" to true), context.files.getValue("sala-push-wish").map)
    }

    @Test fun everyFileName() {
        assertEquals(
            listOf(
                "browser_signin",
                "app_state",
                "file_chooser",
                "app_update",
                "sala-push",
                "sala-push-wish",
                "signin_pending",
            ),
            listOf(
                Prefs.BROWSER_SIGNIN,
                Prefs.APP_STATE,
                Prefs.FILE_CHOOSER,
                Prefs.APP_UPDATE,
                Prefs.PUSH,
                Prefs.PUSH_WISH,
                Prefs.RETIRED_SIGNIN_PENDING,
            ),
        )
    }

    @Test fun aWriteReplacesTheWholeRecordAndNullEmptiesIt() {
        val context = FakeContext()
        val record = PrefsKeyValue(context, Prefs.APP_STATE)
        record.write(mapOf("a" to "1", "b" to "2"))
        record.write(mapOf("b" to "3"))
        assertEquals(mapOf<String, Any?>("b" to "3"), context.files.getValue("app_state").map)
        assertEquals("3", record.read("b"))
        record.write(null)
        assertEquals(emptyMap<String, Any?>(), context.files.getValue("app_state").map)
    }
}

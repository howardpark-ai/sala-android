package hp.ops.calltest.sala

import android.content.ContextWrapper
import android.content.SharedPreferences
import hp.ops.calltest.core.WithWords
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
}

package hp.ops.calltest.sala

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import hp.ops.calltest.core.WithWords
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Runs the real SalaPush sign-out (suspend), the owner's off (turnOff) and the page's notifications-on request (register) against in-memory prefs and a fake connector. */
class SalaPushSignOutTest : WithWords() {
    private class MemoryPrefs : SharedPreferences {
        val map = HashMap<String, Any?>()
        override fun getAll(): MutableMap<String, *> = HashMap(map)
        override fun getString(key: String, defValue: String?): String? = map[key] as String? ?: defValue
        override fun getStringSet(key: String, defValues: MutableSet<String>?): MutableSet<String>? = defValues
        override fun getInt(key: String, defValue: Int): Int = defValue
        override fun getLong(key: String, defValue: Long): Long = defValue
        override fun getFloat(key: String, defValue: Float): Float = defValue
        override fun getBoolean(key: String, defValue: Boolean): Boolean = map[key] as Boolean? ?: defValue
        override fun contains(key: String): Boolean = map.containsKey(key)
        override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            val pending = HashMap<String, Any?>()
            var clear = false
            override fun putString(key: String, value: String?) = apply { pending[key] = value }
            override fun putStringSet(key: String, values: MutableSet<String>?) = apply { pending[key] = values }
            override fun putInt(key: String, value: Int) = apply { pending[key] = value }
            override fun putLong(key: String, value: Long) = apply { pending[key] = value }
            override fun putFloat(key: String, value: Float) = apply { pending[key] = value }
            override fun putBoolean(key: String, value: Boolean) = apply { pending[key] = value }
            override fun remove(key: String) = apply { pending[key] = null }
            override fun clear() = apply { clear = true }
            override fun commit(): Boolean { apply(); return true }
            override fun apply() {
                if (clear) map.clear()
                pending.forEach { (k, v) -> if (v == null) map.remove(k) else map[k] = v }
            }
        }
    }

    private class FakeContext : ContextWrapper(null) {
        val files = HashMap<String, MemoryPrefs>()
        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences = files.getOrPut(name) { MemoryPrefs() }
        override fun getApplicationContext(): Context = this
        override fun getPackageName(): String = "hp.ops.calltest"
    }

    private class FakeConnector : SalaPush.Backend {
        var registered = false // what the push service holds for this app
        var registerCalls = 0
        var unregisterCalls = 0
        override fun distributors(app: Context): List<String> = listOf(app.packageName)
        override fun saveDistributor(app: Context, distributor: String) {}
        override fun register(app: Context, key: String) { registerCalls++; registered = true }
        override fun unregister(app: Context) { unregisterCalls++; registered = false }
        override fun log(text: String) {}
    }

    private val keys = PushSubscriptionKeys("https://p.example/a", "pub", "auth")
    private lateinit var context: FakeContext
    private lateinit var connector: FakeConnector

    @Before
    fun setUp() {
        context = FakeContext()
        connector = FakeConnector()
        SalaPush.backend = connector
    }

    @After
    fun tearDown() {
        SalaPush.finish(false)
    }

    /** The page's notifications-on request: register, and the connector's reply (the service's onNewEndpoint) once it asked. */
    private fun pageAsksForNotifications(): Boolean? {
        var answer: Boolean? = null
        SalaPush.register(context, "vapid-key") { answer = it }
        if (connector.registered) SalaPush.registered(context, keys)
        return answer
    }

    @Test
    fun signOutDropsTheRegistrationAndKeepsTheWish() {
        assertEquals(true, pageAsksForNotifications())
        assertNotNull(SalaPush.subscription(context))
        assertTrue(SalaPush.wanted(context))

        SalaPush.suspend(context)

        assertNull("no subscription is kept after sign-out", SalaPush.subscription(context))
        assertFalse("the push service holds no registration", connector.registered)
        assertEquals(1, connector.unregisterCalls)
        assertTrue("the wish stays", SalaPush.wanted(context))
    }

    @Test
    fun signInWithTheSwitchOnBeforeRegistersAgain() {
        pageAsksForNotifications()
        SalaPush.suspend(context)
        assertEquals(1, connector.registerCalls)

        // sign-in: the page sees the kept wish and asks for notifications again
        assertTrue(SalaPush.wanted(context))
        assertEquals(true, pageAsksForNotifications())

        assertEquals("register was called again", 2, connector.registerCalls)
        assertTrue(connector.registered)
        assertNotNull(SalaPush.subscription(context))
        assertTrue(SalaPush.wanted(context))
    }

    @Test
    fun signInAfterTheOwnerTurnedItOffRegistersNothing() {
        pageAsksForNotifications()
        SalaPush.turnOff(context)
        assertFalse(SalaPush.wanted(context))

        SalaPush.suspend(context)
        assertFalse("sign-out does not revive the wish", SalaPush.wanted(context))

        // sign-in: the wish is off, so the page does not ask; nothing registers by itself
        assertEquals(1, connector.registerCalls)
        assertFalse(connector.registered)
        assertNull(SalaPush.subscription(context))
        assertFalse(SalaPush.wanted(context))
    }
}

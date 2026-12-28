package ai.salamander.app.screen

import ai.salamander.app.push.PushSubscriptionKeys
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PageBridgeControllerTest {
    private class Host : BridgeHost {
        override var destroyed = false
        override var permissionGranted = false
        var allowed = true
        val calls = ArrayList<String>()
        var done: ((Boolean) -> Unit)? = null
        override fun askPermission() {
            calls.add("ask")
        }

        override fun startCall() {
            calls.add("call")
        }

        override fun pushOn() = false
        override fun subscription(): PushSubscriptionKeys? = null
        override fun notificationsAllowed() = allowed
        override fun register(key: String, done: (Boolean) -> Unit) {
            calls.add("register")
            this.done = done
        }

        override fun turnOff() {
            calls.add("off")
        }
    }

    private val host = Host()
    private val log = ArrayList<String>()
    private val answers = ArrayList<JSONObject>()
    private val bridge = PageBridgeController(host) { log.add(it) }
    private val key = "B" + "A".repeat(86)

    private fun send(data: String, origin: String = SalaLogic.HOME_URL, main: Boolean = true) =
        bridge.onMessage(data, origin, main) { answers.add(JSONObject(it)) }

    private val call = """{"type":"call"}"""

    private fun push(what: String, extra: String = "") =
        """{"type":"push","do":"$what","id":7$extra}"""

    @Test
    fun onlySalasMainFrameIsHeard() {
        send(call, origin = "https://example.com")
        send(call, main = false)
        assertTrue(host.calls.isEmpty())
        send(call)
        assertEquals(listOf("call"), host.calls)
    }

    @Test
    fun notificationsAskAndroidFirstAndThenRegister() {
        send(push("on", ""","key":"$key""""))
        assertEquals(listOf("ask"), host.calls)
        bridge.permissionAnswered()
        bridge.permissionAnswered()
        assertEquals(listOf("ask", "register"), host.calls)
        host.done!!(true)
        assertEquals(7, answers.single().getInt("id"))
    }

    @Test
    fun blockedNotificationsAreSaidAsSuch() {
        host.permissionGranted = true
        host.allowed = false
        send(push("on", ""","key":"$key""""))
        assertEquals("blocked", answers.single().getString("error"))
    }

    @Test
    fun aDestroyedScreenAnswersNothing() {
        host.destroyed = true
        send(push("off"))
        assertEquals(listOf("off"), host.calls)
        assertTrue(answers.isEmpty())
    }

    @Test
    fun anUnknownMessageIsCountedAndNotLogged() {
        send("secret-words")
        assertEquals("bridge: ignored a message (12 characters)", log.single())
    }
}

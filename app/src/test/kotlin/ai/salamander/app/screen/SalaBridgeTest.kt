package ai.salamander.app.screen

import ai.salamander.app.core.WithWords
import ai.salamander.app.push.PushSubscriptionKeys
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SalaBridgeTest : WithWords() {
    @Test
    fun theBridgeNameAndOriginAreFixed() {
        assertEquals("salaApp", SalaBridge.NAME)
        assertEquals(setOf("https://board-app.example.test", "https://sala-app.example.test"), SalaBridge.ALLOWED_ORIGINS)
    }

    private val key = "B" + "a1_-".repeat(21) + "zz" // 87 characters, as a P-256 public key in base64url

    @Test
    fun aCallRequestIsRecognized() {
        assertEquals(SalaBridge.Request.Call, SalaBridge.parse("""{"type":"call"}"""))
        assertEquals(SalaBridge.Request.Call, SalaBridge.parse("""  { "type" : "call" }  """))
    }

    @Test
    fun thePushRequestsAreRecognizedAsThePageWritesThem() {
        assertEquals(SalaBridge.Request.PushStatus(1), SalaBridge.parse("""{"type":"push","do":"status","id":1}"""))
        assertEquals(SalaBridge.Request.PushOff(12), SalaBridge.parse("""{"type":"push","do":"off","id":12}"""))
        assertEquals(87, key.length)
        assertEquals(SalaBridge.Request.PushOn(3, key), SalaBridge.parse("""{"type":"push","do":"on","id":3,"key":"$key"}"""))
    }

    @Test
    fun aPushRequestThatIsNotExactlyOneOfThoseIsIgnored() {
        val ignored = listOf(
            """{"type":"push"}""",
            """{"type":"push","do":"status"}""",
            """{"type":"push","do":"send","id":1}""",
            """{"type":"push","do":"status","id":-1}""",
            """{"type":"push","do":"status","id":12345678901}""",
            """{"type":"push","do":"status","id":1,"key":"$key"}""",
            """{"type":"push","do":"on","id":1}""",
            """{"type":"push","do":"on","id":1,"key":"short"}""",
            """{"type":"push","do":"on","id":1,"key":"${key}x"}""",
            """{"type":"push","do":"on","id":1,"key":"$key","endpoint":"https://evil.example"}""",
        )
        for (message in ignored) assertNull("message " + message.take(60), SalaBridge.parse(message))
    }

    @Test
    fun theAnswerIsTheShapeOfABrowsersSubscription() {
        val reply = JSONObject(SalaBridge.pushReply(7, true, PushSubscriptionKeys("https://push.example.test/a\"b", "pub", "secret")))
        assertEquals("push", reply.getString("type"))
        assertEquals(7, reply.getInt("id"))
        assertTrue(reply.getBoolean("on"))
        assertEquals("https://push.example.test/a\"b", reply.getJSONObject("subscription").getString("endpoint"))
        assertEquals("pub", reply.getJSONObject("subscription").getJSONObject("keys").getString("p256dh"))
        assertEquals("secret", reply.getJSONObject("subscription").getJSONObject("keys").getString("auth"))
        assertFalse(reply.has("error"))
    }

    @Test
    fun onWithNoSubscriptionAnswersOnWithoutOne() {
        val reply = JSONObject(SalaBridge.pushReply(10, true, null))
        assertTrue(reply.getBoolean("on"))
        assertFalse(reply.has("subscription"))
        assertFalse(reply.has("error"))
    }

    @Test
    fun anAnswerWithNoSubscriptionSaysWhy() {
        val reply = JSONObject(SalaBridge.pushReply(8, false, null, SalaBridge.PushError.BLOCKED))
        assertFalse(reply.getBoolean("on"))
        assertFalse(reply.has("subscription"))
        assertEquals("blocked", reply.getString("error"))
        assertEquals("failed", JSONObject(SalaBridge.pushReply(9, false, null, SalaBridge.PushError.FAILED)).getString("error"))
    }

    @Test
    fun anythingElseIsIgnored() {
        val ignored = listOf(
            null,
            "",
            "call",
            "{}",
            """{"type":"hangup"}""",
            """{"type":"Call"}""",
            """{"type":"call","number":"112"}""",
            """{"type":"call"} {"type":"call"}""",
            """[{"type":"call"}]""",
            """{"type":["call"]}""",
            """{"type":"call"}""" + " ".repeat(300) + "x",
        )
        for (message in ignored) assertNull("message " + message?.take(40), SalaBridge.parse(message))
    }

    @Test
    fun anOverLongMessageIsIgnoredEvenWhenItStartsRight() {
        assertNull(SalaBridge.parse("""{"type":"call"}""" + " ".repeat(SalaBridge.MAX_MESSAGE_CHARS)))
    }

    @Test
    fun onlyTheMainFrameOfTheSalaOriginMaySend() {
        assertTrue(SalaBridge.senderAllowed("https://sala-app.example.test", true))
        assertFalse(SalaBridge.senderAllowed("https://sala-app.example.test", false))
        assertFalse(SalaBridge.senderAllowed("http://sala-app.example.test", true))
        assertFalse(SalaBridge.senderAllowed("https://sala-app.example.test.evil.example", true))
        assertFalse(SalaBridge.senderAllowed("https://evil.example", true))
        assertFalse(SalaBridge.senderAllowed("https://sala-app.example.test:8443", true))
        assertFalse(SalaBridge.senderAllowed("null", true))
        assertFalse(SalaBridge.senderAllowed(null, true))
    }
}

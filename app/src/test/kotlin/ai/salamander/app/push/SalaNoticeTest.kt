package ai.salamander.app.push

import ai.salamander.app.core.WithWords
import ai.salamander.app.screen.SalaLogic
import com.google.crypto.tink.apps.fixed_webpush.WebPushHybridDecrypt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class SalaNoticeTest : WithWords() {
    private val home = "https://board-app.example.test"
    private val start = "$home/chat"

    @Test
    fun aChatMessageShowsItsFirstLineAndOpensTheChat() {
        val notice = SalaNotice.parse("""{"title":"pier-main","body":"Done.","tag":"sala-chat:pier-main","url":"chat"}""")
        assertEquals(SalaNotice("pier-main", "Done.", "sala-chat:pier-main", "$home/chat", silent = false), notice)
        assertTrue(SalaLogic.staysInApp(notice.url))
    }

    @Test
    fun aSessionsMessageOpensThatSession() {
        assertEquals("$home/s/pier%20two", SalaNotice.parse("""{"title":"t","url":"s/pier%20two"}""").url)
    }

    @Test
    fun aSilentOneStaysSilent() {
        assertTrue(SalaNotice.parse("""{"title":"t","silent":true}""").silent)
    }

    @Test
    fun aBoardItemOnAnotherSiteKeepsItsAddress() {
        val notice = SalaNotice.parse("""{"title":"t","url":"https://board.example.test/other/1"}""")
        assertEquals("https://board.example.test/other/1", notice.url)
        assertFalse(SalaLogic.staysInApp(notice.url))
    }

    @Test
    fun anAddressThatIsNotHttpsLeadsToTheStartPage() {
        for (url in listOf("", "http://board.example.test/1", "intent://x#Intent;end", "javascript:alert(1)", "file:///sdcard/x", "has space")) {
            assertEquals(url, start, SalaNotice.target(url))
        }
    }

    @Test
    fun aMessageThatCannotBeReadStillShows() {
        for (message in listOf("", "not json", "[1]")) {
            assertEquals(message, SalaNotice("sala", "", "sala", start, silent = false), SalaNotice.parse(message))
        }
    }

    // The sala server encrypts as RFC 8291 says (its own tests reproduce the RFC's example, byte for byte). This opens that same example with the
    // class the connector decrypts with, so the two ends agree on the format. Every value here is published in the RFC.
    @Test
    fun theRfcExampleTheServerReproducesOpensInTheConnector() {
        fun bytes(text: String) = Base64.getUrlDecoder().decode(text)
        val sealed = bytes(
            "DGv6ra1nlYgDCS1FRnbzlwAAEABBBP4z9KsN6nGRTbVYI_c7VJSPQTBtkgcy27ml" +
                "mlMoZIIgDll6e3vCYLocInmYWAmS6TlzAC8wEqKK6PBru3jl7A_yl95bQpu6cVPT" +
                "pK4Mqgkf1CXztLVBSt2Ks3oZwbuwXPXLWyouBWLVWGNWQexSgSxsj_Qulcy4a-fN",
        )
        val opened = WebPushHybridDecrypt.Builder()
            .withAuthSecret(bytes("BTBZMqHH6r4Tts7J_aSIgg"))
            .withRecipientPublicKey(bytes("BCVxsr7N_eNgVRqvHtD0zTZsEc6-VV-JvLexhqUzORcxaOzi6-AYWXvTBHm4bjyPjs7Vd8pZGH6SRpkNtoIAiw4"))
            .withRecipientPrivateKey(bytes("q1dXpw3UpT5VOmu_cf_v6ih07Aems3njxI-JWgLcM94"))
            .build()
            .decrypt(sealed, null)
        assertEquals("When I grow up, I want to be a watermelon", String(opened, Charsets.UTF_8))
    }

    // SalaActivity is exported, so it takes a tapped page only from the sala origin: what SalaNotifications hands it must pass that test
    @Test
    fun everyInAppAddressIsOnTheSalaOrigin() {
        for (url in listOf("chat", "s/x", "/home")) assertTrue(url, SalaLogic.isSalaOrigin(SalaNotice.target(url)))
        assertFalse(SalaLogic.isSalaOrigin(SalaNotice.target("//evil.example/x")))
    }
}

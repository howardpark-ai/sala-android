package ai.salamander.app.screen

import ai.salamander.app.core.WithWords
import ai.salamander.app.push.SalaNotice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** Any board item or canvas address opens in the app, and the page asked for is still the page after a sign-in. */
class LinkTargetTest : WithWords() {
    private val web = "https://stackshot.example.test"
    private val app = "https://board-app.example.test"
    private val boards = Hosts.BOARDS
    private val version = "20261222T090000.123456Z"

    @Test
    fun bothItemLinkFormsOfAllThreeBoardsMapToTheAppAddress() {
        for (board in boards) {
            for (host in listOf(web, app)) {
                for (id in listOf("12", "s3", "board-tmp-test-box-4")) {
                    val want = "$app/?item=$board/$id"
                    assertEquals(want, SalaLogic.boardPage("$host/$board/items/$id"))
                    assertEquals(want, SalaLogic.boardPage("$host/?item=$board/$id"))
                    assertEquals(want, SalaLogic.boardPage("$host/?item=$board%2F$id"))
                }
                assertEquals("$app/?item=$board/12", SalaLogic.boardPage("$host/$board/items/12/brief"))
                assertEquals("$app/?item=$board/12", SalaLogic.boardPage("$host/?board=alpha&item=$board/12"))
                assertEquals("$app/?item=$board/12", SalaLogic.boardPage("$host/$board/items/12#log"))
            }
        }
        assertEquals("$app/?item=alpha/5", SalaLogic.boardPage("HTTPS://STACKSHOT.EXAMPLE.TEST:443/alpha/items/5"))
    }

    @Test
    fun canvasLinksOfAllThreeBoardsMapToTheAppAddress() {
        for (board in boards) {
            assertEquals("$app/?board=$board&canvas=3", SalaLogic.boardPage("$web/$board/canvas/3"))
            assertEquals("$app/?board=$board&canvas=3&v=$version", SalaLogic.boardPage("$web/$board/canvas/3/versions/$version"))
            assertEquals("$app/?board=$board&canvas=3", SalaLogic.boardPage("$web/?board=$board&canvas=3"))
            assertEquals("$app/?board=$board&canvas=3&v=$version", SalaLogic.boardPage("$app/?board=$board&canvas=3&v=$version"))
        }
    }

    @Test
    fun onlyTheExactHostsAndPathsAreTaken() {
        val refused = listOf(
            null, "", "not a url", "$web", "$web/", "$web/alpha", "$web/alpha/items", "$web/alpha/items/",
            "http://stackshot.example.test/alpha/items/5",
            "https://stackshot.example.test.evil.example/alpha/items/5",
            "https://evil.example/alpha/items/5",
            "https://evil.example/?item=alpha/5",
            "https://u@stackshot.example.test/alpha/items/5",
            "https://stackshot.example.test@evil.example/alpha/items/5",
            "https://stackshot.example.test:8443/alpha/items/5",
            "https://sala-app.example.test/alpha/items/5",
            "$web/other-board/items/5", "$web/Alpha/items/5", "$web/items/5", "$web/?item=5", "$web/?item=other/5",
            "$web/alpha/items/0", "$web/alpha/items/S1", "$web/alpha/items/1234567890", "$web/alpha/items/5//",
            "$web/alpha/items/5/files/1/a.pdf", "$web/alpha/items/5/answer-frame", "$web/alpha/items/5/answer-frame?x=1",
            "$web/alpha/items/%2e%2e", "$web/alpha/items/5/../../../ui/login",
            "$web/ui/login?next=/?item=alpha/5", "$web/authorize?client_id=x", "$web/consent",
            "$web/?item=alpha/5/..", "$web/?item=alpha/5%26x", "$web/?x=item=alpha/5", "$web/?xitem=alpha/5", "$web/?item=other/5&item=alpha/5",
            "$web/?board=alpha,beta-dev&canvas=3",
            "$web/alpha/canvas/0", "$web/alpha/canvas/3/raw", "$web/alpha/canvas/3/versions/x",
            "$web/?board=alpha", "$web/?board=other&canvas=3", "$web/?board=alpha&canvas=3&v=x",
            "intent://stackshot.example.test/alpha/items/5", "hp.ops.calltest.trial://signin?code=a&state=b",
        )
        for (url in refused) assertNull(url, SalaLogic.boardPage(url))
    }

    @Test
    fun aPathLinkWithAQueryOrATrailingSlashIsTheSameAsThePlainOne() {
        val item = "$app/?item=alpha/5"
        for (tail in listOf("?x=1", "/", "/?x=1", "?", "?x=1#log", "/brief/", "/brief?x=1")) {
            assertEquals(tail, item, SalaLogic.chatLinkPage("$web/alpha/items/5$tail"))
            assertEquals(tail, item, SalaLogic.outsidePage("$web/alpha/items/5$tail"))
        }
        val canvas = "$app/?board=alpha&canvas=3"
        for (tail in listOf("?x=1", "/", "/?x=1", "?at=board")) {
            assertEquals(tail, canvas, SalaLogic.chatLinkPage("$web/alpha/canvas/3$tail"))
            assertEquals(tail, "$canvas&v=$version", SalaLogic.chatLinkPage("$web/alpha/canvas/3/versions/$version$tail"))
        }
    }

    @Test
    fun aQueryLinkWithExtraParametersOpensItsItemOrCanvas() {
        val item = "$app/?item=alpha/5"
        for (query in listOf(
            "board=alpha,beta-dev&item=alpha/5", "board=alpha%2Cbeta-dev&item=alpha%2F5", "item=alpha/5&x=1", "x=1&item=alpha/5",
        )) {
            assertEquals(query, item, SalaLogic.outsidePage("$web/?$query"))
            assertEquals(query, item, SalaLogic.chatLinkPage("$web/?$query"))
        }
        val canvas = "$app/?board=alpha&canvas=3"
        for (query in listOf("board=alpha&canvas=3&x=1", "x=1&canvas=3&board=alpha")) {
            assertEquals(query, canvas, SalaLogic.outsidePage("$web/?$query"))
            assertEquals(query, canvas, SalaLogic.chatLinkPage("$web/?$query"))
        }
        assertEquals("$canvas&v=$version", SalaLogic.outsidePage("$web/?board=alpha&canvas=3&x=1&v=$version"))
    }

    @Test
    fun aLookAlikeWithAQueryOrATrailingSlashIsStillRefused() {
        val origins = listOf(
            "http://stackshot.example.test", "https://stackshot.example.test.evil.example", "https://evil.example",
            "https://u@stackshot.example.test", "https://stackshot.example.test@evil.example", "https://stackshot.example.test:8443",
            "javascript://stackshot.example.test", "file://stackshot.example.test", "content://stackshot.example.test",
        )
        val tails = listOf("/alpha/items/5/", "/alpha/items/5?x=1", "/alpha/canvas/3/?x=1", "/?item=alpha/5&x=1", "/?board=alpha&canvas=3&x=1")
        for (origin in origins) {
            for (tail in tails) {
                assertNull(origin + tail, SalaLogic.boardPage(origin + tail))
                assertNull(origin + tail, SalaLogic.chatLinkPage(origin + tail))
                assertNull(origin + tail, SalaLogic.outsidePage(origin + tail))
            }
        }
        for (url in listOf("javascript:alert(1)//stackshot.example.test/alpha/items/5", "file:///alpha/items/5", "content://x/?item=alpha/5")) {
            assertNull(url, SalaLogic.boardPage(url))
            assertNull(url, SalaLogic.outsidePage(url))
        }
    }

    @Test
    fun aTapOnAShellLinkOpensTheShellsPageOnTheAppsAddress() {
        assertEquals("$app/sessions/terminal?arg=demo-shell", SalaLogic.chatLinkPage("$web/sessions/terminal?arg=demo-shell"))
        for (url in listOf(
            "$app/sessions/terminal?arg=demo-shell", "$web/sessions/terminal/x", "$web/sessions/tty/?arg=demo-shell", "$web/terminal?arg=demo-shell",
            "http://stackshot.example.test/sessions/terminal?arg=demo-shell", "https://evil.example/sessions/terminal?arg=demo-shell",
            "https://u@stackshot.example.test/sessions/terminal?arg=demo-shell",
        )) {
            assertNull(url, SalaLogic.chatLinkPage(url))
        }
    }

    @Test
    fun aTapInTheChatIsRemappedOnlyFromTheBoardsBrowserHost() {
        assertEquals("$app/?item=alpha/5", SalaLogic.chatLinkPage("$web/alpha/items/5"))
        assertEquals("$app/?item=alpha/5", SalaLogic.chatLinkPage("$web/?item=alpha/5"))
        // the board's own links on the app's address are left as they are
        assertNull(SalaLogic.chatLinkPage("$app/alpha/items/5"))
        assertNull(SalaLogic.chatLinkPage("$app/?item=alpha/5"))
        assertNull(SalaLogic.chatLinkPage("$web/alpha/items/5/files/1/a.pdf"))
    }

    @Test
    fun anOutsideLinkThatTheManifestHandsOverAlwaysLandsSomewhereSafe() {
        assertEquals("$app/?item=alpha/5", SalaLogic.outsidePage("$web/alpha/items/5"))
        assertEquals("$app/?item=alpha/5", SalaLogic.outsidePage("$web/?item=alpha/5"))
        // something under an item or a canvas opens that item or canvas; any other page of the board's host opens the board's home
        assertEquals("$app/?item=alpha/5", SalaLogic.outsidePage("$web/alpha/items/5/files/1/a.pdf"))
        assertEquals("$app/?board=alpha&canvas=3", SalaLogic.outsidePage("$web/alpha/canvas/3/raw"))
        assertEquals("$app/", SalaLogic.outsidePage("$web/"))
        assertEquals("$app/", SalaLogic.outsidePage("$web/?item=other/5"))
        assertEquals("$app/", SalaLogic.outsidePage("$web/alpha/items/nope/x"))
        // another host or scheme is nothing: a start as usual
        assertNull(SalaLogic.outsidePage("https://evil.example/alpha/items/5"))
        assertNull(SalaLogic.outsidePage("http://stackshot.example.test/alpha/items/5"))
        assertNull(SalaLogic.outsidePage("$app/alpha/nope"))
        assertNull(SalaLogic.outsidePage(null))
    }

    @Test
    fun aNoticeTapOnAnItemAddressOfEitherFormOpensTheItem() {
        assertEquals("$app/?item=alpha/9", SalaLogic.tappedPage("$app/alpha/items/9"))
        assertEquals("$app/?item=gamma-team/9", SalaLogic.tappedPage(SalaNotice.parse("""{"url":"$web/gamma-team/items/9"}""").url))
        assertEquals("$app/s/x", SalaLogic.tappedPage("$app/s/x"))
        assertNull(SalaLogic.tappedPage("https://evil.example/alpha/items/9"))
    }

    @Test
    fun theTargetIsKeptUntilItsPageShowsSoASignInCannotLoseIt() {
        val target = "$app/?item=alpha/5"
        val kept = KeptTarget()
        kept.keep(target)
        assertEquals(target, kept.next()) // the load
        // the board sends it to its sign-in: nothing of the target was shown
        kept.shown("$app/chat")
        kept.shown("$app/ui/login?next=%2F%3Fitem%3Dalpha%2F5")
        kept.shown(null)
        assertEquals(target, kept.next()) // after the sign-in
        kept.shown(target)
        assertNull(kept.kept)
        assertEquals(SalaLogic.START_URL, kept.next())
    }

    @Test
    fun anErrorPageAtTheTargetsAddressDoesNotCountAsShown() {
        val target = "$app/?item=alpha/6"
        val kept = KeptTarget()
        kept.keep(target)
        kept.loadStarted()
        kept.loadFailed() // no network, or a server error
        kept.shown(target) // the error page commits under the target's address
        assertEquals(target, kept.kept) // a retry that ends in a sign-in still opens the item
        kept.loadStarted() // the retry
        kept.shown(target)
        assertNull(kept.kept)
    }

    @Test
    fun aCanvasThatTheServerRedirectsStillCountsAsShown() {
        val kept = KeptTarget()
        kept.keep("$app/?board=alpha&canvas=3")
        kept.shown("$app/alpha/canvas/3?at=board")
        assertNull(kept.kept)
        kept.keep("$app/?board=alpha&canvas=3&v=$version")
        kept.shown("$app/alpha/canvas/3/versions/$version?at=board")
        assertNull(kept.kept)
        kept.keep("$app/?board=alpha&canvas=4")
        kept.shown("$app/alpha/canvas/3?at=board")
        assertEquals("$app/?board=alpha&canvas=4", kept.kept)
    }

    @Test
    fun aDroppedTargetIsGoneAndANewerOneReplacesTheOlder() {
        val kept = KeptTarget()
        kept.keep("$app/?item=alpha/5")
        kept.keep("$app/?item=alpha/6")
        assertEquals("$app/?item=alpha/6", kept.next())
        kept.drop()
        assertEquals(SalaLogic.START_URL, kept.next())
    }

    @Test
    fun aRelaunchWhileTheBrowserSignInIsOpenShowsTheButton() {
        assertEquals(SalaLogic.SignInGate.WAIT_WITH_BUTTON, SalaLogic.signInGate(deliberate = false, signedOut = false, browserOpen = true))
        assertEquals(SalaLogic.SignInGate.START, SalaLogic.signInGate(deliberate = true, signedOut = false, browserOpen = true))
        assertEquals(SalaLogic.SignInGate.START, SalaLogic.signInGate(deliberate = false, signedOut = false, browserOpen = false))
        assertEquals(SalaLogic.SignInGate.SIGNED_OUT, SalaLogic.signInGate(deliberate = false, signedOut = true, browserOpen = true))
        assertEquals(SalaLogic.SignInGate.START, SalaLogic.signInGate(deliberate = true, signedOut = true, browserOpen = false))
    }

    @Test
    fun theManifestOffersTheBoardsItemAddressesAndNoSignInPage() {
        // the source manifest with its placeholders filled as app/build.gradle.kts fills them
        var source = File("src/main/AndroidManifest.xml").readText()
            .replace("\${boardHost}", Hosts.BOARD_HOST)
            .replace("\${appHost}", Hosts.APP_HOST)
        boards.forEachIndexed { index, board ->
            source = source.replace("\${board${index + 1}}", board)
        }
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(source.byteInputStream())
        val filters = doc.getElementsByTagName("intent-filter").let { list -> (0 until list.length).map { list.item(it) as Element } }
        fun Element.values(tag: String, attribute: String): List<String> =
            getElementsByTagName(tag).let { list -> (0 until list.length).map { (list.item(it) as Element).getAttribute(attribute) }.filter { it.isNotEmpty() } }

        val links = filters.filter { "https" in it.values("data", "android:scheme") }
        assertEquals(2, links.size)
        val filter = links.single { Hosts.BOARD_HOST in it.values("data", "android:host") }
        assertEquals("true", filter.getAttribute("android:autoVerify"))
        assertEquals(listOf("android.intent.action.VIEW"), filter.values("action", "android:name"))
        assertEquals(
            setOf("android.intent.category.DEFAULT", "android.intent.category.BROWSABLE"),
            filter.values("category", "android:name").toSet(),
        )
        assertEquals(listOf("https"), filter.values("data", "android:scheme"))
        assertEquals(listOf(Hosts.BOARD_HOST), filter.values("data", "android:host"))
        val exact = filter.values("data", "android:path")
        val prefixes = filter.values("data", "android:pathPrefix")
        assertEquals(listOf("/"), exact)
        assertEquals(boards.flatMap { listOf("/$it/items/", "/$it/canvas/") }.toSet(), prefixes.toSet())
        for (path in listOf("/ui/login", "/authorize", "/consent", "/app-signin/start", "/cdn-cgi/access/callback")) {
            assertTrue(path, path !in exact && prefixes.none { path.startsWith(it) })
        }
        // the sign-in's answer: one verified address on the app's own host, and no custom scheme that another app could claim
        val signIn = links.single { it !== filter }
        assertEquals("true", signIn.getAttribute("android:autoVerify"))
        assertEquals(listOf("https"), signIn.values("data", "android:scheme"))
        assertEquals(listOf(Hosts.APP_HOST), signIn.values("data", "android:host"))
        assertEquals(listOf("/app-signin/done"), signIn.values("data", "android:path"))
        assertEquals(emptyList<String>(), signIn.values("data", "android:pathPrefix"))
        assertEquals(
            setOf("https"),
            filters.flatMap {
                it.values("data", "android:scheme")
            }.toSet(),
        )
    }
}

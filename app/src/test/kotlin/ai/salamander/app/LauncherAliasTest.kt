package ai.salamander.app

import ai.salamander.app.core.WithWords
import org.junit.Assert.assertEquals
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * A home-screen icon points at a component name. The one the installed apps have stays in the
 * manifest, as the only launcher entry.
 */
class LauncherAliasTest : WithWords() {
    private val manifest = DocumentBuilderFactory.newInstance()
        .newDocumentBuilder()
        .parse(File("src/main/AndroidManifest.xml"))

    private fun elements(parent: Element, tag: String): List<Element> {
        val list = parent.getElementsByTagName(tag)
        return (0 until list.length).map { list.item(it) as Element }
    }

    private fun Element.name(): String = getAttribute("android:name")

    private fun Element.names(tag: String): List<String> = elements(this, tag).map { it.name() }

    @Test
    fun theOldComponentNameIsTheLauncherEntry() {
        val root = manifest.documentElement
        val entries = elements(root, "activity") + elements(root, "activity-alias")
        val launchers = entries.filter {
            "android.intent.category.LAUNCHER" in it.names("category")
        }
        assertEquals(listOf("hp.ops.calltest.sala.SalaActivity"), launchers.map { it.name() })

        val alias = launchers.single()
        assertEquals("activity-alias", alias.tagName)
        assertEquals("true", alias.getAttribute("android:exported"))
        assertEquals("", alias.getAttribute("android:enabled"))
        assertEquals(".screen.SalaActivity", alias.getAttribute("android:targetActivity"))
        assertEquals(listOf("android.intent.action.MAIN"), alias.names("action"))
    }
}

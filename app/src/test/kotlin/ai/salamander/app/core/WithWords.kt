package ai.salamander.app.core

import ai.salamander.app.R
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** The app's strings for a JVM test, read from res/values/strings.xml: a test class that reaches them extends this. */
open class WithWords {
    init {
        Words.source = { id -> STRINGS.getValue(id) }
    }

    private companion object {
        val STRINGS: Map<Int, String> by lazy {
            val xml = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File("src/main/res/values/strings.xml"))
            val nodes = xml.getElementsByTagName("string")
            (0 until nodes.length).associate { i ->
                val node = nodes.item(i)
                val name = node.attributes.getNamedItem("name").nodeValue
                R.string::class.java.getField(name).getInt(null) to unescape(node.textContent)
            }
        }

        /** What the Android build does to a value: surrounding quotes go, and a backslash makes the next character itself (or a line break, a tab). */
        fun unescape(value: String): String {
            val bare = if (value.length > 1 && value.startsWith('"') && value.endsWith('"')) value.substring(1, value.length - 1) else value
            return Regex("""\\(.)""").replace(bare) {
                when (val next = it.groupValues[1]) {
                    "n" -> "\n"
                    "t" -> "\t"
                    else -> next
                }
            }
        }
    }
}

package ai.salamander.app.core

/** The app's words live in res/values/strings.xml. The app hands in the lookup at its start, so the plain classes need no Android Context. */
object Words {
    @Volatile
    var source: (Int) -> String = { error("no string source installed") }

    /** The string [id], with [args] put in its `%1$s` places as their own `toString` writes them. */
    fun of(id: Int, vararg args: Any?): String {
        val text = source(id)
        return if (args.isEmpty()) text else text.format(*Array(args.size) { args[it].toString() })
    }
}

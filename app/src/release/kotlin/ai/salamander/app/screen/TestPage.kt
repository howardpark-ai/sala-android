package ai.salamander.app.screen

import android.content.Intent

/** The release build has no test page: nothing a caller sends changes what the sala screen loads. (The debug build's copy is in src/debug.) */
object TestPage {
    @Suppress("UNUSED_PARAMETER")
    fun html(intent: Intent): String? = null

    @Suppress("UNUSED_PARAMETER")
    fun url(intent: Intent): String? = null

    @Suppress("UNUSED_PARAMETER")
    fun updateSite(intent: Intent): String? = null

    @Suppress("UNUSED_PARAMETER")
    fun originOf(url: String): String? = null
}

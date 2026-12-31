package ai.salamander.app

import ai.salamander.app.signin.BrowserSignIn
import android.content.Context
import android.content.SharedPreferences

/**
 * Every preference file the app has. Installed phones hold data under these names: a new name loses it.
 */
internal object Prefs {
    /** The browser sign-in in flight ([BrowserSignIn]). */
    const val BROWSER_SIGNIN = "browser_signin"
    /** The signed-out flag. */
    const val APP_STATE = "app_state"
    /** The file chooser that is open, so a photo outlives a closed screen. */
    const val FILE_CHOOSER = "file_chooser"
    /** The kept download and the times of [AppUpdater]. */
    const val APP_UPDATE = "app_update"
    const val PUSH = "sala-push"
    /** The push wish lives in its own file: a sign-out clears [PUSH] and must not clear the wish. */
    const val PUSH_WISH = "sala-push-wish"
    /** 0.0.5's browser sign-in kept a verifier here; nothing reads it now, so it is only deleted. */
    const val RETIRED_SIGNIN_PENDING = "signin_pending"

    fun open(context: Context, name: String): SharedPreferences = context.getSharedPreferences(name, Context.MODE_PRIVATE)
}

/** One preference file as the whole of a small record: a write replaces everything in it. */
internal class PrefsKeyValue(context: Context, name: String) : BrowserSignIn.KeyValue {
    private val prefs by lazy { Prefs.open(context, name) }

    override fun read(key: String): String? = prefs.getString(key, null)

    override fun write(values: Map<String, String>?) {
        val edit = prefs.edit().clear()
        values?.forEach { (k, v) -> edit.putString(k, v) }
        edit.commit() // synchronous: the process may die, or the person swipe the app away, right after
    }
}

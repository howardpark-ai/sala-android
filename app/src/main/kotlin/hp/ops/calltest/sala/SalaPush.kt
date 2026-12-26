package hp.ops.calltest.sala

import android.content.Context
import android.util.Log
import hp.ops.calltest.core.Logs
import org.unifiedpush.android.connector.FailedReason
import org.unifiedpush.android.connector.PushService
import org.unifiedpush.android.connector.UnifiedPush
import org.unifiedpush.android.connector.data.PushEndpoint
import org.unifiedpush.android.connector.data.PushMessage

/**
 * The app's side of Web Push. Android's WebView cannot receive it, so the app asks Google's push service for a subscription itself, through
 * UnifiedPush's connector and its embedded FCM distributor (no Firebase project, no account). The page registers that subscription with the
 * sala server, which then sends to it as it sends to a browser. Notifications are on while the app holds a subscription, or while the owner's wish is kept across a sign-out (see [PushWish]).
 *
 * Everything here runs on the main thread (the bridge's listener and the service's callbacks both do). No log line holds the address or a key.
 */
object SalaPush {
    /** The calls SalaPush makes outside its own prefs (UnifiedPush and the log), so a unit test can stand in for them. */
    internal interface Backend {
        fun distributors(app: Context): List<String>
        fun saveDistributor(app: Context, distributor: String)
        fun register(app: Context, key: String)
        fun unregister(app: Context)
        fun log(text: String)
    }

    private object Real : Backend {
        override fun distributors(app: Context): List<String> = UnifiedPush.getDistributors(app)
        override fun saveDistributor(app: Context, distributor: String) = UnifiedPush.saveDistributor(app, distributor)
        override fun register(app: Context, key: String) = UnifiedPush.register(app, vapid = key)
        override fun unregister(app: Context) = UnifiedPush.unregister(app)
        override fun log(text: String) { Log.i(Logs.SALA, "push: $text") }
    }

    internal var backend: Backend = Real
    private const val STORE = "sala-push"
    // the wish lives in its own file: forget() clears STORE, and a sign-out must not clear the wish
    private const val WISH = "sala-push-wish"
    private val waiting = mutableListOf<(Boolean) -> Unit>()

    fun subscription(context: Context): PushSubscriptionKeys? {
        val store = context.getSharedPreferences(STORE, Context.MODE_PRIVATE)
        return PushSubscriptionKeys(
            store.getString("endpoint", null) ?: return null,
            store.getString("p256dh", null) ?: return null,
            store.getString("auth", null) ?: return null,
        )
    }

    internal fun wanted(context: Context): Boolean = context.getSharedPreferences(WISH, Context.MODE_PRIVATE).getBoolean("wanted", false)

    private fun setWanted(context: Context, value: Boolean) {
        context.getSharedPreferences(WISH, Context.MODE_PRIVATE).edit().putBoolean("wanted", value).apply()
    }

    fun isOn(context: Context): Boolean = PushWish.isOn(subscription(context) != null, wanted(context), SalaNotifications.allowed(context))

    /**
     * Gets a subscription for the server whose public key is [key]; [done] hears whether the phone has one now. Safe to repeat: the page
     * does it each time it opens, which is also how a changed address reaches the server.
     */
    fun register(context: Context, key: String, done: (Boolean) -> Unit) {
        val app = context.applicationContext
        try {
            // the app is its own distributor, and only on a phone with Google Play services
            if (app.packageName !in backend.distributors(app)) {
                note("not registered: this phone has no Google Play services")
                done(false)
                return
            }
            waiting.add(done)
            backend.saveDistributor(app, app.packageName)
            note("registering")
            backend.register(app, key)
        } catch (e: Exception) {
            note("not registered: ${e.javaClass.simpleName}")
            finish(false)
        }
    }

    /** The owner's own choice: the connector lets go, the subscription goes, and the wish ends. */
    fun turnOff(context: Context) {
        backend.unregister(context.applicationContext)
        forget(context)
        setWanted(context, PushWish.afterOff())
        note("turned off")
    }

    /** A sign-out: like [turnOff] but the wish stays, so notifications come back after the next sign-in. */
    fun suspend(context: Context) {
        setWanted(context, PushWish.afterSignOut(wanted(context), subscription(context) != null))
        backend.unregister(context.applicationContext)
        forget(context)
        note("suspended for sign-out")
    }

    fun registered(context: Context, subscription: PushSubscriptionKeys) {
        context.getSharedPreferences(STORE, Context.MODE_PRIVATE).edit()
            .putString("endpoint", subscription.endpoint)
            .putString("p256dh", subscription.p256dh)
            .putString("auth", subscription.auth)
            .apply()
        setWanted(context, PushWish.afterRegistered())
        note("registered with Google's push service")
        finish(true)
    }

    fun forget(context: Context) {
        context.getSharedPreferences(STORE, Context.MODE_PRIVATE).edit().clear().apply()
    }

    fun finish(ok: Boolean) {
        val asked = waiting.toList()
        waiting.clear()
        asked.forEach { it(ok) }
    }

    fun note(text: String) {
        backend.log(text)
    }
}

/** Where the connector delivers: the new address, a message, or that registering failed. The manifest declares it for this app alone. */
class SalaPushService : PushService() {
    override fun onNewEndpoint(endpoint: PushEndpoint, instance: String) {
        val keys = endpoint.pubKeySet
        if (keys == null) {
            SalaPush.note("not registered: the address came without keys")
            SalaPush.finish(false)
            return
        }
        SalaPush.registered(this, PushSubscriptionKeys(endpoint.url, keys.pubKey, keys.auth))
    }

    override fun onMessage(message: PushMessage, instance: String) {
        // the connector decrypts; what it could not decrypt is not shown as text
        val notice = SalaNotice.parse(if (message.decrypted) String(message.content, Charsets.UTF_8) else "")
        SalaPush.note("message received (${message.content.size} bytes, readable: ${message.decrypted})")
        notice.deliver(close = { SalaNotifications.close(this, it) }, show = { SalaNotifications.show(this, it) })
    }

    override fun onRegistrationFailed(reason: FailedReason, instance: String) {
        SalaPush.note("not registered: $reason")
        SalaPush.finish(false)
    }

    override fun onUnregistered(instance: String) {
        SalaPush.forget(this)
        SalaPush.note("unregistered by the push service")
    }
}

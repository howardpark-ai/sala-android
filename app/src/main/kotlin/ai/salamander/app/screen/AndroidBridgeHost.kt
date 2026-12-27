package ai.salamander.app.screen

import ai.salamander.app.call.MainActivity
import ai.salamander.app.push.SalaNotifications
import ai.salamander.app.push.SalaPush
import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.webkit.WebView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature

/** [BridgeHost] over the phone. Build it in `onCreate`: it registers the permission's launcher. */
class AndroidBridgeHost(
    private val activity: ComponentActivity,
    private val log: (String) -> Unit,
) : BridgeHost {
    private val controller = PageBridgeController(this, log)

    private val askNotifications = activity.activityResultRegistry.register(
        "notification-permission",
        activity,
        ActivityResultContracts.RequestPermission(),
    ) { controller.permissionAnswered() }

    /**
     * Gives [web] the page's `window.salaApp.postMessage(string)`, sala origin only. [testUrl]'s
     * origin (the debug build's test server, null in the release build) gets the same bridge.
     */
    fun install(web: WebView, testUrl: String?) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            log(
                "bridge: this WebView cannot take page messages, " +
                    "so the page cannot ask for a call or notifications",
            )
            return
        }
        val origins =
            SalaBridge.ALLOWED_ORIGINS + listOfNotNull(testUrl?.let(TestPage::originOf))
        WebViewCompat.addWebMessageListener(web, SalaBridge.NAME, origins) {
                _,
                message,
                sourceOrigin,
                isMainFrame,
                page,
            ->
            controller.onMessage(message.data, sourceOrigin.toString(), isMainFrame) { answer ->
                page.postMessage(answer)
            }
        }
    }

    override val destroyed: Boolean get() = activity.isDestroyed

    override val permissionGranted: Boolean
        get() = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED

    override fun askPermission() {
        // before Android 13 it counts as granted, so this is never asked there
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    override fun startCall() {
        val call = Intent(activity, MainActivity::class.java)
        activity.startActivity(call.putExtra(MainActivity.EXTRA_CALL_REQUEST, true))
    }

    override fun pushOn() = SalaPush.isOn(activity)

    override fun subscription() = SalaPush.subscription(activity)

    override fun notificationsAllowed() = SalaNotifications.allowed(activity)

    override fun register(key: String, done: (Boolean) -> Unit) =
        SalaPush.register(activity, key, done)

    override fun turnOff() = SalaPush.turnOff(activity)
}

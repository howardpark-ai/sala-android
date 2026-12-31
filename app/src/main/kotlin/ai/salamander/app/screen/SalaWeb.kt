package ai.salamander.app.screen

import ai.salamander.app.files.AndroidChooser
import android.net.Uri
import android.webkit.CookieManager
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView

/**
 * The settings, the app's token in the user agent and the two clients of the screen's WebView, all
 * set before the first load. Returns the probe's line about the WebView.
 */
fun configureSalaWeb(
    web: WebView,
    appVersion: String?,
    rules: PageRules,
    chooser: AndroidChooser,
    photos: PhotoDelivery,
): String {
    web.settings.apply {
        javaScriptEnabled = true
        domStorageEnabled = true
        mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        allowFileAccess = false
        allowContentAccess = false
    }
    // the page reads the app version from the user agent's last token
    web.settings.userAgentString =
        SalaLogic.withAppToken(web.settings.userAgentString, appVersion)
    CookieManager.getInstance().apply {
        setAcceptCookie(true)
        setAcceptThirdPartyCookies(web, true)
    }
    web.webViewClient = SalaWebClient(rules, chooser, photos)
    web.webChromeClient = object : WebChromeClient() {
        override fun onReceivedTitle(view: WebView, t: String?) = rules.titled(t)

        // without this override WebView cancels every file request
        override fun onShowFileChooser(
            view: WebView,
            callback: ValueCallback<Array<Uri>>,
            params: FileChooserParams,
        ): Boolean {
            chooser.open(callback, params)
            return true
        }
    }
    val chrome = SalaLogic.chromeVersion(web.settings.userAgentString) ?: "?"
    val pack = WebView.getCurrentWebViewPackage()
    return "Chrome/$chrome (${pack?.packageName ?: "?"} ${pack?.versionName ?: "?"})"
}

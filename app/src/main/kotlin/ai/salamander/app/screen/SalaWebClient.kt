package ai.salamander.app.screen

import ai.salamander.app.files.AndroidChooser
import android.graphics.Bitmap
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONObject
import java.io.ByteArrayInputStream

/** The WebView's client: turns its calls into plain values for [PageRules]. */
class SalaWebClient(
    private val rules: PageRules,
    private val chooser: AndroidChooser,
    private val photos: PhotoDelivery,
) : WebViewClient() {
    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
        rules.overrides(request.url.toString(), request.isForMainFrame, request.isRedirect)

    override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
        if (rules.started(url)) {
            photos.loading = true
            chooser.inputGone()
            return
        }
        view.stopLoading()
        rules.overrides(url ?: "", mainFrame = true, redirect = false)
    }

    override fun onPageCommitVisible(view: WebView, url: String?) =
        rules.committed(url, view.copyBackForwardList().currentIndex)

    override fun onPageFinished(view: WebView, url: String?) {
        photos.loading = false
        rules.finished(url, view.title)
    }

    override fun onReceivedHttpError(
        view: WebView,
        request: WebResourceRequest,
        errorResponse: WebResourceResponse,
    ) {
        if (!request.isForMainFrame) return
        rules.httpError(
            request.url.toString(),
            errorResponse.statusCode,
            errorResponse.reasonPhrase,
        )
    }

    override fun onReceivedError(
        view: WebView,
        request: WebResourceRequest,
        error: WebResourceError,
    ) {
        if (!request.isForMainFrame) return
        rules.loadError(request.url.toString(), error.errorCode, error.description)
    }

    override fun shouldInterceptRequest(
        view: WebView,
        request: WebResourceRequest,
    ): WebResourceResponse? {
        val url = request.url.toString()
        val path = request.url.path
        val served = photos.serve(url, path)
            ?: rules.intercept(url, path) { request.url.getQueryParameter("m") }
            ?: return null
        val headers = mapOf("Cache-Control" to "no-store")
        return WebResourceResponse(
            served.mime,
            null,
            served.code,
            served.reason,
            headers,
            ByteArrayInputStream(served.bytes),
        )
    }
}

/** [PageView] over the real WebView. */
class WebPageView(private val web: WebView) : PageView {
    override val url: String? get() = web.url
    override val historyIndex: Int get() = web.copyBackForwardList().currentIndex
    override val skipsEntries: Boolean
        get() = historyIndex.let { it > 0 && !web.canGoBackOrForward(-it) }
    override fun historyUrl(index: Int): String? =
        web.copyBackForwardList().getItemAtIndex(index)?.url
    override fun load(url: String) = web.loadUrl(url)
    override fun stop() = web.stopLoading()
    override fun move(steps: Int) = web.goBackOrForward(steps)
    override fun askStepBack(answered: () -> Unit) =
        web.evaluateJavascript(STEP_BACK) { answered() }
    override fun ping(answered: () -> Unit) = web.evaluateJavascript("0") { answered() }
    override fun replaceLocation(page: String) =
        web.evaluateJavascript("location.replace(${JSONObject.quote(page)})", null)
    override fun clearHistory() = web.clearHistory()

    private companion object {
        /** Not to another document: a page that sent itself on would do it again. */
        const val STEP_BACK = "(function(){var n=window.navigation,at=n&&n.currentEntry," +
            "to=at&&n.entries()[at.index-1];if(to&&to.sameDocument)history.go(-1)})()"
    }
}

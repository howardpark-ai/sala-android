package ai.salamander.app.signin

import ai.salamander.app.BuildConfig
import ai.salamander.app.push.PushUnsubscribe
import ai.salamander.app.push.SalaPush
import ai.salamander.app.screen.SalaLogic
import android.content.Intent
import android.content.pm.verify.domain.DomainVerificationManager
import android.net.Uri
import android.os.Build
import android.os.CancellationSignal
import android.os.Handler
import android.webkit.CookieManager
import androidx.activity.ComponentActivity
import androidx.browser.auth.AuthTabIntent
import androidx.browser.customtabs.CustomTabsClient
import androidx.browser.customtabs.CustomTabsIntent
import androidx.core.content.ContextCompat
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.CredentialManagerCallback
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.GetCredentialResponse
import androidx.credentials.exceptions.ClearCredentialException
import androidx.credentials.exceptions.GetCredentialException
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.android.libraries.identity.googleid.GoogleIdTokenParsingException
import java.util.concurrent.ExecutorService
import java.util.concurrent.RejectedExecutionException

/**
 * [SignInDevice] over Credential Manager, the browser's Auth Tab or Custom Tab, and the WebView's
 * cookies. Build it in `onCreate`: it registers the Auth Tab's result launchers.
 */
class AndroidSignInDevice(
    private val activity: ComponentActivity,
    private val worker: ExecutorService,
    private val main: Handler,
    private val log: (String) -> Unit,
    private val onAuthResult: (resultCode: Int, url: String?) -> Unit,
) : SignInDevice {
    private var authTabCode = 0 // the newest Auth Tab; 0 before one was opened

    // two launchers, taken in turn, so an older tab's result is told from the newest one's
    private val launchers = listOf(SalaLogic.AUTH_TAB_CODE_A, SalaLogic.AUTH_TAB_CODE_B)
        .associateWith { code ->
            AuthTabIntent.registerActivityResultLauncher(activity) { result ->
                if (SalaLogic.isStaleAuthTabResult(code, authTabCode)) {
                    log("sign-in: ignored the result of an older auth tab")
                } else {
                    if (result.resultCode == AuthTabIntent.RESULT_CANCELED) {
                        log("sign-in: the auth tab was closed")
                    }
                    onAuthResult(result.resultCode, result.resultUri?.toString())
                }
            }
        }

    override val clientId: String = BuildConfig.WEB_CLIENT_ID

    override val alive: Boolean get() = !activity.isFinishing && !activity.isDestroyed

    override fun cookie(): String? = CookieManager.getInstance().getCookie(SalaLogic.HOME_URL)

    override fun keepCookies(cookies: List<NativeSignIn.SessionCookie>) {
        val jar = CookieManager.getInstance()
        for (cookie in cookies) jar.setCookie(SalaLogic.HOME_URL, cookie.header)
        jar.flush()
    }

    override fun clearCookies(then: () -> Unit) {
        val jar = CookieManager.getInstance()
        jar.removeAllCookies {
            try {
                jar.flush()
            } finally {
                then()
            }
        }
    }

    override fun background(task: () -> Unit): Boolean = try {
        worker.execute(task)
        true
    } catch (_: RejectedExecutionException) {
        false
    }

    override fun onMain(task: () -> Unit) {
        main.post(task)
    }

    override fun chooseGoogle(
        nonce: String,
        token: (String) -> Unit,
        failed: (NativeSignIn.Failure) -> Unit,
    ) {
        val option = GetSignInWithGoogleOption.Builder(clientId).setNonce(nonce).build()
        val request = GetCredentialRequest.Builder().addCredentialOption(option).build()
        CredentialManager.create(activity).getCredentialAsync(
            activity,
            request,
            CancellationSignal(),
            ContextCompat.getMainExecutor(activity),
            object : CredentialManagerCallback<GetCredentialResponse, GetCredentialException> {
                override fun onResult(result: GetCredentialResponse) = read(result, token, failed)

                override fun onError(e: GetCredentialException) =
                    failed(NativeSignIn.fromCredentialError(e))
            },
        )
    }

    private fun read(
        result: GetCredentialResponse,
        token: (String) -> Unit,
        failed: (NativeSignIn.Failure) -> Unit,
    ) {
        val credential = result.credential
        val idToken = try {
            if (credential is CustomCredential &&
                credential.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL
            ) {
                GoogleIdTokenCredential.createFrom(credential.data).idToken
            } else {
                null
            }
        } catch (e: GoogleIdTokenParsingException) {
            null
        }
        if (idToken != null) return token(idToken)
        val why = "Google sign-in failed: the answer held no Google ID token (${credential.type})"
        failed(NativeSignIn.Failure(NativeSignIn.Kind.CREDENTIAL, why))
    }

    override fun openBrowser(start: String, why: String) {
        val address = Uri.parse(start)
        val defaultProvider = CustomTabsClient.getPackageName(activity, null)
        val choice = SalaLogic.chooseAuthBrowser(customTabsProviders(defaultProvider)) {
            CustomTabsClient.isAuthTabSupported(activity, it)
        }
        val authTab = choice.authTab
        log(BrowserSignIn.Log.browserChoice(choice, defaultProvider))
        // An ephemeral tab shares no cookies with Chrome: Chrome's Access login does not pass
        // the sign-in silently, and nothing here ends it.
        val ephemeral = SalaLogic.ephemeralBrowsing(choice, defaultProvider) {
            CustomTabsClient.isEphemeralBrowsingSupported(activity, it)
        }
        log(BrowserSignIn.Log.opened(why, authTab, ephemeral))
        if (authTab) {
            // Chrome's Auth Tab: a tab over this app, and the redirect comes back to the
            // launcher with no "open in app" prompt
            val tab = AuthTabIntent.Builder().setEphemeralBrowsingEnabled(ephemeral).build()
            tab.intent.setPackage(choice.pkg)
            authTabCode = SalaLogic.nextAuthTabCode(authTabCode)
            // the browser checks the link against the host's assetlinks.json itself
            tab.launch(
                launchers.getValue(authTabCode),
                address,
                BrowserSignIn.REDIRECT_HOST,
                BrowserSignIn.REDIRECT_PATH,
            )
        } else {
            // the redirect returns through the VIEW intent filter (onNewIntent), so Android has to have verified it
            if (!linkHandled()) throw BrowserSignIn.LinkNotVerified()
            CustomTabsIntent.Builder().setEphemeralBrowsingEnabled(ephemeral).build()
                .launchUrl(activity, address)
        }
    }

    // Android 10 and 11 cannot be asked: there an unverified link stays in the browser, on the server's page that says so
    private fun linkHandled(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        val state = activity.getSystemService(DomainVerificationManager::class.java)
            ?.getDomainVerificationUserState(activity.packageName)
        return state != null &&
            BrowserSignIn.linkHandled(
                state.isLinkHandlingAllowed,
                state.hostToStateMap[BrowserSignIn.REDIRECT_HOST],
            )
    }

    /** The installed Custom Tabs providers, Chrome and Chrome Beta named too in case. */
    private fun customTabsProviders(defaultProvider: String?): List<String> {
        val service = Intent("android.support.customtabs.action.CustomTabsService")
        val listed = activity.packageManager.queryIntentServices(service, 0)
            .mapNotNull { it.serviceInfo?.packageName }
        val named = listOf("com.android.chrome", "com.chrome.beta")
        return (listOfNotNull(defaultProvider) + listed + named).distinct()
    }

    override fun forgetGoogleChoice(done: (String?) -> Unit) {
        CredentialManager.create(activity).clearCredentialStateAsync(
            ClearCredentialStateRequest(),
            CancellationSignal(),
            ContextCompat.getMainExecutor(activity),
            object : CredentialManagerCallback<Void?, ClearCredentialException> {
                override fun onResult(result: Void?) = done(null)
                override fun onError(e: ClearCredentialException) = done(e.type)
            },
        )
    }

    override fun endPush(cookie: String?) {
        // the endpoint is never logged
        val endpoint = SalaPush.subscription(activity)?.endpoint
        if (PushUnsubscribe.canSend(endpoint, cookie)) {
            worker.execute {
                val result = PushUnsubscribe.post(endpoint!!, cookie!!)
                activity.runOnUiThread { log("logout: push unsubscribe $result") }
            }
        }
        // the owner did not turn notifications off: the next sign-in turns them back on
        SalaPush.suspend(activity)
    }
}

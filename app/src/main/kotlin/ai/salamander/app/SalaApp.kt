package ai.salamander.app

import ai.salamander.app.call.CallHub
import ai.salamander.app.call.CallState
import ai.salamander.app.call.runStore
import ai.salamander.app.core.Logs
import ai.salamander.app.core.RunStore
import ai.salamander.app.core.Words
import ai.salamander.app.files.RecordUpload
import ai.salamander.app.screen.SalaLogic
import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.util.Log
import android.webkit.CookieManager
import java.io.File
import java.util.concurrent.Executors

/**
 * Uploads the records that the server does not have yet, when a call ends and whenever a screen of the app comes up (so at every app start, and
 * again after a sign-in). It lives in this package so that the call classes still open no connection: it watches them, and they do not know it.
 */
class SalaApp : Application() {
    private val worker = Executors.newSingleThreadExecutor()
    private var lastState = CallState.IDLE

    private val onCall: () -> Unit = {
        val state = CallHub.state
        val ended = state == CallState.IDLE && lastState != CallState.IDLE
        lastState = state
        if (ended) uploadRecords()
    }

    override fun onCreate() {
        super.onCreate()
        Words.source = applicationContext::getString
        CallHub.listen(onCall)
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) = uploadRecords()
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
    }

    private fun uploadRecords() {
        // On the main thread, which is also where a call starts: while none is on, every run listed here is finished.
        if (CallHub.state != CallState.IDLE) return
        val waiting = runStore(this).list().filterNot(RunStore::isSent)
        if (waiting.isEmpty()) return
        worker.execute {
            try {
                RecordUpload.pass(
                    waiting,
                    File(cacheDir, "upload"),
                    send = { RecordUpload.post(it, CookieManager.getInstance().getCookie(SalaLogic.HOME_URL)) },
                    log = { Log.i(TAG, it) },
                    sent = CallHub::recordSent,
                )
            } catch (e: Exception) {
                // the class name only: a message could quote a request header
                Log.w(TAG, "upload stopped: ${e.javaClass.simpleName}")
            }
        }
    }

    private companion object {
        const val TAG = Logs.UPLOAD
    }
}

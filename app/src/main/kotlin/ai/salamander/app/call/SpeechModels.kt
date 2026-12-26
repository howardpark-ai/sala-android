package ai.salamander.app.call

import ai.salamander.app.R
import ai.salamander.app.core.Codes
import ai.salamander.app.core.ModelState
import ai.salamander.app.core.Models
import ai.salamander.app.core.Words
import android.content.Context
import android.content.Intent
import android.os.Build
import android.speech.ModelDownloadListener
import android.speech.RecognitionSupport
import android.speech.RecognitionSupportCallback
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import androidx.annotation.RequiresApi

/** The on-device recognizer's speech models: which are there and how to ask for the others. Main thread only. */
object SpeechModels {
    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    fun intent(context: Context, language: String): Intent =
        Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, language)
            .putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)

    /**
     * Asks the on-device recognizer, or else the default one. [done] gets the state of each wanted language, the reason when the check
     * failed, and a line for the log.
     */
    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    fun check(context: Context, done: (states: Map<String, ModelState>, error: String?, line: String) -> Unit) {
        val onDevice = SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
        val which = if (onDevice) Words.of(R.string.word_ondevice) else Words.of(R.string.word_default)
        fun report(states: Map<String, ModelState>, error: String?) = done(
            states,
            error,
            Words.of(R.string.model_states, which, Models.logLine(states)) + if (error == null) "" else " ($error)",
        )
        if (!onDevice && !SpeechRecognizer.isRecognitionAvailable(context)) {
            report(Models.failed(), Words.of(R.string.no_recognition_service))
            return
        }
        try {
            val recognizer = create(context)
            recognizer.checkRecognitionSupport(
                intent(context, Models.WANTED.first()),
                context.mainExecutor,
                object : RecognitionSupportCallback {
                    override fun onSupportResult(support: RecognitionSupport) {
                        recognizer.destroy()
                        report(
                            Models.states(
                                support.installedOnDeviceLanguages,
                                support.pendingOnDeviceLanguages,
                                support.supportedOnDeviceLanguages,
                            ),
                            null,
                        )
                    }

                    override fun onError(error: Int) {
                        recognizer.destroy()
                        report(Models.failed(), Codes.recognizerError(error))
                    }
                },
            )
        } catch (e: Exception) {
            report(Models.failed(), "${e.javaClass.simpleName} ${e.message}")
        }
    }

    /**
     * Asks for the model of [language]; on Android 13 the system shows its own dialog, from 14 on the progress comes back to [status].
     * [status] gets a message for the screen, and whether the recognizer has answered, so that the next language can be asked for
     * (never on Android 13, which reports nothing). Every request and answer goes to the system log.
     * The returned recognizer must be destroyed by the caller when it goes away: destroying one at once can drop its request.
     */
    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    fun download(context: Context, language: String, status: (message: String, answered: Boolean) -> Unit): SpeechRecognizer? {
        fun log(text: String) {
            Log.i(CallService.TAG, "MODEL $language $text")
        }
        fun failed(reason: String) {
            log(Words.of(R.string.model_fetch_failed, reason))
            status(context.getString(R.string.model_failed, "$language $reason"), true)
        }
        return try {
            val recognizer = create(context)
            log(Words.of(R.string.model_fetch_requested))
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                recognizer.triggerModelDownload(
                    intent(context, language),
                    context.mainExecutor,
                    object : ModelDownloadListener {
                        override fun onProgress(completedPercent: Int) {
                            log(Words.of(R.string.model_fetching, completedPercent))
                            status(context.getString(R.string.model_progress, language, completedPercent), false)
                        }

                        override fun onSuccess() {
                            log(Words.of(R.string.model_fetch_done))
                            status(context.getString(R.string.model_done, language), true)
                        }

                        override fun onScheduled() {
                            log(Words.of(R.string.model_fetch_scheduled))
                            status(context.getString(R.string.model_requested), true)
                        }

                        override fun onError(error: Int) = failed(Codes.recognizerError(error))
                    },
                )
            } else {
                recognizer.triggerModelDownload(intent(context, language))
                status(context.getString(R.string.model_requested), false)
            }
            recognizer
        } catch (e: Exception) {
            failed("${e.javaClass.simpleName} ${e.message}")
            null
        }
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun create(context: Context): SpeechRecognizer =
        if (SpeechRecognizer.isOnDeviceRecognitionAvailable(context)) {
            SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
        } else {
            SpeechRecognizer.createSpeechRecognizer(context)
        }
}

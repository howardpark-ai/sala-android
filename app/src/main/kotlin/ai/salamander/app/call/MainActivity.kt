package ai.salamander.app.call

import ai.salamander.app.R
import ai.salamander.app.core.DownloadQueue
import ai.salamander.app.core.EventLog
import ai.salamander.app.core.Kind
import ai.salamander.app.core.ModelState
import ai.salamander.app.core.Models
import ai.salamander.app.core.RunStore
import ai.salamander.app.core.Summary
import ai.salamander.app.core.Words
import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.speech.SpeechRecognizer
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.Button
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import java.io.File
import kotlin.concurrent.thread

/** The one screen: the buttons and the live log, or the result of a run. */
class MainActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var root: LinearLayout
    private lateinit var controls: LinearLayout
    private lateinit var resultBar: LinearLayout
    private lateinit var sentState: TextView
    private lateinit var status: TextView
    private lateinit var start: Button
    private lateinit var end: Button
    private lateinit var delete: Button
    private lateinit var model: Button
    private lateinit var modelStates: TextView
    private lateinit var scroll: ScrollView
    private lateinit var live: TextView
    private lateinit var result: LinearLayout

    /** The run whose result is on the screen. */
    private var shown: String? = null

    /** The last answer about the speech models; empty until the first one. */
    private var models = emptyMap<String, ModelState>()
    private var modelError: String? = null
    private var downloadQueue: DownloadQueue? = null
    private val downloads = mutableListOf<SpeechRecognizer>()
    private var sharing = false
    private var visible = false

    private val refresh: () -> Unit = { render() }
    private val recheck = Runnable { checkModels() }
    private val clock = object : Runnable {
        override fun run() {
            renderStatus()
            main.postDelayed(this, 1_000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(build())
        savedInstanceState?.getString(SHOWN)?.let(::showResult)
        if (savedInstanceState == null) takeCallRequest(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        takeCallRequest(intent)
    }

    /** True from a call request of the sala screen until the next onResume, which then starts the call; the extra is removed so a recreate does not ask again. */
    private var callRequested = false

    private fun takeCallRequest(from: Intent) {
        if (!from.getBooleanExtra(EXTRA_CALL_REQUEST, false)) return
        from.removeExtra(EXTRA_CALL_REQUEST)
        callRequested = true
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(SHOWN, shown)
    }

    override fun onStart() {
        super.onStart()
        visible = true
        CallHub.listen(refresh)
        clock.run()
    }

    override fun onResume() {
        super.onResume()
        checkModels()
        if (callRequested) {
            callRequested = false
            if (CallHub.state == CallState.IDLE) askAndStart()
        }
    }

    override fun onStop() {
        visible = false
        CallHub.unlisten(refresh)
        main.removeCallbacks(clock)
        super.onStop()
    }

    override fun onDestroy() {
        main.removeCallbacks(recheck)
        downloadQueue?.stop()
        downloads.forEach { runCatching { it.destroy() } }
        downloads.clear()
        super.onDestroy()
    }

    @Deprecated("used while the manifest keeps the old back handling")
    override fun onBackPressed() {
        if (shown != null) closeResult() else {
            @Suppress("DEPRECATION")
            super.onBackPressed()
        }
    }

    // ---- the screen ----

    private fun build(): View {
        root = column()
        val side = dp(16)

        val title = row()
        title.addView(
            text(getString(R.string.app_name), 22f).apply { setTypeface(typeface, Typeface.BOLD) },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        title.addView(
            button("?") { help(it) }.apply {
                contentDescription = getString(R.string.help)
                minimumWidth = dp(48)
                minWidth = dp(48)
            },
            LinearLayout.LayoutParams(dp(56), ViewGroup.LayoutParams.WRAP_CONTENT),
        )
        root.addView(title)

        controls = column()
        status = text("", 18f).apply { setPadding(0, dp(8), 0, dp(8)) }
        controls.addView(status)
        modelStates = text("", 16f).apply {
            setPadding(0, 0, 0, dp(8))
            visibility = View.GONE
        }
        controls.addView(modelStates)
        start = button(getString(R.string.start)) { askAndStart() }
        end = button(getString(R.string.end)) { startService(CallService.endIntent(this, Words.of(R.string.by_screen_button))) }
        controls.addView(pair(start, end))
        controls.addView(pair(button(getString(R.string.result)) { pickResult() }, button(getString(R.string.share)) { share(null) }))
        delete = button(getString(R.string.delete)) { confirmDelete() }
        controls.addView(delete)
        model = button(getString(R.string.model)) { downloadModels() }.apply { visibility = View.GONE }
        controls.addView(model)
        root.addView(controls)

        resultBar = pair(button(getString(R.string.close)) { closeResult() }, button(getString(R.string.share)) { share(shown) })
        resultBar.visibility = View.GONE
        root.addView(resultBar)
        sentState = text("", 16f).apply {
            minHeight = dp(48)
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            setOnClickListener { explain(it, R.string.upload_help) }
        }
        root.addView(sentState)

        scroll = ScrollView(this)
        val body = column()
        live = mono("")
        result = column().apply { visibility = View.GONE }
        body.addView(live)
        body.addView(result)
        scroll.addView(body)
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        root.setOnApplyWindowInsetsListener { view, insets ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                view.setPadding(side + bars.left, bars.top + dp(8), side + bars.right, bars.bottom)
            } else {
                @Suppress("DEPRECATION")
                view.setPadding(side, insets.systemWindowInsetTop + dp(8), side, insets.systemWindowInsetBottom)
            }
            insets
        }
        return root
    }

    private fun render() {
        val state = CallHub.state
        start.isEnabled = state == CallState.IDLE
        end.isEnabled = state != CallState.IDLE && state != CallState.ENDING
        model.visibility = if (state == CallState.IDLE && Models.toRequest(models).isNotEmpty()) View.VISIBLE else View.GONE
        renderModels()
        renderStatus()
        if (shown == null) {
            // follow the newest line only while the reader is at the bottom
            val follow = !scroll.canScrollVertically(1)
            live.text = CallHub.text()
            if (follow) scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
        } else {
            renderSent()
        }
    }

    /** Whether the server has the record of the run on the screen. */
    private fun renderSent() {
        val run = shown?.let { runStore(this).get(it) } ?: return
        sentState.setText(if (RunStore.isSent(run)) R.string.upload_sent else R.string.upload_waiting)
    }

    private fun renderStatus() {
        val since = CallHub.activeSince
        val time = if (since == null) "" else "  " + Summary.duration(SystemClock.elapsedRealtime() - since)
        status.text = getString(CallHub.state.label) + time
    }

    private fun renderModels() {
        modelStates.visibility = if (models.isEmpty()) View.GONE else View.VISIBLE
        modelStates.text = Models.screenText(models)
        // explained only when asked for: a long press shows it
        modelStates.tooltipText = getString(R.string.model_states_help) + (modelError?.let { "\n$it" } ?: "")
    }

    private fun help(anchor: View) = explain(anchor, R.string.help_text)

    /** A tap tooltip under [anchor]; a tap on it or outside it closes it. */
    private fun explain(anchor: View, message: Int) {
        val body = text(getString(message), 15f).apply { setPadding(dp(16), dp(16), dp(16), dp(16)) }
        val box = ScrollView(this).apply {
            addView(body)
            val dialog = obtainStyledAttributes(intArrayOf(android.R.attr.colorBackgroundFloating))
            setBackgroundColor(dialog.getColor(0, 0))
            dialog.recycle()
        }
        PopupWindow(box, root.width - dp(32), ViewGroup.LayoutParams.WRAP_CONTENT, true).apply {
            elevation = dp(8).toFloat()
            isOutsideTouchable = true
            body.setOnClickListener { dismiss() }
            showAsDropDown(anchor, 0, 0, Gravity.END)
        }
    }

    // ---- the call ----

    private fun granted(permission: String) = checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    private fun askAndStart() {
        val wanted = buildList {
            add(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) add(Manifest.permission.POST_NOTIFICATIONS)
        }.filterNot(::granted)
        if (wanted.isEmpty()) startCall() else requestPermissions(wanted.toTypedArray(), REQUEST_START)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQUEST_START || permissions.isEmpty()) return
        if (granted(Manifest.permission.RECORD_AUDIO)) {
            // without the notification permission the call still runs; only its notification stays hidden
            startCall()
        } else {
            toast(getString(R.string.need_mic))
            if (!shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)) {
                // refused for good: only the settings page can change it
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
            }
        }
    }

    private fun startCall() {
        if (CallHub.state != CallState.IDLE) return
        // a microphone service may only be started while the app is on the screen
        main.post {
            try {
                closeResult()
                startForegroundService(CallService.startIntent(this))
            } catch (e: Exception) {
                toast(getString(R.string.start_failed))
            }
        }
    }

    // ---- results ----

    private fun pickResult() {
        val runs = runStore(this).list()
        when {
            runs.isEmpty() -> toast(getString(R.string.no_runs))
            runs.size == 1 -> showResult(runs[0].name)
            else -> AlertDialog.Builder(this)
                .setTitle(R.string.pick_run)
                .setItems(runs.map(::title).toTypedArray()) { _, i -> showResult(runs[i].name) }
                .show()
        }
    }

    /** 11-27 23:30  12:03 */
    private fun title(run: File): String {
        val n = run.name
        val length = Summary.of(EventLog.read(File(run, RunStore.LOG))).durationMs
        return "${n.substring(4, 6)}-${n.substring(6, 8)} ${n.substring(9, 11)}:${n.substring(11, 13)}   " +
            Summary.duration(length)
    }

    private fun showResult(id: String) {
        val run = runStore(this).get(id) ?: return
        val events = EventLog.read(File(run, RunStore.LOG))
        shown = id
        result.removeAllViews()
        result.addView(heading(getString(R.string.result)))
        result.addView(text(Summary.of(events).render(), 16f))
        result.addView(heading(getString(R.string.heard)))
        val heard = events.filter { it.kind == Kind.HEARD }
        result.addView(text(if (heard.isEmpty()) "-" else heard.joinToString("\n") { it.display() }, 13f))
        result.addView(heading(getString(R.string.log)))
        // in pieces: one very long text view is slow to lay out
        events.chunked(200).forEach { piece -> result.addView(mono(piece.joinToString("\n") { it.display() })) }
        controls.visibility = View.GONE
        live.visibility = View.GONE
        resultBar.visibility = View.VISIBLE
        sentState.visibility = View.VISIBLE
        renderSent()
        result.visibility = View.VISIBLE
        scroll.post { scroll.scrollTo(0, 0) }
    }

    private fun closeResult() {
        if (shown == null) return
        shown = null
        result.removeAllViews()
        result.visibility = View.GONE
        resultBar.visibility = View.GONE
        sentState.visibility = View.GONE
        controls.visibility = View.VISIBLE
        live.visibility = View.VISIBLE
        render()
    }

    /** Zips the run (the newest when none is named) and hands only that zip to the app the user picks. */
    private fun share(id: String?) {
        if (sharing) return
        val store = runStore(this)
        val run = (if (id == null) store.list().firstOrNull() else store.get(id))
            ?: return toast(getString(R.string.no_runs))
        sharing = true
        val folder = File(cacheDir, SHARE)
        thread(name = "share") {
            val zip = File(folder, "call-test-${run.name}.zip")
            val made = runCatching {
                folder.deleteRecursively() // the zip of an earlier share
                RunStore.zip(run, zip)
            }
            main.post {
                sharing = false
                if (isDestroyed || !visible) return@post
                if (made.isFailure) return@post toast(getString(R.string.share_failed))
                val uri = FileProvider.getUriForFile(this, "$packageName.files", zip)
                val send = Intent(Intent.ACTION_SEND)
                    .setType("application/zip")
                    .putExtra(Intent.EXTRA_STREAM, uri)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                send.clipData = ClipData.newRawUri(zip.name, uri)
                startActivity(Intent.createChooser(send, getString(R.string.share)))
            }
        }
    }

    private fun confirmDelete() {
        AlertDialog.Builder(this)
            .setTitle(R.string.delete_title)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.delete_yes) { _, _ ->
                runStore(this).deleteAll(keep = CallHub.runId)
                File(cacheDir, SHARE).deleteRecursively()
                toast(getString(R.string.deleted))
            }
            .show()
    }

    // ---- speech models ----

    private fun checkModels() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || !granted(Manifest.permission.RECORD_AUDIO)) return
        if (CallHub.state != CallState.IDLE) return
        SpeechModels.check(this) { states, error, line ->
            // a check during a call writes the same line into the run's log
            Log.i(CallService.TAG, "${Kind.RECOGNIZER.name} $line")
            if (isDestroyed) return@check
            models = states
            modelError = error
            render()
        }
    }

    @SuppressLint("NewApi") // the button shows only on Android 13 and newer
    private fun downloadModels() {
        // the recognizers of an earlier tap are kept: destroying one can drop its request
        downloadQueue?.stop()
        val wanted = Models.toRequest(models)
        Log.i(CallService.TAG, Words.of(R.string.model_button_log, wanted.joinToString()))
        val queue = DownloadQueue(wanted, ::downloadModel)
        downloadQueue = queue
        queue.start()
    }

    @SuppressLint("NewApi")
    private fun downloadModel(language: String) {
        val queue = downloadQueue
        val recognizer = SpeechModels.download(this, language) { message, answered ->
            if (!isDestroyed) {
                toast(message)
                recheckSoon()
                // posted: the next request starts after this answer has returned to the recognizer
                if (answered) main.post { queue?.answered(language) }
            }
        }
        recognizer?.let(downloads::add)
        recheckSoon()
    }

    /** Looks again at what is installed once the requests and progress reports pause. */
    private fun recheckSoon() {
        main.removeCallbacks(recheck)
        main.postDelayed(recheck, 3_000)
    }

    // ---- small view helpers ----

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

    private fun row() = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    private fun pair(first: Button, second: Button) = row().apply {
        addView(first, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(second, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    }

    private fun button(label: String, click: (View) -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        textSize = 16f
        minHeight = dp(56)
        setOnClickListener(click)
    }

    private fun text(value: String, size: Float) = TextView(this).apply {
        text = value
        textSize = size
        setTextIsSelectable(false)
    }

    private fun heading(value: String) = text(value, 18f).apply {
        setTypeface(typeface, Typeface.BOLD)
        setPadding(0, dp(12), 0, dp(4))
    }

    private fun mono(value: String) = text(value, 11f).apply { typeface = Typeface.MONOSPACE }

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

    companion object {
        /** Set by the sala screen when the page asked for a call: the call screen opens and starts the call (asking for the microphone first). */
        const val EXTRA_CALL_REQUEST = "hp.ops.calltest.CALL_REQUEST"

        private const val REQUEST_START = 1
        private const val SHOWN = "shown"
        private const val SHARE = "share"
    }
}

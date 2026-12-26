package ai.salamander.app.call

import ai.salamander.app.R
import ai.salamander.app.core.Event
import ai.salamander.app.core.RunStore
import android.content.Context
import android.os.Handler
import android.os.Looper
import java.io.File
import java.util.concurrent.CopyOnWriteArraySet

enum class CallState(val label: Int) {
    IDLE(R.string.state_idle),
    CONNECTING(R.string.state_connecting),
    ACTIVE(R.string.state_active),
    HELD(R.string.state_held),
    ENDING(R.string.state_ending),
}

fun runStore(context: Context) = RunStore(File(context.filesDir, "runs"))

/** What the screen needs to know about the running call: held in memory, in the one process the service and the activity share. */
object CallHub {
    private const val KEPT_LINES = 200
    private val main = Handler(Looper.getMainLooper())
    private val lines = ArrayDeque<String>()
    private val listeners = CopyOnWriteArraySet<() -> Unit>()

    @Volatile
    var state = CallState.IDLE
        private set

    /** The folder name of the run in progress. */
    @Volatile
    var runId: String? = null
        private set

    /** When the call connected, on the elapsed-realtime clock. */
    @Volatile
    var activeSince: Long? = null

    fun update(state: CallState, runId: String?) {
        this.state = state
        this.runId = runId
        if (runId == null) activeSince = null
        changed()
    }

    fun newRun(runId: String) {
        synchronized(lines) { lines.clear() }
        activeSince = null
        update(CallState.CONNECTING, runId)
    }

    fun add(event: Event) {
        synchronized(lines) {
            lines.addLast(event.display())
            while (lines.size > KEPT_LINES) lines.removeFirst()
        }
        changed()
    }

    fun text(): String = synchronized(lines) { lines.joinToString("\n") }

    /** A finished run's record reached the server: a result on the screen says so. From any thread. */
    fun recordSent() = changed()

    fun listen(listener: () -> Unit) {
        listeners.add(listener)
        listener()
    }

    fun unlisten(listener: () -> Unit) {
        listeners.remove(listener)
    }

    private val notifyAll = Runnable { listeners.forEach { it() } }

    private fun changed() {
        if (listeners.isEmpty()) return
        main.removeCallbacks(notifyAll)
        main.post(notifyAll)
    }
}

package ai.salamander.app.screen

import ai.salamander.app.core.Logs
import ai.salamander.app.push.PushSubscriptionKeys

/** What the page's requests need from the phone. */
interface BridgeHost {
    val destroyed: Boolean
    val permissionGranted: Boolean
    fun askPermission()
    fun startCall()
    fun pushOn(): Boolean
    fun subscription(): PushSubscriptionKeys?
    fun notificationsAllowed(): Boolean
    fun register(key: String, done: (Boolean) -> Unit)
    fun turnOff()
}

/** Acts on the page's `window.salaApp` messages (the messages and rules are in SalaBridge). */
class PageBridgeController(private val host: BridgeHost, private val log: (String) -> Unit) {
    private var awaitingPermission: (() -> Unit)? = null // runs when Android's question is answered

    fun onMessage(data: String?, origin: String, isMainFrame: Boolean, answer: (String) -> Unit) {
        if (!SalaBridge.senderAllowed(origin, isMainFrame)) {
            log("bridge: ignored a message from ${Logs.redact(origin)} (main frame: $isMainFrame)")
            return
        }
        fun tell(id: Int, error: SalaBridge.PushError? = null) {
            if (!host.destroyed) {
                answer(SalaBridge.pushReply(id, host.pushOn(), host.subscription(), error))
            }
        }
        when (val request = SalaBridge.parse(data)) {
            SalaBridge.Request.Call -> {
                log("bridge: the page asked for a call")
                host.startCall()
            }

            is SalaBridge.Request.PushStatus -> tell(request.id)

            is SalaBridge.Request.PushOn -> {
                log("bridge: the page asked for notifications")
                withPermission {
                    if (!host.notificationsAllowed()) {
                        log("push: Android blocks this app's notifications")
                        tell(request.id, SalaBridge.PushError.BLOCKED)
                    } else {
                        host.register(request.key) { ok ->
                            if (!host.destroyed) {
                                log(if (ok) "push: registered" else "push: could not register")
                            }
                            tell(request.id, if (ok) null else SalaBridge.PushError.FAILED)
                        }
                    }
                }
            }

            is SalaBridge.Request.PushOff -> {
                host.turnOff()
                log("push: turned off")
                tell(request.id)
            }

            // its text is not logged: only the known messages are trusted
            null -> log("bridge: ignored a message (${data?.length ?: 0} characters)")
        }
    }

    /** Runs [then] at once when notifications are permitted; otherwise asks first. */
    private fun withPermission(then: () -> Unit) {
        if (host.permissionGranted) return then()
        awaitingPermission = then
        host.askPermission()
    }

    fun permissionAnswered() {
        val then = awaitingPermission ?: return
        awaitingPermission = null
        then() // it looks again at whether notifications are allowed
    }
}

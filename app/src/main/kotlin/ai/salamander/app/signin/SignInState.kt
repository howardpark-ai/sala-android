package ai.salamander.app.signin

/**
 * What the screen is doing about a sign-in right now. Signed out and an open browser sign-in are not
 * here: they are read from their stores, because they outlive the process.
 */
sealed interface SignInState {
    data object Idle : SignInState

    /** The native calls or the pickup run; [switching] when "switch account" still waits. */
    data class Running(val switching: Boolean = false) : SignInState

    /** "switch account" waits for the cookies and Google's choice to be cleared. */
    data object Switching : SignInState

    enum class Event { STARTED, ENDED, SWITCH_ASKED, SWITCH_DONE }

    fun next(event: Event): SignInState = when (event) {
        Event.STARTED -> when (this) {
            Idle -> Running()
            Switching -> Running(switching = true)
            is Running -> this
        }

        Event.ENDED -> if (this is Running) if (switching) Switching else Idle else this

        Event.SWITCH_ASKED -> if (this == Idle) Switching else this

        Event.SWITCH_DONE -> when (this) {
            Switching -> Idle
            is Running -> Running()
            Idle -> this
        }
    }
}

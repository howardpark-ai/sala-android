package ai.salamander.app.signin

import ai.salamander.app.signin.SignInState.Event
import ai.salamander.app.signin.SignInState.Idle
import ai.salamander.app.signin.SignInState.Running
import ai.salamander.app.signin.SignInState.Switching
import org.junit.Assert.assertEquals
import org.junit.Test

class SignInStateTest {
    private fun after(vararg events: Event) =
        events.fold(Idle as SignInState) { state, event -> state.next(event) }

    @Test
    fun aSignInRunsAndEnds() {
        assertEquals(Running(), after(Event.STARTED))
        assertEquals(Idle, after(Event.STARTED, Event.ENDED))
        assertEquals(Idle, after(Event.ENDED))
    }

    @Test
    fun switchAccountWaitsAndThenIsFree() {
        assertEquals(Switching, after(Event.SWITCH_ASKED))
        assertEquals(Idle, after(Event.SWITCH_ASKED, Event.SWITCH_DONE))
        assertEquals(Running(), after(Event.STARTED, Event.SWITCH_ASKED))
    }

    @Test
    fun aPickupThatRunsWhileASwitchWaitsLeavesTheSwitchWaiting() {
        assertEquals(Running(switching = true), after(Event.SWITCH_ASKED, Event.STARTED))
        assertEquals(Switching, after(Event.SWITCH_ASKED, Event.STARTED, Event.ENDED))
        assertEquals(Running(), after(Event.SWITCH_ASKED, Event.STARTED, Event.SWITCH_DONE))
    }
}

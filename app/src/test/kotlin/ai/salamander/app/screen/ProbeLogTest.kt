package ai.salamander.app.screen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProbeLogTest {
    private val recorded = ArrayList<String>()
    private var shown = ""
    private val probe = ProbeLog({ recorded.add(it) }, { shown = it })

    @Test
    fun thePanelShowsTheLastLinesAndTheReportAllOfThem() {
        for (i in 1..10) probe.event("line $i")
        assertEquals(10, recorded.size)
        assertEquals(10, probe.size)
        assertTrue("line 2\n" !in shown && "line 10" in shown)
        assertTrue("line 1\n" in probe.report(true))
    }

    @Test
    fun aSignInPageIsMarkedAndTheQueryNeverShows() {
        probe.address = "https://accounts.google.com/x?token=abc"
        probe.checkSignIn()
        probe.signInStatus = "signing in"
        assertTrue("sign-in or blocked page: YES" in shown)
        assertTrue("native sign-in: signing in" in shown)
        assertTrue("token=abc" !in shown)
    }
}

package ai.salamander.app.signin

import ai.salamander.app.screen.Rig
import org.junit.Assert.assertEquals
import org.junit.Test

class ForgettingDeviceTest {
    @Test
    fun clearingTheSessionForgetsFirst() {
        val order = ArrayList<String>()
        val device = ForgettingDevice(Rig().device) { order.add("forgot") }
        device.clearCookies { order.add("cleared") }
        assertEquals(listOf("forgot", "cleared"), order)
    }
}

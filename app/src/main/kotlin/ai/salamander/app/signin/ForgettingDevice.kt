package ai.salamander.app.signin

/**
 * [device], with [forget] run whenever the app's session is cleared: at the page's log out and at
 * a change of account, the two places that clear the cookies.
 */
class ForgettingDevice(private val device: SignInDevice, private val forget: () -> Unit) :
    SignInDevice by device {
    override fun clearCookies(then: () -> Unit) {
        forget()
        device.clearCookies(then)
    }
}

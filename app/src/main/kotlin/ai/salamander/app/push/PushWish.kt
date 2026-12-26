package ai.salamander.app.push

/**
 * Whether the owner wants notifications on, kept apart from the subscription. A sign-out drops the subscription (the server stops sending to a
 * signed-out phone) but not the wish, so the page's resume at the next sign-in sees "on" and registers a new subscription. Only the owner's own
 * "off" ends the wish. No Context here: [SalaPush] stores the flag and asks these functions what it becomes.
 */
object PushWish {
    /** A registration succeeded: the owner has notifications on. */
    fun afterRegistered(): Boolean = true

    /** The owner turned notifications off by hand. */
    fun afterOff(): Boolean = false

    /** A sign-out keeps the wish. A subscription from before the flag existed counts as the wish, so an update does not lose it. */
    fun afterSignOut(wanted: Boolean, hasSubscription: Boolean): Boolean = wanted || hasSubscription

    /** What the page's status answer says: on when a subscription exists or the wish is kept, and Android lets the app show notifications. */
    fun isOn(hasSubscription: Boolean, wanted: Boolean, androidAllows: Boolean): Boolean = (hasSubscription || wanted) && androidAllows
}

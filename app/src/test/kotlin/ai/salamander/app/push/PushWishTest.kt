package ai.salamander.app.push

import ai.salamander.app.core.WithWords
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PushWishTest : WithWords() {
    @Test
    fun aRegistrationSetsTheWish() {
        assertTrue(PushWish.afterRegistered())
    }

    @Test
    fun aSignOutKeepsTheWishAndAnAbsentOneStaysAbsent() {
        assertTrue(PushWish.afterSignOut(wanted = true, hasSubscription = false))
        assertTrue(PushWish.afterSignOut(wanted = true, hasSubscription = true))
        assertFalse(PushWish.afterSignOut(wanted = false, hasSubscription = false))
    }

    @Test
    fun aSubscriptionFromBeforeTheFlagExistedBecomesTheWishAtSignOut() {
        assertTrue(PushWish.afterSignOut(wanted = false, hasSubscription = true))
    }

    @Test
    fun theOwnersOffClearsTheWish() {
        assertFalse(PushWish.afterOff())
    }

    @Test
    fun theWishAloneMakesNotificationsOnAfterASignOut() {
        assertTrue(PushWish.isOn(hasSubscription = false, wanted = true, androidAllows = true))
        assertTrue(PushWish.isOn(hasSubscription = true, wanted = false, androidAllows = true))
    }

    @Test
    fun withNeitherNotificationsAreOff() {
        assertFalse(PushWish.isOn(hasSubscription = false, wanted = false, androidAllows = true))
    }

    @Test
    fun androidBlockingNotificationsMeansOff() {
        assertFalse(PushWish.isOn(hasSubscription = true, wanted = true, androidAllows = false))
        assertFalse(PushWish.isOn(hasSubscription = false, wanted = true, androidAllows = false))
    }

    @Test
    fun signOutThenSignInRoundTrip() {
        var wanted = PushWish.afterRegistered()
        wanted = PushWish.afterSignOut(wanted, hasSubscription = true) // the subscription is forgotten after this
        assertTrue(PushWish.isOn(hasSubscription = false, wanted = wanted, androidAllows = true))
        wanted = PushWish.afterOff()
        wanted = PushWish.afterSignOut(wanted, hasSubscription = false)
        assertFalse(PushWish.isOn(hasSubscription = false, wanted = wanted, androidAllows = true))
    }
}

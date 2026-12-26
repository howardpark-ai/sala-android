package ai.salamander.app.core

import ai.salamander.app.R
import ai.salamander.app.core.RecognizerPolicy.Next
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ResumePolicyTest : WithWords() {
    private val normal = Codes.MODE_NORMAL
    private val ringing = Codes.MODE_RINGTONE
    private val inCall = Codes.MODE_IN_CALL
    private val voip = Codes.MODE_IN_COMMUNICATION

    @Test
    fun asksForTheCallAfterAPhoneCallIsOverAndSettled() {
        val policy = ResumePolicy(settleMs = 3_000)
        policy.onHold(ringing)
        assertFalse(policy.shouldResume(inCall, 1_000))
        assertFalse(policy.shouldResume(normal, 10_000))
        assertFalse(policy.shouldResume(normal, 12_999))
        assertTrue(policy.shouldResume(normal, 13_000))
    }

    @Test
    fun seesAPhoneCallThatStartsAfterTheHold() {
        val policy = ResumePolicy(settleMs = 0)
        policy.onHold(voip)
        assertFalse(policy.shouldResume(inCall, 1_000))
        assertTrue(policy.shouldResume(voip, 2_000))
    }

    @Test
    fun leavesAHoldWithoutAPhoneCallAlone() {
        val policy = ResumePolicy(settleMs = 0)
        policy.onHold(voip) // the car's hold button, or another internet call
        assertFalse(policy.shouldResume(voip, 1_000))
        assertFalse(policy.shouldResume(normal, 100_000))
    }

    @Test
    fun doesNothingWhenNotHeldOrAfterTheSystemResumed() {
        val policy = ResumePolicy(settleMs = 0)
        assertFalse(policy.shouldResume(normal, 0))
        policy.onHold(inCall)
        policy.onResumed()
        assertFalse(policy.shouldResume(normal, 10_000))
    }

    @Test
    fun waitsAgainWhenTheOtherCallComesBackAndStopsAfterThreeTries() {
        val policy = ResumePolicy(settleMs = 3_000, retryMs = 5_000, maxAttempts = 3)
        policy.onHold(inCall)
        assertFalse(policy.shouldResume(normal, 0))
        assertFalse(policy.shouldResume(4, 2_000)) // call screening: still being handled
        assertFalse(policy.shouldResume(normal, 4_000))
        assertTrue(policy.shouldResume(normal, 7_000))
        assertFalse(policy.shouldResume(normal, 11_999))
        assertTrue(policy.shouldResume(normal, 12_000))
        assertTrue(policy.shouldResume(normal, 17_000))
        assertFalse(policy.shouldResume(normal, 60_000))
    }
}

class RecognizerPolicyTest : WithWords() {
    @Test
    fun silenceJustStartsOver() {
        val policy = RecognizerPolicy()
        repeat(20) { assertEquals(Next.Restart(250), policy.onError(RecognizerPolicy.NO_MATCH, true, 8_000)) }
    }

    @Test
    fun silenceThatComesBackAtOnceSlowsDownButStaysOnDevice() {
        val policy = RecognizerPolicy()
        val delays = (1..10).map { policy.onError(RecognizerPolicy.SPEECH_TIMEOUT, true, 100) }
        assertTrue(delays.all { it is Next.Restart })
        assertEquals(listOf(500L, 1_000, 2_000, 4_000), delays.take(4).map { it.delayMs })
        assertEquals(30_000, delays.last().delayMs)
    }

    @Test
    fun leavesTheOnDeviceRecognizerWithoutTheLanguageAtOnce() {
        val policy = RecognizerPolicy()
        assertTrue(policy.onError(RecognizerPolicy.LANGUAGE_UNAVAILABLE, true, 100) is Next.Fallback)
        assertEquals(Next.Restart(10_000), policy.onError(RecognizerPolicy.LANGUAGE_UNAVAILABLE, false, 100))
    }

    @Test
    fun leavesTheOnDeviceRecognizerAfterThreeFailures() {
        val policy = RecognizerPolicy()
        assertTrue(policy.onError(5, true, 100) is Next.Restart)
        assertTrue(policy.onError(5, true, 100) is Next.Restart)
        assertTrue(policy.onError(5, true, 100) is Next.Fallback)
    }

    @Test
    fun textInBetweenForgetsTheFailures() {
        val policy = RecognizerPolicy()
        policy.onError(5, true, 100)
        policy.onError(5, true, 100)
        policy.onSuccess()
        assertEquals(Next.Restart(500), policy.onError(5, true, 100))
    }

    @Test
    fun theDefaultRecognizerIsRetriedForeverWithACeiling() {
        val policy = RecognizerPolicy()
        val last = (1..100).map { policy.onError(2, false, 100) }.last()
        assertEquals(Next.Restart(30_000), last)
        assertEquals(10_000, RecognizerPolicy().onError(RecognizerPolicy.TOO_MANY_REQUESTS, false, 100).delayMs)
    }
}

class ModelsTest : WithWords() {
    private val ko = "ko-KR"
    private val en = "en-US"

    @Test
    fun tellsTheStateOfEachWantedLanguage() {
        assertEquals(
            mapOf(ko to ModelState.INSTALLED, en to ModelState.DOWNLOADABLE),
            Models.states(listOf("ko_kr"), emptyList(), listOf(ko, en)),
        )
        assertEquals(
            mapOf(ko to ModelState.NOT_OFFERED, en to ModelState.DOWNLOADING),
            Models.states(listOf("en-GB"), listOf("en-us"), listOf(en, "fr-FR")),
        )
    }

    @Test
    fun asksOnlyForWhatCanBeFetchedAndStartsWithWhatIsNotBeingFetched() {
        assertEquals(listOf(ko, en), Models.toRequest(Models.states(emptyList(), emptyList(), listOf(ko, en))))
        assertEquals(listOf(en, ko), Models.toRequest(Models.states(emptyList(), listOf(ko), listOf(en))))
        assertEquals(listOf(en), Models.toRequest(Models.states(listOf(ko), emptyList(), listOf(ko, en))))
        assertEquals(emptyList<String>(), Models.toRequest(Models.states(listOf(ko, en), emptyList(), listOf(ko))))
        assertEquals(emptyList<String>(), Models.toRequest(Models.failed()))
    }

    @Test
    fun writesTheStatesForTheScreenAndTheLog() {
        val states = Models.states(listOf(ko), emptyList(), listOf(en))
        assertEquals("${Words.of(R.string.language_korean)}: ${Words.of(R.string.model_installed)}\n${Words.of(R.string.language_english)}: ${Words.of(R.string.model_downloadable)}", Models.screenText(states))
        assertEquals("ko-KR ${Words.of(R.string.model_installed)}, en-US ${Words.of(R.string.model_downloadable)}", Models.logLine(states))
        assertEquals("ko-KR ${Words.of(R.string.model_check_failed)}, en-US ${Words.of(R.string.model_check_failed)}", Models.logLine(Models.failed()))
    }
}

class DownloadQueueTest : WithWords() {
    private val asked = mutableListOf<String>()

    @Test
    fun asksForOneAtATime() {
        val queue = DownloadQueue(listOf("ko-KR", "en-US"), asked::add)
        queue.start()
        queue.start()
        assertEquals(listOf("ko-KR"), asked)
        queue.answered("en-US")
        assertEquals(listOf("ko-KR"), asked)
        queue.answered("ko-KR")
        queue.answered("ko-KR") // scheduled first, finished later
        assertEquals(listOf("ko-KR", "en-US"), asked)
        queue.answered("en-US")
        assertEquals(listOf("ko-KR", "en-US"), asked)
    }

    @Test
    fun takesAnAnswerThatComesAtOnce() {
        lateinit var queue: DownloadQueue
        queue = DownloadQueue(listOf("ko-KR", "en-US")) {
            asked.add(it)
            queue.answered(it)
        }
        queue.start()
        assertEquals(listOf("ko-KR", "en-US"), asked)
    }

    @Test
    fun asksForNothingMoreOnceStopped() {
        val queue = DownloadQueue(listOf("ko-KR", "en-US"), asked::add)
        queue.start()
        queue.stop()
        queue.answered("ko-KR")
        assertEquals(listOf("ko-KR"), asked)
    }
}

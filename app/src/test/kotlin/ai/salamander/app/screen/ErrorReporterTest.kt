package ai.salamander.app.screen

import org.junit.Assert.assertEquals
import org.junit.Test

class ErrorReporterTest {
    private val background = ArrayList<() -> Unit>() // never run: a report would go to sala
    private val reporter = ErrorReporter(
        store = { error("not sent") },
        cookie = { "c" },
        background = { background.add(it) },
        appVersion = { "1" },
        sdk = 36,
        now = { 0 },
    )

    @Test
    fun oneReportAStartAndTheRetryOpensAnother() {
        reporter.report(AppErrorReport.LOAD_ERROR, -2, SalaLogic.START_URL)
        reporter.report(AppErrorReport.HTTP_ERROR, 500, SalaLogic.START_URL)
        assertEquals(1, background.size)
        reporter.retry()
        reporter.report(AppErrorReport.HTTP_ERROR, 500, SalaLogic.START_URL)
        assertEquals(2, background.size)
    }

    @Test
    fun aKeptReportWaitsForASession() {
        reporter.sendPending(hasSession = false)
        assertEquals(0, background.size)
        reporter.sendPending(hasSession = true)
        assertEquals(1, background.size)
    }
}

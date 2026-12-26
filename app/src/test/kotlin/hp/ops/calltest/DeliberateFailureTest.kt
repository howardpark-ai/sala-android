package hp.ops.calltest

import org.junit.Assert.fail
import org.junit.Test

class DeliberateFailureTest {
    @Test
    fun failsOnPurpose() {
        fail("fails on purpose, to show that CI stops on a failing unit test")
    }
}

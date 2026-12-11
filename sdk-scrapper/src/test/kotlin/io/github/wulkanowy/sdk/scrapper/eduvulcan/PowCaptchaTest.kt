package io.github.wulkanowy.sdk.scrapper.eduvulcan

import io.github.wulkanowy.sdk.scrapper.exception.CaptchaSolveException
import org.junit.Assert.assertEquals
import org.junit.Test

class PowCaptchaTest {

    @Test
    fun solve_vector1() = assertEquals("8;58;1", PowCaptcha.solve(PowChallenge("test-challenge", 268435456, 3)))

    @Test(timeout = 2000)
    fun solve_vector2() = assertEquals(
        "78943;15825;70186;3331;23778;27945;60743;9911;24161;88387;54895;65879;39708;10697;133355",
        PowCaptcha.solve(PowChallenge("ebfaa169-9ed1-4116-ab83-9dde475ef182", 100000, 15)),
    )

    @Test
    fun solve_zeroRounds() = assertEquals("", PowCaptcha.solve(PowChallenge("x", 100000, 0)))

    @Test(expected = CaptchaSolveException::class)
    fun solve_impossible() {
        PowCaptcha.solve(PowChallenge("x", 0, 1), maxNonce = 1000)
    }
}

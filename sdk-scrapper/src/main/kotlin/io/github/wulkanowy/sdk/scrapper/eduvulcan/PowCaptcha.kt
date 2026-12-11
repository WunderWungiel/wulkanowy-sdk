package io.github.wulkanowy.sdk.scrapper.eduvulcan

import io.github.wulkanowy.sdk.scrapper.exception.CaptchaSolveException
import java.security.MessageDigest

internal object PowCaptcha {

    /**
     * Each round appends the smallest nonce e >= 1 such that the big-endian uint32 of the first four bytes of
     * SHA-256(latin1(challenge + previous nonces + e)) is below difficulty. Found nonces extend the prefix of later rounds.
     */
    fun solve(c: PowChallenge, maxNonce: Long = 1_000_000_000L): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val prefix = StringBuilder(c.challenge)
        val nonces = ArrayList<Long>(c.rounds)
        repeat(c.rounds) { round ->
            val base = prefix.toString()
            var e = 1L
            while (true) {
                if (e > maxNonce) throw CaptchaSolveException("Captcha nonce limit exceeded in round ${round + 1}")
                val d = digest.digest((base + e).toByteArray(Charsets.ISO_8859_1))
                val head = ((d[0].toLong() and 0xff) shl 24) or
                    ((d[1].toLong() and 0xff) shl 16) or
                    ((d[2].toLong() and 0xff) shl 8) or
                    (d[3].toLong() and 0xff)
                if (head < c.difficulty) break
                e++
            }
            nonces.add(e)
            prefix.append(e)
        }
        return nonces.joinToString(";")
    }
}

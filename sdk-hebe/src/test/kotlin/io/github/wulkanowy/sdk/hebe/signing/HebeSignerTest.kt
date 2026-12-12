package io.github.wulkanowy.sdk.hebe.signing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.PublicKey
import java.security.Signature
import java.security.interfaces.RSAPrivateCrtKey
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.RSAPublicKeySpec
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.util.Base64

class HebeSignerTest {

    private companion object {
        const val KEY_ID = "0123456789abcdef0123456789abcdef"
        const val URL = "https://lekcjaplus.vulcan.net.pl/warszawa/api/mobile/register/hebe?mode=2"
        val FIXED_NOW: ZonedDateTime = ZonedDateTime.of(2026, 12, 10, 12, 0, 0, 0, ZoneOffset.UTC)

        val TEST_PEM: String = HebeSignerTest::class.java
            .getResource("/hebe/test-key.pem")!!
            .readText()

        val TEST_PUBLIC: PublicKey = run {
            val der = Base64.getMimeDecoder().decode(
                TEST_PEM.lines().filterNot { it.startsWith("-----") }.joinToString(""),
            )
            val factory = KeyFactory.getInstance("RSA")
            val private = factory.generatePrivate(PKCS8EncodedKeySpec(der)) as RSAPrivateCrtKey
            factory.generatePublic(RSAPublicKeySpec(private.modulus, private.publicExponent))
        }

        val TEST_PUBLIC_DER: ByteArray = TEST_PUBLIC.encoded
    }

    @Test
    fun canonicalUrl_stripsTenantAndQuery() = assertEquals(
        "api%2fmobile%2fregister%2fhebe",
        HebeSigner.canonicalUrl("https://lekcjaplus.vulcan.net.pl/warszawa/api/mobile/register/hebe?mode=2"),
    )

    @Test
    fun canonicalUrl_lowercasesEncodedPath() = assertEquals(
        "api%2fmobile%2fgrade%2fbypupil",
        HebeSigner.canonicalUrl("https://uczen.eduvulcan.pl/warszawa/123456/api/mobile/grade/byPupil?pupilId=1"),
    )

    @Test
    fun digest_isBase64Sha256() = assertEquals(
        "47DEQpj8HBSa+/TImW+5JCeuQeRkm5NMpJWZG3hSuFU=",
        HebeSigner.digest(""),
    )

    @Test
    fun headers_withoutBody_signCanonicalAndDate() {
        val h = HebeSigner.signatureHeaders(KEY_ID, TEST_PEM, URL, null, FIXED_NOW)

        assertEquals("Thu, 10 Dec 2026 12:00:00 GMT", h["vDate"])
        assertEquals("api%2fmobile%2fregister%2fhebe", h["vCanonicalUrl"])
        assertFalse(h.containsKey("Digest"))
        assertTrue(
            h.getValue("Signature").startsWith(
                "keyId=\"$KEY_ID\",headers=\"vCanonicalUrl vDate\",algorithm=\"sha256withrsa\",signature=Base64(SHA256withRSA(",
            ),
        )
        assertTrue(verifyRsaSha256(TEST_PUBLIC, h.getValue("vCanonicalUrl") + h.getValue("vDate"), extractSig(h)))
    }

    @Test
    fun headers_withBody_includeDigestBetween() {
        val h = HebeSigner.signatureHeaders(KEY_ID, TEST_PEM, URL, "{}", FIXED_NOW)

        assertTrue(h.getValue("Signature").contains("headers=\"vCanonicalUrl Digest vDate\""))
        assertEquals("SHA-256=" + HebeSigner.digest("{}"), h["Digest"])
        val signed = h.getValue("vCanonicalUrl") + HebeSigner.digest("{}") + h.getValue("vDate")
        assertTrue(verifyRsaSha256(TEST_PUBLIC, signed, extractSig(h)))
    }

    @Test
    fun headers_dateIsConvertedToGmt() {
        val warsaw = FIXED_NOW.withZoneSameInstant(java.time.ZoneId.of("Europe/Warsaw"))
        val h = HebeSigner.signatureHeaders(KEY_ID, TEST_PEM, URL, null, warsaw)

        assertEquals("Thu, 10 Dec 2026 12:00:00 GMT", h["vDate"])
    }

    @Test
    fun thumbprint_isMd5OfPemWith64ColumnLines() = assertEquals(
        md5Hex(pemOf(TEST_PUBLIC_DER)),
        HebeSigner.thumbprint(TEST_PUBLIC_DER),
    )

    private fun verifyRsaSha256(key: PublicKey, input: String, signature: ByteArray): Boolean =
        Signature.getInstance("SHA256withRSA").run {
            initVerify(key)
            update(input.toByteArray(Charsets.UTF_8))
            verify(signature)
        }

    private fun extractSig(headers: Map<String, String>): ByteArray {
        val value = headers.getValue("Signature")
            .substringAfter("signature=Base64(SHA256withRSA(")
            .removeSuffix("))")
        return Base64.getDecoder().decode(value)
    }

    private fun pemOf(der: ByteArray): String {
        val body = Base64.getEncoder().encodeToString(der).chunked(64).joinToString("\n")
        return "-----BEGIN PUBLIC KEY-----\n$body\n-----END PUBLIC KEY-----\n"
    }

    private fun md5Hex(text: String): String = MessageDigest.getInstance("MD5")
        .digest(text.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }

    @Test
    fun keyPair_toStringHidesPrivateKey() {
        val text = HebeKeyPair(publicPem = "PUBLIC", privatePem = TEST_PEM, thumbprint = "thumb").toString()
        assertFalse(text.contains(TEST_PEM.lines().first { !it.startsWith("-----") }))
        assertTrue(text.contains("thumb"))
    }
}

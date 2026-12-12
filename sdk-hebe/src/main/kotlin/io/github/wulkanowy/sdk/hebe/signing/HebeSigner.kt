package io.github.wulkanowy.sdk.hebe.signing

import java.net.URI
import java.net.URLEncoder
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.PKCS8EncodedKeySpec
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Base64
import java.util.Locale

/**
 * Hebe CE request signing (see docs/api.md, "Signed HTTP requests" in the app repo).
 *
 * Signed input: vCanonicalUrl + (Base64 SHA-256 body digest, if any) + vDate,
 * signed with RSA PKCS#1 v1.5 / SHA-256.
 */
object HebeSigner {

    private const val CANONICAL_MARKER = "api/mobile/"

    private val dateFormatter: DateTimeFormatter =
        DateTimeFormatter.ofPattern("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US)

    /**
     * URL path from the first `api/mobile/` through the end of the path (no origin, tenant
     * prefix or query), percent-encoded as a whole (slashes included) and lowercased.
     */
    fun canonicalUrl(url: String): String {
        val path = URI(url).path.orEmpty()
        val start = path.indexOf(CANONICAL_MARKER)
        require(start >= 0) { "URL path has no '$CANONICAL_MARKER' segment: $path" }
        return URLEncoder.encode(path.substring(start), Charsets.UTF_8.name())
            .replace("+", "%20")
            .lowercase(Locale.ROOT)
    }

    /** Base64 SHA-256 of the UTF-8 body bytes (without the `SHA-256=` prefix). */
    fun digest(body: String): String = Base64.getEncoder().encodeToString(
        MessageDigest.getInstance("SHA-256").digest(body.toByteArray(Charsets.UTF_8)),
    )

    /** Lowercase hex MD5 of the public key PEM (64-column Base64 lines, trailing newline). */
    fun thumbprint(spkiDer: ByteArray): String = MessageDigest.getInstance("MD5")
        .digest(publicPem(spkiDer).toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }

    fun signatureHeaders(
        keyId: String,
        privatePem: String,
        url: String,
        body: String?,
        now: ZonedDateTime,
    ): Map<String, String> {
        val canonicalUrl = canonicalUrl(url)
        val date = dateFormatter.format(now.withZoneSameInstant(ZoneOffset.UTC))
        val bodyDigest = body?.let(::digest)

        val signedInput = canonicalUrl + bodyDigest.orEmpty() + date
        val signedHeaderNames = if (bodyDigest != null) "vCanonicalUrl Digest vDate" else "vCanonicalUrl vDate"
        val signature = Signature.getInstance("SHA256withRSA").run {
            initSign(parsePrivateKey(privatePem))
            update(signedInput.toByteArray(Charsets.UTF_8))
            Base64.getEncoder().encodeToString(sign())
        }

        return buildMap {
            put("vCanonicalUrl", canonicalUrl)
            if (bodyDigest != null) put("Digest", "SHA-256=$bodyDigest")
            put("vDate", date)
            put(
                "Signature",
                "keyId=\"$keyId\",headers=\"$signedHeaderNames\",algorithm=\"sha256withrsa\",signature=Base64(SHA256withRSA($signature))",
            )
        }
    }

    /**
     * Generates a new 2048-bit RSA key pair. Both keys are returned as bare Base64 DER
     * (SPKI for the public key, PKCS#8 for the private key); the thumbprint is [thumbprint]
     * of the public key.
     */
    fun generateKeyPair(): HebeKeyPair {
        val pair = KeyPairGenerator.getInstance("RSA").run {
            initialize(2048)
            generateKeyPair()
        }
        val encoder = Base64.getEncoder()
        return HebeKeyPair(
            publicPem = encoder.encodeToString(pair.public.encoded),
            privatePem = encoder.encodeToString(pair.private.encoded),
            thumbprint = thumbprint(pair.public.encoded),
        )
    }

    private fun publicPem(spkiDer: ByteArray): String {
        val body = Base64.getEncoder().encodeToString(spkiDer).chunked(64).joinToString("\n")
        return "-----BEGIN PUBLIC KEY-----\n$body\n-----END PUBLIC KEY-----\n"
    }

    /** Accepts a PKCS#8 key either as a full PEM or as bare Base64 DER. */
    private fun parsePrivateKey(privatePem: String) = KeyFactory.getInstance("RSA").generatePrivate(
        PKCS8EncodedKeySpec(
            Base64.getMimeDecoder().decode(
                privatePem.lineSequence()
                    .filterNot { it.startsWith("-----") }
                    .joinToString(""),
            ),
        ),
    )
}

data class HebeKeyPair(
    val publicPem: String,
    val privatePem: String,
    val thumbprint: String,
) {
    /** Never prints the private key. */
    override fun toString() = "HebeKeyPair(thumbprint=$thumbprint, privatePem=***)"
}

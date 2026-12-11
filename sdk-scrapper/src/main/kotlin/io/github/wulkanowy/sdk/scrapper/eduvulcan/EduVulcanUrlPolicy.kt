package io.github.wulkanowy.sdk.scrapper.eduvulcan

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Where the eduVULCAN login and SSO chain may go. Every redirect `Location` and every auto-submit form `action`
 * is checked here before a request (and so any cookie or credential) is sent.
 *
 * Production defaults (plan Global Constraints): https on the default port only; hosts `eduvulcan.pl`,
 * `dziennik-logowanie.vulcan.net.pl`, `uczen.{accepted domain}`, `wiadomosci.{accepted domain}`; at most 10 hops per chain.
 */
internal class EduVulcanUrlPolicy(
    private val acceptedDomains: Set<String> = DEFAULT_ACCEPTED_DOMAINS,
    private val fixedHosts: Set<String> = setOf(PORTAL_HOST, STS_HOST),
    private val allowedSchemes: Set<String> = setOf("https"),
    val maxHops: Int = 10,
) {

    companion object {
        const val PORTAL_HOST = "eduvulcan.pl"
        const val STS_HOST = "dziennik-logowanie.vulcan.net.pl"
        val DEFAULT_ACCEPTED_DOMAINS = setOf("eduvulcan.pl", "edu.lublin.eu")
        private val diaryHostPrefixes = listOf("uczen.", "wiadomosci.")
    }

    fun isAllowed(url: String): Boolean = url.toHttpUrlOrNull()?.let(::isAllowed) ?: false

    fun isAllowed(url: HttpUrl): Boolean = url.scheme in allowedSchemes &&
        url.port == HttpUrl.defaultPort(url.scheme) &&
        (url.host in fixedHosts || isDiaryHost(url.host))

    /** `uczen.{accepted domain}` or `wiadomosci.{accepted domain}`. */
    fun isDiaryHost(host: String): Boolean = diaryHostPrefixes.any { prefix ->
        host.startsWith(prefix) && host.removePrefix(prefix) in acceptedDomains
    }

    fun isPortalLogin(url: HttpUrl): Boolean = url.host == PORTAL_HOST && url.encodedPath.startsWith("/logowanie", ignoreCase = true)

    /** A diary start URL `https://uczen.{accepted domain}/{city}/…`, or null. */
    fun diaryFrom(url: HttpUrl): EduVulcanDiary? {
        if (!isAllowed(url) || !url.host.startsWith("uczen.")) return null
        return EduVulcanParser.diaryFromLocation(url.toString())?.takeIf { it.domain in acceptedDomains }
    }
}

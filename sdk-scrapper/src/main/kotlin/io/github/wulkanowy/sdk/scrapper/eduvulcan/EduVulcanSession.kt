package io.github.wulkanowy.sdk.scrapper.eduvulcan

import kotlinx.coroutines.sync.Mutex
import okhttp3.HttpUrl
import java.util.concurrent.ConcurrentHashMap

/**
 * The two `X-V-*` values from the inline `var VParam = {…}` of a host's `/App` page. POST/PUT/DELETE requests to that
 * host must carry them. [toString] never prints them.
 */
internal data class VParam(val antiForgeryToken: String, val appGuid: String) {
    override fun toString() = "VParam(***)"
}

/**
 * eduVULCAN session state shared by every client of one `Scrapper` instance.
 *
 * Sessions are tracked per site (`{host}/{city}`, e.g. `uczen.eduvulcan.pl/warszawa`): the `uczen` and `wiadomosci`
 * hosts expire separately, while the portal session behind them is shared. Each site has a monotonic generation that
 * grows whenever a restore of that site finishes (successfully or not). A caller remembers the generation before it
 * sends a request; if a restore finished in the meantime, it retries instead of logging in again.
 *
 * Writes happen only while [mutex] is held (or before any request, e.g. right after login); reads are lock-free.
 */
internal class EduVulcanSession {

    internal data class SiteState(val generation: Long = 0, val vParam: VParam? = null, val failed: Boolean = false)

    /** Serialises restores (SSO re-hop and password login) across all requests of one `Scrapper`. */
    val mutex = Mutex()

    private val sites = ConcurrentHashMap<String, SiteState>()

    /**
     * Set when eduVULCAN rejected the stored credentials during an automatic re-login (wrong password, 2FA, consents,
     * password change, no diary, additional verification). While set, automatic restores rethrow it without sending
     * anything, so one sync does not repeat the rejected password for every request. Only new credentials
     * ([clearLoginRejection], called by the `Scrapper` email/password setters) or a successful explicit login clear it.
     */
    @Volatile
    var loginRejection: Throwable? = null
        private set

    fun rejectLogin(error: Throwable) {
        loginRejection = error
    }

    fun clearLoginRejection() {
        loginRejection = null
    }

    fun state(site: String): SiteState = sites[site] ?: SiteState()

    /** A restore of [site] finished and the landed `/App` page carried [vParam]. */
    fun succeeded(site: String, vParam: VParam) {
        sites.compute(site) { _, old -> SiteState(generation = (old?.generation ?: 0) + 1, vParam = vParam, failed = false) }
    }

    /** A restore of [site] failed. Callers that waited for it fail too instead of repeating the login. */
    fun failed(site: String) {
        sites.compute(site) { _, old -> SiteState(generation = (old?.generation ?: 0) + 1, vParam = null, failed = true) }
    }

    /** Stores the `VParam` of a session opened elsewhere (e.g. at login) for the site of [url]. */
    fun remember(url: HttpUrl, vParam: VParam) {
        siteKey(url)?.let { succeeded(it, vParam) }
    }

    /** Parses and stores the `VParam` of an `/App` page landed on at [url]. Returns false when the page has none. */
    fun rememberAppPage(url: HttpUrl, html: String): Boolean {
        val vParam = EduVulcanParser.parseVParam(html) ?: return false
        remember(url, vParam)
        return true
    }

    /** Called before every portal login: the old `VParam`s belong to cookies that are about to be dropped. */
    fun forgetVParams() {
        sites.replaceAll { _, state -> state.copy(vParam = null) }
    }

    companion object {
        /** `{host}/{city}` of a `uczen.*` / `wiadomosci.*` URL, or null when the URL has no city segment. */
        fun siteKey(url: HttpUrl): String? {
            val city = url.pathSegments.firstOrNull()?.takeIf { it.isNotBlank() } ?: return null
            return "${url.host}/${city.lowercase()}"
        }
    }
}

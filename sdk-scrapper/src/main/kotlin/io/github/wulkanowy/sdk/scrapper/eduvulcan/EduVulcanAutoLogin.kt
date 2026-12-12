package io.github.wulkanowy.sdk.scrapper.eduvulcan

import io.github.wulkanowy.sdk.scrapper.exception.AdditionalVerificationRequiredException
import io.github.wulkanowy.sdk.scrapper.exception.ConsentRequiredException
import io.github.wulkanowy.sdk.scrapper.exception.NoDiaryAccessException
import io.github.wulkanowy.sdk.scrapper.exception.ScrapperException
import io.github.wulkanowy.sdk.scrapper.exception.TwoFactorRequiredException
import io.github.wulkanowy.sdk.scrapper.login.BadCredentialsException
import io.github.wulkanowy.sdk.scrapper.login.NotLoggedInException
import io.github.wulkanowy.sdk.scrapper.login.PasswordChangeRequiredException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import java.io.IOException

/**
 * Session handling for `uczen.*` / `wiadomosci.*` requests of an `EDUVULCAN` account (the `EDUVULCAN` branch of
 * `AutoLoginInterceptor`).
 *
 * - Before the first request to a site whose `VParam` is unknown, the site's session is opened (see [restore]), so
 *   mutating requests always carry `X-V-RequestVerificationToken` / `X-V-AppGuid` and the messages `/App` is initialised.
 * - A response that shows an expired session ([isNotLoggedIn]) triggers one [restore] and one retry. A second
 *   "not logged in" answer throws [NotLoggedInException]; nothing is wiped.
 * - A password login rejected by the portal (see [EduVulcanSession.loginRejection]) is sticky: later restores rethrow it
 *   without any request until the credentials change.
 * - [restore] runs under the per-`Scrapper` [EduVulcanSession.mutex]. A caller whose request was sent before another
 *   restore of the same site finished skips its own restore and only retries (generation check).
 *
 * Credentials, cookies, tokens and response bodies never reach logs or exception messages here.
 */
internal class EduVulcanAutoLogin(
    private val session: EduVulcanSession,
    private val login: suspend () -> Unit,
    private val openSession: suspend (String) -> SessionResult,
    private val policy: EduVulcanUrlPolicy = EduVulcanUrlPolicy(),
) {

    private companion object {
        val MUTATING_METHODS = setOf("POST", "PUT", "DELETE", "PATCH")
        const val SESSION_LOST = "eduVULCAN session expired and could not be restored"
        const val RESTORE_FAILED = "eduVULCAN re-login failed"
    }

    private class Site(val key: String, val base: String, val isMessages: Boolean) {
        /** Where the SSO re-hop starts: `Start` on the diary host, `App` on the messages host. */
        val entryUrl get() = base + if (isMessages) "App" else "Start"
    }

    fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val site = siteOf(request.url) ?: return chain.proceed(request)

        var generation = session.state(site.key).generation
        var restored = false
        if (session.state(site.key).vParam == null) {
            restored = restore(site, generation)
            generation = session.state(site.key).generation
        }

        val first = chain.proceed(request.withSiteHeaders(site))
        if (!isNotLoggedIn(first)) return first
        first.close()
        if (restored) throw NotLoggedInException(SESSION_LOST)

        restore(site, generation)
        val retry = chain.proceed(request.withSiteHeaders(site))
        if (!isNotLoggedIn(retry)) return retry
        retry.close()
        throw NotLoggedInException(SESSION_LOST)
    }

    /**
     * Re-opens [site]'s session: SSO re-hop first (no password); only if that ends on the portal login, a password
     * login followed by a second re-hop. The landed page must carry `VParam`, otherwise the session is not usable.
     *
     * @return true if this call performed the restore, false if another caller had already finished one after
     * [observedGeneration] (its result is reused).
     */
    private fun restore(site: Site, observedGeneration: Long): Boolean = runBlocking {
        session.mutex.withLock {
            val state = session.state(site.key)
            if (state.generation != observedGeneration) {
                if (state.failed) throw NotLoggedInException(RESTORE_FAILED)
                return@withLock false
            }
            // An earlier password login was rejected: repeating it with the same credentials cannot help.
            session.loginRejection?.let { throw it.sanitized() }
            val vParam = try {
                openWithVParam(site)
            } catch (e: Throwable) {
                session.failed(site.key)
                throw e.sanitized()
            }
            session.succeeded(site.key, vParam)
            true
        }
    }

    private suspend fun openWithVParam(site: Site): VParam {
        var result = openSession(site.entryUrl)
        if (result is SessionResult.LoginRequired) {
            try {
                login()
            } catch (e: ScrapperException) {
                if (e.isAccountRejection()) session.rejectLogin(e)
                throw e
            }
            result = openSession(site.entryUrl)
        }
        return when (result) {
            is SessionResult.Ok -> EduVulcanParser.parseVParam(result.html) ?: throw NotLoggedInException(SESSION_LOST)
            is SessionResult.Inactive -> throw ScrapperException("eduVULCAN pupil is inactive")
            SessionResult.LoginRequired -> throw NotLoggedInException(SESSION_LOST)
        }
    }

    /** The portal answered the credentials with an account state that only the user can change; not a transient error. */
    private fun ScrapperException.isAccountRejection() = this is BadCredentialsException ||
        this is TwoFactorRequiredException ||
        this is ConsentRequiredException ||
        this is PasswordChangeRequiredException ||
        this is NoDiaryAccessException ||
        this is AdditionalVerificationRequiredException

    /** Messages of our own exceptions are body-free; anything else is replaced, as its message may quote a response. */
    private fun Throwable.sanitized(): IOException = this as? IOException ?: NotLoggedInException("$RESTORE_FAILED (${this::class.java.simpleName})")

    private fun siteOf(url: HttpUrl): Site? {
        if (!policy.isDiaryHost(url.host)) return null
        val key = EduVulcanSession.siteKey(url) ?: return null
        val city = url.pathSegments.first()
        return Site(key = key, base = "https://${url.host}/$city/", isMessages = url.host.startsWith("wiadomosci."))
    }

    private fun Request.withSiteHeaders(site: Site): Request = newBuilder().apply {
        if (site.isMessages) {
            header("X-Requested-With", "XMLHttpRequest")
            header("Referer", "${site.base}App")
        }
        if (method.uppercase() in MUTATING_METHODS) {
            session.state(site.key).vParam?.let {
                header("X-V-RequestVerificationToken", it.antiForgeryToken)
                header("X-V-AppGuid", it.appGuid)
            }
        }
    }.build()

    /**
     * An expired session redirects to `/{city}/Account/Login` and on to the STS and the portal. Seen as a redirect
     * (the eduVULCAN clients do not follow them) or, if one was followed, as the final URL; or as a login /
     * WS-Fed auto-submit page; or as a `/api/Context` without `uczniowie`.
     */
    private fun isNotLoggedIn(response: Response): Boolean {
        if (response.isRedirect) {
            val location = response.header("Location")?.let(response.request.url::resolve) ?: return false
            return isLoginUrl(location)
        }
        val url = response.request.url
        if (isLoginUrl(url)) return true

        val contentType = response.body?.contentType()
        return when {
            contentType?.subtype == "html" -> {
                val body = response.peekBody(Long.MAX_VALUE).string()
                "name=\"hiddenform\"" in body || "name=\"UserName\"" in body
            }

            response.isSuccessful && isContext(url) -> {
                val body = response.peekBody(Long.MAX_VALUE).string()
                val context = runCatching { Json.parseToJsonElement(body) as? JsonObject }.getOrNull()
                context?.containsKey("uczniowie") != true
            }

            else -> false
        }
    }

    private fun isLoginUrl(url: HttpUrl): Boolean {
        val path = url.encodedPath
        return path.contains("/Account/Login", ignoreCase = true) ||
            url.host == EduVulcanUrlPolicy.STS_HOST ||
            (url.host == EduVulcanUrlPolicy.PORTAL_HOST && (path.startsWith("/fs/ls", ignoreCase = true) || path.startsWith("/logowanie", ignoreCase = true)))
    }

    private fun isContext(url: HttpUrl): Boolean {
        val segments = url.pathSegments
        return segments.size >= 2 && segments[segments.size - 2].equals("api", ignoreCase = true) && segments.last().equals("Context", ignoreCase = true)
    }
}

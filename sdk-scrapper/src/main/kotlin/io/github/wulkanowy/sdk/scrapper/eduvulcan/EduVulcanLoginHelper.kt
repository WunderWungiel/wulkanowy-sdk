package io.github.wulkanowy.sdk.scrapper.eduvulcan

import io.github.wulkanowy.sdk.scrapper.exception.AdditionalVerificationRequiredException
import io.github.wulkanowy.sdk.scrapper.exception.CaptchaSolveException
import io.github.wulkanowy.sdk.scrapper.exception.ConsentRequiredException
import io.github.wulkanowy.sdk.scrapper.exception.NoDiaryAccessException
import io.github.wulkanowy.sdk.scrapper.exception.ScrapperException
import io.github.wulkanowy.sdk.scrapper.exception.TwoFactorRequiredException
import io.github.wulkanowy.sdk.scrapper.login.BadCredentialsException
import io.github.wulkanowy.sdk.scrapper.login.PasswordChangeRequiredException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/**
 * eduVULCAN portal login, diary discovery and the WS-Federation SSO hop into `uczen.*` / `wiadomosci.*`.
 *
 * [client] must share the user's cookie jar and must not follow redirects: every hop is followed here, only after
 * [policy] has accepted it. Nothing in this class logs; the client passed in must not carry logging interceptors.
 */
internal class EduVulcanLoginHelper(
    private val service: EduVulcanLoginService,
    private val client: OkHttpClient,
    private val policy: EduVulcanUrlPolicy = EduVulcanUrlPolicy(),
    private val beforeLogin: () -> Unit = {},
) {

    companion object {
        const val RETURN_URL = "/dostep-do-dziennika/"
        const val LOGIN_URL = "https://eduvulcan.pl/logowanie?ReturnUrl=%2Fdostep-do-dziennika%2F"
        const val DIARY_ACCESS_URL = "https://eduvulcan.pl/dostep-do-dziennika/"
    }

    init {
        require(!client.followRedirects && !client.followSslRedirects) { "eduVULCAN client must not follow redirects" }
    }

    /**
     * Logs in on the portal and returns the diaries reachable from `dostep-do-dziennika`, deduplicated by (domain, symbol).
     * Each diary carries its validated [EduVulcanDiary.startUrl] for [openSession].
     */
    suspend fun login(email: String, password: String): List<EduVulcanDiary> {
        beforeLogin()
        val page = service.getLoginPage(RETURN_URL)
        if (page.code() != 200) throw ScrapperException("Unexpected eduVULCAN login page response (HTTP ${page.code()})", page.code())
        val form = EduVulcanParser.parseLoginForm(page.body().orEmpty())
        if (form.requestVerificationToken.isBlank()) throw ScrapperException("eduVULCAN login page has no request verification token")

        val userInfo = service.queryUserInfo(alias = email, token = form.requestVerificationToken)
        val captchaAnswer = if (!userInfo.success || userInfo.data?.showCaptcha == true) {
            val challenge = form.captcha ?: throw CaptchaSolveException("eduVULCAN requested a captcha, but the login page has no challenge")
            withContext(Dispatchers.Default) { PowCaptcha.solve(challenge) }
        } else {
            ""
        }

        val response = service.sendCredentials(
            returnUrl = RETURN_URL,
            fields = linkedMapOf(
                "UserName" to email,
                "Password" to password,
                "captcha-response" to captchaAnswer,
                "__RequestVerificationToken" to form.requestVerificationToken,
            ),
        )
        if (response.code() in 300..399) {
            val location = response.headers()["Location"]?.let { LOGIN_URL.toHttpUrl().resolve(it) }
                ?: throw ScrapperException("eduVULCAN login redirect has no valid Location")
            redirectError(location)?.let { throw it }
            if (policy.isPortalLogin(location)) throw BadCredentialsException("eduVULCAN returned to the login page")
            // Anything but the requested ReturnUrl is a step we do not know (e.g. a passkey prompt): the user must finish it.
            if (!isDiaryAccess(location)) throw additionalVerification(location)
        } else {
            // Only a non-3xx answer to POST /logowanie may be passed to detectLoginError (see its contract).
            val html = response.body() ?: response.errorBody()?.string().orEmpty()
            throw EduVulcanParser.detectLoginError(html) ?: BadCredentialsException("eduVULCAN login failed (HTTP ${response.code()})")
        }

        return discoverDiaries()
    }

    private suspend fun discoverDiaries(): List<EduVulcanDiary> {
        val access = service.getDiaryAccess()
        if (access.code() in 300..399) {
            val location = access.headers()["Location"]?.let { DIARY_ACCESS_URL.toHttpUrl().resolve(it) }
            location?.let(::redirectError)?.let { throw it }
            if (location != null && location.host == EduVulcanUrlPolicy.PORTAL_HOST && !policy.isPortalLogin(location)) {
                throw additionalVerification(location)
            }
            throw ScrapperException("eduVULCAN diary access page redirected to ${location?.describe() ?: "an invalid location"}")
        }
        val html = access.body().orEmpty()
        var firstError: Throwable? = null
        val diaries = EduVulcanParser.parseDiaryAccessLinks(html, DIARY_ACCESS_URL)
            .mapNotNull { link ->
                // One broken link must not hide the other children's diaries.
                try {
                    resolveDiary(link)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (firstError == null) firstError = e
                    null
                }
            }
            .distinct()
        if (diaries.isEmpty()) {
            // Every link failed with an error (e.g. a server outage): report it rather than a definite "no diary".
            firstError?.let { throw it }
            // The password was already accepted; detectLoginError only applies to the POST /logowanie page.
            throw NoDiaryAccessException("No diary is available on this eduVULCAN account")
        }
        return diaries
    }

    /** `GET https://eduvulcan.pl/dziennik?<token>` without following; the `Location` names the diary. */
    private suspend fun resolveDiary(link: String): EduVulcanDiary? {
        val url = link.toHttpUrlOrNull()?.takeIf { policy.isAllowed(it) } ?: return null
        return execute(Request.Builder().url(url).get().build()).use { response ->
            if (!response.isRedirect) return null
            val location = response.header("Location")?.let(url::resolve) ?: return null
            policy.diaryFrom(location)?.apply { startUrl = location.toString() }
        }
    }

    /**
     * Opens a diary or messages session at [url] (e.g. a diary `startUrl`, `{diary}/Start`, `{messages}/App`).
     * Redirects are followed and WS-Fed `hiddenform` pages are auto-submitted, each hop only within [policy].
     * A hop outside the allowlist, or more than [EduVulcanUrlPolicy.maxHops] hops, throws [ScrapperException]
     * before anything is sent there.
     */
    suspend fun openSession(url: String): SessionResult {
        val start = url.toHttpUrlOrNull()?.takeIf { policy.isAllowed(it) }
            ?: throw ScrapperException("Refusing to open an eduVULCAN session outside the allowed hosts")
        var request = Request.Builder().url(start).get().build()
        var hops = 0

        while (true) {
            val current = request.url
            request = execute(request).use { response ->
                when {
                    response.isRedirect -> {
                        val location = response.header("Location")?.let(current::resolve)
                            ?: throw ScrapperException("Redirect without a valid Location from ${current.host}")
                        checkHop(location, ++hops)
                        Request.Builder().url(location).get().build()
                    }

                    response.code == 200 -> {
                        val html = response.body?.string().orEmpty()
                        val form = EduVulcanParser.parseHiddenForm(html, current.toString())
                        when {
                            current.encodedPath.contains("/End/NieaktywnyUczen", ignoreCase = true) -> return SessionResult.Inactive(current.toString())
                            form != null -> {
                                val action = form.action.toHttpUrlOrNull()
                                    ?: throw ScrapperException("Invalid auto-submit form action on ${current.host}")
                                checkHop(action, ++hops)
                                val body = FormBody.Builder().apply { form.fields.forEach { (name, value) -> add(name, value) } }.build()
                                Request.Builder().url(action).post(body).build()
                            }

                            policy.isPortalLogin(current) -> return SessionResult.LoginRequired
                            policy.isDiaryHost(current.host) -> return SessionResult.Ok(current.toString(), html)
                            else -> throw ScrapperException("Unexpected eduVULCAN page at ${current.describe()}")
                        }
                    }

                    else -> throw ScrapperException("Unexpected HTTP ${response.code} at ${current.describe()}", response.code)
                }
            }
        }
    }

    private fun checkHop(target: HttpUrl, hop: Int) {
        if (!policy.isAllowed(target)) throw ScrapperException("Refusing to follow eduVULCAN redirect to ${target.scheme}://${target.host}")
        if (hop > policy.maxHops) throw ScrapperException("Too many eduVULCAN redirects (more than ${policy.maxHops})")
    }

    /** Portal states that may answer a login with a redirect instead of a page. */
    private fun redirectError(location: HttpUrl): Throwable? {
        val path = location.encodedPath.lowercase()
        return when {
            "weryfikacja" in path -> TwoFactorRequiredException("Two-factor authentication is required")
            path.startsWith("/konto/zgody") -> ConsentRequiredException("Account consents must be accepted on the eduVULCAN website")
            "haslo" in path -> PasswordChangeRequiredException("Password change is required", location.newBuilder().query(null).build().toString())
            else -> null
        }
    }

    private fun isDiaryAccess(location: HttpUrl) =
        location.host == EduVulcanUrlPolicy.PORTAL_HOST && location.encodedPath.trimEnd('/').equals(RETURN_URL.trimEnd('/'), ignoreCase = true)

    private fun additionalVerification(location: HttpUrl) =
        AdditionalVerificationRequiredException("eduVULCAN requires an additional sign-in step at ${location.describe()}")

    /** Scheme, host and path only: queries may carry tokens and are never put into messages. */
    private fun HttpUrl.describe() = "$scheme://$host$encodedPath"

    private suspend fun execute(request: Request): Response = withContext(Dispatchers.IO) {
        client.newCall(request).execute()
    }
}

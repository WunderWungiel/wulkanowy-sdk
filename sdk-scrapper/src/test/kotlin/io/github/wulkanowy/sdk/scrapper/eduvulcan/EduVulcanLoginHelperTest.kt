package io.github.wulkanowy.sdk.scrapper.eduvulcan

import io.github.wulkanowy.sdk.scrapper.BaseLocalTest
import io.github.wulkanowy.sdk.scrapper.exception.AdditionalVerificationRequiredException
import io.github.wulkanowy.sdk.scrapper.exception.ConsentRequiredException
import io.github.wulkanowy.sdk.scrapper.exception.NoDiaryAccessException
import io.github.wulkanowy.sdk.scrapper.exception.ScrapperException
import io.github.wulkanowy.sdk.scrapper.exception.ServiceUnavailableException
import io.github.wulkanowy.sdk.scrapper.exception.TwoFactorRequiredException
import io.github.wulkanowy.sdk.scrapper.exception.VulcanClientError
import io.github.wulkanowy.sdk.scrapper.login.BadCredentialsException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.Interceptor
import okhttp3.JavaNetCookieJar
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import retrofit2.converter.scalars.ScalarsConverterFactory
import retrofit2.create
import java.net.CookieManager
import java.net.CookiePolicy
import java.net.URLDecoder

/**
 * The helper talks to the real https hosts (eduvulcan.pl, dziennik-logowanie.vulcan.net.pl, uczen.*, wiadomosci.*).
 * [RouteToMockServer] sits below the helper and sends every request to the local MockWebServer, recording the URL the
 * helper asked for in [ORIGINAL_URL]. The helper therefore runs against the production allowlist.
 */
class EduVulcanLoginHelperTest : BaseLocalTest() {

    private companion object {
        const val ORIGINAL_URL = "X-Test-Original-Url"
        const val START_URL = "https://uczen.eduvulcan.pl/warszawa/Start?profil=3fb3c253-d84e-49a1-d78d-1ff0aaa9cff4"
        const val TWO_DIARY_LINKS = """<a class="panel-access__profile" href="/dziennik?broken"></a><a class="panel-access__profile" href="/dziennik?ok"></a>"""
        val CAPTCHA_CHALLENGE = PowChallenge("ebfaa169-9ed1-4116-ab83-9dde475ef182", 100000, 15)
    }

    private class RouteToMockServer(private val server: MockWebServer) : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            val original = chain.request()
            val target = original.url.newBuilder().scheme("http").host(server.hostName).port(server.port).build()
            return chain.proceed(original.newBuilder().url(target).header(ORIGINAL_URL, original.url.toString()).build())
        }
    }

    private val client by lazy {
        OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .cookieJar(JavaNetCookieJar(CookieManager(null, CookiePolicy.ACCEPT_ALL)))
            .addInterceptor(EduVulcanHttpErrorInterceptor())
            .addInterceptor(RouteToMockServer(server))
            .build()
    }

    private val service by lazy {
        Retrofit.Builder()
            .baseUrl("https://eduvulcan.pl/")
            .client(client)
            .addConverterFactory(ScalarsConverterFactory.create())
            .addConverterFactory(Json { ignoreUnknownKeys = true }.asConverterFactory("application/json".toMediaType()))
            .build()
            .create<EduVulcanLoginService>()
    }

    private fun helper(policy: EduVulcanUrlPolicy = EduVulcanUrlPolicy()) = EduVulcanLoginHelper(service, client, policy)

    private fun fixture(name: String) = EduVulcanLoginHelperTest::class.java.getResource(name)!!.readText()

    private fun MockWebServer.enqueueFixture(name: String) = enqueue(MockResponse().setBody(fixture(name)))

    private fun MockWebServer.enqueueRedirect(location: String) = enqueue(MockResponse().setResponseCode(302).setHeader("Location", location))

    private fun RecordedRequest.originalUrl(): String = getHeader(ORIGINAL_URL)!!

    private fun RecordedRequest.formFields(): List<Pair<String, String>> = body.clone().readUtf8().split("&").filter { it.isNotEmpty() }.map {
        URLDecoder.decode(it.substringBefore("="), "UTF-8") to URLDecoder.decode(it.substringAfter("=", ""), "UTF-8")
    }

    private fun takeRequests(n: Int) = List(n) { server.takeRequest() }

    private fun enqueueLoginUntilDiaryAccess(loginPage: String, queryUserInfo: String) {
        server.enqueueFixture(loginPage)
        server.enqueueFixture(queryUserInfo)
        server.enqueueRedirect("/dostep-do-dziennika/")
        server.enqueueFixture("dostep-do-dziennika.html")
    }

    @Test
    fun login_withCaptcha_postsSolvedAnswer() = runTest {
        enqueueLoginUntilDiaryAccess("login-page-captcha.html", "query-user-info-captcha.json")
        server.enqueueRedirect(START_URL)
        server.enqueueRedirect("https://uczen.eduvulcan.pl/warszawa/Start?profil=0e8c1a7e-0000-4000-8000-000000000001")

        val diaries = helper().login("jan@example.com", "secret")

        assertEquals(listOf(EduVulcanDiary("eduvulcan.pl", "warszawa")), diaries)
        assertEquals(START_URL, diaries.single().startUrl)

        val (getPage, query, post, dostep, link1, link2) = takeRequests(6)
        assertEquals("GET", getPage.method)
        assertEquals("https://eduvulcan.pl/logowanie?ReturnUrl=%2Fdostep-do-dziennika%2F", getPage.originalUrl())

        assertEquals("POST", query.method)
        assertEquals("https://eduvulcan.pl/Account/QueryUserInfo", query.originalUrl())
        assertEquals("XMLHttpRequest", query.getHeader("X-Requested-With"))
        assertEquals(listOf("alias", "__RequestVerificationToken"), query.formFields().map { it.first })
        assertEquals("jan@example.com", query.formFields().toMap()["alias"])

        assertEquals("POST", post.method)
        assertEquals("https://eduvulcan.pl/logowanie?ReturnUrl=%2Fdostep-do-dziennika%2F", post.originalUrl())
        val fields = post.formFields()
        assertEquals(listOf("UserName", "Password", "captcha-response", "__RequestVerificationToken"), fields.map { it.first })
        val form = fields.toMap()
        assertEquals("jan@example.com", form["UserName"])
        assertEquals("secret", form["Password"])
        assertEquals(PowCaptcha.solve(CAPTCHA_CHALLENGE), form["captcha-response"])
        assertEquals(query.formFields().toMap()["__RequestVerificationToken"], form["__RequestVerificationToken"])
        assertTrue(form["__RequestVerificationToken"]!!.isNotBlank())

        assertEquals("https://eduvulcan.pl/dostep-do-dziennika/", dostep.originalUrl())
        assertTrue(link1.originalUrl().startsWith("https://eduvulcan.pl/dziennik?WUKU3Z5Z"))
        assertTrue(link2.originalUrl().startsWith("https://eduvulcan.pl/dziennik?RN2XYOHF"))
        assertEquals(6, server.requestCount)
    }

    @Test
    fun login_noCaptcha_sendsEmptyAnswer() = runTest {
        enqueueLoginUntilDiaryAccess("login-page.html", "query-user-info-nocaptcha.json")
        server.enqueueRedirect(START_URL)
        server.enqueueRedirect("https://uczen.eduvulcan.pl/krakow/Start?profil=0e8c1a7e-0000-4000-8000-000000000001")

        val diaries = helper().login("jan@example.com", "secret")

        assertEquals(listOf(EduVulcanDiary("eduvulcan.pl", "warszawa"), EduVulcanDiary("eduvulcan.pl", "krakow")), diaries)
        val post = takeRequests(3).last()
        assertEquals("", post.formFields().toMap()["captcha-response"])
    }

    @Test
    fun login_queryUserInfoUnsuccessful_solvesCaptcha() = runTest {
        server.enqueueFixture("login-page-captcha.html")
        server.enqueue(MockResponse().setBody("""{"success":false,"data":null}"""))
        server.enqueueRedirect("/dostep-do-dziennika/")
        server.enqueueFixture("dostep-do-dziennika.html")
        server.enqueueRedirect(START_URL)
        server.enqueueRedirect(START_URL)

        helper().login("jan@example.com", "secret")

        val post = takeRequests(3).last()
        assertEquals(PowCaptcha.solve(CAPTCHA_CHALLENGE), post.formFields().toMap()["captcha-response"])
    }

    @Test
    fun login_badPassword_throws() = runTest {
        server.enqueueFixture("login-page.html")
        server.enqueueFixture("query-user-info-nocaptcha.json")
        server.enqueueFixture("login-bad-password.html")

        val e = runCatching { helper().login("jan@example.com", "wrong") }.exceptionOrNull()

        assertTrue("$e", e is BadCredentialsException)
        assertEquals(3, server.requestCount)
    }

    @Test
    fun login_httpError_messageHasNoBody() = runTest {
        val body = fixture("login-page.html")
        val token = EduVulcanParser.parseLoginForm(body).requestVerificationToken
        assertTrue(token.isNotBlank())
        server.enqueue(MockResponse().setResponseCode(400).setBody(body))

        val e = runCatching { helper().login("jan@example.com", "secret") }.exceptionOrNull()

        assertTrue("$e", e is VulcanClientError)
        assertEquals("HTTP 400", e!!.message)
        assertFalse(e.message!!.contains(token))
    }

    @Test
    fun login_httpErrorOnCredentialsPost_messageHasNoBody() = runTest {
        server.enqueueFixture("login-page.html")
        server.enqueueFixture("query-user-info-nocaptcha.json")
        server.enqueue(MockResponse().setResponseCode(402).setBody(fixture("login-bad-password.html")))

        val e = runCatching { helper().login("jan@example.com", "secret") }.exceptionOrNull()

        assertTrue("$e", e is VulcanClientError)
        assertEquals("HTTP 402", e!!.message)
    }

    @Test
    fun openSession_serverError_messageHasNoBody() = runTest {
        server.enqueue(MockResponse().setResponseCode(500).setBody("<html>secret-session-data</html>"))

        val e = runCatching { helper().openSession(START_URL) }.exceptionOrNull()

        assertTrue("$e", e is ServiceUnavailableException)
        assertEquals("HTTP 500", e!!.message)
    }

    @Test
    fun login_twoFactor_throws() = runTest {
        server.enqueueFixture("login-page.html")
        server.enqueueFixture("query-user-info-nocaptcha.json")
        server.enqueueFixture("login-2fa.html")

        val e = runCatching { helper().login("jan@example.com", "secret") }.exceptionOrNull()

        assertTrue("$e", e is TwoFactorRequiredException)
    }

    @Test
    fun login_redirectBackToLogin_throwsBadCredentials() = runTest {
        server.enqueueFixture("login-page.html")
        server.enqueueFixture("query-user-info-nocaptcha.json")
        server.enqueueRedirect("/logowanie?ReturnUrl=%2Fdostep-do-dziennika%2F")

        val e = runCatching { helper().login("jan@example.com", "wrong") }.exceptionOrNull()

        assertTrue("$e", e is BadCredentialsException)
        assertEquals(3, server.requestCount)
    }

    @Test
    fun login_redirectToConsents_throws() = runTest {
        server.enqueueFixture("login-page.html")
        server.enqueueFixture("query-user-info-nocaptcha.json")
        server.enqueueRedirect("/konto/zgody")

        val e = runCatching { helper().login("jan@example.com", "secret") }.exceptionOrNull()

        assertTrue("$e", e is ConsentRequiredException)
        assertEquals(3, server.requestCount)
    }

    @Test
    fun login_unknownRedirectAfterCredentials_requiresAdditionalVerification() = runTest {
        server.enqueueFixture("login-page.html")
        server.enqueueFixture("query-user-info-nocaptcha.json")
        server.enqueueRedirect("/konto/klucz-dostepu?token=secret-token")

        val e = runCatching { helper().login("jan@example.com", "secret") }.exceptionOrNull()

        assertTrue("$e", e is AdditionalVerificationRequiredException)
        assertFalse(e!!.message.orEmpty().contains("secret-token"))
        assertEquals(3, server.requestCount) // the unknown step is never requested
    }

    @Test
    fun login_diaryAccessRedirectsToUnknownPage_requiresAdditionalVerification() = runTest {
        server.enqueueFixture("login-page.html")
        server.enqueueFixture("query-user-info-nocaptcha.json")
        server.enqueueRedirect("/dostep-do-dziennika/")
        server.enqueueRedirect("/konto/passkey")

        val e = runCatching { helper().login("jan@example.com", "secret") }.exceptionOrNull()

        assertTrue("$e", e is AdditionalVerificationRequiredException)
        assertEquals(4, server.requestCount)
    }

    @Test
    fun login_failingDiaryLinkDoesNotHideOthers() = runTest {
        server.enqueueFixture("login-page.html")
        server.enqueueFixture("query-user-info-nocaptcha.json")
        server.enqueueRedirect("/dostep-do-dziennika/")
        server.enqueue(MockResponse().setBody(TWO_DIARY_LINKS))
        server.enqueue(MockResponse().setResponseCode(500))
        server.enqueueRedirect(START_URL)

        val diaries = helper().login("jan@example.com", "secret")

        assertEquals(listOf(EduVulcanDiary("eduvulcan.pl", "warszawa")), diaries)
        assertEquals(6, server.requestCount)
    }

    @Test
    fun login_allDiaryLinksFail_rethrowsError() = runTest {
        server.enqueueFixture("login-page.html")
        server.enqueueFixture("query-user-info-nocaptcha.json")
        server.enqueueRedirect("/dostep-do-dziennika/")
        server.enqueue(MockResponse().setBody(TWO_DIARY_LINKS))
        server.enqueue(MockResponse().setResponseCode(500))
        server.enqueue(MockResponse().setResponseCode(503))

        val e = runCatching { helper().login("jan@example.com", "secret") }.exceptionOrNull()

        // A server error is not a definite "no diary on this account".
        assertTrue("$e", e != null && e !is NoDiaryAccessException)
    }

    @Test
    fun login_foreignDiaryLocation_dropped() = runTest {
        enqueueLoginUntilDiaryAccess("login-page.html", "query-user-info-nocaptcha.json")
        server.enqueueRedirect("https://uczen.evil.example/warszawa/Start?profil=x")
        server.enqueueRedirect(START_URL)

        val diaries = helper().login("jan@example.com", "secret")

        assertEquals(listOf(EduVulcanDiary("eduvulcan.pl", "warszawa")), diaries)
        assertEquals(6, server.requestCount) // the foreign Location is never requested
    }

    @Test
    fun login_noDiaries_throwsNoDiaryAccess() = runTest {
        enqueueLoginUntilDiaryAccess("login-page.html", "query-user-info-nocaptcha.json")
        server.enqueueRedirect("https://evil.example/")
        server.enqueueRedirect("http://uczen.eduvulcan.pl/warszawa/Start")

        val e = runCatching { helper().login("jan@example.com", "secret") }.exceptionOrNull()

        assertTrue("$e", e is NoDiaryAccessException)
        assertEquals(6, server.requestCount)
    }

    @Test
    fun openSession_followsWsFedChain() = runTest {
        server.enqueueRedirect(
            "https://dziennik-logowanie.vulcan.net.pl/warszawa/Fs/Ls?wa=wsignoutcleanup1.0&wreply=https%3A%2F%2Fuczen.eduvulcan.pl%2Fwarszawa%2FAccount%2FLogin&wctx=llo%3D1",
        )
        server.enqueueRedirect("https://uczen.eduvulcan.pl/warszawa/Account/Login?returnUrl=%2Fwarszawa%2FStart")
        server.enqueueRedirect(
            "https://dziennik-logowanie.vulcan.net.pl/warszawa/Fs/Ls?wa=wsignin1.0&wtrealm=https%3A%2F%2Fuczen.eduvulcan.pl%2Fwarszawa%2FAccount%2FLogin&wctx=auth%3DstudentEV%26nslo%3D1",
        )
        server.enqueueRedirect("https://eduvulcan.pl/fs/ls?wa=wsignin1.0&wtrealm=x&wctx=nslo%3d1")
        server.enqueueFixture("fs-ls-eduvulcan-form.html")
        server.enqueueFixture("fs-ls-form.html")
        server.enqueueRedirect(START_URL)
        server.enqueueRedirect("/warszawa/App/S0VZ/tablica")
        server.enqueueFixture("uczen-app.html")

        val result = helper().openSession(START_URL)

        assertTrue("$result", result is SessionResult.Ok)
        result as SessionResult.Ok
        assertEquals("https://uczen.eduvulcan.pl/warszawa/App/S0VZ/tablica", result.finalUrl)
        assertTrue(result.html.contains("var VParam"))

        val requests = takeRequests(9)
        assertEquals(List(5) { "GET" } + listOf("POST", "POST", "GET", "GET"), requests.map { it.method })
        assertEquals(START_URL, requests[0].originalUrl())
        assertEquals("https://eduvulcan.pl/fs/ls?wa=wsignin1.0&wtrealm=x&wctx=nslo%3d1", requests[4].originalUrl())

        val stsPost = requests[5]
        assertTrue(stsPost.originalUrl().startsWith("https://dziennik-logowanie.vulcan.net.pl/warszawa/Fs/Ls?wa=wsignin1.0&wtrealm="))
        assertEquals(listOf("wa", "wresult", "wctx"), stsPost.formFields().map { it.first })
        assertEquals("wsignin1.0", stsPost.formFields().toMap()["wa"])
        assertTrue(stsPost.formFields().toMap()["wresult"]!!.startsWith("<trust:RequestSecurityTokenResponseCollection"))

        val rpPost = requests[6]
        assertEquals(
            "https://uczen.eduvulcan.pl/warszawa/Account/Login?returnUrl=https://uczen.eduvulcan.pl/warszawa/Start?profil=3fb3c253-d84e-49a1-d78d-1ff0aaa9cff4",
            rpPost.originalUrl(),
        )
        assertEquals(listOf("wa", "wresult", "wctx"), rpPost.formFields().map { it.first })
        assertEquals(START_URL, requests[7].originalUrl())
    }

    @Test
    fun openSession_messagesWithValidSts() = runTest {
        server.enqueueRedirect("/warszawa/Account/Login?returnUrl=%2Fwarszawa%2FApp")
        server.enqueueRedirect("https://dziennik-logowanie.vulcan.net.pl/warszawa/Fs/Ls?wa=wsignin1.0&wtrealm=x")
        server.enqueueFixture("fs-ls-wiadomosci-form.html")
        server.enqueueRedirect("/warszawa/App")
        server.enqueueFixture("messages-app.html")

        val result = helper().openSession("https://wiadomosci.eduvulcan.pl/warszawa/App")

        assertEquals(SessionResult.Ok("https://wiadomosci.eduvulcan.pl/warszawa/App", fixture("messages-app.html")), result)
        assertEquals(5, server.requestCount)
    }

    @Test
    fun openSession_rejectsForeignRedirect() = runTest {
        server.enqueueRedirect("https://evil.example/steal")

        val e = runCatching { helper().openSession(START_URL) }.exceptionOrNull()

        assertTrue("$e", e is ScrapperException)
        assertEquals(1, server.requestCount) // evil.example is never contacted
    }

    @Test
    fun openSession_rejectsLookalikeDiaryHost() = runTest {
        server.enqueueRedirect("https://uczen.eduvulcan.pl.evil.example/warszawa/Start")

        val e = runCatching { helper().openSession(START_URL) }.exceptionOrNull()

        assertTrue("$e", e is ScrapperException)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun openSession_rejectsHttpDowngrade() = runTest {
        server.enqueueRedirect("http://eduvulcan.pl/fs/ls?wa=wsignin1.0")

        val e = runCatching { helper().openSession(START_URL) }.exceptionOrNull()

        assertTrue("$e", e is ScrapperException)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun openSession_rejectsForeignFormAction() = runTest {
        server.enqueueContent(
            """<html><body><form method="POST" name="hiddenform" action="https://evil.example/Fs/Ls">
              |<input type="hidden" name="wa" value="wsignin1.0" /><input type="hidden" name="wresult" value="token" />
              |</form></body></html>
            """.trimMargin(),
        )

        val e = runCatching { helper().openSession(START_URL) }.exceptionOrNull()

        assertTrue("$e", e is ScrapperException)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun openSession_rejectsForeignStartUrl() = runTest {
        val e = runCatching { helper().openSession("https://evil.example/warszawa/Start") }.exceptionOrNull()

        assertTrue("$e", e is ScrapperException)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun openSession_policyIsInjectable() = runTest {
        val lublinOnly = EduVulcanUrlPolicy(acceptedDomains = setOf("edu.lublin.eu"))

        val e = runCatching { helper(lublinOnly).openSession(START_URL) }.exceptionOrNull()

        assertTrue("$e", e is ScrapperException)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun openSession_loginRequired() = runTest {
        server.enqueueRedirect("/warszawa/Account/Login?returnUrl=%2Fwarszawa%2FApp")
        server.enqueueRedirect("https://dziennik-logowanie.vulcan.net.pl/warszawa/Fs/Ls?wa=wsignin1.0&wtrealm=x")
        server.enqueueRedirect("https://eduvulcan.pl/fs/ls?wa=wsignin1.0&wtrealm=y")
        server.enqueueRedirect("https://eduvulcan.pl/logowanie?ReturnUrl=%2Ffs%2Fls")
        server.enqueueFixture("login-page.html")

        val result = helper().openSession("https://wiadomosci.eduvulcan.pl/warszawa/App")

        assertEquals(SessionResult.LoginRequired, result)
        assertEquals(5, server.requestCount)
    }

    @Test
    fun openSession_inactive() = runTest {
        server.enqueueRedirect("/warszawa/End/NieaktywnyUczen")
        server.enqueueContent("<html><body>Konto nieaktywne</body></html>")

        val result = helper().openSession(START_URL)

        assertEquals(SessionResult.Inactive("https://uczen.eduvulcan.pl/warszawa/End/NieaktywnyUczen"), result)
    }

    @Test
    fun openSession_tooManyHops() = runTest {
        repeat(11) { server.enqueueRedirect(START_URL) }

        val e = runCatching { helper().openSession(START_URL) }.exceptionOrNull()

        assertTrue("$e", e is ScrapperException)
        assertEquals(11, server.requestCount) // initial request + 10 followed hops, the 11th Location is refused
    }

    @Test
    fun openSession_unexpectedPage_throws() = runTest {
        server.enqueueRedirect("https://dziennik-logowanie.vulcan.net.pl/warszawa/Fs/Ls?wa=wsignin1.0")
        server.enqueueContent("<html><head><title>Logowanie</title></head><body>STS form</body></html>")

        val e = runCatching { helper().openSession(START_URL) }.exceptionOrNull()

        assertTrue("$e", e is ScrapperException)
        assertNotEquals(true, e?.message?.contains("wsignin"))
    }

    @Test
    fun urlPolicy_defaults() {
        val p = EduVulcanUrlPolicy()
        listOf(
            "https://eduvulcan.pl/logowanie",
            "https://dziennik-logowanie.vulcan.net.pl/warszawa/Fs/Ls",
            "https://uczen.eduvulcan.pl/warszawa/Start",
            "https://wiadomosci.eduvulcan.pl/warszawa/App",
            "https://uczen.edu.lublin.eu/lublin/App",
        ).forEach { assertTrue(it, p.isAllowed(it)) }
        listOf(
            "http://eduvulcan.pl/logowanie",
            "https://evil.example/",
            "https://uczen.evil.example/warszawa",
            "https://www.eduvulcan.pl/",
            "https://uczen.eduvulcan.pl.evil.example/",
            "https://vulcan.net.pl/",
            "https://eduvulcan.pl:8443/",
            "not a url",
        ).forEach { if (p.isAllowed(it)) fail(it) }
    }

    private operator fun <T> List<T>.component6(): T = this[5]
}

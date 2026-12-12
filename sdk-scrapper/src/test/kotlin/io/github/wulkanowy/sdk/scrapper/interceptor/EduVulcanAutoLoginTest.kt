package io.github.wulkanowy.sdk.scrapper.interceptor

import io.github.wulkanowy.sdk.scrapper.CookieJarCabinet
import io.github.wulkanowy.sdk.scrapper.Scrapper
import io.github.wulkanowy.sdk.scrapper.eduvulcan.EduVulcanAutoLogin
import io.github.wulkanowy.sdk.scrapper.eduvulcan.EduVulcanHttpErrorInterceptor
import io.github.wulkanowy.sdk.scrapper.eduvulcan.EduVulcanLoginHelper
import io.github.wulkanowy.sdk.scrapper.eduvulcan.EduVulcanLoginService
import io.github.wulkanowy.sdk.scrapper.eduvulcan.EduVulcanSession
import io.github.wulkanowy.sdk.scrapper.eduvulcan.VParam
import io.github.wulkanowy.sdk.scrapper.login.BadCredentialsException
import io.github.wulkanowy.sdk.scrapper.login.NotLoggedInException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.JavaNetCookieJar
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import retrofit2.converter.scalars.ScalarsConverterFactory
import retrofit2.create
import java.io.IOException
import java.net.CookieManager
import java.net.CookiePolicy
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Exercises the `EDUVULCAN` branch of [AutoLoginInterceptor] against a stateful fake of eduvulcan.pl, the STS and the
 * `uczen` / `wiadomosci` hosts. Clients talk to the real https URLs; [RouteToMockServer] (the innermost interceptor)
 * sends everything to the local [MockWebServer] and records the original URL, so the production allowlist applies.
 */
class EduVulcanAutoLoginTest {

    private companion object {
        const val ORIGINAL_URL = "X-Test-Original-Url"
        const val UCZEN = "https://uczen.eduvulcan.pl/warszawa/"
        const val WIADOMOSCI = "https://wiadomosci.eduvulcan.pl/warszawa/"
        const val STS = "https://dziennik-logowanie.vulcan.net.pl/warszawa/Fs/Ls"
        const val UCZEN_TOKEN = "BlLx7siIVN14bgO644PQ3oMYTI4x7r1ufNOwXEgbBLhNmNG0OCZa3eMa7QvxYa30M57rguNRV7X3W2p8ALwMqJ7ThFH4LpWKp68KuOYuJ-dGmlUAcf8DbHXq6GgJbX_LP0zrGG9"
        const val UCZEN_GUID = "13c2f462c00d35aec5d463d4ffdd1c4b"
        const val JSON_OK = """{"ok":true}"""
    }

    private class RouteToMockServer(private val server: MockWebServer) : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            val original = chain.request()
            val target = original.url.newBuilder().scheme("http").host(server.hostName).port(server.port).build()
            return chain.proceed(original.newBuilder().url(target).header(ORIGINAL_URL, original.url.toString()).build())
        }
    }

    private data class Hit(val method: String, val url: HttpUrl, val headers: Map<String, String?>)

    /** Stateful fake of the portal, the STS and both relying parties. */
    private inner class FakeEduVulcan : Dispatcher() {
        @Volatile var portalLoggedIn = false

        @Volatile var acceptPassword = true

        /** `GET /logowanie` answers with a server error (a transient outage). */
        @Volatile var loginPageError = false

        /** API calls keep redirecting to the login even after a successful re-login. */
        @Volatile var apiAlwaysExpired = false

        /** The first `/api/Context` answer lacks `uczniowie`. */
        @Volatile var contextWithoutPupilsOnce = false

        /** Holds expired-session API answers until this many requests have arrived. */
        @Volatile var expiredGate: CountDownLatch? = null

        val rpLoggedIn: MutableSet<String> = Collections.synchronizedSet(mutableSetOf())

        @Volatile private var lastRp = "uczen"

        val hits: MutableList<Hit> = Collections.synchronizedList(mutableListOf())

        override fun dispatch(request: RecordedRequest): MockResponse {
            val url = request.getHeader(ORIGINAL_URL)!!.toHttpUrl()
            hits += Hit(
                method = request.method!!,
                url = url,
                headers = listOf("X-V-RequestVerificationToken", "X-V-AppGuid", "X-Requested-With", "Referer").associateWith { request.getHeader(it) },
            )
            val path = url.encodedPath
            return when (url.host) {
                "eduvulcan.pl" -> portal(request.method!!, path)
                "dziennik-logowanie.vulcan.net.pl" -> sts(request.method!!, url)
                "uczen.eduvulcan.pl", "wiadomosci.eduvulcan.pl" -> relyingParty(request.method!!, url)
                else -> MockResponse().setResponseCode(500)
            }
        }

        private fun portal(method: String, path: String): MockResponse = when {
            method == "GET" && path == "/logowanie" -> if (loginPageError) MockResponse().setResponseCode(503) else page(fixture("login-page.html"))
            method == "POST" && path == "/Account/QueryUserInfo" -> json(fixture("query-user-info-nocaptcha.json"))
            method == "POST" && path == "/logowanie" -> if (acceptPassword) {
                portalLoggedIn = true
                redirect("/dostep-do-dziennika/")
            } else {
                page(fixture("login-bad-password.html"))
            }

            path == "/dostep-do-dziennika/" -> page(fixture("dostep-do-dziennika.html"))
            path == "/dziennik" -> redirect("${UCZEN}Start?profil=3fb3c253-d84e-49a1-d78d-1ff0aaa9cff4")
            path == "/fs/ls" -> if (portalLoggedIn) page(fixture("fs-ls-eduvulcan-form.html")) else redirect("https://eduvulcan.pl/logowanie?ReturnUrl=%2Ffs%2Fls")
            else -> MockResponse().setResponseCode(404)
        }

        private fun sts(method: String, url: HttpUrl): MockResponse {
            if (method == "GET") {
                lastRp = if (url.queryParameter("wtrealm").orEmpty().contains("wiadomosci")) "wiadomosci" else "uczen"
                return redirect("https://eduvulcan.pl/fs/ls?wa=wsignin1.0&wtrealm=${STS.replace(":", "%3A").replace("/", "%2F")}")
            }
            return page(fixture(if (lastRp == "wiadomosci") "fs-ls-wiadomosci-form.html" else "fs-ls-form.html"))
        }

        private fun relyingParty(method: String, url: HttpUrl): MockResponse {
            val host = url.host
            val messages = host.startsWith("wiadomosci.")
            val path = url.encodedPath
            val loggedIn = host in rpLoggedIn
            val toLogin = redirect("/warszawa/Account/Login?returnUrl=%2Fwarszawa%2F${if (messages) "App" else "Start"}")
            return when {
                path == "/warszawa/Account/Login" && method == "GET" -> redirect(
                    "$STS?wa=wsignin1.0&wtrealm=${"https://$host/warszawa/Account/Login".replace(":", "%3A").replace("/", "%2F")}",
                )
                path == "/warszawa/Account/Login" && method == "POST" -> {
                    rpLoggedIn += host
                    redirect(if (messages) "/warszawa/App" else "/warszawa/Start")
                }

                path == "/warszawa/Start" -> if (loggedIn) redirect("/warszawa/App/S0VZ/tablica") else toLogin
                path == "/warszawa/App/S0VZ/tablica" -> if (loggedIn) page(fixture("uczen-app.html")) else toLogin
                path == "/warszawa/App" -> if (loggedIn) page(fixture("messages-app.html")) else toLogin
                path.startsWith("/warszawa/api/") -> {
                    if (!loggedIn || apiAlwaysExpired) {
                        expiredGate?.let {
                            it.countDown()
                            it.await(10, TimeUnit.SECONDS)
                        }
                        toLogin
                    } else if (path == "/warszawa/api/Context") {
                        if (contextWithoutPupilsOnce) {
                            contextWithoutPupilsOnce = false
                            json("""{"config":{}}""")
                        } else {
                            json(fixture("context.json"))
                        }
                    } else {
                        json(JSON_OK)
                    }
                }

                else -> MockResponse().setResponseCode(404)
            }
        }

        private fun page(body: String) = MockResponse().setHeader("Content-Type", "text/html; charset=utf-8").setBody(body)

        private fun json(body: String) = MockResponse().setHeader("Content-Type", "application/json; charset=utf-8").setBody(body)

        private fun redirect(location: String) = MockResponse().setResponseCode(302).setHeader("Location", location)
    }

    private val server = MockWebServer()
    private val fake = FakeEduVulcan().also { server.dispatcher = it }
    private val session = EduVulcanSession()
    private val cookieJar = JavaNetCookieJar(CookieManager(null, CookiePolicy.ACCEPT_ALL))

    private val loginClient = OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .cookieJar(cookieJar)
        .addInterceptor(EduVulcanHttpErrorInterceptor())
        .addInterceptor(RouteToMockServer(server))
        .build()

    private val helper = EduVulcanLoginHelper(
        service = Retrofit.Builder()
            .baseUrl("https://eduvulcan.pl/")
            .client(loginClient)
            .addConverterFactory(ScalarsConverterFactory.create())
            .addConverterFactory(Json { ignoreUnknownKeys = true }.asConverterFactory("application/json".toMediaType()))
            .build()
            .create<EduVulcanLoginService>(),
        client = loginClient,
        beforeLogin = session::forgetVParams,
    )

    private val interceptor = AutoLoginInterceptor(
        loginType = Scrapper.LoginType.EDUVULCAN,
        cookieJarCabinet = CookieJarCabinet(),
        notLoggedInCallback = { error("legacy login must not run") },
        fetchModuleCookies = { error("legacy module login must not run") },
        json = Json,
        eduVulcanAutoLogin = EduVulcanAutoLogin(
            session = session,
            login = { helper.login("jan@example.com", "secret") },
            openSession = { helper.openSession(it) },
        ),
    )

    private val apiClient = OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .cookieJar(cookieJar)
        .addInterceptor(interceptor)
        .addInterceptor(HttpErrorInterceptor())
        .addInterceptor(RouteToMockServer(server))
        .build()

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun fixture(name: String): String = EduVulcanSession::class.java.getResource(name)!!.readText()

    /** Marks a session that was established earlier (e.g. at login) and has since expired on the server. */
    private fun seedSession(base: String) {
        session.remember(base.toHttpUrl(), VParam(antiForgeryToken = "old-token", appGuid = "old-guid"))
    }

    private fun get(url: String): String = apiClient.newCall(Request.Builder().url(url).build()).execute().use { it.body!!.string() }

    private fun post(url: String): String = apiClient.newCall(
        Request.Builder().url(url).post("""{"key":"k"}""".toRequestBody("application/json".toMediaType())).build(),
    ).execute().use { it.body!!.string() }

    private fun hits(method: String, host: String, path: String) = fake.hits.filter { it.method == method && it.url.host == host && it.url.encodedPath == path }

    private fun indicesOf(method: String, host: String, path: String) =
        fake.hits.indices.filter { fake.hits[it].method == method && fake.hits[it].url.host == host && fake.hits[it].url.encodedPath == path }

    private fun passwordPosts() = hits("POST", "eduvulcan.pl", "/logowanie").size

    @Test
    fun autoLogin_reloginsOnceThenSucceeds() {
        seedSession(UCZEN)

        assertEquals(JSON_OK, get("${UCZEN}api/Oceny?key=k"))

        assertEquals(1, passwordPosts())
        val api = indicesOf("GET", "uczen.eduvulcan.pl", "/warszawa/api/Oceny")
        assertEquals(2, api.size)
        val loginIndex = indicesOf("POST", "eduvulcan.pl", "/logowanie").single()
        assertTrue(api[0] < loginIndex && loginIndex < api[1])
    }

    @Test
    fun autoLogin_reloginsOnceThenFails() {
        seedSession(UCZEN)
        fake.apiAlwaysExpired = true

        try {
            get("${UCZEN}api/Oceny?key=k")
            fail("expected NotLoggedInException")
        } catch (e: NotLoggedInException) {
            assertFalse(e.message.orEmpty().contains("secret"))
        }

        assertEquals(1, passwordPosts())
        assertEquals(2, hits("GET", "uczen.eduvulcan.pl", "/warszawa/api/Oceny").size)
    }

    @Test
    fun autoLogin_ssoRehopWithoutPassword() {
        seedSession(UCZEN)
        fake.portalLoggedIn = true

        assertEquals(JSON_OK, get("${UCZEN}api/Oceny?key=k"))

        assertEquals(0, passwordPosts())
        assertEquals(0, hits("GET", "eduvulcan.pl", "/logowanie").size)
        assertEquals(1, hits("POST", "uczen.eduvulcan.pl", "/warszawa/Account/Login").size)
        assertEquals(1, hits("GET", "uczen.eduvulcan.pl", "/warszawa/App/S0VZ/tablica").size)
        assertEquals(2, hits("GET", "uczen.eduvulcan.pl", "/warszawa/api/Oceny").size)
    }

    @Test
    fun autoLogin_concurrentRequestsShareOneLogin() = runBlocking {
        seedSession(UCZEN)
        fake.expiredGate = CountDownLatch(5)

        val results = List(5) { i ->
            async(Dispatchers.IO) { get("${UCZEN}api/Endpoint$i?key=k") }
        }.awaitAll()

        assertEquals(List(5) { JSON_OK }, results)
        assertEquals(1, passwordPosts())
        // One landing on the login page at the end of the failed re-hop, one by login() itself.
        assertEquals(2, hits("GET", "eduvulcan.pl", "/logowanie").size)
        // Waiters reuse the new session: exactly one SSO chain, no re-hop of their own.
        assertEquals(1, hits("POST", "uczen.eduvulcan.pl", "/warszawa/Account/Login").size)
        assertEquals(1, hits("GET", "uczen.eduvulcan.pl", "/warszawa/App/S0VZ/tablica").size)
        assertEquals(10, fake.hits.count { it.url.host == "uczen.eduvulcan.pl" && it.url.encodedPath.startsWith("/warszawa/api/") })
    }

    @Test
    fun autoLogin_failedReloginIsNotRepeatedByWaiters() = runBlocking {
        seedSession(UCZEN)
        fake.acceptPassword = false
        fake.expiredGate = CountDownLatch(5)

        val results = List(5) { i ->
            async(Dispatchers.IO) { runCatching { get("${UCZEN}api/Endpoint$i?key=k") } }
        }.awaitAll()

        assertTrue(results.all { it.exceptionOrNull() is IOException })
        assertEquals(1, results.count { it.exceptionOrNull() is BadCredentialsException })
        assertEquals(1, passwordPosts())
        assertEquals(5, fake.hits.count { it.url.encodedPath.startsWith("/warszawa/api/") })
    }

    @Test
    fun autoLogin_rejectedLoginIsNotRepeatedBySequentialRequests() {
        seedSession(UCZEN)
        fake.acceptPassword = false

        val first = runCatching { get("${UCZEN}api/Oceny?key=k") }.exceptionOrNull()
        val second = runCatching { get("${UCZEN}api/Uwagi?key=k") }.exceptionOrNull()
        val messages = runCatching { get("${WIADOMOSCI}api/Skrzynki") }.exceptionOrNull()

        assertTrue("$first", first is BadCredentialsException)
        assertTrue("$second", second is BadCredentialsException)
        assertTrue("$messages", messages is BadCredentialsException)
        assertEquals(1, passwordPosts())
        // The later requests are refused before anything is sent.
        assertEquals(0, hits("GET", "uczen.eduvulcan.pl", "/warszawa/api/Uwagi").size)
        assertEquals(0, hits("GET", "wiadomosci.eduvulcan.pl", "/warszawa/api/Skrzynki").size)
    }

    @Test
    fun autoLogin_rejectionClearedByNewCredentials() {
        seedSession(UCZEN)
        fake.acceptPassword = false
        assertTrue(runCatching { get("${UCZEN}api/Oceny?key=k") }.exceptionOrNull() is BadCredentialsException)

        // What the Scrapper email/password setters do.
        session.forgetVParams()
        session.clearLoginRejection()
        fake.acceptPassword = true

        assertEquals(JSON_OK, get("${UCZEN}api/Oceny?key=k"))
        assertEquals(2, passwordPosts())
    }

    @Test
    fun autoLogin_transientErrorIsNotSticky() {
        seedSession(UCZEN)
        fake.loginPageError = true
        assertTrue(runCatching { get("${UCZEN}api/Oceny?key=k") }.exceptionOrNull() is IOException)
        assertNull(session.loginRejection)

        fake.loginPageError = false
        assertEquals(JSON_OK, get("${UCZEN}api/Oceny?key=k"))
        assertEquals(1, passwordPosts())
    }

    @Test
    fun autoLogin_messagesHostInitialisesApp() {
        seedSession(WIADOMOSCI)

        assertEquals(JSON_OK, get("${WIADOMOSCI}api/Skrzynki"))

        assertEquals(1, passwordPosts())
        val api = indicesOf("GET", "wiadomosci.eduvulcan.pl", "/warszawa/api/Skrzynki")
        assertEquals(2, api.size)
        val appInit = indicesOf("GET", "wiadomosci.eduvulcan.pl", "/warszawa/App").last()
        val loginIndex = indicesOf("POST", "eduvulcan.pl", "/logowanie").single()
        assertTrue(appInit > loginIndex)
        assertTrue(api[1] > appInit)
        api.map { fake.hits[it] }.forEach {
            assertEquals("XMLHttpRequest", it.headers["X-Requested-With"])
            assertEquals("${WIADOMOSCI}App", it.headers["Referer"])
        }
    }

    @Test
    fun vparam_headersOnPost() {
        fake.portalLoggedIn = true

        assertEquals(JSON_OK, post("${UCZEN}api/SzczesliwyNumerTablica"))
        assertEquals(JSON_OK, get("${UCZEN}api/SzczesliwyNumerTablica?key=k"))

        // No VParam was known: the session was opened (SSO re-hop, no password) before the POST went out.
        assertEquals(0, passwordPosts())
        val appPage = indicesOf("GET", "uczen.eduvulcan.pl", "/warszawa/App/S0VZ/tablica").single()
        val postIndex = indicesOf("POST", "uczen.eduvulcan.pl", "/warszawa/api/SzczesliwyNumerTablica").single()
        assertTrue(appPage < postIndex)
        val postHit = fake.hits[postIndex]
        assertEquals(UCZEN_TOKEN, postHit.headers["X-V-RequestVerificationToken"])
        assertEquals(UCZEN_GUID, postHit.headers["X-V-AppGuid"])

        val getHit = hits("GET", "uczen.eduvulcan.pl", "/warszawa/api/SzczesliwyNumerTablica").single()
        assertNull(getHit.headers["X-V-RequestVerificationToken"])
        assertNull(getHit.headers["X-V-AppGuid"])
        assertNull(getHit.headers["X-Requested-With"])
    }

    @Test
    fun autoLogin_contextWithoutPupilsTriggersRelogin() {
        seedSession(UCZEN)
        fake.portalLoggedIn = true
        fake.rpLoggedIn += "uczen.eduvulcan.pl"
        fake.contextWithoutPupilsOnce = true

        assertTrue(get("${UCZEN}api/Context").contains("\"uczniowie\""))

        assertEquals(2, hits("GET", "uczen.eduvulcan.pl", "/warszawa/api/Context").size)
        assertEquals(1, hits("GET", "uczen.eduvulcan.pl", "/warszawa/Start").size)
        assertEquals(0, passwordPosts())
    }

    @Test
    fun autoLogin_otherHostsPassThrough() {
        fake.portalLoggedIn = true

        val code = apiClient.newCall(Request.Builder().url("https://eduvulcan.pl/dostep-do-dziennika/").build()).execute().use { it.code }

        assertEquals(200, code)
        assertEquals(1, fake.hits.size)
    }
}

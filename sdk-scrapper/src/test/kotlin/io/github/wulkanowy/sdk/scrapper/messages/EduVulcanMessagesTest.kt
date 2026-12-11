package io.github.wulkanowy.sdk.scrapper.messages

import io.github.wulkanowy.sdk.scrapper.CookieJarCabinet
import io.github.wulkanowy.sdk.scrapper.Scrapper
import io.github.wulkanowy.sdk.scrapper.eduvulcan.EduVulcanAutoLogin
import io.github.wulkanowy.sdk.scrapper.eduvulcan.EduVulcanSession
import io.github.wulkanowy.sdk.scrapper.eduvulcan.SessionResult
import io.github.wulkanowy.sdk.scrapper.exception.VulcanClientError
import io.github.wulkanowy.sdk.scrapper.interceptor.AutoLoginInterceptor
import io.github.wulkanowy.sdk.scrapper.interceptor.HttpErrorInterceptor
import io.github.wulkanowy.sdk.scrapper.login.UrlGenerator
import io.github.wulkanowy.sdk.scrapper.repository.MessagesRepository
import io.github.wulkanowy.sdk.scrapper.service.MessagesService
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.JavaNetCookieJar
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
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
import java.net.CookieManager
import java.net.CookiePolicy
import java.util.Collections

/**
 * [MessagesRepository] under `EDUVULCAN`, against a fake `wiadomosci.eduvulcan.pl/warszawa/`. The real `EDUVULCAN`
 * [AutoLoginInterceptor] sits in the client; its session opening is stubbed with the captured `/App` page, so VParam
 * headers come from `messages-app.html`. Requests go to the real https URL and are routed to the [MockWebServer].
 */
class EduVulcanMessagesTest {

    private companion object {
        const val ORIGINAL_URL = "X-Test-Original-Url"
        const val WIADOMOSCI = "https://wiadomosci.eduvulcan.pl/warszawa/"
        const val MAILBOX = "85df9e42-2280-3326-f281-27fa3574d184"
        const val TOKEN = "DyBEhm4hEkVxDpUAE8UPVlB4Yr5Z4pAJmR4p6HxAiFgQIUvPzbXiUYSOMthOWTuuD8lVHl11ZRt3x6kNY8L61AVvzG3yfBlXi5D0-0JKhyUQXlnErBVVSs99C8EhKMy0xxguQr4"
        const val GUID = "3c794fb0a8bedfbaa130991da7243d72"
    }

    private class RouteToMockServer(private val server: MockWebServer) : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            val original = chain.request()
            val target = original.url.newBuilder().scheme("http").host(server.hostName).port(server.port).build()
            return chain.proceed(original.newBuilder().url(target).header(ORIGINAL_URL, original.url.toString()).build())
        }
    }

    private class Hit(val method: String, val url: HttpUrl, val body: String, val headers: Map<String, String?>)

    private inner class FakeMessages : Dispatcher() {
        /** Number of inbox requests answered with HTTP 409 before a 200. */
        @Volatile var inboxConflicts = 0

        val hits: MutableList<Hit> = Collections.synchronizedList(mutableListOf())

        override fun dispatch(request: RecordedRequest): MockResponse {
            val url = request.getHeader(ORIGINAL_URL)!!.toHttpUrl()
            hits += Hit(
                method = request.method!!,
                url = url,
                body = request.body.readUtf8(),
                headers = listOf("X-V-RequestVerificationToken", "X-V-AppGuid", "X-Requested-With", "Referer").associateWith { request.getHeader(it) },
            )
            if (url.host != "wiadomosci.eduvulcan.pl") return MockResponse().setResponseCode(500)
            return when ("${request.method} ${url.encodedPath}") {
                "GET /warszawa/api/Skrzynki" -> json(fixture("skrzynki.json"))
                "GET /warszawa/api/OdebraneSkrzynka", "GET /warszawa/api/Odebrane" -> if (inboxConflicts > 0) {
                    inboxConflicts--
                    MockResponse().setResponseCode(409)
                } else {
                    json(fixture("odebrane.json"))
                }

                "GET /warszawa/api/WiadomoscSzczegoly" -> json(fixture("wiadomosc-szczegoly.json"))
                "PUT /warszawa/api/WiadomoscSzczegoly",
                "POST /warszawa/api/WiadomoscNowa",
                "POST /warszawa/api/MoveTrash",
                "POST /warszawa/api/Delete",
                "POST /warszawa/api/RestoreTrash",
                -> MockResponse().setResponseCode(204)

                else -> MockResponse().setResponseCode(404)
            }
        }

        private fun json(body: String) = MockResponse().setHeader("Content-Type", "application/json; charset=utf-8").setBody(body)
    }

    private val server = MockWebServer()
    private val fake = FakeMessages().also { server.dispatcher = it }
    private val session = EduVulcanSession()
    private val openedSessions = Collections.synchronizedList(mutableListOf<String>())

    private val interceptor = AutoLoginInterceptor(
        loginType = Scrapper.LoginType.EDUVULCAN,
        cookieJarCabinet = CookieJarCabinet(),
        notLoggedInCallback = { error("legacy login must not run") },
        fetchModuleCookies = { error("legacy module login must not run") },
        json = Json,
        eduVulcanAutoLogin = EduVulcanAutoLogin(
            session = session,
            login = { error("password login must not run") },
            openSession = {
                openedSessions += it
                SessionResult.Ok(it, fixture("messages-app.html"))
            },
        ),
    )

    private val client = OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .cookieJar(JavaNetCookieJar(CookieManager(null, CookiePolicy.ACCEPT_ALL)))
        .addInterceptor(interceptor)
        .addInterceptor(HttpErrorInterceptor())
        .addInterceptor(RouteToMockServer(server))
        .build()

    private val repo = MessagesRepository(
        api = Retrofit.Builder()
            .baseUrl(WIADOMOSCI)
            .client(client)
            .addConverterFactory(ScalarsConverterFactory.create())
            .addConverterFactory(Json { ignoreUnknownKeys = true }.asConverterFactory("application/json".toMediaType()))
            .build()
            .create<MessagesService>(),
        urlGenerator = UrlGenerator(schema = "https", host = "eduvulcan.pl", domainSuffix = "", symbol = "warszawa", schoolId = "", isEduVulcan = true),
    )

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun fixture(name: String): String = EduVulcanSession::class.java.getResource(name)!!.readText()

    private fun hits(method: String, path: String) = fake.hits.filter { it.method == method && it.url.encodedPath == "/warszawa/$path" }

    private fun assertNoLegacyModuleLogin() {
        assertTrue(fake.hits.none { it.url.encodedPath.contains("LoginEndpoint", ignoreCase = true) })
    }

    private fun assertVParamHeaders(hit: Hit) {
        assertEquals(TOKEN, hit.headers["X-V-RequestVerificationToken"])
        assertEquals(GUID, hit.headers["X-V-AppGuid"])
        assertEquals("XMLHttpRequest", hit.headers["X-Requested-With"])
        assertEquals("${WIADOMOSCI}App", hit.headers["Referer"])
    }

    @Test
    fun mailboxes_parse() = runTest {
        val mailboxes = repo.getMailboxes()

        assertEquals(2, mailboxes.size)
        with(mailboxes[0]) {
            assertEquals(MAILBOX, globalKey)
            assertEquals("Kowalski Jan - U - (SZKB)", fullName)
            assertEquals("Kowalski Jan", userName)
            assertEquals(RecipientType.STUDENT, type)
            assertEquals("SZKB", schoolNameShort)
        }
        assertEquals("931b1578-e15c-6ae8-9973-105691f6e590", mailboxes[1].globalKey)
        assertEquals("SZK", mailboxes[1].schoolNameShort)

        assertEquals(listOf("${WIADOMOSCI}App"), openedSessions)
        val get = hits("GET", "api/Skrzynki").single()
        assertEquals("XMLHttpRequest", get.headers["X-Requested-With"])
        assertNull(get.headers["X-V-RequestVerificationToken"])
        assertNoLegacyModuleLogin()
    }

    @Test
    fun received_parse() = runTest {
        val messages = repo.getReceivedMessages(MAILBOX)

        assertEquals(50, messages.size)
        assertEquals(messages.sortedBy { it.date }, messages)
        with(messages.last()) {
            assertEquals("5f1dff4a-2e76-18af-60e6-cdcee923fc70", apiGlobalKey)
            assertEquals("Agnieszka Stępień [Za] - P - (SZKB)", correspondents)
            assertEquals("Wiadomość testowa 167", subject)
            assertEquals(java.time.LocalDateTime.of(2026, 12, 7, 21, 24, 44, 640_000_000), date)
            assertEquals("Kowalski Jan - U - (SZKB)", mailbox)
            assertFalse(isRead)
            assertFalse(isAttachments)
            assertEquals(9106230, id)
        }

        val url = hits("GET", "api/OdebraneSkrzynka").single().url
        assertEquals(MAILBOX, url.queryParameter("globalKeySkrzynka"))
        assertEquals("0", url.queryParameter("idLastWiadomosc"))
        assertEquals("50", url.queryParameter("pageSize"))
        assertTrue(hits("GET", "api/Odebrane").isEmpty())
        assertNoLegacyModuleLogin()
    }

    @Test
    fun received_withoutMailboxKeyUsesOdebrane() = runTest {
        assertEquals(50, repo.getReceivedMessages(null).size)

        assertEquals(1, hits("GET", "api/Odebrane").size)
        assertTrue(hits("GET", "api/OdebraneSkrzynka").isEmpty())
    }

    @Test
    fun received_409RetriedOnce() = runTest {
        fake.inboxConflicts = 1

        val messages = repo.getReceivedMessages(MAILBOX)

        assertEquals(50, messages.size)
        assertEquals(2, hits("GET", "api/OdebraneSkrzynka").size)
        assertEquals(2_000L, testScheduler.currentTime)
    }

    @Test
    fun received_409TwiceThrows() = runTest {
        fake.inboxConflicts = 2

        try {
            repo.getReceivedMessages(MAILBOX)
            fail("expected VulcanClientError")
        } catch (e: VulcanClientError) {
            assertEquals(409, e.httpCode)
        }

        assertEquals(2, hits("GET", "api/OdebraneSkrzynka").size)
        assertEquals(2_000L, testScheduler.currentTime)
    }

    @Test
    fun details_markAsReadPutsApiGlobalKey() = runTest {
        val details = repo.getMessageDetails("5f1dff4a-2e76-18af-60e6-cdcee923fc70", markAsRead = true)

        assertEquals("Wiadomość testowa 167", details.subject)
        assertEquals(9106230, details.id)
        assertTrue(details.content.startsWith("<p>"))

        val put = hits("PUT", "api/WiadomoscSzczegoly").single()
        assertEquals("5f1dff4a-2e76-18af-60e6-cdcee923fc70", Json.parseToJsonElement(put.body).jsonObject["apiGlobalKey"]!!.jsonPrimitive.content)
        assertVParamHeaders(put)
        assertNoLegacyModuleLogin()
    }

    @Test
    fun send_postsWiadomoscNowa() = runTest {
        val recipients = listOf("11111111-2222-3333-4444-555555555555", "66666666-7777-8888-9999-000000000000")

        repo.sendMessage(subject = "Temat testowy", content = "Treść", recipients = recipients, senderMailboxId = MAILBOX)

        val post = hits("POST", "api/WiadomoscNowa").single()
        val body = Json.parseToJsonElement(post.body).jsonObject
        assertEquals("Temat testowy", body["tytul"]!!.jsonPrimitive.content)
        assertEquals(recipients, body["adresaciSkrzynkiGlobalKeys"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals(MAILBOX, body["nadawcaSkrzynkaGlobalKey"]!!.jsonPrimitive.content)
        assertVParamHeaders(post)
        assertNoLegacyModuleLogin()
    }

    @Test
    fun delete_and_restore() = runTest {
        val keys = listOf("5f1dff4a-2e76-18af-60e6-cdcee923fc70")

        repo.deleteMessages(keys, removeForever = false)
        repo.deleteMessages(keys, removeForever = true)
        repo.restoreFromTrash(keys)

        listOf("api/MoveTrash", "api/Delete", "api/RestoreTrash").forEach { path ->
            val hit = hits("POST", path).single()
            assertEquals(keys, Json.parseToJsonElement(hit.body).jsonArray.map { it.jsonPrimitive.content })
            assertVParamHeaders(hit)
        }
        assertNoLegacyModuleLogin()
    }
}

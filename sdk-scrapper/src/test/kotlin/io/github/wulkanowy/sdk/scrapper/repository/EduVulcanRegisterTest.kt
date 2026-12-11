package io.github.wulkanowy.sdk.scrapper.repository

import io.github.wulkanowy.sdk.scrapper.Scrapper
import io.github.wulkanowy.sdk.scrapper.eduvulcan.EduVulcanDiary
import io.github.wulkanowy.sdk.scrapper.eduvulcan.EduVulcanLoginHelper
import io.github.wulkanowy.sdk.scrapper.eduvulcan.EduVulcanSession
import io.github.wulkanowy.sdk.scrapper.eduvulcan.SessionResult
import io.github.wulkanowy.sdk.scrapper.exception.NoDiaryAccessException
import io.github.wulkanowy.sdk.scrapper.exception.StudentGraduateException
import io.github.wulkanowy.sdk.scrapper.register.ContextResponse
import io.github.wulkanowy.sdk.scrapper.register.RegisterStudent
import io.github.wulkanowy.sdk.scrapper.service.StudentPlusService
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import retrofit2.converter.scalars.ScalarsConverterFactory
import retrofit2.create
import java.util.Collections

class EduVulcanRegisterTest {

    private companion object {
        const val ORIGINAL_URL = "X-Test-Original-Url"
        const val PASSWORD = "s3cret-pass"
        val APP_HTML: String = EduVulcanSession::class.java.getResource("uczen-app.html")!!.readText()
    }

    private class RouteToMockServer(private val server: MockWebServer) : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            val original = chain.request()
            val target = original.url.newBuilder().scheme("http").host(server.hostName).port(server.port).build()
            return chain.proceed(original.newBuilder().url(target).header(ORIGINAL_URL, original.url.toString()).build())
        }
    }

    private val server = MockWebServer()
    private val requested: MutableList<HttpUrl> = Collections.synchronizedList(mutableListOf())

    /** `host/city/api/Name` to response; anything else is a 404. */
    private val apiResponses = mutableMapOf<String, () -> MockResponse>()

    private val session = EduVulcanSession()
    private val helper = mockk<EduVulcanLoginHelper>()

    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val url = request.getHeader(ORIGINAL_URL)!!.toHttpUrl()
                requested += url
                return apiResponses["${url.host}${url.encodedPath}"]?.invoke() ?: MockResponse().setResponseCode(404)
            }
        }
    }

    private val studentPlus: StudentPlusService = Retrofit.Builder()
        .baseUrl("https://uczen.eduvulcan.pl/warszawa/")
        .client(OkHttpClient.Builder().addInterceptor(RouteToMockServer(server)).build())
        .addConverterFactory(ScalarsConverterFactory.create())
        .addConverterFactory(Json { ignoreUnknownKeys = true }.asConverterFactory("application/json".toMediaType()))
        .build()
        .create()

    private val repository = EduVulcanRegisterRepository(
        email = "jan.kowalski@example.com",
        password = PASSWORD,
        loginHelper = helper,
        studentPlus = studentPlus,
        session = session,
    )

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun fixture(name: String): String = EduVulcanSession::class.java.getResource(name)!!.readText()

    private fun json(body: String) = MockResponse().setHeader("Content-Type", "application/json; charset=utf-8").setBody(body)

    private fun diary(domain: String, city: String) = EduVulcanDiary(domain, city).apply {
        startUrl = "https://uczen.$domain/$city/Start?profil=3fb3c253-d84e-49a1-d78d-1ff0aaa9cff4"
    }

    private fun stubSessions(vararg diaries: EduVulcanDiary, inactive: Set<String> = emptySet()) {
        coEvery { helper.login(any(), any()) } returns diaries.toList()
        diaries.forEach { diary ->
            coEvery { helper.openSession(diary.startUrl) } returns when (diary.symbol) {
                in inactive -> SessionResult.Inactive("https://uczen.${diary.domain}/${diary.symbol}/End/NieaktywnyUczen")
                else -> SessionResult.Ok("https://uczen.${diary.domain}/${diary.symbol}/App/S0VZ/tablica", APP_HTML)
            }
        }
    }

    private fun singleChildContext(): String {
        val all = Json.parseToJsonElement(fixture("context.json")).jsonObject
        return JsonObject(mapOf("uczniowie" to JsonArray(all["uczniowie"]!!.jsonArray.take(1)))).toString()
    }

    private fun students(user: io.github.wulkanowy.sdk.scrapper.register.RegisterUser) =
        user.symbols.flatMap { it.schools }.flatMap { it.subjects }.filterIsInstance<RegisterStudent>()

    @Test
    fun eduVulcanUser_singleChild() = runBlocking {
        stubSessions(diary("eduvulcan.pl", "warszawa"))
        apiResponses["uczen.eduvulcan.pl/warszawa/api/Context"] = { json(singleChildContext()) }
        apiResponses["uczen.eduvulcan.pl/warszawa/api/OkresyKlasyfikacyjne"] = { json(fixture("okresy.json")) }

        val user = repository.getStudentsEduVulcan()

        assertEquals(Scrapper.LoginType.EDUVULCAN, user.loginType)
        assertEquals("https://eduvulcan.pl", user.baseUrl)
        assertEquals("jan.kowalski@example.com", user.email)
        val symbol = user.symbols.single()
        assertEquals("warszawa", symbol.symbol)
        assertNull(symbol.error)
        val student = students(user).single()
        assertEquals("Jan", student.studentName)
        assertEquals("Kowalski", student.studentSurname)
        assertTrue(student.isEduOne)
        assertEquals(2, student.semesters.size)
        assertEquals(44722, student.semesters.first().diaryId)
        assertEquals(1, symbol.schools.size)
        // The session opened for discovery is reused by the API calls (no second re-hop)
        assertNotNull(session.state("uczen.eduvulcan.pl/warszawa").vParam)
        assertFalse(requested.any { it.encodedPath.contains("Account/Login") })
    }

    @Test
    fun eduVulcanUser_multipleDiariesAndInactiveSkipped() = runBlocking {
        stubSessions(diary("eduvulcan.pl", "warszawa"), diary("eduvulcan.pl", "krakow"), inactive = setOf("krakow"))
        apiResponses["uczen.eduvulcan.pl/warszawa/api/Context"] = { json(fixture("context-parent-two-children.json")) }
        apiResponses["uczen.eduvulcan.pl/warszawa/api/OkresyKlasyfikacyjne"] = { json(fixture("okresy.json")) }

        val user = repository.getStudentsEduVulcan()

        assertEquals(listOf("warszawa", "krakow"), user.symbols.map { it.symbol })
        assertEquals(2, students(user).size)
        assertEquals(setOf("Jan", "Zofia"), students(user).map { it.studentName }.toSet())
        assertTrue(students(user).all { it.isParent })
        val krakow = user.symbols.single { it.symbol == "krakow" }
        assertTrue(krakow.error is StudentGraduateException)
        assertTrue(krakow.schools.isEmpty())
        assertNull(user.symbols.single { it.symbol == "warszawa" }.error)
        assertTrue(requested.none { it.encodedPath.startsWith("/krakow/") })
    }

    @Test
    fun eduVulcanUser_failingDiaryDoesNotFailOthers() = runBlocking {
        stubSessions(diary("eduvulcan.pl", "warszawa"), diary("eduvulcan.pl", "gdansk"))
        apiResponses["uczen.eduvulcan.pl/warszawa/api/Context"] = { json(singleChildContext()) }
        apiResponses["uczen.eduvulcan.pl/warszawa/api/OkresyKlasyfikacyjne"] = { json(fixture("okresy.json")) }
        apiResponses["uczen.eduvulcan.pl/gdansk/api/Context"] = { MockResponse().setResponseCode(500).setBody("secret body $PASSWORD") }

        val user = repository.getStudentsEduVulcan()

        assertEquals(1, students(user).size)
        val error = user.symbols.single { it.symbol == "gdansk" }.error
        assertNotNull(error)
        assertFalse(error!!.message.orEmpty().contains(PASSWORD))
    }

    @Test
    fun eduVulcanUser_inactiveChildInContextIsSkipped() = runBlocking {
        stubSessions(diary("eduvulcan.pl", "warszawa"))
        val context = Json.parseToJsonElement(fixture("context-parent-two-children.json")).jsonObject
        val withInactive = JsonObject(
            mapOf(
                "uczniowie" to JsonArray(
                    context["uczniowie"]!!.jsonArray.mapIndexed { i, child ->
                        if (i == 1) JsonObject(child.jsonObject + ("aktywny" to JsonPrimitive(false))) else child
                    },
                ),
            ),
        )
        apiResponses["uczen.eduvulcan.pl/warszawa/api/Context"] = { json(withInactive.toString()) }
        apiResponses["uczen.eduvulcan.pl/warszawa/api/OkresyKlasyfikacyjne"] = { json(fixture("okresy.json")) }

        val user = repository.getStudentsEduVulcan()

        assertEquals(listOf("Jan"), students(user).map { it.studentName })
    }

    @Test
    fun eduVulcanUser_diaryPageWithoutVParamIsAnError() = runBlocking {
        val diary = diary("eduvulcan.pl", "warszawa")
        coEvery { helper.login(any(), any()) } returns listOf(diary)
        coEvery { helper.openSession(diary.startUrl) } returns SessionResult.Ok("https://uczen.eduvulcan.pl/warszawa/Start", "<html>no params</html>")

        val user = repository.getStudentsEduVulcan()

        assertNotNull(user.symbols.single().error)
        assertTrue(students(user).isEmpty())
        assertTrue(requested.isEmpty())
    }

    @Test
    fun eduVulcanUser_noDiariesPropagates() {
        coEvery { helper.login(any(), any()) } throws NoDiaryAccessException("No diary is available on this eduVULCAN account")

        try {
            runBlocking { repository.getStudentsEduVulcan() }
            fail("expected NoDiaryAccessException")
        } catch (e: NoDiaryAccessException) {
            assertFalse(e.message.orEmpty().contains(PASSWORD))
        }
    }

    @Test
    fun context_toleratesMissingOptionalFields() {
        val context = Json.parseToJsonElement(fixture("context.json")).jsonObject
        val stripped = JsonObject(
            mapOf(
                "unknownTopLevel" to JsonPrimitive(true),
                "uczniowie" to JsonArray(
                    context["uczniowie"]!!.jsonArray.map { child ->
                        val obj = child.jsonObject
                        JsonObject(
                            obj - setOf("config", "isDydaktyka", "jednostkaGodzinaOd", "jednostkaGodzinaDo", "dziennikDataOd", "dziennikDataDo", "globalKeySkrzynka", "oddzial", "jednostka") +
                                ("someNewField" to JsonPrimitive("x")),
                        )
                    },
                ),
            ),
        )

        val parsed = Json { ignoreUnknownKeys = true }.decodeFromString<ContextResponse>(stripped.toString())

        assertEquals(2, parsed.students.size)
        assertEquals("Jan Kowalski", parsed.students.first().studentName)
        assertFalse(parsed.students.first().config.isDydaktyka)
        assertEquals("", parsed.students.first().className)
    }

    @Test
    fun context_requiresKeyDiaryAndName() {
        val json = Json { ignoreUnknownKeys = true }
        try {
            json.decodeFromString<ContextResponse>("""{"uczniowie":[{"idDziennik":1,"uczen":"A B"}]}""")
            fail("key is required")
        } catch (_: kotlinx.serialization.SerializationException) {
        }
        assertEquals(1, json.decodeFromString<ContextResponse>("""{"uczniowie":[{"key":"MS0xLTEtMQ==","idDziennik":1,"uczen":"A B"}]}""").students.size)
    }
}

package io.github.wulkanowy.sdk.scrapper.repository

import io.github.wulkanowy.sdk.scrapper.BaseLocalTest
import io.github.wulkanowy.sdk.scrapper.eduvulcan.EduVulcanParserTest
import io.github.wulkanowy.sdk.scrapper.home.LuckyNumber
import io.github.wulkanowy.sdk.scrapper.register.RegisterTest
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StudentPlusLuckyNumberTest : BaseLocalTest() {

    private fun luckyNumber(post: MockResponse, get: (okhttp3.mockwebserver.MockWebServer) -> Unit): LuckyNumber? = runBlocking {
        getStudentPlusRepo {
            it.enqueue("Context-all-enabled.json", RegisterTest::class.java)
            it.enqueue(post)
            get(it)
        }.getLuckyNumber(1, 2, 3)
    }

    private val noContent get() = MockResponse().setResponseCode(204)

    @Test
    fun luckyNumber_present() {
        val result = luckyNumber(noContent) { it.enqueue("szczesliwy-numer.json", EduVulcanParserTest::class.java) }

        assertEquals(LuckyNumber(unitName = "", school = "", number = 13), result)
    }

    @Test
    fun luckyNumber_zeroMeansNone() {
        assertNull(luckyNumber(noContent) { it.enqueueContent("""{"numer":0}""") })
    }

    @Test
    fun luckyNumber_emptyBody() {
        assertNull(luckyNumber(noContent) { it.enqueueContent("", 204) })
    }

    @Test
    fun luckyNumber_nullBody() {
        assertNull(luckyNumber(noContent) { it.enqueue("szczesliwy-numer-null.json", EduVulcanParserTest::class.java) })
    }

    @Test
    fun luckyNumber_postPrecedesGet() {
        luckyNumber(noContent) { it.enqueueContent("""{"numer":5,"id":1}""") }

        server.takeRequest() // Context
        val post = server.takeRequest()
        val get = server.takeRequest()
        assertEquals("POST", post.method)
        assertEquals("/api/SzczesliwyNumerTablica", post.path)
        assert(post.body.readUtf8().startsWith("""{"key":"""))
        assertEquals("GET", get.method)
        assert(get.path!!.startsWith("/api/SzczesliwyNumerTablica?key="))
    }

    @Test
    fun luckyNumber_failedPostStillGets() {
        val result = luckyNumber(MockResponse().setResponseCode(500)) { it.enqueueContent("""{"numer":5,"id":1}""") }

        assertEquals(5, result?.number)
    }
}

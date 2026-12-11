package io.github.wulkanowy.sdk.scrapper.repository

import io.github.wulkanowy.sdk.scrapper.BaseLocalTest
import io.github.wulkanowy.sdk.scrapper.attendance.Subject
import io.github.wulkanowy.sdk.scrapper.eduvulcan.EduVulcanParserTest
import io.github.wulkanowy.sdk.scrapper.register.RegisterTest
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class StudentPlusSubjectsTest : BaseLocalTest() {

    private fun subjects(body: (okhttp3.mockwebserver.MockWebServer) -> Unit): List<Subject> = runBlocking {
        getStudentPlusRepo {
            it.enqueue("Context-all-enabled.json", RegisterTest::class.java)
            body(it)
        }.getSubjects(1, 2, 3)
    }

    @Test
    fun subjects_passthroughWhenAllPresent() {
        val result = subjects { it.enqueue("przedmioty.json", EduVulcanParserTest::class.java) }

        assertEquals(24, result.size)
        assertEquals(
            listOf(
                -1, 1038, 9544, 1641, 8149, 3300, 2878, 6355, 5722, 3152, 9257, 5910,
                5887, 9395, 2221, 3225, 7015, 9112, 9778, 6044, 3113, 41460, 7822, 8507,
            ),
            result.map { it.value },
        )
        assertEquals(1, result.count { it.value == -1 })
        assertEquals("Wszystkie", result.first().name)
        assertEquals("Język polski", result[1].name)
    }

    @Test
    fun subjects_prependWhenMissing() {
        val result = subjects { it.enqueueContent("""[{"nazwa":"Historia","id":8149}]""") }

        assertEquals(
            listOf(Subject(name = "Wszystkie", value = -1), Subject(name = "Historia", value = 8149)),
            result,
        )
    }

    @Test
    fun subjects_prependWhenEmpty() {
        val result = subjects { it.enqueueContent("[]") }

        assertEquals(listOf(Subject(name = "Wszystkie", value = -1)), result)
    }
}

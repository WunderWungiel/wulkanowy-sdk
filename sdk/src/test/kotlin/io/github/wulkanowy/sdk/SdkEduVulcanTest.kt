package io.github.wulkanowy.sdk

import io.github.wulkanowy.sdk.hebe.Hebe
import io.github.wulkanowy.sdk.scrapper.Scrapper
import io.github.wulkanowy.sdk.scrapper.register.RegisterStudent
import io.github.wulkanowy.sdk.scrapper.register.RegisterSymbol
import io.github.wulkanowy.sdk.scrapper.register.RegisterUnit
import io.github.wulkanowy.sdk.scrapper.register.RegisterUser
import io.mockk.coEvery
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import io.github.wulkanowy.sdk.pojo.RegisterStudent as SdkRegisterStudent

class SdkEduVulcanTest {

    private fun student(id: Int) = RegisterStudent(
        studentId = id,
        studentName = "Jan",
        studentSecondName = "",
        studentSurname = "Kowalski",
        schoolName = "Szkoła",
        schoolNameShort = null,
        className = "1a",
        classId = 0,
        unitId = 1,
        isParent = false,
        semesters = emptyList(),
        isAuthorized = true,
        isEduOne = true,
    )

    @Test
    fun sdk_getStudentsEduVulcan_setsLoginFields() = runTest {
        val scrapper = mockk<Scrapper>(relaxed = true)
        coEvery { scrapper.getStudentsEduVulcan() } returns RegisterUser(
            email = "jan@example.com",
            login = "jan@example.com",
            baseUrl = "https://eduvulcan.pl",
            loginType = Scrapper.LoginType.EDUVULCAN,
            symbols = listOf(
                RegisterSymbol(
                    symbol = "warszawa",
                    error = null,
                    userName = "Jan Kowalski",
                    schools = listOf(
                        RegisterUnit(-1, "1", "Szkoła", "", emptyList(), emptyList(), emptyList(), null, listOf(student(1), student(2))),
                    ),
                ),
                RegisterSymbol(symbol = "krakow", error = IllegalStateException("inactive"), userName = "", schools = emptyList()),
            ),
        )

        val user = Sdk(scrapper, mockk<Hebe>(relaxed = true)).getStudentsEduVulcan("jan@example.com", "secret")

        verify { scrapper.email = "jan@example.com" }
        verify { scrapper.password = "secret" }
        assertEquals(Scrapper.LoginType.EDUVULCAN, user.loginType)
        assertEquals(Sdk.Mode.SCRAPPER, user.loginMode)
        assertEquals("https://eduvulcan.pl", user.scrapperBaseUrl)
        assertEquals(listOf("warszawa", "krakow"), user.symbols.map { it.symbol })
        assertNotNull(user.symbols[1].error)
        val students = user.symbols.flatMap { it.schools }.flatMap { it.subjects }.filterIsInstance<SdkRegisterStudent>()
        assertEquals(2, students.size)
        assertTrue(students.all { it.isEduOne })
        assertEquals(Sdk.ScrapperLoginType.EDUVULCAN, Sdk.ScrapperLoginType.valueOf(user.loginType!!.name))
    }
}

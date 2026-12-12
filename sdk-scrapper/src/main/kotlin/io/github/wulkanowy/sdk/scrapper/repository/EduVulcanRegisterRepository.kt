package io.github.wulkanowy.sdk.scrapper.repository

import io.github.wulkanowy.sdk.scrapper.Scrapper
import io.github.wulkanowy.sdk.scrapper.eduvulcan.EduVulcanDiary
import io.github.wulkanowy.sdk.scrapper.eduvulcan.EduVulcanLoginHelper
import io.github.wulkanowy.sdk.scrapper.eduvulcan.EduVulcanSession
import io.github.wulkanowy.sdk.scrapper.eduvulcan.SessionResult
import io.github.wulkanowy.sdk.scrapper.exception.ScrapperException
import io.github.wulkanowy.sdk.scrapper.exception.StudentGraduateException
import io.github.wulkanowy.sdk.scrapper.login.NotLoggedInException
import io.github.wulkanowy.sdk.scrapper.login.UrlGenerator
import io.github.wulkanowy.sdk.scrapper.register.RegisterStudent
import io.github.wulkanowy.sdk.scrapper.register.RegisterSymbol
import io.github.wulkanowy.sdk.scrapper.register.RegisterUnit
import io.github.wulkanowy.sdk.scrapper.register.RegisterUser
import io.github.wulkanowy.sdk.scrapper.register.mapToRegisterStudent
import io.github.wulkanowy.sdk.scrapper.service.StudentPlusService
import kotlinx.coroutines.CancellationException
import okhttp3.HttpUrl.Companion.toHttpUrl

/**
 * Student discovery for an eduVULCAN account: portal login, then one `/api/Context` per diary (`uczen.{domain}/{city}`).
 *
 * A diary that fails (inactive pupil, expired session, HTTP error) becomes a [RegisterSymbol] with `error` and no
 * students; it never fails the other diaries. Credentials, cookies and tokens are never logged or put into messages here.
 */
internal class EduVulcanRegisterRepository(
    private val email: String,
    private val password: String,
    private val loginHelper: EduVulcanLoginHelper,
    private val studentPlus: StudentPlusService,
    private val session: EduVulcanSession,
) {

    suspend fun getStudentsEduVulcan(): RegisterUser {
        val diaries = loginHelper.login(email, password)
        session.clearLoginRejection()

        return RegisterUser(
            email = email,
            login = email,
            baseUrl = "https://${diaries.first().domain}",
            loginType = Scrapper.LoginType.EDUVULCAN,
            symbols = diaries.map { diary ->
                runCatching { getStudents(diary) }
                    .onFailure { if (it is CancellationException) throw it }
                    .fold(
                        onSuccess = { it.toSymbol(diary, error = null) },
                        onFailure = { emptyList<RegisterStudent>().toSymbol(diary, error = it) },
                    )
            },
        )
    }

    private suspend fun getStudents(diary: EduVulcanDiary): List<RegisterStudent> {
        val landed = when (val result = loginHelper.openSession(diary.startUrl)) {
            is SessionResult.Ok -> result
            is SessionResult.Inactive -> throw StudentGraduateException("eduVULCAN pupil is inactive")
            SessionResult.LoginRequired -> throw NotLoggedInException("eduVULCAN session could not be opened")
        }
        // Hands the landed /App page to the session, so the first API call does not repeat the SSO hop.
        if (!session.rememberAppPage(landed.finalUrl.toHttpUrl(), landed.html)) {
            throw ScrapperException("eduVULCAN diary page has no session parameters")
        }

        val base = UrlGenerator(
            schema = "https",
            host = diary.domain,
            domainSuffix = "",
            symbol = diary.symbol,
            schoolId = "",
            isEduVulcan = true,
        ).generate(UrlGenerator.Site.STUDENT_PLUS)

        return studentPlus.getContextByUrl(vHeaders = emptyMap(), url = base + "api/Context").students
            .filter { it.isActive }
            .distinctBy { it.key }
            .map { contextStudent ->
                val semesters = when {
                    contextStudent.isAuthorizationRequired -> emptyList()
                    else -> runCatching {
                        studentPlus.getSemestersByUrl(
                            vHeaders = emptyMap(),
                            url = base + "api/OkresyKlasyfikacyjne",
                            key = contextStudent.key,
                            diaryId = contextStudent.registerId,
                        )
                    }.onFailure { if (it is CancellationException) throw it }.getOrDefault(emptyList())
                }
                contextStudent.mapToRegisterStudent(semesters)
            }
    }

    private fun List<RegisterStudent>.toSymbol(diary: EduVulcanDiary, error: Throwable?) = RegisterSymbol(
        symbol = diary.symbol,
        error = error,
        userName = firstOrNull { !it.isParent }?.let { "${it.studentName} ${it.studentSurname}" }.orEmpty(),
        schools = groupBy { it.unitId }.map { (unitId, students) ->
            RegisterUnit(
                userLoginId = -1,
                schoolId = unitId.toString(),
                schoolName = students.first().schoolName,
                schoolShortName = students.first().schoolNameShort.orEmpty(),
                error = null,
                employeeIds = emptyList(),
                studentIds = emptyList(),
                parentIds = emptyList(),
                subjects = students,
            )
        },
    )
}

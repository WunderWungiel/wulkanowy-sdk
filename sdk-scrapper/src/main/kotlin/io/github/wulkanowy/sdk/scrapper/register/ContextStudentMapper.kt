package io.github.wulkanowy.sdk.scrapper.register

import io.github.wulkanowy.sdk.scrapper.getDecodedKey
import io.github.wulkanowy.sdk.scrapper.grades.GradeSemester
import java.time.LocalDate
import java.time.LocalDateTime

internal fun List<GradeSemester>.mapToSemester(contextStudent: ContextStudent): List<Semester> {
    val key = getDecodedKey(contextStudent.key)
    val registerStart = contextStudent.registerDateFrom ?: currentSchoolYearStart()
    val registerEnd = contextStudent.registerDateTo ?: registerStart.plusYears(1).minusDays(1)
    return ifEmpty {
        listOf(
            GradeSemester(
                dataOd = registerStart,
                dataDo = registerEnd,
                id = -1, //
                numerOkresu = 0, //
            ),
        )
    }.map { semester ->
        Semester(
            diaryId = contextStudent.registerId,
            diaryName = contextStudent.className,
            schoolYear = registerStart.year,
            semesterId = semester.id,
            semesterNumber = semester.numerOkresu,
            start = semester.dataOd.toLocalDate(),
            end = semester.dataDo.toLocalDate(),
            className = contextStudent.className,
            unitId = key.unitId,
            classId = 0, // not available
            kindergartenDiaryId = 0, // not available?
        )
    }
}

/** Fallback for a Context without `dziennikDataOd`: 1 September of the school year that is running now. */
private fun currentSchoolYearStart(): LocalDateTime {
    val today = LocalDate.now()
    val year = if (today.monthValue < 9) today.year - 1 else today.year
    return LocalDate.of(year, 9, 1).atStartOfDay()
}

internal fun ContextStudent.mapToRegisterStudent(semesters: List<GradeSemester>): RegisterStudent {
    val key = getDecodedKey(key)
    return RegisterStudent(
        studentId = key.studentId,
        studentName = studentName.substringBefore(" "),
        studentSurname = studentName.substringAfterLast(" "),
        className = className,
        isParent = opiekunUcznia,
        unitId = key.unitId,
        schoolName = schoolName,
        schoolNameShort = null,
        semesters = semesters.mapToSemester(this),
        isAuthorized = !isAuthorizationRequired,
        isEduOne = true, // we already in eduOne context here
        studentSecondName = "", //
        classId = 0, //
    )
}

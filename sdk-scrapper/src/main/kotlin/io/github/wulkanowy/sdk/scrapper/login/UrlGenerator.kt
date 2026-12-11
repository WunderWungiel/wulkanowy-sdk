package io.github.wulkanowy.sdk.scrapper.login

import io.github.wulkanowy.sdk.scrapper.login.UrlGenerator.Site.BASE
import io.github.wulkanowy.sdk.scrapper.login.UrlGenerator.Site.HOME
import io.github.wulkanowy.sdk.scrapper.login.UrlGenerator.Site.LOGIN
import io.github.wulkanowy.sdk.scrapper.login.UrlGenerator.Site.MESSAGES
import io.github.wulkanowy.sdk.scrapper.login.UrlGenerator.Site.STUDENT
import io.github.wulkanowy.sdk.scrapper.login.UrlGenerator.Site.STUDENT_PLUS
import java.net.URL

internal class UrlGenerator(
    private val schema: String,
    private val host: String,
    private val domainSuffix: String,
    var symbol: String,
    var schoolId: String,
    /** eduVULCAN scheme: `{schema}://uczen.{host}/{symbol}/` and `{schema}://wiadomosci.{host}/{symbol}/`; other sites are unavailable. */
    val isEduVulcan: Boolean = false,
) {

    constructor(url: URL, domainSuffix: String, symbol: String, schoolId: String, isEduVulcan: Boolean = false) :
        this(url.protocol, url.host, domainSuffix, symbol, schoolId, isEduVulcan)

    enum class Site {
        BASE,
        LOGIN,
        HOME,
        STUDENT,
        STUDENT_PLUS,
        MESSAGES,
        ;

        val isStudent: Boolean
            get() = this == STUDENT_PLUS || this == STUDENT
    }

    companion object {
        val EMPTY = UrlGenerator("https", "fakelog.cf", "", "powiatwulkanowy", "")
    }

    fun generate(type: Site): String {
        if (type == BASE) return "$schema://$host"
        if (isEduVulcan) return "${generateBase(type)}$symbol/"
        return "${generateBase(type).removeSuffix("/")}/$symbol/${if (type.isStudent) "$schoolId/" else ""}"
    }

    fun generateBase(type: Site): String {
        if (isEduVulcan) return "$schema://${getEduVulcanSubDomain(type)}.$host/"
        return "$schema://${getSubDomain(type)}$domainSuffix.$host/"
    }

    fun createReferer(type: Site): String {
        if (isEduVulcan) return ""
        return when (type) {
            LOGIN -> "$schema://cufs$domainSuffix.$host/"
            STUDENT -> "$schema://uonetplus$domainSuffix.$host/"
            else -> ""
        }
    }

    private fun getEduVulcanSubDomain(type: Site): String {
        return when (type) {
            STUDENT_PLUS -> "uczen"
            MESSAGES -> "wiadomosci"
            else -> error("Site $type is not available on eduVULCAN")
        }
    }

    private fun getSubDomain(type: Site): String {
        return when (type) {
            LOGIN -> "cufs"
            HOME -> "uonetplus"
            STUDENT -> "uonetplus-uczen"
            STUDENT_PLUS -> "uonetplus-uczenplus"
            MESSAGES -> "uonetplus-wiadomosciplus"
            else -> error("unknown")
        }
    }
}

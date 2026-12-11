package io.github.wulkanowy.sdk.scrapper.login

import io.github.wulkanowy.sdk.scrapper.login.UrlGenerator.Site.BASE
import io.github.wulkanowy.sdk.scrapper.login.UrlGenerator.Site.HOME
import io.github.wulkanowy.sdk.scrapper.login.UrlGenerator.Site.LOGIN
import io.github.wulkanowy.sdk.scrapper.login.UrlGenerator.Site.MESSAGES
import io.github.wulkanowy.sdk.scrapper.login.UrlGenerator.Site.STUDENT
import io.github.wulkanowy.sdk.scrapper.login.UrlGenerator.Site.STUDENT_PLUS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class UrlGeneratorTest {

    @Test
    fun urlGenerator_eduVulcan() {
        val g = UrlGenerator("https", "eduvulcan.pl", "", "warszawa", "", isEduVulcan = true)
        assertEquals("https://uczen.eduvulcan.pl/warszawa/", g.generate(STUDENT_PLUS))
        assertEquals("https://wiadomosci.eduvulcan.pl/warszawa/", g.generate(MESSAGES))
        assertEquals("https://uczen.eduvulcan.pl/", g.generateBase(STUDENT_PLUS))
        assertEquals("https://wiadomosci.eduvulcan.pl/", g.generateBase(MESSAGES))
        assertEquals("https://eduvulcan.pl", g.generate(BASE))
    }

    @Test
    fun urlGenerator_eduVulcan_municipalDomain() {
        val g = UrlGenerator("https", "edu.lublin.eu", "", "lublin", "", isEduVulcan = true)
        assertEquals("https://uczen.edu.lublin.eu/lublin/", g.generate(STUDENT_PLUS))
        assertEquals("https://wiadomosci.edu.lublin.eu/lublin/", g.generate(MESSAGES))
    }

    @Test
    fun urlGenerator_eduVulcan_otherSitesThrow() {
        val g = UrlGenerator("https", "eduvulcan.pl", "", "warszawa", "", isEduVulcan = true)
        listOf(LOGIN, HOME, STUDENT).forEach { site ->
            assertThrows(IllegalStateException::class.java) { g.generate(site) }
        }
    }

    @Test
    fun urlGenerator_legacyUnchanged() {
        val g = UrlGenerator("https", "vulcan.net.pl", "", "warszawa", "000088")
        assertEquals("https://uonetplus-uczenplus.vulcan.net.pl/warszawa/000088/", g.generate(STUDENT_PLUS))
        assertEquals("https://uonetplus-wiadomosciplus.vulcan.net.pl/warszawa/", g.generate(MESSAGES))
        assertEquals("https://cufs.vulcan.net.pl/warszawa/", g.generate(LOGIN))
    }
}

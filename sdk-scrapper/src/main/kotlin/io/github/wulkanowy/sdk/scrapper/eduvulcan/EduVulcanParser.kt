package io.github.wulkanowy.sdk.scrapper.eduvulcan

import io.github.wulkanowy.sdk.scrapper.exception.ConsentRequiredException
import io.github.wulkanowy.sdk.scrapper.exception.TwoFactorRequiredException
import io.github.wulkanowy.sdk.scrapper.login.BadCredentialsException
import io.github.wulkanowy.sdk.scrapper.login.PasswordChangeRequiredException
import org.jsoup.Jsoup

internal object EduVulcanParser {

    private val diaryRegex = Regex("""^https://uczen\.([a-z0-9.-]+)/([a-z0-9_-]{1,64})(/|$)""")
    private const val DIARY_ACCESS_BASE = "https://eduvulcan.pl/dziennik"

    fun parseLoginForm(html: String): EduVulcanLoginForm {
        val doc = Jsoup.parse(html)
        val token = doc.selectFirst("input[name=__RequestVerificationToken]")?.attr("value").orEmpty()
        val div = doc.selectFirst("div.captcha-wrapper[data-challenge]")
        val captcha = div?.let {
            val difficulty = it.attr("data-difficulty").toLongOrNull()
            val rounds = it.attr("data-rounds").toIntOrNull()
            if (difficulty == null || rounds == null) null else PowChallenge(it.attr("data-challenge"), difficulty, rounds)
        }
        return EduVulcanLoginForm(token, captcha)
    }

    fun parseDiaryAccessLinks(html: String, pageUrl: String): List<String> = Jsoup.parse(html, pageUrl)
        .select("""a.panel-access__profile, a.connected-account.access-row, a[title="Przejdź do Dziennika"]""")
        .map { it.absUrl("href") }
        .filter { it.startsWith("$DIARY_ACCESS_BASE?") && it.length > DIARY_ACCESS_BASE.length + 1 }
        .distinct()

    fun diaryFromLocation(location: String): EduVulcanDiary? {
        val m = diaryRegex.find(location) ?: return null
        return EduVulcanDiary(m.groupValues[1], m.groupValues[2])
    }

    fun parseHiddenForm(html: String, pageUrl: String): HiddenForm? {
        val form = Jsoup.parse(html, pageUrl).selectFirst("form[name=hiddenform]") ?: return null
        val action = form.absUrl("action").ifBlank { return null }
        val fields = form.select("input[type=hidden][name]").associate { it.attr("name") to it.attr("value") }
        return HiddenForm(action, fields)
    }

    fun detectLoginError(html: String): Throwable? {
        // Parsed against the login URL, so relative form actions become absolute eduvulcan.pl URLs.
        val doc = Jsoup.parse(html, EduVulcanLoginHelper.LOGIN_URL)
        if (doc.selectFirst("form#formTwoFactor, form[action*=weryfikacja]") != null) {
            return TwoFactorRequiredException("Two-factor authentication is required")
        }
        if (doc.selectFirst("form#formConsents, form[action*=/konto/zgody]") != null) {
            return ConsentRequiredException("Account consents must be accepted on the eduVULCAN website")
        }
        doc.selectFirst("form#formChangePassword, form[action*=zmianaHasla]")?.let {
            return PasswordChangeRequiredException("Password change is required", it.absUrl("action").substringBefore('?'))
        }
        val message = doc.select(".message-snackbar-error .message-snackbar-content, #localMessage, #localMessage2")
            .map { it.text().trim() }
            .firstOrNull { it.isNotEmpty() }
        if (message != null) return BadCredentialsException(message)
        if (doc.selectFirst("input[name=Password]") != null) {
            return BadCredentialsException("Login form was shown again: ${doc.title().ifBlank { "unknown error" }}")
        }
        return null
    }

    private val vParamBlockRegex = Regex("""var\s+VParam\s*=\s*\{(.*?)\}\s*;""", RegexOption.DOT_MATCHES_ALL)

    private fun vParamValue(block: String, name: String): String? =
        Regex("""(?:^|[\s,{])$name\s*:\s*'([^']*)'""").find(block)?.groupValues?.get(1)?.takeIf { it.isNotBlank() }

    /** `antiForgeryToken` and `appGuid` from the inline `var VParam = {…}` of an `/App` page, or null when either is missing. */
    fun parseVParam(html: String): VParam? {
        val block = vParamBlockRegex.find(html)?.groupValues?.get(1) ?: return null
        val token = vParamValue(block, "antiForgeryToken") ?: return null
        val appGuid = vParamValue(block, "appGuid") ?: return null
        return VParam(antiForgeryToken = token, appGuid = appGuid)
    }
}

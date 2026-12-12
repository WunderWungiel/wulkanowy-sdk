package io.github.wulkanowy.sdk.scrapper.eduvulcan

import io.github.wulkanowy.sdk.scrapper.exception.ConsentRequiredException
import io.github.wulkanowy.sdk.scrapper.exception.TwoFactorRequiredException
import io.github.wulkanowy.sdk.scrapper.login.BadCredentialsException
import io.github.wulkanowy.sdk.scrapper.login.PasswordChangeRequiredException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EduVulcanParserTest {

    private fun fixture(name: String): String = EduVulcanParserTest::class.java.getResource(name)!!.readText()

    @Test
    fun parseLoginForm_tokenAndCaptcha() {
        val f = EduVulcanParser.parseLoginForm(fixture("login-page-captcha.html"))
        assertTrue(f.requestVerificationToken.isNotBlank())
        assertEquals(PowChallenge("ebfaa169-9ed1-4116-ab83-9dde475ef182", 100000, 15), f.captcha)
    }

    @Test
    fun parseLoginForm_realPageHasCaptchaParams() {
        val f = EduVulcanParser.parseLoginForm(fixture("login-page.html"))
        assertEquals(PowChallenge("00000000-0000-4000-8000-000000000000", 100000, 15), f.captcha)
    }

    @Test
    fun parseLoginForm_noCaptchaDiv() {
        val f = EduVulcanParser.parseLoginForm("""<form><input name="__RequestVerificationToken" type="hidden" value="tok"></form>""")
        assertEquals("tok", f.requestVerificationToken)
        assertNull(f.captcha)
    }

    @Test
    fun parseDiaryAccessLinks_fixture() {
        val links = EduVulcanParser.parseDiaryAccessLinks(fixture("dostep-do-dziennika.html"), "https://eduvulcan.pl/dostep-do-dziennika/")
        assertEquals(2, links.size)
        assertTrue(links.all { it.startsWith("https://eduvulcan.pl/dziennik?") })
        assertTrue(links[0].startsWith("https://eduvulcan.pl/dziennik?WUKU3Z5Z"))
        assertTrue(links[1].startsWith("https://eduvulcan.pl/dziennik?RN2XYOHF"))
    }

    @Test
    fun parseDiaryAccessLinks_rejectsForeignHosts() = assertEquals(
        emptyList<String>(),
        EduVulcanParser.parseDiaryAccessLinks(
            """<a class="panel-access__profile" href="https://evil.example/dziennik?abc">x</a>""",
            "https://eduvulcan.pl/",
        ),
    )

    @Test
    fun diaryFromLocation_valid() = assertEquals(
        EduVulcanDiary("eduvulcan.pl", "warszawa"),
        EduVulcanParser.diaryFromLocation("https://uczen.eduvulcan.pl/warszawa/Start?profil=x"),
    )

    @Test
    fun diaryFromLocation_rejects() {
        assertNull(EduVulcanParser.diaryFromLocation("http://uczen.eduvulcan.pl/warszawa/Start"))
        assertNull(EduVulcanParser.diaryFromLocation("https://evil.example/warszawa/Start"))
        assertNull(EduVulcanParser.diaryFromLocation("https://uczen.eduvulcan.pl/../Start"))
        assertNull(EduVulcanParser.diaryFromLocation("https://uczen.eduvulcan.pl/War szawa/Start"))
        assertNull(EduVulcanParser.diaryFromLocation("https://uczen.eduvulcan.pl/Warszawa/Start"))
    }

    @Test
    fun parseHiddenForm_eduvulcan() {
        val f = EduVulcanParser.parseHiddenForm(fixture("fs-ls-eduvulcan-form.html"), "https://eduvulcan.pl/fs/ls")!!
        assertTrue(f.action.startsWith("https://dziennik-logowanie.vulcan.net.pl/warszawa/Fs/Ls?wa=wsignin1.0&wtrealm="))
        assertEquals(setOf("wa", "wresult", "wctx"), f.fields.keys)
        assertEquals("wsignin1.0", f.fields["wa"])
    }

    @Test
    fun parseHiddenForm_diary() {
        val f = EduVulcanParser.parseHiddenForm(fixture("fs-ls-form.html"), "https://dziennik-logowanie.vulcan.net.pl/warszawa/Fs/Ls")!!
        assertTrue(f.action.startsWith("https://uczen.eduvulcan.pl/warszawa/Account/Login"))
        assertEquals(setOf("wa", "wresult", "wctx"), f.fields.keys)
        assertEquals("wsignin1.0", f.fields["wa"])
        assertTrue(f.fields["wresult"]!!.startsWith("<"))
    }

    @Test
    fun parseHiddenForm_resolvesRelativeAction() {
        val f = EduVulcanParser.parseHiddenForm(
            """<form name="hiddenform" method="POST" action="/x/y"><input type="hidden" name="a" value="1&amp;2"></form>""",
            "https://uczen.eduvulcan.pl/warszawa/z",
        )
        assertEquals("https://uczen.eduvulcan.pl/x/y", f!!.action)
        assertEquals("1&2", f.fields["a"])
    }

    @Test
    fun parseHiddenForm_noneOnLoginPage() = assertNull(EduVulcanParser.parseHiddenForm(fixture("login-page.html"), "https://eduvulcan.pl/logowanie"))

    @Test
    fun login_detectsBadPassword() {
        assertTrue(EduVulcanParser.detectLoginError(fixture("login-bad-password.html")) is BadCredentialsException)
    }

    @Test
    fun login_detectsTwoFactor() {
        assertTrue(EduVulcanParser.detectLoginError(fixture("login-2fa.html")) is TwoFactorRequiredException)
    }

    @Test
    fun login_detectsConsent() {
        assertTrue(EduVulcanParser.detectLoginError(fixture("login-consent.html")) is ConsentRequiredException)
    }

    @Test
    fun login_detectsPasswordChange() {
        val e = EduVulcanParser.detectLoginError(fixture("login-password-change.html"))
        assertTrue(e is PasswordChangeRequiredException)
        // Relative form actions are resolved against the login page, so the app can recognise and open them.
        assertEquals("https://eduvulcan.pl/konto/zmianaHasla", (e as PasswordChangeRequiredException).redirectUrl)
    }

    @Test
    fun login_passwordChangeUrl_isAbsoluteWithoutQuery() {
        val e = EduVulcanParser.detectLoginError("""<form id="formChangePassword" action="zmianaHasla?token=abc"></form>""")
        assertEquals("https://eduvulcan.pl/zmianaHasla", (e as PasswordChangeRequiredException).redirectUrl)

        val absolute = EduVulcanParser.detectLoginError("""<form action="https://eduvulcan.pl/konto/zmianaHasla"></form>""")
        assertEquals("https://eduvulcan.pl/konto/zmianaHasla", (absolute as PasswordChangeRequiredException).redirectUrl)
    }

    @Test
    fun login_detectsRerenderedLoginForm() {
        assertTrue(EduVulcanParser.detectLoginError("""<form id="form1"><input name="Password"></form>""") is BadCredentialsException)
    }

    @Test
    fun login_nullForUnrelatedPages() {
        assertNull(EduVulcanParser.detectLoginError(fixture("dostep-do-dziennika.html")))
    }

    @Test
    fun parseVParam_uczenApp() {
        val v = EduVulcanParser.parseVParam(fixture("uczen-app.html"))!!
        assertEquals(
            "BlLx7siIVN14bgO644PQ3oMYTI4x7r1ufNOwXEgbBLhNmNG0OCZa3eMa7QvxYa30M57rguNRV7X3W2p8ALwMqJ7ThFH4LpWKp68KuOYuJ-dGmlUAcf8DbHXq6GgJbX_LP0zrGG9",
            v.antiForgeryToken,
        )
        assertEquals("13c2f462c00d35aec5d463d4ffdd1c4b", v.appGuid)
        assertEquals("VParam(***)", v.toString())
    }

    @Test
    fun parseVParam_messagesApp() {
        val v = EduVulcanParser.parseVParam(fixture("messages-app.html"))!!
        assertEquals(
            "DyBEhm4hEkVxDpUAE8UPVlB4Yr5Z4pAJmR4p6HxAiFgQIUvPzbXiUYSOMthOWTuuD8lVHl11ZRt3x6kNY8L61AVvzG3yfBlXi5D0-0JKhyUQXlnErBVVSs99C8EhKMy0xxguQr4",
            v.antiForgeryToken,
        )
        assertEquals("3c794fb0a8bedfbaa130991da7243d72", v.appGuid)
    }

    @Test
    fun parseVParam_nullWithoutVParam() {
        assertNull(EduVulcanParser.parseVParam(fixture("login-page.html")))
        assertNull(EduVulcanParser.parseVParam("<script>var VParam = { appGuid: 'x' };</script>"))
    }
}

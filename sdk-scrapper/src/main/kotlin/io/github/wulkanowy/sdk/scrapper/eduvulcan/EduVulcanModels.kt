package io.github.wulkanowy.sdk.scrapper.eduvulcan

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

internal data class PowChallenge(val challenge: String, val difficulty: Long, val rounds: Int)

internal data class EduVulcanLoginForm(val requestVerificationToken: String, val captcha: PowChallenge?)

internal data class HiddenForm(val action: String, val fields: Map<String, String>)

/**
 * One diary (`https://uczen.{domain}/{symbol}/`) reachable from the eduVULCAN portal.
 *
 * [startUrl] is the validated `Location` the portal's diary link redirected to (`https://uczen.{domain}/{symbol}/Start?profil=…`).
 * It is deliberately not a constructor property, so it stays out of `equals`/`hashCode`: two portal profiles that lead
 * to the same diary compare equal and are deduplicated by (domain, symbol).
 */
data class EduVulcanDiary(val domain: String, val symbol: String) {

    var startUrl: String = ""
        internal set
}

@Serializable
internal data class QueryUserInfoResponse(
    val success: Boolean,
    val data: QueryUserInfoData? = null,
)

@Serializable
internal data class QueryUserInfoData(
    @SerialName("ShowCaptcha") val showCaptcha: Boolean = false,
    @SerialName("ExtraMessage") val extraMessage: String? = null,
)

/**
 * Outcome of [EduVulcanLoginHelper.openSession].
 */
internal sealed interface SessionResult {

    /** The chain landed on a `uczen.*` or `wiadomosci.*` page; [html] is its body (e.g. the `/App` shell with `VParam`). */
    data class Ok(val finalUrl: String, val html: String) : SessionResult

    /** The portal session is gone: the chain ended on `eduvulcan.pl/logowanie`. Run `login()` and try again. */
    data object LoginRequired : SessionResult

    /** The pupil of this diary is inactive (`/End/NieaktywnyUczen`). */
    data class Inactive(val finalUrl: String) : SessionResult
}

package io.github.wulkanowy.sdk.scrapper.eduvulcan

internal data class PowChallenge(val challenge: String, val difficulty: Long, val rounds: Int)

internal data class EduVulcanLoginForm(val requestVerificationToken: String, val captcha: PowChallenge?)

internal data class HiddenForm(val action: String, val fields: Map<String, String>)

data class EduVulcanDiary(val domain: String, val symbol: String)

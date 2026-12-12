package io.github.wulkanowy.sdk.scrapper.exception

/**
 * eduVULCAN accepted the password but sent the user to a step the SDK does not know (e.g. a passkey/FIDO prompt or a
 * new verification page). The user has to finish signing in on eduvulcan.pl in a browser.
 */
class AdditionalVerificationRequiredException internal constructor(message: String) : ScrapperException(message)

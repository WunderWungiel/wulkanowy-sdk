package io.github.wulkanowy.sdk.scrapper.exception

/** The eduVULCAN login succeeded, but the account has no diary that can be opened. */
class NoDiaryAccessException(message: String) : ScrapperException(message)

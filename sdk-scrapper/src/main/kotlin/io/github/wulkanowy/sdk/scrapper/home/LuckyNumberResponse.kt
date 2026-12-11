package io.github.wulkanowy.sdk.scrapper.home

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
internal data class LuckyNumberResponse(
    @SerialName("numer") val number: Int? = null,
    @SerialName("id") val id: Int? = null,
)

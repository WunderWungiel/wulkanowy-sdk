package io.github.wulkanowy.sdk.scrapper.attendance

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
internal data class SubjectResponse(

    @SerialName("id")
    val id: Int,

    @SerialName("nazwa")
    val nazwa: String,
)

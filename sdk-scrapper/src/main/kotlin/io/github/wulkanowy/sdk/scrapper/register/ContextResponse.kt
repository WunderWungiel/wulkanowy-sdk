package io.github.wulkanowy.sdk.scrapper.register

import io.github.wulkanowy.sdk.scrapper.adapter.CustomDateAdapter
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.time.LocalDateTime

@Serializable
internal data class ContextResponse(
    @SerialName("uczniowie")
    val students: List<ContextStudent>,
)

/**
 * Only [key], [registerId] and [studentName] are required: eduVULCAN adds and drops Context fields between releases,
 * so every other field has a default and unknown keys are ignored by the SDK `Json`.
 */
@Serializable
internal data class ContextStudent(
    @SerialName("config")
    val config: ContextConfig = ContextConfig(),
    @Serializable(with = CustomDateAdapter::class)
    @SerialName("dziennikDataOd")
    val registerDateFrom: LocalDateTime? = null,
    @Serializable(with = CustomDateAdapter::class)
    @SerialName("dziennikDataDo")
    val registerDateTo: LocalDateTime? = null,
    @SerialName("aktywny")
    val isActive: Boolean = true,
    @SerialName("globalKeySkrzynka")
    val globalKeyMailbox: String = "",
    @SerialName("idDziennik")
    val registerId: Int,
    @SerialName("is13")
    val is13: Boolean = false,
    @SerialName("isArtystyczna")
    val isArtystyczna: Boolean = false,
    @SerialName("isArtystyczna13")
    val isArtystyczna13: Boolean = false,
    @SerialName("isDorosli")
    val isAdults: Boolean = false,
    @SerialName("isPolicealna")
    val isPolicealna: Boolean = false,
    @SerialName("isPrzedszkolak")
    val isPrzedszkolak: Boolean = false,
    @SerialName("isSpecjalna")
    val isSpecjalna: Boolean = false,
    @SerialName("isUczen")
    val isStudent: Boolean = false,
    @SerialName("isWychowanek")
    val isWychowanek: Boolean = false,
    @SerialName("jednostka")
    val schoolName: String = "",
    @SerialName("jednostkaGodzinaOd")
    val schoolHourFrom: String? = null,
    @SerialName("jednostkaGodzinaDo")
    val schoolHourTo: String? = null,
    @SerialName("key")
    val key: String,
    @SerialName("oddzial")
    val className: String = "",
    @SerialName("opiekunUcznia")
    val opiekunUcznia: Boolean = false,
    @SerialName("pelnoletniUczen")
    val isAdultStudent: Boolean = false,
    @SerialName("posiadaPesel")
    val hasPesel: Boolean = false,
    @SerialName("rodzajDziennika")
    val registerType: Int = 0,
    @SerialName("uczen")
    val studentName: String,
    @SerialName("wymagaAutoryzacji")
    val isAuthorizationRequired: Boolean = false,
)

@Serializable
internal data class ContextConfig(
    @SerialName("isDydaktyka")
    val isDydaktyka: Boolean = false,
    @SerialName("isJadlospis")
    val isJadlospis: Boolean = false,
    @SerialName("isLekcjeZaplanowane")
    val isLekcjeZaplanowane: Boolean = false,
    @SerialName("isLekcjeZrealizowane")
    val showCompletedLessons: Boolean = false,
    @SerialName("isNadzorPedagogiczny")
    val isNadzorPedagogiczny: Boolean = false,
    @SerialName("isOffice365")
    val isOffice365: Boolean = false,
    @SerialName("isOplaty")
    val isOplaty: Boolean = false,
    @SerialName("isPlatnosci")
    val isPlatnosci: Boolean = false,
    @SerialName("isPodreczniki")
    val isPodreczniki: Boolean = false,
    @SerialName("isScalanieKont")
    val isScalanieKont: Boolean = false,
    @SerialName("isSynchronizacjaEsb")
    val isSynchronizacjaEsb: Boolean = false,
    @SerialName("isZaplac")
    val isZaplac: Boolean = false,
    @SerialName("isZglaszanieNieobecnosci")
    val isZglaszanieNieobecnosci: Boolean = false,
    @SerialName("isZmianaZdjecia")
    val isZmianaZdjecia: Boolean = false,
    @SerialName("oneDriveClientId")
    val oneDriveClientId: String = "",
    @SerialName("payByNetUrlForPayment")
    val payByNetUrlForPayment: String = "",
    @SerialName("projectClient")
    val projectClient: String? = null,
)

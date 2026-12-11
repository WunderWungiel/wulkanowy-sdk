package io.github.wulkanowy.sdk.scrapper.eduvulcan

import retrofit2.Response
import retrofit2.http.Field
import retrofit2.http.FieldMap
import retrofit2.http.FormUrlEncoded
import retrofit2.http.GET
import retrofit2.http.Headers
import retrofit2.http.POST
import retrofit2.http.Query

/**
 * Portal endpoints on `https://eduvulcan.pl/`. The backing client must not follow redirects:
 * the login outcome is read from the `POST /logowanie` status and `Location`.
 */
internal interface EduVulcanLoginService {

    @GET("logowanie")
    suspend fun getLoginPage(@Query("ReturnUrl") returnUrl: String = EduVulcanLoginHelper.RETURN_URL): Response<String>

    @FormUrlEncoded
    @Headers("X-Requested-With: XMLHttpRequest")
    @POST("Account/QueryUserInfo")
    suspend fun queryUserInfo(
        @Field("alias") alias: String,
        @Field("__RequestVerificationToken") token: String,
    ): QueryUserInfoResponse

    @FormUrlEncoded
    @POST("logowanie")
    suspend fun sendCredentials(
        @Query("ReturnUrl") returnUrl: String,
        @FieldMap fields: Map<String, String>,
    ): Response<String>

    @GET("dostep-do-dziennika/")
    suspend fun getDiaryAccess(): Response<String>
}

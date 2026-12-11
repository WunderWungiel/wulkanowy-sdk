package io.github.wulkanowy.sdk.hebe.interceptor

import io.github.wulkanowy.sdk.hebe.signing.HebeSigner
import okhttp3.Interceptor
import okhttp3.Response
import okio.Buffer
import java.time.ZoneOffset
import java.time.ZonedDateTime

internal class SignInterceptor(
    private val keyId: String,
    private val privatePem: String,
    private val deviceModel: String,
) : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        val original = chain.request()
        val request = original.newBuilder()

        request.header("User-Agent", "Dart/2.10 (dart:io)")
        request.header("vOS", "Android")
        request.header("vDeviceModel", deviceModel)
        request.header("vAPI", "1")

        if (privatePem.isNotBlank()) {
            val body = original.body?.let { requestBody ->
                Buffer().run {
                    requestBody.writeTo(this)
                    readString(Charsets.UTF_8)
                }
            }
            val signatureHeaders = HebeSigner.signatureHeaders(
                keyId = keyId,
                privatePem = privatePem,
                url = original.url.toString(),
                body = body,
                now = ZonedDateTime.now(ZoneOffset.UTC),
            )
            signatureHeaders.forEach { (key, value) ->
                request.header(key, value)
            }
        }

        return chain.proceed(request.method(original.method, original.body).build())
    }
}

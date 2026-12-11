package io.github.wulkanowy.sdk.scrapper.eduvulcan

import io.github.wulkanowy.sdk.scrapper.exception.ScrapperException
import io.github.wulkanowy.sdk.scrapper.exception.ServiceUnavailableException
import io.github.wulkanowy.sdk.scrapper.exception.VulcanClientError
import io.github.wulkanowy.sdk.scrapper.login.NotLoggedInException
import okhttp3.Interceptor
import okhttp3.Response

/**
 * HTTP error mapping for the eduVULCAN login client. Same exception types as the legacy `HttpErrorInterceptor`,
 * but messages carry only the status code: login responses contain antiforgery tokens, WS-Fed tokens and
 * account data that must never reach exception messages (which the app may log).
 */
internal class EduVulcanHttpErrorInterceptor : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        val response = chain.proceed(chain.request())
        if (response.isSuccessful || response.isRedirect) return response

        val code = response.code
        response.close()
        val message = "HTTP $code"
        throw when (code) {
            429 -> NotLoggedInException(message)
            404 -> ScrapperException(message, code)
            in 400..499 -> VulcanClientError(message, code)
            in 500..599 -> ServiceUnavailableException(message)
            else -> ScrapperException(message, code)
        }
    }
}

package io.github.wulkanowy.sdk.scrapper.repository

import io.github.wulkanowy.sdk.scrapper.exception.VulcanClientError
import io.github.wulkanowy.sdk.scrapper.login.CertificateResponse
import io.github.wulkanowy.sdk.scrapper.login.UrlGenerator
import io.github.wulkanowy.sdk.scrapper.messages.Mailbox
import io.github.wulkanowy.sdk.scrapper.messages.MessageDetails
import io.github.wulkanowy.sdk.scrapper.messages.MessageMeta
import io.github.wulkanowy.sdk.scrapper.messages.MessageReplayDetails
import io.github.wulkanowy.sdk.scrapper.messages.Recipient
import io.github.wulkanowy.sdk.scrapper.messages.SendMessageRequest
import io.github.wulkanowy.sdk.scrapper.normalizeRecipients
import io.github.wulkanowy.sdk.scrapper.parseName
import io.github.wulkanowy.sdk.scrapper.service.MessagesService
import io.github.wulkanowy.sdk.scrapper.toMailbox
import io.github.wulkanowy.sdk.scrapper.toRecipient
import kotlinx.coroutines.delay
import org.jsoup.Jsoup
import org.slf4j.LoggerFactory
import pl.droidsonroids.jspoon.Jspoon
import java.io.IOException
import java.util.UUID

internal class MessagesRepository(
    private val api: MessagesService,
    private val urlGenerator: UrlGenerator,
) {

    private val certificateAdapter by lazy {
        Jspoon.create().adapter(CertificateResponse::class.java)
    }

    companion object {
        @JvmStatic
        private val logger = LoggerFactory.getLogger(this::class.java)

        /** eduVULCAN inbox answers HTTP 409 while busy; one retry after this delay (docs/api.md §Messages). */
        private const val INBOX_CONFLICT_RETRY_DELAY_MS = 2_000L
        private const val HTTP_CONFLICT = 409
    }

    /**
     * eduVULCAN (`wiadomosci.{domain}/{city}/`): the session, the `/App` init and the VParam headers are handled by
     * the `EDUVULCAN` auto-login interceptor, so the legacy `LoginEndpoint.aspx` module login is skipped.
     */
    private val isEduVulcan get() = urlGenerator.isEduVulcan

    suspend fun getMailboxes(): List<Mailbox> {
        return api.getMailboxes().map {
            it.toRecipient()
                .parseName()
                .toMailbox()
        }
    }

    suspend fun getRecipients(mailboxKey: String): List<Recipient> {
        return api.getRecipients(mailboxKey).normalizeRecipients()
    }

    suspend fun getReceivedMessages(mailboxKey: String?, lastMessageKey: Int = 0, pageSize: Int = 50): List<MessageMeta> {
        val messages = retryInboxConflict {
            when (mailboxKey) {
                null -> api.getReceived(lastMessageKey = lastMessageKey, pageSize = pageSize)
                else -> api.getReceivedMailbox(
                    mailboxKey = mailboxKey,
                    lastMessageKey = lastMessageKey,
                    pageSize = pageSize,
                )
            }
        }

        return messages
            .sortedBy { it.date }
            .toList()
    }

    suspend fun getSentMessages(mailboxKey: String?, lastMessageKey: Int = 0, pageSize: Int = 50): List<MessageMeta> {
        val messages = when (mailboxKey) {
            null -> api.getSent(lastMessageKey = lastMessageKey, pageSize = pageSize)
            else -> api.getSentMailbox(mailboxKey = mailboxKey, lastMessageKey = lastMessageKey, pageSize = pageSize)
        }
        return messages
            .sortedBy { it.date }
            .toList()
    }

    suspend fun getDeletedMessages(mailboxKey: String?, lastMessageKey: Int = 0, pageSize: Int = 50): List<MessageMeta> {
        val messages = when (mailboxKey) {
            null -> api.getDeleted(lastMessageKey = lastMessageKey, pageSize = pageSize)
            else -> api.getDeletedMailbox(
                mailboxKey = mailboxKey,
                lastMessageKey = lastMessageKey,
                pageSize = pageSize,
            )
        }
        return messages
            .sortedBy { it.date }
            .toList()
    }

    suspend fun getMessageReplayDetails(globalKey: String): MessageReplayDetails {
        return api.getMessageReplayDetails(globalKey = globalKey).let {
            it.apply {
                sender = Recipient(
                    mailboxGlobalKey = it.senderMailboxId,
                    fullName = it.senderMailboxName,
                ).parseName()
            }
        }
    }

    suspend fun getMessageDetails(globalKey: String, markAsRead: Boolean): MessageDetails {
        val details = api.getMessageDetails(globalKey) ?: error("Message not exist")
        if (markAsRead) {
            runCatching {
                loginModule()
                api.markMessageAsRead(body = mapOf("apiGlobalKey" to globalKey))
            }
                .onFailure { logger.error("Error occur while marking message as read", it) }
                .getOrNull()
        }
        return details
    }

    suspend fun sendMessage(subject: String, content: String, recipients: List<String>, senderMailboxId: String) {
        loginModule()
        val body = SendMessageRequest(
            globalKey = UUID.randomUUID().toString(),
            threadGlobalKey = UUID.randomUUID().toString(),
            senderMailboxGlobalKey = senderMailboxId,
            recipientsMailboxGlobalKeys = recipients,
            subject = subject,
            content = content,
            attachments = emptyList(),
        )

        api.sendMessage(
            body = body,
        )
    }

    suspend fun deleteMessages(globalKeys: List<String>, removeForever: Boolean) {
        loginModule()
        when {
            !removeForever -> api.moveMessageToTrash(body = globalKeys)
            else -> api.deleteMessage(body = globalKeys)
        }
    }

    suspend fun restoreFromTrash(globalKeys: List<String>) {
        api.restoreFromTrash(body = globalKeys)
    }

    /** eduVULCAN only: an inbox HTTP 409 is retried exactly once after [INBOX_CONFLICT_RETRY_DELAY_MS]. */
    private suspend fun <T> retryInboxConflict(block: suspend () -> T): T {
        if (!isEduVulcan) return block()
        return try {
            block()
        } catch (e: VulcanClientError) {
            if (e.httpCode != HTTP_CONFLICT) throw e
            logger.debug("Inbox answered HTTP 409, retrying once")
            delay(INBOX_CONFLICT_RETRY_DELAY_MS)
            block()
        }
    }

    private suspend fun loginModule() {
        if (isEduVulcan) return
        val site = UrlGenerator.Site.MESSAGES
        val startHtml = api.getModuleStart()
        val startDoc = Jsoup.parse(startHtml)

        if ("Working" in startDoc.title()) {
            val cert = certificateAdapter.fromHtml(startHtml)
            val certResponseHtml = api.sendModuleCertificate(
                referer = urlGenerator.createReferer(site),
                url = cert.action,
                certificate = mapOf(
                    "wa" to cert.wa,
                    "wresult" to cert.wresult,
                    "wctx" to cert.wctx,
                ),
            )
            val certResponseDoc = Jsoup.parse(certResponseHtml)
            if ("antiForgeryToken" !in certResponseHtml) {
                throw IOException("Unknown module start page: ${certResponseDoc.title()}")
            } else {
                logger.debug("{} cookies fetch successfully!", site)
            }
        } else {
            logger.debug("{} cookies already fetched!", site)
        }
    }
}

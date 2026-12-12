package com.multichat.deck.domain

import android.content.Context
import com.multichat.deck.bridge.BridgeEvent
import com.multichat.deck.bridge.SendResponse
import com.multichat.deck.bridge.SocketBridgeClient
import com.multichat.deck.data.db.AppDatabase
import com.multichat.deck.data.db.BridgeLogEntity
import com.multichat.deck.data.db.ChatMessageEntity
import com.multichat.deck.data.db.DeckChatEntity
import com.multichat.deck.data.db.TaggedReplyEntity
import com.multichat.deck.data.model.DeliveryStatus
import com.multichat.deck.data.model.TagSendStatus
import com.multichat.deck.data.model.buildMessageKey
import com.multichat.deck.data.prefs.SettingsRepository
import com.multichat.deck.root.RootShellHelper
import com.multichat.deck.service.AccessibilityAutoSender
import com.multichat.deck.service.NotificationReplyBridge
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

fun interface SendTransport {
    suspend fun send(
        pkg: String,
        chatJid: String,
        displayName: String,
        text: String,
        quotedMessageId: String?,
        quotedFromMe: Boolean,
        quotedParticipantJid: String?
    ): SendResponse
}

class DefaultSendTransport(
    private val context: Context,
    private val socketBridgeClient: SocketBridgeClient,
    private val settingsRepository: SettingsRepository
) : SendTransport {
    override suspend fun send(
        pkg: String,
        chatJid: String,
        displayName: String,
        text: String,
        quotedMessageId: String?,
        quotedFromMe: Boolean,
        quotedParticipantJid: String?
    ): SendResponse {
        var primary = socketBridgeClient.sendTextWithQuote(
            pkg = pkg,
            chatJid = chatJid,
            text = text,
            quotedMessageId = quotedMessageId,
            quotedFromMe = quotedFromMe,
            quotedParticipantJid = quotedParticipantJid
        )
        if (primary.ok) return primary

        // If WhatsApp was closed/asleep, silently wake it via root and retry bridge send
        val socketUnavailable = primary.error?.contains("Socket unavailable", ignoreCase = true) == true ||
            primary.error?.contains("Bridge unavailable", ignoreCase = true) == true ||
            primary.error?.contains("Binder bridge", ignoreCase = true) == true ||
            primary.error?.contains("initializing", ignoreCase = true) == true
        if (socketUnavailable && RootShellHelper.isRootGranted()) {
            val woke = RootShellHelper.wakeWhatsAppBackground(pkg)
            if (woke) {
                var ready = false
                repeat(8) {
                    delay(250L)
                    val ping = socketBridgeClient.pingAndSyncStatus(pkg)
                    if (ping.ok) {
                        val report = ping.statusJson?.let { BridgeEvent.fromJson(it) as? BridgeEvent.HookStatusReport }
                        val scanning = report?.dexkitCacheVersion in setOf("initializing...", "scanning...")
                        if (!scanning) {
                            ready = true
                            return@repeat
                        }
                    }
                }
                if (!ready) delay(400L)
                primary = socketBridgeClient.sendTextWithQuote(
                    pkg = pkg,
                    chatJid = chatJid,
                    text = text,
                    quotedMessageId = quotedMessageId,
                    quotedFromMe = quotedFromMe,
                    quotedParticipantJid = quotedParticipantJid
                )
                if (primary.ok) return primary
            }
        }

        // Fallback 2: NotificationListener RemoteInput (background, always sent without quote)
        val fallbackOk = NotificationReplyBridge.sendViaRemoteInput(
            context = context,
            pkg = pkg,
            chatJid = chatJid,
            displayName = displayName,
            text = text
        )
        if (fallbackOk) {
            return SendResponse(
                ok = true,
                sentWithoutQuote = true,
                messageId = "notif_reply_${System.currentTimeMillis()}"
            )
        }

        // Fallback 3 (OPTIONAL, off by default): UI Accessibility auto-send (only if user opted in)
        val allowUiFallback = runCatching {
            settingsRepository.settingsFlow.first().accessibilityAutoSendFallbackEnabled
        }.getOrDefault(false)
        if (allowUiFallback) {
            val accResult = AccessibilityAutoSender.send(
                context = context,
                pkg = pkg,
                chatJid = chatJid,
                displayName = displayName,
                text = text,
                isGroup = chatJid.endsWith("@g.us")
            )
            if (accResult.ok) {
                return accResult
            }
            return SendResponse(
                ok = false,
                error = accResult.error ?: primary.error ?: "Send failed"
            )
        }

        return primary
    }
}

sealed interface BatchValidationResult {
    data object Valid : BatchValidationResult
    data class EmptyFields(val emptyTagKeys: Set<String>) : BatchValidationResult
}

class SendQueueManager(
    private val db: AppDatabase,
    private val settingsRepository: SettingsRepository,
    private val transport: SendTransport
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val chatMutexes = ConcurrentHashMap<String, Mutex>()
    private val lastSendAtByChat = ConcurrentHashMap<String, Long>()

    fun validateBatchTags(tags: List<TaggedReplyEntity>): BatchValidationResult {
        val emptyKeys = tags.filter { it.draftText.isBlank() }.map { it.tagKey }.toSet()
        return if (emptyKeys.isEmpty()) {
            BatchValidationResult.Valid
        } else {
            BatchValidationResult.EmptyFields(emptyKeys)
        }
    }

    fun enqueuePlainReply(chat: DeckChatEntity, text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        scope.launch {
            val mutex = chatMutexes.getOrPut(chat.chatKey) { Mutex() }
            mutex.withLock {
                enforceDelay(chat.chatKey)
                executeSend(
                    chat = chat,
                    text = clean,
                    tag = null
                )
            }
        }
    }

    fun enqueueSingleTag(chat: DeckChatEntity, tag: TaggedReplyEntity) {
        val clean = tag.draftText.trim()
        if (clean.isEmpty()) {
            scope.launch {
                db.taggedReplyDao().updateStatus(tag.tagKey, TagSendStatus.FAILED.name, "Reply text cannot be empty")
            }
            return
        }
        scope.launch {
            db.taggedReplyDao().updateStatus(tag.tagKey, TagSendStatus.QUEUED.name, null)
            val mutex = chatMutexes.getOrPut(chat.chatKey) { Mutex() }
            mutex.withLock {
                enforceDelay(chat.chatKey)
                executeSend(chat, clean, tag)
            }
        }
    }

    suspend fun enqueueSendAllTags(chat: DeckChatEntity, tags: List<TaggedReplyEntity>): BatchValidationResult {
        val validation = validateBatchTags(tags)
        if (validation is BatchValidationResult.EmptyFields) {
            validation.emptyTagKeys.forEach { key ->
                db.taggedReplyDao().updateStatus(key, TagSendStatus.IDLE.name, "Please type a reply before sending all")
            }
            return validation
        }

        tags.forEach { tag ->
            db.taggedReplyDao().updateStatus(tag.tagKey, TagSendStatus.QUEUED.name, null)
        }

        scope.launch {
            val mutex = chatMutexes.getOrPut(chat.chatKey) { Mutex() }
            mutex.withLock {
                for (tag in tags) {
                    enforceDelay(chat.chatKey)
                    executeSend(chat, tag.draftText.trim(), tag)
                }
            }
        }
        return BatchValidationResult.Valid
    }

    private suspend fun enforceDelay(chatKey: String) {
        val delayMs = runCatching {
            settingsRepository.settingsFlow.first().sendDelayMs
        }.getOrDefault(750L).coerceIn(600L, 1500L)
        val lastAt = lastSendAtByChat[chatKey] ?: 0L
        val elapsed = System.currentTimeMillis() - lastAt
        if (elapsed in 0 until delayMs) {
            delay(delayMs - elapsed)
        }
    }

    private suspend fun executeSend(
        chat: DeckChatEntity,
        text: String,
        tag: TaggedReplyEntity?
    ) {
        val localMsgId = "local_${UUID.randomUUID().toString().take(12)}"
        val msgKey = buildMessageKey(chat.packageName, chat.chatJid, localMsgId)
        val now = System.currentTimeMillis()

        if (tag != null) {
            db.taggedReplyDao().updateStatus(tag.tagKey, TagSendStatus.SENDING.name, null)
        }

        val pendingMsg = ChatMessageEntity(
            messageKey = msgKey,
            chatKey = chat.chatKey,
            packageName = chat.packageName,
            chatJid = chat.chatJid,
            messageId = localMsgId,
            senderJid = "me",
            senderName = "You",
            text = text,
            messageType = "TEXT",
            timestamp = now,
            fromMe = true,
            deliveryStatus = DeliveryStatus.SENDING.name,
            quotedMessageId = tag?.quotedMessageId,
            quotedSenderName = tag?.quotedSenderName,
            quotedText = tag?.quotedText
        )
        db.chatMessageDao().upsert(pendingMsg)

        // Immediately remove the composer tag like WhatsApp once the bubble is inserted in chat_messages
        // (if delivery fails, the bubble itself displays the Failed status + Retry button).
        if (tag != null) {
            db.taggedReplyDao().deleteByKey(tag.tagKey)
        }

        val response = transport.send(
            pkg = chat.packageName,
            chatJid = chat.chatJid,
            displayName = chat.displayName,
            text = text,
            quotedMessageId = tag?.quotedMessageId,
            quotedFromMe = tag?.quotedFromMe ?: false,
            quotedParticipantJid = tag?.quotedParticipantJid
        )
        lastSendAtByChat[chat.chatKey] = System.currentTimeMillis()

        if (response.ok) {
            val status = if (response.sentWithoutQuote) {
                DeliveryStatus.SENT_WITHOUT_QUOTE.name
            } else {
                DeliveryStatus.SENT.name
            }
            db.chatMessageDao().updateDeliveryStatus(msgKey, status, null)
            val latestChat = db.deckChatDao().getByKey(chat.chatKey)
            if (latestChat != null) {
                db.deckChatDao().upsert(
                    latestChat.copy(
                        needsReply = false,
                        unreadCount = 0,
                        lastMessageText = text,
                        lastMessageType = "TEXT",
                        lastMessageFromMe = true,
                        lastMessageTimestamp = maxOf(latestChat.lastMessageTimestamp, now),
                        mainDraft = if (tag == null) "" else latestChat.mainDraft
                    )
                )
            }
            com.multichat.deck.bridge.BridgeEventBus.requestImmediateSync(chat.packageName)
        } else {
            val err = response.error ?: "Send failed"
            db.chatMessageDao().updateDeliveryStatus(msgKey, DeliveryStatus.FAILED.name, err)
        }

        db.bridgeLogDao().insert(
            BridgeLogEntity(
                timestamp = System.currentTimeMillis(),
                source = "DECK_SEND",
                eventType = if (response.ok) "send_ok" else "send_failed",
                summary = "${chat.displayName}: ${if (response.ok) "sent" else response.error}",
                payloadJson = response.toJson()
            )
        )
    }

    suspend fun retryFailedMessage(chat: DeckChatEntity, msg: ChatMessageEntity) {
        val mutex = chatMutexes.getOrPut(chat.chatKey) { Mutex() }
        mutex.withLock {
            enforceDelay(chat.chatKey)
            db.chatMessageDao().updateDeliveryStatus(msg.messageKey, DeliveryStatus.SENDING.name, null)
            val response = transport.send(
                pkg = chat.packageName,
                chatJid = chat.chatJid,
                displayName = chat.displayName,
                text = msg.text,
                quotedMessageId = msg.quotedMessageId,
                quotedFromMe = false,
                quotedParticipantJid = null
            )
            val now = System.currentTimeMillis()
            lastSendAtByChat[chat.chatKey] = now
            if (response.ok) {
                val status = if (response.sentWithoutQuote) {
                    DeliveryStatus.SENT_WITHOUT_QUOTE.name
                } else {
                    DeliveryStatus.SENT.name
                }
                db.chatMessageDao().updateDeliveryStatus(msg.messageKey, status, null)
                val latestChat = db.deckChatDao().getByKey(chat.chatKey)
                if (latestChat != null) {
                    db.deckChatDao().upsert(
                        latestChat.copy(
                            needsReply = false,
                            unreadCount = 0,
                            lastMessageText = msg.text,
                            lastMessageType = msg.messageType,
                            lastMessageFromMe = true,
                            lastMessageTimestamp = maxOf(latestChat.lastMessageTimestamp, now)
                        )
                    )
                }
                com.multichat.deck.bridge.BridgeEventBus.requestImmediateSync(chat.packageName)
            } else {
                db.chatMessageDao().updateDeliveryStatus(
                    msg.messageKey,
                    DeliveryStatus.FAILED.name,
                    response.error ?: "Retry failed"
                )
            }
            db.bridgeLogDao().insert(
                BridgeLogEntity(
                    timestamp = now,
                    source = "DECK_SEND",
                    eventType = if (response.ok) "retry_ok" else "retry_failed",
                    summary = "${chat.displayName}: ${if (response.ok) "retry sent" else response.error}",
                    payloadJson = response.toJson()
                )
            )
        }
    }

    suspend fun deleteFailedMessage(messageKey: String) {
        db.chatMessageDao().deleteByKey(messageKey)
    }
}

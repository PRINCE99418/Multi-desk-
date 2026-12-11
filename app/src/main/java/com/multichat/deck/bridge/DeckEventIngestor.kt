package com.multichat.deck.bridge

import android.content.Context
import com.multichat.deck.data.db.AppDatabase
import com.multichat.deck.data.db.BridgeLogEntity
import com.multichat.deck.data.db.ChatMessageEntity
import com.multichat.deck.data.db.DeckChatEntity
import com.multichat.deck.data.db.SeenChatEntity
import com.multichat.deck.data.model.buildChatKey
import com.multichat.deck.data.model.buildMessageKey
import com.multichat.deck.data.prefs.SettingsRepository
import kotlinx.coroutines.flow.first

class DeckEventIngestor(
    private val db: AppDatabase,
    private val settingsRepository: SettingsRepository
) {
    suspend fun ingest(event: BridgeEvent, source: String) {
        val logSummary = when (event) {
            is BridgeEvent.IncomingMessage -> "${event.pkg} <- ${event.senderName.ifBlank { event.chatJid }}: ${event.text.take(40)}"
            is BridgeEvent.OutgoingMessage -> "${event.pkg} -> ${event.chatJid}: ${event.text.take(40)}"
            is BridgeEvent.MessageStatusUpdate -> "${event.pkg} status ${event.messageId} -> ${event.status}"
            is BridgeEvent.MessageDeleted -> "${event.pkg} deleted ${event.messageId}"
            is BridgeEvent.MessageEdited -> "${event.pkg} edited ${event.messageId}"
            is BridgeEvent.MessageReaction -> "${event.pkg} react ${event.emoji ?: "cleared"} on ${event.messageId}"
            is BridgeEvent.ChatRead -> "${event.pkg} read ${event.chatJid}"
            is BridgeEvent.ChatSeen -> "${event.pkg} seen ${event.displayName}"
            is BridgeEvent.HookStatusReport -> "${event.pkg} hooks=${event.hooks.size} active=${event.moduleActive}"
            is BridgeEvent.AddChatFromWhatsAppMenu -> "${event.pkg} menu-add ${event.displayName}"
        }

        db.bridgeLogDao().insert(
            BridgeLogEntity(
                timestamp = event.timestamp,
                source = source,
                eventType = event.eventType,
                summary = logSummary,
                payloadJson = event.toJson()
            )
        )
        db.bridgeLogDao().trimLogs()

        val historyLimit = runCatching {
            settingsRepository.settingsFlow.first().historyLimitPerChat
        }.getOrDefault(500)

        when (event) {
            is BridgeEvent.IncomingMessage -> {
                val chatKey = buildChatKey(event.pkg, event.chatJid)
                val preview = formatPreview(event.type, event.text, event.caption)
                val displayName = if (event.isGroup) event.chatJid.substringBefore("@") else event.senderName.ifBlank { event.chatJid.substringBefore("@") }

                val existingSeen = db.seenChatDao().getByPackage(event.pkg).firstOrNull { it.chatKey == chatKey }
                db.seenChatDao().upsert(
                    SeenChatEntity(
                        chatKey = chatKey,
                        packageName = event.pkg,
                        chatJid = event.chatJid,
                        displayName = existingSeen?.displayName?.takeIf { it.isNotBlank() } ?: displayName,
                        isGroup = event.isGroup,
                        lastMessagePreview = preview,
                        lastTimestamp = event.timestamp,
                        source = source
                    )
                )

                val msgKey = buildMessageKey(event.pkg, event.chatJid, event.messageId)
                val quotedMsg = event.quotedMessageId?.let {
                    db.chatMessageDao().findByMessageId(event.pkg, event.chatJid, it)
                }
                val insertedId = db.chatMessageDao().insertIgnore(
                    ChatMessageEntity(
                        messageKey = msgKey,
                        chatKey = chatKey,
                        packageName = event.pkg,
                        chatJid = event.chatJid,
                        messageId = event.messageId,
                        senderJid = event.senderJid,
                        senderName = event.senderName.ifBlank { event.senderJid.substringBefore("@") },
                        text = event.text,
                        messageType = event.type,
                        caption = event.caption,
                        mediaSizeBytes = event.mediaSizeBytes,
                        timestamp = event.timestamp,
                        fromMe = false,
                        deliveryStatus = "NONE",
                        quotedMessageId = event.quotedMessageId,
                        quotedSenderName = event.quotedSenderName ?: quotedMsg?.senderName,
                        quotedText = event.quotedText ?: quotedMsg?.text
                    )
                )

                if (insertedId != -1L) {
                    val deckChat = db.deckChatDao().getByKey(chatKey)
                    if (deckChat != null) {
                        db.deckChatDao().upsert(
                            deckChat.copy(
                                unreadCount = deckChat.unreadCount + 1,
                                needsReply = true,
                                lastMessageText = preview,
                                lastMessageType = event.type,
                                lastMessageFromMe = false,
                                lastMessageTimestamp = maxOf(deckChat.lastMessageTimestamp, event.timestamp)
                            )
                        )
                        db.chatMessageDao().trimChatHistory(chatKey, historyLimit)
                    }
                }
                BridgeStatusStore.markHeartbeat(event.pkg)
            }

            is BridgeEvent.OutgoingMessage -> {
                val chatKey = buildChatKey(event.pkg, event.chatJid)
                val preview = formatPreview(event.type, event.text, event.caption)
                val msgKey = buildMessageKey(event.pkg, event.chatJid, event.messageId)
                val quotedMsg = event.quotedMessageId?.let {
                    db.chatMessageDao().findByMessageId(event.pkg, event.chatJid, it)
                }
                val insertedId = db.chatMessageDao().insertIgnore(
                    ChatMessageEntity(
                        messageKey = msgKey,
                        chatKey = chatKey,
                        packageName = event.pkg,
                        chatJid = event.chatJid,
                        messageId = event.messageId,
                        senderJid = event.senderJid,
                        senderName = event.senderName.ifBlank { "You" },
                        text = event.text,
                        messageType = event.type,
                        caption = event.caption,
                        mediaSizeBytes = event.mediaSizeBytes,
                        timestamp = event.timestamp,
                        fromMe = true,
                        deliveryStatus = event.status,
                        quotedMessageId = event.quotedMessageId,
                        quotedSenderName = event.quotedSenderName ?: quotedMsg?.senderName,
                        quotedText = event.quotedText ?: quotedMsg?.text
                    )
                )
                if (insertedId != -1L) {
                    val deckChat = db.deckChatDao().getByKey(chatKey)
                    if (deckChat != null) {
                        db.deckChatDao().upsert(
                            deckChat.copy(
                                needsReply = false,
                                unreadCount = 0,
                                lastMessageText = preview,
                                lastMessageType = event.type,
                                lastMessageFromMe = true,
                                lastMessageTimestamp = maxOf(deckChat.lastMessageTimestamp, event.timestamp)
                            )
                        )
                        db.chatMessageDao().trimChatHistory(chatKey, historyLimit)
                    }
                }
                BridgeStatusStore.markHeartbeat(event.pkg)
            }

            is BridgeEvent.MessageStatusUpdate -> {
                val msgKey = buildMessageKey(event.pkg, event.chatJid, event.messageId)
                db.chatMessageDao().updateDeliveryStatus(msgKey, event.status, null)
            }

            is BridgeEvent.MessageDeleted -> {
                db.chatMessageDao().markDeleted(event.pkg, event.chatJid, event.messageId)
            }

            is BridgeEvent.MessageEdited -> {
                db.chatMessageDao().markEdited(event.pkg, event.chatJid, event.messageId, event.newText)
            }

            is BridgeEvent.MessageReaction -> {
                db.chatMessageDao().updateReaction(event.pkg, event.chatJid, event.messageId, event.emoji)
            }

            is BridgeEvent.ChatRead -> {
                val chatKey = buildChatKey(event.pkg, event.chatJid)
                db.deckChatDao().clearUnread(chatKey)
            }

            is BridgeEvent.ChatSeen -> {
                val chatKey = buildChatKey(event.pkg, event.chatJid)
                db.seenChatDao().upsert(
                    SeenChatEntity(
                        chatKey = chatKey,
                        packageName = event.pkg,
                        chatJid = event.chatJid,
                        displayName = event.displayName,
                        isGroup = event.isGroup,
                        lastMessagePreview = event.lastPreview,
                        lastTimestamp = event.timestamp,
                        source = source
                    )
                )
            }

            is BridgeEvent.HookStatusReport -> {
                BridgeStatusStore.updateFromReport(event)
            }

            is BridgeEvent.AddChatFromWhatsAppMenu -> {
                val chatKey = buildChatKey(event.pkg, event.chatJid)
                val maxOrder = db.deckChatDao().getMaxSortOrder()
                db.deckChatDao().insertIfAbsent(
                    DeckChatEntity(
                        chatKey = chatKey,
                        packageName = event.pkg,
                        chatJid = event.chatJid,
                        displayName = event.displayName,
                        isGroup = event.isGroup,
                        sortOrder = maxOrder + 1
                    )
                )
            }
        }

        BridgeEventBus.tryEmit(event)
    }

    private fun formatPreview(type: String, text: String, caption: String?): String {
        if (text.isNotBlank()) return text
        return when (type.uppercase()) {
            "IMAGE" -> "[Photo] ${caption.orEmpty()}".trim()
            "VIDEO" -> "[Video] ${caption.orEmpty()}".trim()
            "VOICE", "AUDIO" -> "[Voice note]"
            "DOCUMENT" -> "[Document] ${caption.orEmpty()}".trim()
            "STICKER" -> "[Sticker]"
            "LOCATION" -> "[Location]"
            "CONTACT" -> "[Contact]"
            else -> ""
        }
    }

    companion object {
        fun create(context: Context): DeckEventIngestor {
            return DeckEventIngestor(
                AppDatabase.getInstance(context),
                SettingsRepository(context)
            )
        }
    }
}

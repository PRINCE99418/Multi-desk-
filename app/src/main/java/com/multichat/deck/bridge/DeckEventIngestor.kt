package com.multichat.deck.bridge

import android.content.Context
import com.multichat.deck.data.db.AppDatabase
import com.multichat.deck.data.db.BridgeLogEntity
import com.multichat.deck.data.db.ChatMessageEntity
import com.multichat.deck.data.db.DeckChatEntity
import com.multichat.deck.data.db.SeenChatEntity
import com.multichat.deck.data.model.buildChatKey
import com.multichat.deck.data.model.buildMessageKey
import com.multichat.deck.data.model.isUselessNotificationText
import com.multichat.deck.data.model.isUselessPickerEntry
import com.multichat.deck.data.model.isValidWhatsAppChatJid
import com.multichat.deck.data.model.sanitizePickerPreview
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
                if (source == "NOTIFICATION" && isUselessNotificationText(event.senderName, event.text)) {
                    return
                }
                val resolvedJid = if (source == "NOTIFICATION") {
                    resolveNotificationChatJid(event.pkg, event.senderName, event.chatJid)
                } else {
                    event.chatJid
                }
                if (!isValidWhatsAppChatJid(resolvedJid, allowSyntheticNotificationJid = (source == "NOTIFICATION"))) {
                    if (source == "XPOSED") {
                        BridgeStatusStore.markHeartbeat(event.pkg)
                    }
                    return
                }
                val chatKey = buildChatKey(event.pkg, resolvedJid)
                val preview = formatPreview(event.type, event.text, event.caption)
                val displayName = if (event.isGroup) resolvedJid.substringBefore("@") else event.senderName.ifBlank { resolvedJid.substringBefore("@") }

                // Deduplicate ONLY when matching an exact messageId or reconciling a synthetic notification placeholder.
                // Never drop two distinct real WhatsApp messages just because they have the same text (e.g. "ok", "Acha").
                val exactExisting = db.chatMessageDao().findByMessageId(event.pkg, resolvedJid, event.messageId)
                if (exactExisting != null) {
                    if (source == "XPOSED") {
                        BridgeStatusStore.markRealtimeMessage(event.pkg)
                    }
                    return
                }

                val dupWindow = if (source == "NOTIFICATION") 25_000L else 15_000L
                val existingDup = if (event.text.isNotBlank()) {
                    db.chatMessageDao().findRecentByText(
                        chatKey = chatKey,
                        fromMe = false,
                        text = event.text,
                        minTs = event.timestamp - dupWindow,
                        maxTs = event.timestamp + dupWindow
                    )
                } else {
                    null
                }
                val isSyntheticReconciliation = existingDup != null && (
                    source == "NOTIFICATION" ||
                        existingDup.messageId.startsWith("notif_") ||
                        existingDup.messageId == event.messageId
                    )
                if (isSyntheticReconciliation && existingDup != null) {
                    if (source == "XPOSED" && existingDup.messageId.startsWith("notif_")) {
                        db.chatMessageDao().linkWhatsAppMessageId(existingDup.messageKey, event.messageId, existingDup.deliveryStatus)
                    }
                    if (source == "XPOSED") {
                        BridgeStatusStore.markRealtimeMessage(event.pkg)
                    }
                    return
                }

                val existingSeen = db.seenChatDao().getByPackage(event.pkg).firstOrNull { it.chatKey == chatKey }
                val finalDisplayName = existingSeen?.displayName?.takeIf { it.isNotBlank() } ?: displayName
                val cleanPreview = sanitizePickerPreview(preview)
                if (!isUselessPickerEntry(resolvedJid, finalDisplayName, cleanPreview, event.timestamp, source)) {
                    db.seenChatDao().upsert(
                        SeenChatEntity(
                            chatKey = chatKey,
                            packageName = event.pkg,
                            chatJid = resolvedJid,
                            displayName = finalDisplayName,
                            isGroup = event.isGroup,
                            lastMessagePreview = cleanPreview,
                            lastTimestamp = event.timestamp,
                            source = source
                        )
                    )
                }

                val msgKey = buildMessageKey(event.pkg, resolvedJid, event.messageId)
                val quotedMsg = event.quotedMessageId?.let {
                    db.chatMessageDao().findByMessageId(event.pkg, resolvedJid, it)
                }
                val insertedId = db.chatMessageDao().insertIgnore(
                    ChatMessageEntity(
                        messageKey = msgKey,
                        chatKey = chatKey,
                        packageName = event.pkg,
                        chatJid = resolvedJid,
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
                        quotedText = event.quotedText ?: quotedMsg?.text,
                        whatsappMessageId = if (source == "XPOSED") event.messageId else null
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
                if (source == "XPOSED") {
                    BridgeStatusStore.markRealtimeMessage(event.pkg)
                }
            }

            is BridgeEvent.OutgoingMessage -> {
                val chatKey = buildChatKey(event.pkg, event.chatJid)
                val preview = formatPreview(event.type, event.text, event.caption)

                // Reconcile ONLY against synthetic local_* messages created by SendQueueManager so real repeated texts never collide
                val recentLocal = if (event.text.isNotBlank()) {
                    db.chatMessageDao().findRecentByText(
                        chatKey = chatKey,
                        fromMe = true,
                        text = event.text.trim(),
                        minTs = event.timestamp - 120_000L,
                        maxTs = event.timestamp + 120_000L
                    )?.takeIf { it.messageId.startsWith("local_") && it.whatsappMessageId == null }
                } else {
                    null
                }
                if (recentLocal != null) {
                    val bestStatus = pickHigherStatus(recentLocal.deliveryStatus, event.status)
                    db.chatMessageDao().linkWhatsAppMessageId(
                        messageKey = recentLocal.messageKey,
                        waMsgId = event.messageId,
                        status = bestStatus
                    )
                    if (source == "XPOSED") {
                        BridgeStatusStore.markRealtimeMessage(event.pkg)
                    }
                    return
                }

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
                        quotedText = event.quotedText ?: quotedMsg?.text,
                        whatsappMessageId = event.messageId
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
                } else {
                    val existing = db.chatMessageDao().findByMessageId(event.pkg, event.chatJid, event.messageId)
                    if (existing != null) {
                        val best = pickHigherStatus(existing.deliveryStatus, event.status)
                        if (best != existing.deliveryStatus) {
                            db.chatMessageDao().updateDeliveryStatus(existing.messageKey, best, null)
                        }
                    }
                }
                if (source == "XPOSED") {
                    BridgeStatusStore.markRealtimeMessage(event.pkg)
                }
            }

            is BridgeEvent.MessageStatusUpdate -> {
                val existing = db.chatMessageDao().findByMessageId(event.pkg, event.chatJid, event.messageId)
                if (existing != null) {
                    val best = pickHigherStatus(existing.deliveryStatus, event.status)
                    db.chatMessageDao().updateDeliveryStatus(existing.messageKey, best, null)
                } else {
                    db.chatMessageDao().updateStatusByAnyId(event.pkg, event.chatJid, event.messageId, event.status, null)
                }
                if (source == "XPOSED") {
                    BridgeStatusStore.markHeartbeat(event.pkg)
                }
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
                if (isValidWhatsAppChatJid(event.chatJid) &&
                    !isUselessPickerEntry(event.chatJid, event.displayName, event.lastPreview, event.timestamp, source)
                ) {
                    val chatKey = buildChatKey(event.pkg, event.chatJid)
                    db.seenChatDao().upsert(
                        SeenChatEntity(
                            chatKey = chatKey,
                            packageName = event.pkg,
                            chatJid = event.chatJid,
                            displayName = event.displayName,
                            isGroup = event.isGroup,
                            lastMessagePreview = sanitizePickerPreview(event.lastPreview),
                            lastTimestamp = event.timestamp,
                            source = source
                        )
                    )
                }
            }

            is BridgeEvent.HookStatusReport -> {
                BridgeStatusStore.updateFromReport(event)
            }

            is BridgeEvent.AddChatFromWhatsAppMenu -> {
                if (isValidWhatsAppChatJid(event.chatJid)) {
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
        }

        BridgeEventBus.tryEmit(event)
    }

    private fun pickHigherStatus(current: String, incoming: String): String {
        fun rank(s: String): Int = when (s.uppercase()) {
            "FAILED" -> 0
            "SENDING" -> 1
            "SENT_WITHOUT_QUOTE" -> 2
            "SENT" -> 3
            "DELIVERED" -> 4
            "READ" -> 5
            else -> 0
        }
        return if (rank(incoming) >= rank(current)) incoming else current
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

    private suspend fun resolveNotificationChatJid(pkg: String, rawSenderName: String, fallbackJid: String): String {
        val cleaned = rawSenderName
            .replace(Regex("[\\u200E\\u200F\\u202A-\\u202E\\u2066-\\u2069]"), "")
            .replace(Regex("\\s*\\(\\d+\\s+[^)]*\\)\\s*$"), "")
            .trim()
            .replace(Regex("\\s+"), " ")
        if (cleaned.isBlank()) return fallbackJid

        db.deckChatDao().findByDisplayName(pkg, cleaned)?.chatJid?.let { return it }
        db.seenChatDao().findByDisplayName(pkg, cleaned)?.chatJid?.let { return it }

        val digits = cleaned.filter { it.isDigit() }
        val lower = cleaned.lowercase()
        val deckChats = db.deckChatDao().getAllDeckChats().filter { it.packageName == pkg }
        deckChats.firstOrNull { c ->
            val cn = c.displayName.trim().lowercase()
            cn == lower ||
                (digits.length >= 7 && c.chatJid.substringBefore("@").filter { it.isDigit() }.endsWith(digits.takeLast(10)))
        }?.chatJid?.let { return it }

        val seenChats = db.seenChatDao().getByPackage(pkg)
        seenChats.firstOrNull { s ->
            val sn = s.displayName.trim().lowercase()
            sn == lower ||
                (digits.length >= 7 && s.chatJid.substringBefore("@").filter { it.isDigit() }.endsWith(digits.takeLast(10)))
        }?.chatJid?.let { return it }

        return fallbackJid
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

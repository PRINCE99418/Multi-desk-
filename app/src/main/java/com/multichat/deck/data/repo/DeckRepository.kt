package com.multichat.deck.data.repo

import android.content.Context
import com.multichat.deck.bridge.SocketBridgeClient
import com.multichat.deck.data.db.AppDatabase
import com.multichat.deck.data.db.BridgeLogEntity
import com.multichat.deck.data.db.ChatMessageEntity
import com.multichat.deck.data.db.DeckChatEntity
import com.multichat.deck.data.db.QuickReplyEntity
import com.multichat.deck.data.db.SeenChatEntity
import com.multichat.deck.data.db.TaggedReplyEntity
import com.multichat.deck.data.model.TagSendStatus
import com.multichat.deck.data.model.buildChatKey
import com.multichat.deck.data.prefs.SettingsRepository
import com.multichat.deck.domain.BatchValidationResult
import com.multichat.deck.domain.DeckBackupManager
import com.multichat.deck.domain.SendQueueManager
import com.multichat.deck.root.DbReadResult
import com.multichat.deck.root.WhatsAppDbReader
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first

data class PickerSourceResult(
    val chats: List<SeenChatEntity>,
    val diagnosticNotice: String?
)

sealed interface TagAddResult {
    data object Added : TagAddResult
    data object LimitReached : TagAddResult
}

data class RemovedChatSnapshot(
    val chat: DeckChatEntity,
    val tags: List<TaggedReplyEntity>,
    val deletedHistory: Boolean
)

class DeckRepository(
    private val context: Context,
    private val db: AppDatabase,
    val settingsRepository: SettingsRepository,
    val socketBridgeClient: SocketBridgeClient,
    val dbReader: WhatsAppDbReader,
    val sendQueueManager: SendQueueManager,
    val backupManager: DeckBackupManager
) {
    val deckChatsFlow: Flow<List<DeckChatEntity>> = db.deckChatDao().observeDeckChats()
    val allTagsFlow: Flow<List<TaggedReplyEntity>> = db.taggedReplyDao().observeAllTags()
    val seenChatsFlow: Flow<List<SeenChatEntity>> = db.seenChatDao().observeSeenChats()
    val quickRepliesFlow: Flow<List<QuickReplyEntity>> = db.quickReplyDao().observeAll()
    val bridgeLogsFlow: Flow<List<BridgeLogEntity>> = db.bridgeLogDao().observeRecentLogs(50)

    fun observeMessagesForChat(chatKey: String, limit: Int): Flow<List<ChatMessageEntity>> =
        db.chatMessageDao().observeRecentMessages(chatKey, limit)

    suspend fun loadPickerChatsForPackage(pkg: String): PickerSourceResult {
        val dbRes = dbReader.readRecentChats(pkg, limit = 150)
        val seen = db.seenChatDao().getByPackage(pkg)

        return when (dbRes) {
            is DbReadResult.Success -> {
                val merged = LinkedHashMap<String, SeenChatEntity>()
                dbRes.data.forEach { merged[it.chatKey] = it }
                seen.forEach { s ->
                    val existing = merged[s.chatKey]
                    if (existing == null || s.lastTimestamp > existing.lastTimestamp) {
                        merged[s.chatKey] = s
                    }
                }
                db.seenChatDao().upsertAll(merged.values.toList())
                PickerSourceResult(
                    chats = merged.values.sortedByDescending { it.lastTimestamp },
                    diagnosticNotice = null
                )
            }

            is DbReadResult.Error -> {
                PickerSourceResult(
                    chats = seen.sortedByDescending { it.lastTimestamp },
                    diagnosticNotice = dbRes.userMessage
                )
            }
        }
    }

    suspend fun addChatsToDeck(candidates: List<SeenChatEntity>): Int {
        var order = db.deckChatDao().getMaxSortOrder()
        var added = 0
        val historyLimit = runCatching {
            settingsRepository.settingsFlow.first().historyLimitPerChat
        }.getOrDefault(500)

        for (candidate in candidates) {
            val chatKey = buildChatKey(candidate.packageName, candidate.chatJid)
            if (db.deckChatDao().getByKey(chatKey) != null) continue
            order += 1
            val inserted = db.deckChatDao().insertIfAbsent(
                DeckChatEntity(
                    chatKey = chatKey,
                    packageName = candidate.packageName,
                    chatJid = candidate.chatJid,
                    displayName = candidate.displayName,
                    isGroup = candidate.isGroup,
                    sortOrder = order,
                    lastMessageText = candidate.lastMessagePreview,
                    lastMessageTimestamp = candidate.lastTimestamp
                )
            )
            if (inserted != -1L) {
                added += 1
                // Load recent history once from read-only copy of msgstore.db if available
                val historyRes = dbReader.readChatHistory(
                    pkg = candidate.packageName,
                    chatJid = candidate.chatJid,
                    limit = minOf(historyLimit, 100)
                )
                if (historyRes is DbReadResult.Success && historyRes.data.isNotEmpty()) {
                    db.chatMessageDao().insertAllIgnore(historyRes.data)
                    val latest = historyRes.data.last()
                    val current = db.deckChatDao().getByKey(chatKey)
                    if (current != null) {
                        db.deckChatDao().upsert(
                            current.copy(
                                lastMessageText = latest.text.ifBlank { "[${latest.messageType}]" },
                                lastMessageType = latest.messageType,
                                lastMessageFromMe = latest.fromMe,
                                lastMessageTimestamp = latest.timestamp,
                                needsReply = !latest.fromMe
                            )
                        )
                    }
                } else {
                    // Check if local history already existed from prior add
                    val localExisting = db.chatMessageDao().getMessagesForChat(chatKey)
                    if (localExisting.isNotEmpty()) {
                        val latest = localExisting.last()
                        val current = db.deckChatDao().getByKey(chatKey)
                        if (current != null) {
                            db.deckChatDao().upsert(
                                current.copy(
                                    lastMessageText = latest.text.ifBlank { "[${latest.messageType}]" },
                                    lastMessageType = latest.messageType,
                                    lastMessageFromMe = latest.fromMe,
                                    lastMessageTimestamp = latest.timestamp
                                )
                            )
                        }
                    }
                }
            }
        }
        return added
    }

    suspend fun removeChatFromDeck(chatKey: String, deleteHistory: Boolean): RemovedChatSnapshot? {
        val chat = db.deckChatDao().getByKey(chatKey) ?: return null
        val tags = db.taggedReplyDao().getTagsForChat(chatKey)
        db.deckChatDao().deleteByKey(chatKey)
        db.taggedReplyDao().deleteForChat(chatKey)
        if (deleteHistory) {
            db.chatMessageDao().deleteForChat(chatKey)
        }
        return RemovedChatSnapshot(chat, tags, deleteHistory)
    }

    suspend fun restoreRemovedChat(snapshot: RemovedChatSnapshot) {
        db.deckChatDao().upsert(snapshot.chat)
        snapshot.tags.forEach { db.taggedReplyDao().upsert(it) }
    }

    suspend fun removeAllChats(deleteHistory: Boolean) {
        db.deckChatDao().deleteAll()
        db.taggedReplyDao().deleteAll()
        if (deleteHistory) {
            db.chatMessageDao().deleteAll()
        }
    }

    suspend fun setExpanded(chatKey: String, expanded: Boolean) {
        db.deckChatDao().setExpanded(chatKey, expanded)
    }

    suspend fun setAllExpanded(expanded: Boolean) {
        db.deckChatDao().setAllExpanded(expanded)
    }

    suspend fun togglePin(chat: DeckChatEntity) {
        db.deckChatDao().setPinned(chat.chatKey, !chat.isPinned)
    }

    suspend fun toggleMute(chat: DeckChatEntity) {
        db.deckChatDao().setMuted(chat.chatKey, !chat.isMuted)
    }

    suspend fun setColorLabel(chatKey: String, colorIndex: Int?) {
        db.deckChatDao().setColorLabel(chatKey, colorIndex)
    }

    suspend fun snoozeChat(chatKey: String, minutes: Int) {
        val until = if (minutes <= 0) 0L else System.currentTimeMillis() + minutes * 60_000L
        db.deckChatDao().setSnoozedUntil(chatKey, until)
    }

    suspend fun markHandled(chat: DeckChatEntity) {
        db.deckChatDao().markHandled(chat.chatKey)
        socketBridgeClient.markChatRead(chat.packageName, chat.chatJid)
    }

    suspend fun updateMainDraft(chatKey: String, draft: String) {
        db.deckChatDao().updateMainDraft(chatKey, draft)
    }

    suspend fun reorderChats(orderedKeys: List<String>) {
        orderedKeys.forEachIndexed { idx, key ->
            db.deckChatDao().updateSortOrder(key, idx)
        }
    }

    suspend fun tagMessageForReply(chatKey: String, msg: ChatMessageEntity): TagAddResult {
        val count = db.taggedReplyDao().countForChat(chatKey)
        val tagKey = "$chatKey:${msg.messageId}"
        val existing = db.taggedReplyDao().getTagsForChat(chatKey).any { it.tagKey == tagKey }
        if (!existing && count >= 4) {
            return TagAddResult.LimitReached
        }
        val preview = msg.text.ifBlank { msg.caption ?: "[${msg.messageType}]" }
        db.taggedReplyDao().upsert(
            TaggedReplyEntity(
                tagKey = tagKey,
                chatKey = chatKey,
                quotedMessageId = msg.messageId,
                quotedFromMe = msg.fromMe,
                quotedParticipantJid = msg.senderJid,
                quotedSenderName = if (msg.fromMe) "You" else msg.senderName,
                quotedText = preview,
                draftText = "",
                sendStatus = TagSendStatus.IDLE.name
            )
        )
        return TagAddResult.Added
    }

    suspend fun updateTagDraft(tagKey: String, draft: String) {
        db.taggedReplyDao().updateDraft(tagKey, draft)
    }

    suspend fun removeTag(tagKey: String) {
        db.taggedReplyDao().deleteByKey(tagKey)
    }

    fun sendMainReply(chat: DeckChatEntity, text: String) {
        sendQueueManager.enqueuePlainReply(chat, text)
    }

    fun sendSingleTag(chat: DeckChatEntity, tag: TaggedReplyEntity) {
        sendQueueManager.enqueueSingleTag(chat, tag)
    }

    suspend fun sendAllTags(chat: DeckChatEntity, tags: List<TaggedReplyEntity>): BatchValidationResult {
        return sendQueueManager.enqueueSendAllTags(chat, tags)
    }

    suspend fun retryFailedMessage(chat: DeckChatEntity, msg: ChatMessageEntity) {
        sendQueueManager.retryFailedMessage(chat, msg)
    }

    suspend fun addQuickReply(chatKey: String?, label: String, body: String) {
        if (body.isBlank()) return
        db.quickReplyDao().insert(
            QuickReplyEntity(
                chatKey = chatKey,
                label = label.ifBlank { body.take(16) },
                body = body.trim()
            )
        )
    }

    suspend fun deleteQuickReply(id: Long) {
        db.quickReplyDao().deleteById(id)
    }

    suspend fun exportDeckJson(): String = backupManager.exportDeckJson()

    suspend fun importDeckJson(raw: String): Result<Int> = backupManager.importDeckJson(raw)

    suspend fun clearBridgeLogs() = db.bridgeLogDao().clearAll()

    suspend fun sendTestMessageToOwnNumber(pkg: String, ownPhone: String): String {
        val clean = ownPhone.filter { it.isDigit() }
        if (clean.length < 7) return "Enter your phone number with country code (e.g. 923001234567)"
        val jid = "${clean}@s.whatsapp.net"
        val res = socketBridgeClient.sendTextWithQuote(
            pkg = pkg,
            chatJid = jid,
            text = "MultiChat Deck bridge test (${System.currentTimeMillis() % 10000})"
        )
        return if (res.ok) {
            "Test send succeeded (${if (res.sentWithoutQuote) "plain" else "bridge"})"
        } else {
            "Test send failed: ${res.error}"
        }
    }
}

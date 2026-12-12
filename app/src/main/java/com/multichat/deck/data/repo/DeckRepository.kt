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
import com.multichat.deck.data.model.isUselessPickerEntry
import com.multichat.deck.data.model.normalizePhoneToJid
import com.multichat.deck.data.model.sanitizePickerPreview
import com.multichat.deck.data.prefs.SettingsRepository
import com.multichat.deck.domain.BatchValidationResult
import com.multichat.deck.domain.DeckBackupManager
import com.multichat.deck.domain.SendQueueManager
import com.multichat.deck.root.DbReadResult
import com.multichat.deck.root.WhatsAppDbReader
import com.multichat.deck.service.AccessibilityAutoSender
import com.multichat.deck.util.ParsedSharedContact
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.math.abs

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
        val bridgeChats = socketBridgeClient.fetchRecentChatsViaBridge(pkg, limit = 150)
        val dbRes = if (!bridgeChats.isNullOrEmpty()) {
            DbReadResult.Success(bridgeChats, "bridge_in_process(${bridgeChats.size})")
        } else {
            dbReader.readRecentChats(pkg, limit = 150)
        }
        val seen = db.seenChatDao().getByPackage(pkg)

        // Purge any stale useless / system / synthetic notification entries from seen_chats
        val uselessKeys = seen
            .filter { isUselessPickerEntry(it.chatJid, it.displayName, it.lastMessagePreview, it.lastTimestamp, it.source) }
            .map { it.chatKey }
        if (uselessKeys.isNotEmpty()) {
            db.seenChatDao().deleteByKeys(uselessKeys)
        }
        val uselessSet = uselessKeys.toHashSet()
        val validSeen = seen
            .filterNot { it.chatKey in uselessSet }
            .map { it.copy(lastMessagePreview = sanitizePickerPreview(it.lastMessagePreview)) }

        val hiddenKeys = runCatching {
            settingsRepository.settingsFlow.first().hiddenPickerKeys
        }.getOrDefault(emptySet())

        return when (dbRes) {
            is DbReadResult.Success -> {
                val merged = LinkedHashMap<String, SeenChatEntity>()
                dbRes.data
                    .filterNot { isUselessPickerEntry(it.chatJid, it.displayName, it.lastMessagePreview, it.lastTimestamp, it.source) }
                    .forEach { merged[it.chatKey] = it }

                val canonicalNames = merged.values
                    .mapTo(HashSet()) { it.displayName.trim().lowercase() }

                validSeen.forEach { s ->
                    if (s.source == "NOTIFICATION" && s.displayName.trim().lowercase() in canonicalNames) {
                        return@forEach
                    }
                    val existing = merged[s.chatKey]
                    if (existing == null || s.lastTimestamp > existing.lastTimestamp) {
                        merged[s.chatKey] = s
                    }
                }
                if (merged.isNotEmpty()) {
                    db.seenChatDao().upsertAll(merged.values.toList())
                }
                PickerSourceResult(
                    chats = merged.values
                        .filterNot { it.chatKey in hiddenKeys }
                        .sortedByDescending { it.lastTimestamp },
                    diagnosticNotice = null
                )
            }

            is DbReadResult.Error -> {
                PickerSourceResult(
                    chats = validSeen
                        .filterNot { it.chatKey in hiddenKeys }
                        .sortedByDescending { it.lastTimestamp },
                    diagnosticNotice = dbRes.userMessage
                )
            }
        }
    }

    suspend fun removePickerChat(chatKey: String) {
        db.seenChatDao().deleteByKey(chatKey)
        settingsRepository.hidePickerChatKey(chatKey)
    }

    suspend fun loadWhatsAppContacts(pkg: String): List<PhoneContactItem> {
        val bridgeContacts = socketBridgeClient.fetchContactsViaBridge(pkg, limit = 600)
        if (!bridgeContacts.isNullOrEmpty()) {
            return bridgeContacts
        }
        val dbRes = dbReader.readWhatsAppContacts(pkg)
        if (dbRes is DbReadResult.Success && dbRes.data.isNotEmpty()) {
            return dbRes.data
        }
        // Fallback: extract 1-on-1 phone contacts from locally cached seen_chats
        val seen = db.seenChatDao().getByPackage(pkg)
        return seen
            .filter { !it.isGroup && it.chatJid.endsWith("@s.whatsapp.net") }
            .mapNotNull { s ->
                val digits = s.chatJid.substringBefore("@").replace(Regex(":[0-9]+$"), "").filter { it.isDigit() }
                if (digits.length < 7) null
                else PhoneContactItem(
                    id = "seen_$digits",
                    displayName = s.displayName.ifBlank { "+$digits" },
                    phoneNumber = "+$digits"
                )
            }
            .distinctBy { it.phoneNumber }
            .sortedBy { it.displayName.lowercase() }
    }

    suspend fun isChatTitleInDeck(pkg: String, chatTitle: String): Boolean {
        val clean = chatTitle.trim()
        if (clean.isBlank()) return false
        val digits = clean.filter { it.isDigit() }
        val existing = db.deckChatDao().getAllDeckChats().filter { it.packageName == pkg }
        return existing.any { chat ->
            chat.displayName.trim().equals(clean, ignoreCase = true) ||
                (digits.length >= 7 && chat.chatJid.substringBefore("@").filter { it.isDigit() }.endsWith(digits.takeLast(10)))
        }
    }

    suspend fun addChatFromWhatsAppScreen(pkg: String, chatTitle: String): Pair<Boolean, String> {
        val clean = chatTitle.trim()
        if (clean.isBlank()) return false to ""
        val digits = clean.filter { it.isDigit() }

        // 1. Check if already in Deck
        val existingDeck = db.deckChatDao().getAllDeckChats().firstOrNull { chat ->
            chat.packageName == pkg && (
                chat.displayName.trim().equals(clean, ignoreCase = true) ||
                    (digits.length >= 7 && chat.chatJid.substringBefore("@").filter { it.isDigit() }.endsWith(digits.takeLast(10)))
                )
        }
        if (existingDeck != null) {
            return false to existingDeck.displayName
        }

        // 2. Check seen_chats for exact match with a real JID
        val seenList = db.seenChatDao().getByPackage(pkg)
        val seenMatch = seenList.firstOrNull { s ->
            s.displayName.trim().equals(clean, ignoreCase = true) ||
                (digits.length >= 7 && s.chatJid.substringBefore("@").filter { it.isDigit() }.endsWith(digits.takeLast(10)))
        }

        // 3. Query WhatsApp's live DB via Binder bridge (or root fallback) to get canonical JID & group status
        val bridgeMatch = socketBridgeClient.fetchRecentChatsViaBridge(pkg, limit = 200)?.let { list ->
            list.firstOrNull { it.displayName.trim().equals(clean, ignoreCase = true) }
                ?: if (digits.length >= 7) {
                    val tail = digits.takeLast(10)
                    list.firstOrNull {
                        it.chatJid.substringBefore("@").filter { ch -> ch.isDigit() }.endsWith(tail)
                    }
                } else null
        }
        val dbMatch = bridgeMatch ?: dbReader.findChatByNameOrNumber(pkg, clean)

        val candidate = dbMatch ?: seenMatch ?: run {
            val nonPhoneLetters = clean.count { it.isLetter() }
            val jid = if (nonPhoneLetters == 0 && digits.length in 7..15) {
                if (clean.startsWith("+")) "${digits}@s.whatsapp.net"
                else normalizePhoneToJid("92", digits)
            } else {
                val slug = clean.lowercase().replace(Regex("[^a-z0-9]"), "").take(24).ifBlank {
                    "chat_${System.currentTimeMillis() % 100000}"
                }
                "wa_name_${slug}@s.whatsapp.net"
            }
            SeenChatEntity(
                chatKey = buildChatKey(pkg, jid),
                packageName = pkg,
                chatJid = jid,
                displayName = clean,
                isGroup = false,
                lastMessagePreview = "Added from WhatsApp",
                lastTimestamp = System.currentTimeMillis(),
                source = "WHATSAPP_SCREEN"
            )
        }

        val addedCount = addChatsToDeck(listOf(candidate))
        return (addedCount > 0) to candidate.displayName
    }

    suspend fun addSharedContact(pkg: String, parsed: ParsedSharedContact): Pair<Boolean, String> {
        val candidate = SeenChatEntity(
            chatKey = buildChatKey(pkg, parsed.chatJid),
            packageName = pkg,
            chatJid = parsed.chatJid,
            displayName = parsed.displayName,
            isGroup = false,
            lastMessagePreview = "+${parsed.phoneDigits}",
            lastTimestamp = System.currentTimeMillis(),
            source = "SHARED"
        )
        val addedCount = addChatsToDeck(listOf(candidate))
        return (addedCount > 0) to candidate.displayName
    }

    suspend fun addChatsToDeck(candidates: List<SeenChatEntity>): Int {
        var order = db.deckChatDao().getMaxSortOrder()
        var added = 0
        val historyLimit = runCatching {
            settingsRepository.settingsFlow.first().historyLimitPerChat
        }.getOrDefault(500)

        for (candidate in candidates) {
            val chatKey = buildChatKey(candidate.packageName, candidate.chatJid)
            settingsRepository.unhidePickerChatKey(chatKey)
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
                // Load recent history via Binder bridge first, falling back to read-only root snapshot
                val historyLimitCapped = minOf(historyLimit, 80)
                val bridgeHistory = socketBridgeClient.fetchChatHistoryViaBridge(
                    pkg = candidate.packageName,
                    chatJid = candidate.chatJid,
                    limit = historyLimitCapped
                )
                val historyRes = if (!bridgeHistory.isNullOrEmpty()) {
                    DbReadResult.Success(bridgeHistory, "bridge_history")
                } else {
                    dbReader.readChatHistory(
                        pkg = candidate.packageName,
                        chatJid = candidate.chatJid,
                        limit = historyLimitCapped
                    )
                }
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

    private val lastStatusSyncByChat = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val dbSyncMutex = Mutex()

    suspend fun syncRecentDeliveryStatuses(chat: DeckChatEntity) {
        val now = System.currentTimeMillis()
        val lastSync = lastStatusSyncByChat[chat.chatKey] ?: 0L
        if (now - lastSync < 2_500L) return
        lastStatusSyncByChat[chat.chatKey] = now

        val recent = db.chatMessageDao().getMessagesForChat(chat.chatKey)
            .takeLast(30)
            .filter {
                it.fromMe && it.deliveryStatus in setOf("SENDING", "SENT", "SENT_WITHOUT_QUOTE", "DELIVERED")
            }
        if (recent.isEmpty()) return

        val bridgeHist = socketBridgeClient.fetchChatHistoryViaBridge(chat.packageName, chat.chatJid, limit = 35)
        val res = if (!bridgeHist.isNullOrEmpty()) {
            DbReadResult.Success(bridgeHist, "bridge_history")
        } else {
            dbReader.readChatHistory(chat.packageName, chat.chatJid, limit = 35)
        }
        if (res !is DbReadResult.Success || res.data.isEmpty()) return

        val dbMsgs = res.data.filter { it.fromMe }
        val usedDbIds = HashSet<String>()
        for (local in recent) {
            val localTrim = local.text.trim()
            val match = dbMsgs.firstOrNull {
                it.messageId == local.messageId || it.messageId == local.whatsappMessageId
            } ?: if (localTrim.isNotBlank()) {
                dbMsgs.filter {
                    it.messageId !in usedDbIds &&
                        it.text.trim() == localTrim &&
                        abs(it.timestamp - local.timestamp) < 120_000L
                }.minByOrNull { abs(it.timestamp - local.timestamp) }
            } else {
                null
            } ?: continue
            usedDbIds.add(match.messageId)
            if (match.deliveryStatus != local.deliveryStatus && statusRank(match.deliveryStatus) > statusRank(local.deliveryStatus)) {
                db.chatMessageDao().linkWhatsAppMessageId(local.messageKey, match.messageId, match.deliveryStatus)
            } else if (local.whatsappMessageId == null) {
                val best = if (statusRank(match.deliveryStatus) >= statusRank(local.deliveryStatus)) {
                    match.deliveryStatus
                } else {
                    local.deliveryStatus
                }
                db.chatMessageDao().linkWhatsAppMessageId(local.messageKey, match.messageId, best)
            }
        }
    }

    suspend fun syncAllDeckChatsFromDb(): Int = dbSyncMutex.withLock {
        val allChats = db.deckChatDao().getAllDeckChats()
        if (allChats.isEmpty()) return@withLock 0

        val historyLimit = runCatching {
            settingsRepository.settingsFlow.first().historyLimitPerChat
        }.getOrDefault(500)

        var syncedUpdates = 0
        val byPkg = allChats.groupBy { it.packageName }
        for ((pkg, chats) in byPkg) {
            var rootSnapDir: java.io.File? = null
            var rootSnapTried = false

            for (chat in chats) {
                val bridgeHist = socketBridgeClient.fetchChatHistoryViaBridge(pkg, chat.chatJid, limit = 30)
                val res = if (!bridgeHist.isNullOrEmpty()) {
                    DbReadResult.Success(bridgeHist, "bridge_history")
                } else {
                    if (!rootSnapTried) {
                        rootSnapTried = true
                        rootSnapDir = (dbReader.prepareSnapshotDir(pkg) as? DbReadResult.Success)?.data
                    }
                    val dir = rootSnapDir ?: continue
                    dbReader.readChatHistoryFromSnapshotDir(dir, pkg, chat.chatJid, limit = 30)
                }
                if (res !is DbReadResult.Success || res.data.isEmpty()) continue

                val existingList = db.chatMessageDao().getMessagesForChat(chat.chatKey)
                val byKey = existingList.associateBy { it.messageKey }
                val byWaId = LinkedHashMap<String, ChatMessageEntity>()
                existingList.forEach { msg ->
                    byWaId[msg.messageId] = msg
                }
                existingList.forEach { msg ->
                    msg.whatsappMessageId?.let { byWaId[it] = msg }
                }

                val matchedLocalKeys = HashSet<String>()
                val toInsert = mutableListOf<ChatMessageEntity>()
                var newIncomingCount = 0

                for (dbMsg in res.data) {
                    val dbTrim = dbMsg.text.trim()
                    val matched = byKey[dbMsg.messageKey]
                        ?: byWaId[dbMsg.messageId]
                        ?: if (dbTrim.isNotBlank()) {
                            // Fuzzy text reconciliation ONLY against synthetic local_* / notif_* rows so two real WhatsApp messages with the same text (e.g. "ok", "Acha") are NEVER swallowed!
                            val windowMs = if (dbMsg.fromMe) 120_000L else 60_000L
                            existingList.filter { ex ->
                                ex.messageKey !in matchedLocalKeys &&
                                    ex.fromMe == dbMsg.fromMe &&
                                    (ex.messageId.startsWith("local_") || ex.messageId.startsWith("notif_")) &&
                                    ex.whatsappMessageId == null &&
                                    ex.text.trim() == dbTrim &&
                                    abs(ex.timestamp - dbMsg.timestamp) < windowMs
                            }.minByOrNull { abs(it.timestamp - dbMsg.timestamp) }
                        } else {
                            null
                        }

                    if (matched != null) {
                        matchedLocalKeys.add(matched.messageKey)
                        if (dbMsg.fromMe && (statusRank(dbMsg.deliveryStatus) > statusRank(matched.deliveryStatus) || matched.whatsappMessageId == null)) {
                            val best = if (statusRank(dbMsg.deliveryStatus) >= statusRank(matched.deliveryStatus)) {
                                dbMsg.deliveryStatus
                            } else {
                                matched.deliveryStatus
                            }
                            db.chatMessageDao().linkWhatsAppMessageId(matched.messageKey, dbMsg.messageId, best)
                            syncedUpdates++
                        } else if (!dbMsg.fromMe && matched.whatsappMessageId == null) {
                            db.chatMessageDao().linkWhatsAppMessageId(matched.messageKey, dbMsg.messageId, matched.deliveryStatus)
                        }
                    } else {
                        toInsert.add(dbMsg)
                        val isRecentIncoming = !dbMsg.fromMe && (
                            dbMsg.timestamp > chat.lastMessageTimestamp ||
                                (existingList.isNotEmpty() && dbMsg.timestamp >= chat.lastMessageTimestamp - 300_000L)
                            )
                        if (isRecentIncoming) {
                            newIncomingCount++
                        }
                    }
                }

                if (toInsert.isNotEmpty()) {
                    db.chatMessageDao().insertAllIgnore(toInsert)
                    syncedUpdates += toInsert.size
                    db.chatMessageDao().trimChatHistory(chat.chatKey, historyLimit)
                }

                val latest = res.data.last()
                val newestInsertedIncoming = toInsert.filter { !it.fromMe }.maxByOrNull { it.timestamp }
                if (latest.timestamp > chat.lastMessageTimestamp || newIncomingCount > 0 || newestInsertedIncoming != null) {
                    val effectiveLatest = if (newestInsertedIncoming != null && newestInsertedIncoming.timestamp >= latest.timestamp) {
                        newestInsertedIncoming
                    } else {
                        latest
                    }
                    val latestPreview = effectiveLatest.text.ifBlank { "[${effectiveLatest.messageType}]" }
                    db.deckChatDao().upsert(
                        chat.copy(
                            lastMessageText = latestPreview,
                            lastMessageType = effectiveLatest.messageType,
                            lastMessageFromMe = effectiveLatest.fromMe,
                            lastMessageTimestamp = maxOf(chat.lastMessageTimestamp, effectiveLatest.timestamp),
                            needsReply = if (!effectiveLatest.fromMe || newIncomingCount > 0) true else chat.needsReply,
                            unreadCount = chat.unreadCount + newIncomingCount
                        )
                    )
                }
            }
        }
        syncedUpdates
    }

    private fun statusRank(s: String): Int = when (s.uppercase()) {
        "FAILED" -> 0
        "SENDING" -> 1
        "SENT_WITHOUT_QUOTE" -> 2
        "SENT" -> 3
        "DELIVERED" -> 4
        "READ" -> 5
        else -> 0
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

    suspend fun deleteFailedMessage(messageKey: String) {
        sendQueueManager.deleteFailedMessage(messageKey)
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
        val testText = "MultiChat Deck test (${System.currentTimeMillis() % 10000})"
        val res = socketBridgeClient.sendTextWithQuote(
            pkg = pkg,
            chatJid = jid,
            text = testText
        )
        return if (res.ok) {
            "Test send succeeded silently (${if (res.sentWithoutQuote) "plain" else "bridge"})"
        } else {
            "Silent bridge send failed: ${res.error}"
        }
    }
}

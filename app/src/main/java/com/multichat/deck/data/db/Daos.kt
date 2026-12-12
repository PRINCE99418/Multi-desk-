package com.multichat.deck.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface DeckChatDao {
    @Query("SELECT * FROM deck_chats ORDER BY sortOrder ASC, addedAtMs ASC")
    fun observeDeckChats(): Flow<List<DeckChatEntity>>

    @Query("SELECT * FROM deck_chats ORDER BY sortOrder ASC, addedAtMs ASC")
    suspend fun getAllDeckChats(): List<DeckChatEntity>

    @Query("SELECT * FROM deck_chats WHERE chatKey = :chatKey LIMIT 1")
    suspend fun getByKey(chatKey: String): DeckChatEntity?

    @Query("SELECT * FROM deck_chats WHERE packageName = :pkg AND LOWER(displayName) = LOWER(:name) LIMIT 1")
    suspend fun findByDisplayName(pkg: String, name: String): DeckChatEntity?

    @Query("SELECT COALESCE(MAX(sortOrder), -1) FROM deck_chats")
    suspend fun getMaxSortOrder(): Int

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIfAbsent(chat: DeckChatEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(chat: DeckChatEntity)

    @Update
    suspend fun updateAll(chats: List<DeckChatEntity>)

    @Query("UPDATE deck_chats SET isExpanded = :expanded WHERE chatKey = :chatKey")
    suspend fun setExpanded(chatKey: String, expanded: Boolean)

    @Query("UPDATE deck_chats SET isExpanded = :expanded")
    suspend fun setAllExpanded(expanded: Boolean)

    @Query("UPDATE deck_chats SET isPinned = :pinned WHERE chatKey = :chatKey")
    suspend fun setPinned(chatKey: String, pinned: Boolean)

    @Query("UPDATE deck_chats SET isMuted = :muted WHERE chatKey = :chatKey")
    suspend fun setMuted(chatKey: String, muted: Boolean)

    @Query("UPDATE deck_chats SET colorLabelIndex = :colorIndex WHERE chatKey = :chatKey")
    suspend fun setColorLabel(chatKey: String, colorIndex: Int?)

    @Query("UPDATE deck_chats SET snoozedUntilMs = :untilMs WHERE chatKey = :chatKey")
    suspend fun setSnoozedUntil(chatKey: String, untilMs: Long)

    @Query("UPDATE deck_chats SET mainDraft = :draft WHERE chatKey = :chatKey")
    suspend fun updateMainDraft(chatKey: String, draft: String)

    @Query("UPDATE deck_chats SET needsReply = 0, unreadCount = 0 WHERE chatKey = :chatKey")
    suspend fun markHandled(chatKey: String)

    @Query("UPDATE deck_chats SET unreadCount = 0 WHERE chatKey = :chatKey")
    suspend fun clearUnread(chatKey: String)

    @Query("UPDATE deck_chats SET sortOrder = :sortOrder WHERE chatKey = :chatKey")
    suspend fun updateSortOrder(chatKey: String, sortOrder: Int)

    @Query("DELETE FROM deck_chats WHERE chatKey = :chatKey")
    suspend fun deleteByKey(chatKey: String)

    @Query("DELETE FROM deck_chats")
    suspend fun deleteAll()
}

@Dao
interface ChatMessageDao {
    @Query("SELECT * FROM chat_messages WHERE chatKey = :chatKey ORDER BY timestamp DESC LIMIT :limit")
    fun observeRecentMessages(chatKey: String, limit: Int): Flow<List<ChatMessageEntity>>

    @Query("SELECT * FROM chat_messages WHERE chatKey = :chatKey ORDER BY timestamp ASC")
    suspend fun getMessagesForChat(chatKey: String): List<ChatMessageEntity>

    @Query("SELECT * FROM chat_messages WHERE messageKey = :messageKey LIMIT 1")
    suspend fun getByKey(messageKey: String): ChatMessageEntity?

    @Query("SELECT * FROM chat_messages WHERE packageName = :pkg AND chatJid = :chatJid AND (messageId = :messageId OR whatsappMessageId = :messageId) LIMIT 1")
    suspend fun findByMessageId(pkg: String, chatJid: String, messageId: String): ChatMessageEntity?

    @Query(
        """
        SELECT * FROM chat_messages
        WHERE chatKey = :chatKey AND fromMe = :fromMe AND text = :text
          AND timestamp BETWEEN :minTs AND :maxTs
        ORDER BY timestamp DESC
        LIMIT 1
        """
    )
    suspend fun findRecentByText(
        chatKey: String,
        fromMe: Boolean,
        text: String,
        minTs: Long,
        maxTs: Long
    ): ChatMessageEntity?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnore(message: ChatMessageEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(message: ChatMessageEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAllIgnore(messages: List<ChatMessageEntity>)

    @Query("UPDATE chat_messages SET deliveryStatus = :status, errorMessage = :error WHERE messageKey = :messageKey")
    suspend fun updateDeliveryStatus(messageKey: String, status: String, error: String?)

    @Query("UPDATE chat_messages SET whatsappMessageId = :waMsgId, deliveryStatus = :status, errorMessage = NULL WHERE messageKey = :messageKey")
    suspend fun linkWhatsAppMessageId(messageKey: String, waMsgId: String, status: String)

    @Query("UPDATE chat_messages SET deliveryStatus = :status, errorMessage = :error WHERE packageName = :pkg AND chatJid = :chatJid AND (messageId = :msgId OR whatsappMessageId = :msgId)")
    suspend fun updateStatusByAnyId(pkg: String, chatJid: String, msgId: String, status: String, error: String?)

    @Query("UPDATE chat_messages SET isDeleted = 1, text = 'This message was deleted' WHERE packageName = :pkg AND chatJid = :chatJid AND messageId = :messageId")
    suspend fun markDeleted(pkg: String, chatJid: String, messageId: String)

    @Query("UPDATE chat_messages SET text = :newText, isEdited = 1 WHERE packageName = :pkg AND chatJid = :chatJid AND messageId = :messageId")
    suspend fun markEdited(pkg: String, chatJid: String, messageId: String, newText: String)

    @Query("UPDATE chat_messages SET reactionEmoji = :emoji WHERE packageName = :pkg AND chatJid = :chatJid AND messageId = :messageId")
    suspend fun updateReaction(pkg: String, chatJid: String, messageId: String, emoji: String?)

    @Query("DELETE FROM chat_messages WHERE messageKey = :messageKey")
    suspend fun deleteByKey(messageKey: String)

    @Query("DELETE FROM chat_messages WHERE chatKey = :chatKey")
    suspend fun deleteForChat(chatKey: String)

    @Query("DELETE FROM chat_messages")
    suspend fun deleteAll()

    @Query(
        """
        DELETE FROM chat_messages
        WHERE chatKey = :chatKey
        AND messageKey NOT IN (
            SELECT messageKey FROM chat_messages
            WHERE chatKey = :chatKey
            ORDER BY timestamp DESC
            LIMIT :maxCount
        )
        """
    )
    suspend fun trimChatHistory(chatKey: String, maxCount: Int)
}

@Dao
interface TaggedReplyDao {
    @Query("SELECT * FROM tagged_replies ORDER BY createdAtMs ASC")
    fun observeAllTags(): Flow<List<TaggedReplyEntity>>

    @Query("SELECT * FROM tagged_replies WHERE chatKey = :chatKey ORDER BY createdAtMs ASC")
    suspend fun getTagsForChat(chatKey: String): List<TaggedReplyEntity>

    @Query("SELECT COUNT(*) FROM tagged_replies WHERE chatKey = :chatKey")
    suspend fun countForChat(chatKey: String): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(tag: TaggedReplyEntity)

    @Query("UPDATE tagged_replies SET draftText = :draft, errorText = NULL WHERE tagKey = :tagKey")
    suspend fun updateDraft(tagKey: String, draft: String)

    @Query("UPDATE tagged_replies SET sendStatus = :status, errorText = :error WHERE tagKey = :tagKey")
    suspend fun updateStatus(tagKey: String, status: String, error: String?)

    @Query("DELETE FROM tagged_replies WHERE tagKey = :tagKey")
    suspend fun deleteByKey(tagKey: String)

    @Query("DELETE FROM tagged_replies WHERE chatKey = :chatKey")
    suspend fun deleteForChat(chatKey: String)

    @Query("DELETE FROM tagged_replies")
    suspend fun deleteAll()
}

@Dao
interface SeenChatDao {
    @Query("SELECT * FROM seen_chats ORDER BY lastTimestamp DESC")
    fun observeSeenChats(): Flow<List<SeenChatEntity>>

    @Query("SELECT * FROM seen_chats WHERE packageName = :pkg ORDER BY lastTimestamp DESC")
    suspend fun getByPackage(pkg: String): List<SeenChatEntity>

    @Query("SELECT * FROM seen_chats WHERE packageName = :pkg AND LOWER(displayName) = LOWER(:name) LIMIT 1")
    suspend fun findByDisplayName(pkg: String, name: String): SeenChatEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(chat: SeenChatEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(chats: List<SeenChatEntity>)

    @Query("DELETE FROM seen_chats WHERE chatKey = :chatKey")
    suspend fun deleteByKey(chatKey: String)

    @Query("DELETE FROM seen_chats WHERE chatKey IN (:keys)")
    suspend fun deleteByKeys(keys: List<String>)
}

@Dao
interface QuickReplyDao {
    @Query("SELECT * FROM quick_replies ORDER BY sortOrder ASC, id ASC")
    fun observeAll(): Flow<List<QuickReplyEntity>>

    @Query("SELECT * FROM quick_replies ORDER BY sortOrder ASC, id ASC")
    suspend fun getAll(): List<QuickReplyEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(reply: QuickReplyEntity): Long

    @Query("DELETE FROM quick_replies WHERE id = :id")
    suspend fun deleteById(id: Long)
}

@Dao
interface BridgeLogDao {
    @Query("SELECT * FROM bridge_logs ORDER BY timestamp DESC, id DESC LIMIT :limit")
    fun observeRecentLogs(limit: Int = 50): Flow<List<BridgeLogEntity>>

    @Query("SELECT * FROM bridge_logs ORDER BY timestamp DESC, id DESC LIMIT :limit")
    suspend fun getRecentLogs(limit: Int = 50): List<BridgeLogEntity>

    @Insert
    suspend fun insert(log: BridgeLogEntity)

    @Query(
        """
        DELETE FROM bridge_logs
        WHERE id NOT IN (
            SELECT id FROM bridge_logs ORDER BY timestamp DESC, id DESC LIMIT 200
        )
        """
    )
    suspend fun trimLogs()

    @Query("DELETE FROM bridge_logs")
    suspend fun clearAll()
}

package com.multichat.deck.data.db

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "deck_chats",
    indices = [Index(value = ["packageName", "chatJid"], unique = true)]
)
data class DeckChatEntity(
    @PrimaryKey val chatKey: String,
    val packageName: String,
    val chatJid: String,
    val displayName: String,
    val isGroup: Boolean = false,
    val sortOrder: Int = 0,
    val isPinned: Boolean = false,
    val isMuted: Boolean = false,
    val isExpanded: Boolean = false,
    val colorLabelIndex: Int? = null,
    val snoozedUntilMs: Long = 0L,
    val unreadCount: Int = 0,
    val needsReply: Boolean = false,
    val lastMessageText: String = "",
    val lastMessageType: String = "TEXT",
    val lastMessageFromMe: Boolean = false,
    val lastMessageTimestamp: Long = 0L,
    val mainDraft: String = "",
    val addedAtMs: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "chat_messages",
    indices = [
        Index(value = ["chatKey", "timestamp"]),
        Index(value = ["packageName", "chatJid", "messageId"], unique = true)
    ]
)
data class ChatMessageEntity(
    @PrimaryKey val messageKey: String,
    val chatKey: String,
    val packageName: String,
    val chatJid: String,
    val messageId: String,
    val senderJid: String,
    val senderName: String,
    val text: String,
    val messageType: String = "TEXT",
    val caption: String? = null,
    val mediaSizeBytes: Long? = null,
    val mediaPath: String? = null,
    val timestamp: Long,
    val fromMe: Boolean,
    val deliveryStatus: String = "NONE",
    val quotedMessageId: String? = null,
    val quotedSenderName: String? = null,
    val quotedText: String? = null,
    val isDeleted: Boolean = false,
    val isEdited: Boolean = false,
    val reactionEmoji: String? = null,
    val errorMessage: String? = null,
    val whatsappMessageId: String? = null
)

@Entity(
    tableName = "tagged_replies",
    indices = [Index(value = ["chatKey", "createdAtMs"])]
)
data class TaggedReplyEntity(
    @PrimaryKey val tagKey: String,
    val chatKey: String,
    val quotedMessageId: String,
    val quotedFromMe: Boolean,
    val quotedParticipantJid: String,
    val quotedSenderName: String,
    val quotedText: String,
    val draftText: String = "",
    val createdAtMs: Long = System.currentTimeMillis(),
    val sendStatus: String = "IDLE",
    val errorText: String? = null
)

@Entity(tableName = "seen_chats")
data class SeenChatEntity(
    @PrimaryKey val chatKey: String,
    val packageName: String,
    val chatJid: String,
    val displayName: String,
    val isGroup: Boolean = false,
    val lastMessagePreview: String = "",
    val lastTimestamp: Long = 0L,
    val source: String = "XPOSED"
)

@Entity(tableName = "quick_replies")
data class QuickReplyEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val chatKey: String? = null,
    val label: String,
    val body: String,
    val sortOrder: Int = 0
)

@Entity(tableName = "bridge_logs")
data class BridgeLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val timestamp: Long = System.currentTimeMillis(),
    val source: String,
    val eventType: String,
    val summary: String,
    val payloadJson: String
)

package com.multichat.deck.data.model

object WhatsAppPackages {
    const val WHATSAPP = "com.whatsapp"
    const val WHATSAPP_BUSINESS = "com.whatsapp.w4b"

    fun label(packageName: String): String = when (packageName) {
        WHATSAPP_BUSINESS -> "Business"
        else -> "WhatsApp"
    }

    fun shortLabel(packageName: String): String = when (packageName) {
        WHATSAPP_BUSINESS -> "WA Biz"
        else -> "WA"
    }

    fun isSupported(packageName: String?): Boolean =
        packageName == WHATSAPP || packageName == WHATSAPP_BUSINESS
}

enum class MessageType {
    TEXT,
    IMAGE,
    VIDEO,
    AUDIO,
    VOICE,
    DOCUMENT,
    STICKER,
    LOCATION,
    CONTACT,
    SYSTEM;

    companion object {
        fun fromString(raw: String?): MessageType {
            return entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: TEXT
        }
    }
}

enum class DeliveryStatus {
    NONE,
    SENDING,
    SENT,
    DELIVERED,
    READ,
    FAILED,
    SENT_WITHOUT_QUOTE;

    companion object {
        fun fromString(raw: String?): DeliveryStatus {
            return entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: NONE
        }
    }
}

enum class TagSendStatus {
    IDLE,
    QUEUED,
    SENDING,
    SENT,
    FAILED,
    SENT_WITHOUT_QUOTE;

    companion object {
        fun fromString(raw: String?): TagSendStatus {
            return entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: IDLE
        }
    }
}

enum class ThemeMode {
    SYSTEM, LIGHT, DARK, AMOLED
}

enum class SortMode {
    CUSTOM, NEEDS_REPLY_FIRST, RECENT_ACTIVITY
}

enum class DeckFilter {
    ALL, NEEDS_REPLY, WHATSAPP, BUSINESS, UNREAD, PINNED
}

fun buildChatKey(packageName: String, chatJid: String): String = "$packageName:$chatJid"

fun buildMessageKey(packageName: String, chatJid: String, messageId: String): String =
    "$packageName:$chatJid:$messageId"

fun normalizePhoneToJid(countryCode: String, rawNumber: String): String {
    val cc = countryCode.filter { it.isDigit() }
    val num = rawNumber.filter { it.isDigit() }.trimStart('0')
    val combined = if (num.startsWith(cc) && cc.isNotEmpty()) num else "$cc$num"
    return "${combined}@s.whatsapp.net"
}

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

fun contactToJid(defaultCountryCode: String, rawNumber: String): String {
    val trimmed = rawNumber.trim()
    return if (trimmed.startsWith("+")) {
        normalizePhoneToJid("", trimmed)
    } else if (trimmed.startsWith("0") && defaultCountryCode.isNotBlank()) {
        normalizePhoneToJid(defaultCountryCode, trimmed)
    } else {
        normalizePhoneToJid("", trimmed)
    }
}

private val PHONE_LOCAL_REGEX = Regex("^[0-9]{5,18}(:[0-9]{1,4})?$")
private val GROUP_LOCAL_REGEX = Regex("^[0-9-]{6,40}$")
private val LID_LOCAL_REGEX = Regex("^[0-9]{5,24}(:[0-9]{1,4})?$")
private val COUNT_NEW_MSGS_REGEX = Regex("^\\d+\\s+new\\s+messages?$")
private val MULTI_CHAT_SUMMARY_REGEX = Regex("^\\d+\\s+messages?\\s+from\\s+\\d+\\s+chats?$")
private val SYNTHETIC_JUNK_LOCAL_PARTS = setOf(
    "whatsapp",
    "whatsappbusiness",
    "status",
    "you",
    "whatsappweb",
    "checkingfornewmessages",
    "backingupmessages",
    "backupinprogress",
    "chat"
)

fun isValidWhatsAppChatJid(jid: String, allowSyntheticNotificationJid: Boolean = false): Boolean {
    val trimmed = jid.trim().lowercase()
    if (trimmed.isEmpty() || !trimmed.contains("@")) return false
    if (trimmed == "status@broadcast" || trimmed == "0@s.whatsapp.net" || trimmed == "server@s.whatsapp.net") {
        return false
    }
    if (trimmed.endsWith("@broadcast") || trimmed.endsWith("@newsletter") || trimmed.endsWith("@call") || trimmed.endsWith("@temp")) {
        return false
    }
    val local = trimmed.substringBefore("@")
    if (local in SYNTHETIC_JUNK_LOCAL_PARTS) return false
    if (local.endsWith("newmessages") || local.endsWith("newmessage")) return false

    return when {
        trimmed.endsWith("@s.whatsapp.net") -> {
            PHONE_LOCAL_REGEX.matches(local) ||
                (allowSyntheticNotificationJid && local.any { it.isLetterOrDigit() })
        }
        trimmed.endsWith("@g.us") -> {
            GROUP_LOCAL_REGEX.matches(local) ||
                (allowSyntheticNotificationJid && local.any { it.isLetterOrDigit() })
        }
        trimmed.endsWith("@lid") -> LID_LOCAL_REGEX.matches(local)
        else -> false
    }
}

fun isUselessNotificationText(title: String, text: String): Boolean {
    val lowerTitle = title.trim().lowercase()
    val lowerText = text.trim().lowercase()
    if (lowerTitle in setOf("whatsapp", "whatsapp business", "status", "you", "whatsapp web")) return true
    if (lowerText.contains("checking for new messages")) return true
    if (lowerText.contains("backing up messages") || lowerText.contains("backup in progress")) return true
    if (lowerText.contains("whatsapp web is currently active")) return true
    if (lowerText.contains("restoring media") || lowerText.contains("finished backup")) return true
    if (COUNT_NEW_MSGS_REGEX.matches(lowerText)) return true
    if (MULTI_CHAT_SUMMARY_REGEX.matches(lowerText)) return true
    if (lowerText in setOf(
            "missed voice call",
            "missed video call",
            "incoming voice call",
            "incoming video call",
            "ongoing voice call",
            "ongoing video call"
        )
    ) {
        return true
    }
    return false
}

fun sanitizePickerPreview(raw: String): String {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return ""
    val lower = trimmed.lowercase()
    if (lower.contains("messages and calls are end-to-end encrypted") ||
        lower.contains("waiting for this message") ||
        lower.contains("checking for new messages") ||
        lower.contains("tap to learn more") ||
        COUNT_NEW_MSGS_REGEX.matches(lower) ||
        MULTI_CHAT_SUMMARY_REGEX.matches(lower)
    ) {
        return ""
    }
    return trimmed
}

fun isUselessPickerEntry(
    chatJid: String,
    displayName: String,
    lastMessagePreview: String,
    lastTimestamp: Long,
    source: String
): Boolean {
    val allowSynthetic = source == "NOTIFICATION"
    if (!isValidWhatsAppChatJid(chatJid, allowSyntheticNotificationJid = allowSynthetic)) return true
    val cleanName = displayName.trim()
    if (cleanName.isEmpty()) return true
    if (cleanName.lowercase() in setOf("whatsapp", "whatsapp business", "status", "you")) return true
    if (isUselessNotificationText(cleanName, lastMessagePreview)) return true
    if (chatJid.endsWith("@lid") && lastTimestamp <= 0L && lastMessagePreview.isBlank()) return true
    return false
}


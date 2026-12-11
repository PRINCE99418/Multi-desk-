package com.multichat.deck.bridge

import org.json.JSONObject

sealed interface BridgeEvent {
    val eventType: String
    val pkg: String
    val timestamp: Long

    fun toJson(): String

    data class IncomingMessage(
        override val pkg: String,
        val chatJid: String,
        val isGroup: Boolean,
        val senderJid: String,
        val senderName: String,
        val messageId: String,
        val text: String,
        val type: String = "TEXT",
        val caption: String? = null,
        val mediaSizeBytes: Long? = null,
        override val timestamp: Long,
        val quotedMessageId: String? = null,
        val quotedSenderName: String? = null,
        val quotedText: String? = null
    ) : BridgeEvent {
        override val eventType: String = TYPE_INCOMING_MESSAGE

        override fun toJson(): String = JSONObject().apply {
            put("eventType", eventType)
            put("pkg", pkg)
            put("chatJid", chatJid)
            put("isGroup", isGroup)
            put("senderJid", senderJid)
            put("senderName", senderName)
            put("messageId", messageId)
            put("text", text)
            put("type", type)
            if (caption != null) put("caption", caption)
            if (mediaSizeBytes != null) put("mediaSizeBytes", mediaSizeBytes)
            put("timestamp", timestamp)
            put("fromMe", false)
            if (quotedMessageId != null) put("quotedMessageId", quotedMessageId)
            if (quotedSenderName != null) put("quotedSenderName", quotedSenderName)
            if (quotedText != null) put("quotedText", quotedText)
        }.toString()
    }

    data class OutgoingMessage(
        override val pkg: String,
        val chatJid: String,
        val isGroup: Boolean,
        val senderJid: String,
        val senderName: String,
        val messageId: String,
        val text: String,
        val type: String = "TEXT",
        val caption: String? = null,
        val mediaSizeBytes: Long? = null,
        override val timestamp: Long,
        val status: String = "SENT",
        val quotedMessageId: String? = null,
        val quotedSenderName: String? = null,
        val quotedText: String? = null
    ) : BridgeEvent {
        override val eventType: String = TYPE_OUTGOING_MESSAGE

        override fun toJson(): String = JSONObject().apply {
            put("eventType", eventType)
            put("pkg", pkg)
            put("chatJid", chatJid)
            put("isGroup", isGroup)
            put("senderJid", senderJid)
            put("senderName", senderName)
            put("messageId", messageId)
            put("text", text)
            put("type", type)
            if (caption != null) put("caption", caption)
            if (mediaSizeBytes != null) put("mediaSizeBytes", mediaSizeBytes)
            put("timestamp", timestamp)
            put("fromMe", true)
            put("status", status)
            if (quotedMessageId != null) put("quotedMessageId", quotedMessageId)
            if (quotedSenderName != null) put("quotedSenderName", quotedSenderName)
            if (quotedText != null) put("quotedText", quotedText)
        }.toString()
    }

    data class MessageStatusUpdate(
        override val pkg: String,
        val chatJid: String,
        val messageId: String,
        val status: String,
        override val timestamp: Long = System.currentTimeMillis()
    ) : BridgeEvent {
        override val eventType: String = TYPE_STATUS_UPDATE

        override fun toJson(): String = JSONObject().apply {
            put("eventType", eventType)
            put("pkg", pkg)
            put("chatJid", chatJid)
            put("messageId", messageId)
            put("status", status)
            put("timestamp", timestamp)
        }.toString()
    }

    data class MessageDeleted(
        override val pkg: String,
        val chatJid: String,
        val messageId: String,
        override val timestamp: Long = System.currentTimeMillis()
    ) : BridgeEvent {
        override val eventType: String = TYPE_MESSAGE_DELETED

        override fun toJson(): String = JSONObject().apply {
            put("eventType", eventType)
            put("pkg", pkg)
            put("chatJid", chatJid)
            put("messageId", messageId)
            put("timestamp", timestamp)
        }.toString()
    }

    data class MessageEdited(
        override val pkg: String,
        val chatJid: String,
        val messageId: String,
        val newText: String,
        override val timestamp: Long = System.currentTimeMillis()
    ) : BridgeEvent {
        override val eventType: String = TYPE_MESSAGE_EDITED

        override fun toJson(): String = JSONObject().apply {
            put("eventType", eventType)
            put("pkg", pkg)
            put("chatJid", chatJid)
            put("messageId", messageId)
            put("newText", newText)
            put("timestamp", timestamp)
        }.toString()
    }

    data class MessageReaction(
        override val pkg: String,
        val chatJid: String,
        val messageId: String,
        val emoji: String?,
        val senderJid: String,
        override val timestamp: Long = System.currentTimeMillis()
    ) : BridgeEvent {
        override val eventType: String = TYPE_MESSAGE_REACTION

        override fun toJson(): String = JSONObject().apply {
            put("eventType", eventType)
            put("pkg", pkg)
            put("chatJid", chatJid)
            put("messageId", messageId)
            if (emoji != null) put("emoji", emoji)
            put("senderJid", senderJid)
            put("timestamp", timestamp)
        }.toString()
    }

    data class ChatRead(
        override val pkg: String,
        val chatJid: String,
        override val timestamp: Long = System.currentTimeMillis()
    ) : BridgeEvent {
        override val eventType: String = TYPE_CHAT_READ

        override fun toJson(): String = JSONObject().apply {
            put("eventType", eventType)
            put("pkg", pkg)
            put("chatJid", chatJid)
            put("timestamp", timestamp)
        }.toString()
    }

    data class ChatSeen(
        override val pkg: String,
        val chatJid: String,
        val displayName: String,
        val isGroup: Boolean,
        val lastPreview: String,
        override val timestamp: Long = System.currentTimeMillis()
    ) : BridgeEvent {
        override val eventType: String = TYPE_CHAT_SEEN

        override fun toJson(): String = JSONObject().apply {
            put("eventType", eventType)
            put("pkg", pkg)
            put("chatJid", chatJid)
            put("displayName", displayName)
            put("isGroup", isGroup)
            put("lastPreview", lastPreview)
            put("timestamp", timestamp)
        }.toString()
    }

    data class HookStatusReport(
        override val pkg: String,
        val moduleActive: Boolean,
        val versionName: String,
        val versionCode: Long,
        val dexkitCacheVersion: String,
        val hooks: Map<String, String>,
        override val timestamp: Long = System.currentTimeMillis()
    ) : BridgeEvent {
        override val eventType: String = TYPE_HOOK_STATUS

        override fun toJson(): String = JSONObject().apply {
            put("eventType", eventType)
            put("pkg", pkg)
            put("moduleActive", moduleActive)
            put("versionName", versionName)
            put("versionCode", versionCode)
            put("dexkitCacheVersion", dexkitCacheVersion)
            put("hooks", JSONObject(hooks))
            put("timestamp", timestamp)
        }.toString()
    }

    data class AddChatFromWhatsAppMenu(
        override val pkg: String,
        val chatJid: String,
        val displayName: String,
        val isGroup: Boolean,
        override val timestamp: Long = System.currentTimeMillis()
    ) : BridgeEvent {
        override val eventType: String = TYPE_ADD_CHAT_MENU

        override fun toJson(): String = JSONObject().apply {
            put("eventType", eventType)
            put("pkg", pkg)
            put("chatJid", chatJid)
            put("displayName", displayName)
            put("isGroup", isGroup)
            put("timestamp", timestamp)
        }.toString()
    }

    companion object {
        const val TYPE_INCOMING_MESSAGE = "incoming_message"
        const val TYPE_OUTGOING_MESSAGE = "outgoing_message"
        const val TYPE_STATUS_UPDATE = "status_update"
        const val TYPE_MESSAGE_DELETED = "message_deleted"
        const val TYPE_MESSAGE_EDITED = "message_edited"
        const val TYPE_MESSAGE_REACTION = "message_reaction"
        const val TYPE_CHAT_READ = "chat_read"
        const val TYPE_CHAT_SEEN = "chat_seen"
        const val TYPE_HOOK_STATUS = "hook_status"
        const val TYPE_ADD_CHAT_MENU = "add_chat_menu"

        fun fromJson(raw: String): BridgeEvent? {
            return runCatching {
                val obj = JSONObject(raw)
                val type = obj.optString("eventType", "")
                val pkg = obj.optString("pkg", "")
                val ts = obj.optLong("timestamp", System.currentTimeMillis())

                when (type) {
                    TYPE_INCOMING_MESSAGE -> IncomingMessage(
                        pkg = pkg,
                        chatJid = obj.getString("chatJid"),
                        isGroup = obj.optBoolean("isGroup", obj.getString("chatJid").endsWith("@g.us")),
                        senderJid = obj.optString("senderJid", obj.getString("chatJid")),
                        senderName = obj.optString("senderName", ""),
                        messageId = obj.getString("messageId"),
                        text = obj.optString("text", ""),
                        type = obj.optString("type", "TEXT"),
                        caption = obj.optString("caption").takeIf { obj.has("caption") && it.isNotEmpty() },
                        mediaSizeBytes = if (obj.has("mediaSizeBytes")) obj.optLong("mediaSizeBytes") else null,
                        timestamp = ts,
                        quotedMessageId = obj.optString("quotedMessageId").takeIf { obj.has("quotedMessageId") && it.isNotEmpty() },
                        quotedSenderName = obj.optString("quotedSenderName").takeIf { obj.has("quotedSenderName") && it.isNotEmpty() },
                        quotedText = obj.optString("quotedText").takeIf { obj.has("quotedText") && it.isNotEmpty() }
                    )

                    TYPE_OUTGOING_MESSAGE -> OutgoingMessage(
                        pkg = pkg,
                        chatJid = obj.getString("chatJid"),
                        isGroup = obj.optBoolean("isGroup", obj.getString("chatJid").endsWith("@g.us")),
                        senderJid = obj.optString("senderJid", "me"),
                        senderName = obj.optString("senderName", "You"),
                        messageId = obj.getString("messageId"),
                        text = obj.optString("text", ""),
                        type = obj.optString("type", "TEXT"),
                        caption = obj.optString("caption").takeIf { obj.has("caption") && it.isNotEmpty() },
                        mediaSizeBytes = if (obj.has("mediaSizeBytes")) obj.optLong("mediaSizeBytes") else null,
                        timestamp = ts,
                        status = obj.optString("status", "SENT"),
                        quotedMessageId = obj.optString("quotedMessageId").takeIf { obj.has("quotedMessageId") && it.isNotEmpty() },
                        quotedSenderName = obj.optString("quotedSenderName").takeIf { obj.has("quotedSenderName") && it.isNotEmpty() },
                        quotedText = obj.optString("quotedText").takeIf { obj.has("quotedText") && it.isNotEmpty() }
                    )

                    TYPE_STATUS_UPDATE -> MessageStatusUpdate(
                        pkg = pkg,
                        chatJid = obj.getString("chatJid"),
                        messageId = obj.getString("messageId"),
                        status = obj.getString("status"),
                        timestamp = ts
                    )

                    TYPE_MESSAGE_DELETED -> MessageDeleted(
                        pkg = pkg,
                        chatJid = obj.getString("chatJid"),
                        messageId = obj.getString("messageId"),
                        timestamp = ts
                    )

                    TYPE_MESSAGE_EDITED -> MessageEdited(
                        pkg = pkg,
                        chatJid = obj.getString("chatJid"),
                        messageId = obj.getString("messageId"),
                        newText = obj.optString("newText", ""),
                        timestamp = ts
                    )

                    TYPE_MESSAGE_REACTION -> MessageReaction(
                        pkg = pkg,
                        chatJid = obj.getString("chatJid"),
                        messageId = obj.getString("messageId"),
                        emoji = obj.optString("emoji").takeIf { obj.has("emoji") && it.isNotEmpty() },
                        senderJid = obj.optString("senderJid", ""),
                        timestamp = ts
                    )

                    TYPE_CHAT_READ -> ChatRead(
                        pkg = pkg,
                        chatJid = obj.getString("chatJid"),
                        timestamp = ts
                    )

                    TYPE_CHAT_SEEN -> ChatSeen(
                        pkg = pkg,
                        chatJid = obj.getString("chatJid"),
                        displayName = obj.optString("displayName", obj.getString("chatJid")),
                        isGroup = obj.optBoolean("isGroup", obj.getString("chatJid").endsWith("@g.us")),
                        lastPreview = obj.optString("lastPreview", ""),
                        timestamp = ts
                    )

                    TYPE_HOOK_STATUS -> {
                        val hooksJson = obj.optJSONObject("hooks") ?: JSONObject()
                        val hooksMap = mutableMapOf<String, String>()
                        val keys = hooksJson.keys()
                        while (keys.hasNext()) {
                            val k = keys.next()
                            hooksMap[k] = hooksJson.optString(k, "missing")
                        }
                        HookStatusReport(
                            pkg = pkg,
                            moduleActive = obj.optBoolean("moduleActive", true),
                            versionName = obj.optString("versionName", "unknown"),
                            versionCode = obj.optLong("versionCode", 0L),
                            dexkitCacheVersion = obj.optString("dexkitCacheVersion", "none"),
                            hooks = hooksMap,
                            timestamp = ts
                        )
                    }

                    TYPE_ADD_CHAT_MENU -> AddChatFromWhatsAppMenu(
                        pkg = pkg,
                        chatJid = obj.getString("chatJid"),
                        displayName = obj.optString("displayName", obj.getString("chatJid")),
                        isGroup = obj.optBoolean("isGroup", obj.getString("chatJid").endsWith("@g.us")),
                        timestamp = ts
                    )

                    else -> {
                        // Support flat message payload with fromMe flag as documented in Stage 2 spec
                        if (obj.has("chatJid") && obj.has("messageId")) {
                            val fromMe = obj.optBoolean("fromMe", false)
                            if (fromMe) {
                                OutgoingMessage(
                                    pkg = pkg,
                                    chatJid = obj.getString("chatJid"),
                                    isGroup = obj.optBoolean("isGroup", obj.getString("chatJid").endsWith("@g.us")),
                                    senderJid = obj.optString("senderJid", "me"),
                                    senderName = obj.optString("senderName", "You"),
                                    messageId = obj.getString("messageId"),
                                    text = obj.optString("text", ""),
                                    type = obj.optString("type", "TEXT"),
                                    caption = obj.optString("caption").takeIf { obj.has("caption") && it.isNotEmpty() },
                                    mediaSizeBytes = if (obj.has("mediaSizeBytes")) obj.optLong("mediaSizeBytes") else null,
                                    timestamp = ts,
                                    quotedMessageId = obj.optString("quotedMessageId").takeIf { obj.has("quotedMessageId") && it.isNotEmpty() }
                                )
                            } else {
                                IncomingMessage(
                                    pkg = pkg,
                                    chatJid = obj.getString("chatJid"),
                                    isGroup = obj.optBoolean("isGroup", obj.getString("chatJid").endsWith("@g.us")),
                                    senderJid = obj.optString("senderJid", obj.getString("chatJid")),
                                    senderName = obj.optString("senderName", ""),
                                    messageId = obj.getString("messageId"),
                                    text = obj.optString("text", ""),
                                    type = obj.optString("type", "TEXT"),
                                    caption = obj.optString("caption").takeIf { obj.has("caption") && it.isNotEmpty() },
                                    mediaSizeBytes = if (obj.has("mediaSizeBytes")) obj.optLong("mediaSizeBytes") else null,
                                    timestamp = ts,
                                    quotedMessageId = obj.optString("quotedMessageId").takeIf { obj.has("quotedMessageId") && it.isNotEmpty() }
                                )
                            }
                        } else {
                            null
                        }
                    }
                }
            }.getOrNull()
        }
    }
}

data class SendCommand(
    val action: String,
    val token: String,
    val requestId: String,
    val chatJid: String = "",
    val text: String = "",
    val quotedMessageId: String? = null,
    val quotedFromMe: Boolean = false,
    val quotedParticipantJid: String? = null,
    val limit: Int = 0
) {
    fun toJson(): String = JSONObject().apply {
        put("action", action)
        put("token", token)
        put("requestId", requestId)
        put("chatJid", chatJid)
        put("text", text)
        if (quotedMessageId != null) put("quotedMessageId", quotedMessageId)
        put("quotedFromMe", quotedFromMe)
        if (quotedParticipantJid != null) put("quotedParticipantJid", quotedParticipantJid)
        if (limit > 0) put("limit", limit)
    }.toString()

    companion object {
        fun fromJson(raw: String): SendCommand? = runCatching {
            val obj = JSONObject(raw)
            SendCommand(
                action = obj.getString("action"),
                token = obj.optString("token", ""),
                requestId = obj.optString("requestId", ""),
                chatJid = obj.optString("chatJid", ""),
                text = obj.optString("text", ""),
                quotedMessageId = obj.optString("quotedMessageId").takeIf { obj.has("quotedMessageId") && it.isNotEmpty() },
                quotedFromMe = obj.optBoolean("quotedFromMe", false),
                quotedParticipantJid = obj.optString("quotedParticipantJid").takeIf { obj.has("quotedParticipantJid") && it.isNotEmpty() },
                limit = obj.optInt("limit", 0)
            )
        }.getOrNull()
    }
}

data class SendResponse(
    val ok: Boolean,
    val error: String? = null,
    val sentWithoutQuote: Boolean = false,
    val messageId: String? = null,
    val statusJson: String? = null,
    val dataJson: String? = null
) {
    fun toJson(): String = JSONObject().apply {
        put("ok", ok)
        if (error != null) put("error", error)
        put("sentWithoutQuote", sentWithoutQuote)
        if (messageId != null) put("messageId", messageId)
        if (statusJson != null) put("statusJson", statusJson)
        if (dataJson != null) put("dataJson", dataJson)
    }.toString()

    companion object {
        fun fromJson(raw: String): SendResponse = runCatching {
            val obj = JSONObject(raw)
            SendResponse(
                ok = obj.optBoolean("ok", false),
                error = obj.optString("error").takeIf { obj.has("error") && it.isNotEmpty() },
                sentWithoutQuote = obj.optBoolean("sentWithoutQuote", false),
                messageId = obj.optString("messageId").takeIf { obj.has("messageId") && it.isNotEmpty() },
                statusJson = obj.optString("statusJson").takeIf { obj.has("statusJson") && it.isNotEmpty() },
                dataJson = obj.optString("dataJson").takeIf { obj.has("dataJson") && it.isNotEmpty() }
            )
        }.getOrElse {
            SendResponse(ok = false, error = "Invalid JSON response: ${it.message}")
        }
    }
}

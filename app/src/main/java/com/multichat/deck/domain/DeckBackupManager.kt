package com.multichat.deck.domain

import com.multichat.deck.data.db.AppDatabase
import com.multichat.deck.data.db.DeckChatEntity
import com.multichat.deck.data.db.QuickReplyEntity
import com.multichat.deck.data.model.buildChatKey
import org.json.JSONArray
import org.json.JSONObject

class DeckBackupManager(private val db: AppDatabase) {

    suspend fun exportDeckJson(): String {
        val chats = db.deckChatDao().getAllDeckChats()
        val quickReplies = db.quickReplyDao().getAll()

        val root = JSONObject()
        root.put("schemaVersion", 1)
        root.put("exportedAtMs", System.currentTimeMillis())

        val chatsArray = JSONArray()
        chats.forEach { c ->
            chatsArray.put(JSONObject().apply {
                put("chatKey", c.chatKey)
                put("packageName", c.packageName)
                put("chatJid", c.chatJid)
                put("displayName", c.displayName)
                put("isGroup", c.isGroup)
                put("sortOrder", c.sortOrder)
                put("isPinned", c.isPinned)
                put("isMuted", c.isMuted)
                put("isExpanded", c.isExpanded)
                if (c.colorLabelIndex != null) put("colorLabelIndex", c.colorLabelIndex)
                put("snoozedUntilMs", c.snoozedUntilMs)
                put("mainDraft", c.mainDraft)
            })
        }
        root.put("chats", chatsArray)

        val qrArray = JSONArray()
        quickReplies.forEach { q ->
            qrArray.put(JSONObject().apply {
                if (q.chatKey != null) put("chatKey", q.chatKey)
                put("label", q.label)
                put("body", q.body)
                put("sortOrder", q.sortOrder)
            })
        }
        root.put("quickReplies", qrArray)
        return root.toString(2)
    }

    suspend fun importDeckJson(rawJson: String): Result<Int> = runCatching {
        val root = JSONObject(rawJson)
        val chatsArray = root.optJSONArray("chats") ?: JSONArray()
        var importedCount = 0

        for (i in 0 until chatsArray.length()) {
            val obj = chatsArray.getJSONObject(i)
            val pkg = obj.getString("packageName")
            val jid = obj.getString("chatJid")
            val chatKey = obj.optString("chatKey").ifBlank { buildChatKey(pkg, jid) }
            val entity = DeckChatEntity(
                chatKey = chatKey,
                packageName = pkg,
                chatJid = jid,
                displayName = obj.optString("displayName", jid.substringBefore("@")),
                isGroup = obj.optBoolean("isGroup", jid.endsWith("@g.us")),
                sortOrder = obj.optInt("sortOrder", i),
                isPinned = obj.optBoolean("isPinned", false),
                isMuted = obj.optBoolean("isMuted", false),
                isExpanded = obj.optBoolean("isExpanded", false),
                colorLabelIndex = if (obj.has("colorLabelIndex")) obj.optInt("colorLabelIndex") else null,
                snoozedUntilMs = obj.optLong("snoozedUntilMs", 0L),
                mainDraft = obj.optString("mainDraft", "")
            )
            val rowId = db.deckChatDao().insertIfAbsent(entity)
            if (rowId != -1L) importedCount++
        }

        val qrArray = root.optJSONArray("quickReplies") ?: JSONArray()
        for (i in 0 until qrArray.length()) {
            val obj = qrArray.getJSONObject(i)
            val label = obj.optString("label", "")
            val body = obj.optString("body", "")
            if (body.isNotBlank()) {
                db.quickReplyDao().insert(
                    QuickReplyEntity(
                        chatKey = obj.optString("chatKey").takeIf { obj.has("chatKey") && it.isNotBlank() },
                        label = label.ifBlank { body.take(18) },
                        body = body,
                        sortOrder = obj.optInt("sortOrder", i)
                    )
                )
            }
        }
        importedCount
    }
}

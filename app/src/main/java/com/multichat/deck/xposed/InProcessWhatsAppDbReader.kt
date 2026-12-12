package com.multichat.deck.xposed

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.multichat.deck.data.model.MessageType
import com.multichat.deck.data.model.isUselessPickerEntry
import com.multichat.deck.data.model.isValidWhatsAppChatJid
import com.multichat.deck.data.model.sanitizePickerPreview
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Read-only SQLite reader running directly inside WhatsApp / WhatsApp Business's own process.
 * Because it uses WhatsApp's own Context.getDatabasePath(...) with OPEN_READONLY, it requires
 * ZERO root, ZERO file copies, and works regardless of mount namespace / Dual-App / Work Profile.
 */
object InProcessWhatsAppDbReader {

    private val deviceSuffixRegex = Regex(":[0-9]+@")

    fun readChatsJson(context: Context, limit: Int = 120): Result<String> = runCatching {
        val msgstore = context.getDatabasePath("msgstore.db")
        if (!msgstore.exists()) {
            error("msgstore.db does not exist at ${msgstore.absolutePath}")
        }
        val waDb = context.getDatabasePath("wa.db")
        val contactNames = if (waDb.exists()) readContactNamesMap(waDb) else emptyMap()
        val safeLimit = limit.coerceIn(1, 200)

        openReadOnly(msgstore).use { db ->
            val tables = getTables(db)
            val arr = when {
                "chat" in tables && "jid" in tables -> readModernChatsArray(db, tables, contactNames, safeLimit)
                "chat_list" in tables -> readLegacyChatsArray(db, contactNames, safeLimit)
                else -> error("Unrecognized msgstore schema: ${tables.take(15).joinToString()}")
            }
            arr.toString()
        }
    }

    fun readContactsJson(context: Context, limit: Int = 600): Result<String> = runCatching {
        val safeLimit = limit.coerceIn(1, 800)
        val waDb = context.getDatabasePath("wa.db")
        val arr = JSONArray()
        val seenDigits = HashSet<String>()

        if (waDb.exists()) {
            runCatching {
                openReadOnly(waDb).use { db ->
                    val tables = getTables(db)
                    if ("wa_contacts" !in tables) return@use
                    val cols = getColumns(db, "wa_contacts")
                    if ("jid" !in cols) return@use
                    val displayExpr = if ("display_name" in cols) "display_name" else "NULL"
                    val waNameExpr = if ("wa_name" in cols) "wa_name" else "NULL"
                    val numberExpr = if ("number" in cols) "number" else "NULL"
                    val isWaFilter = if ("is_whatsapp_user" in cols) "AND COALESCE(is_whatsapp_user, 1) = 1" else ""

                    val sql = """
                        SELECT jid, $displayExpr, $waNameExpr, $numberExpr
                        FROM wa_contacts
                        WHERE jid LIKE '%@s.whatsapp.net'
                          AND jid != '0@s.whatsapp.net'
                          AND jid != 'server@s.whatsapp.net'
                          $isWaFilter
                        ORDER BY COALESCE(NULLIF($displayExpr, ''), NULLIF($waNameExpr, ''), jid) COLLATE NOCASE ASC
                        LIMIT ?
                    """.trimIndent()

                    db.rawQuery(sql, arrayOf(safeLimit.toString())).use { c ->
                        while (c.moveToNext()) {
                            val jid = c.getString(0) ?: continue
                            val jidDigits = jid.substringBefore("@").replace(Regex(":[0-9]+$"), "").filter { it.isDigit() }
                            val rawNum = c.getString(3)?.trim().orEmpty()
                            val digits = if (jidDigits.length in 7..15) jidDigits else rawNum.filter { it.isDigit() }
                            if (digits.length < 7 || !seenDigits.add(digits)) continue
                            val dName = c.getString(1)?.trim()?.takeIf { it.isNotBlank() && it != jid }
                            val wName = c.getString(2)?.trim()?.takeIf { it.isNotBlank() && it != jid }
                            arr.put(
                                JSONObject().apply {
                                    put("id", "wadb_$digits")
                                    put("name", dName ?: wName ?: "+$digits")
                                    put("phone", "+$digits")
                                }
                            )
                        }
                    }
                }
            }
        }

        // Fallback: extract 1-on-1 contacts from msgstore.db if wa.db returned none
        if (arr.length() == 0) {
            val chatsJson = readChatsJson(context, limit = 200).getOrNull()
            if (!chatsJson.isNullOrBlank()) {
                val chatsArr = JSONArray(chatsJson)
                for (i in 0 until chatsArr.length()) {
                    val item = chatsArr.getJSONObject(i)
                    val jid = item.optString("jid", "")
                    if (item.optBoolean("isGroup", false) || !jid.endsWith("@s.whatsapp.net")) continue
                    val digits = jid.substringBefore("@").replace(Regex(":[0-9]+$"), "").filter { it.isDigit() }
                    if (digits.length < 7 || !seenDigits.add(digits)) continue
                    arr.put(
                        JSONObject().apply {
                            put("id", "wachat_$digits")
                            put("name", item.optString("name", "+$digits").ifBlank { "+$digits" })
                            put("phone", "+$digits")
                        }
                    )
                }
            }
        }

        arr.toString()
    }

    fun readHistoryJson(context: Context, chatJid: String, limit: Int = 60): Result<String> = runCatching {
        val msgstore = context.getDatabasePath("msgstore.db")
        if (!msgstore.exists()) {
            error("msgstore.db does not exist at ${msgstore.absolutePath}")
        }
        val waDb = context.getDatabasePath("wa.db")
        val contactNames = if (waDb.exists()) readContactNamesMap(waDb) else emptyMap()
        val safeLimit = limit.coerceIn(1, 100)

        openReadOnly(msgstore).use { db ->
            val tables = getTables(db)
            val arr = when {
                "message" in tables && "chat" in tables && "jid" in tables ->
                    readModernMessagesArray(db, chatJid, tables, contactNames, safeLimit)
                "messages" in tables ->
                    readLegacyMessagesArray(db, chatJid, contactNames, safeLimit)
                else -> JSONArray()
            }
            arr.toString()
        }
    }

    fun readMessageTextByKeyId(context: Context, keyId: String): String? = runCatching {
        if (keyId.isBlank()) return@runCatching null
        val msgstore = context.getDatabasePath("msgstore.db")
        if (!msgstore.exists()) return@runCatching null
        openReadOnly(msgstore).use { db ->
            val tables = getTables(db)
            val table = when {
                "message" in tables -> "message"
                "messages" in tables -> "messages"
                else -> return@use null
            }
            val cols = getColumns(db, table)
            if ("key_id" !in cols) return@use null
            val textCol = listOf("text_data", "data").firstOrNull { it in cols } ?: return@use null
            db.rawQuery(
                "SELECT $textCol FROM $table WHERE key_id = ? LIMIT 1",
                arrayOf(keyId)
            ).use { c ->
                if (c.moveToFirst()) c.getString(0)?.takeIf { it.isNotBlank() } else null
            }
        }
    }.getOrNull()

    private fun openReadOnly(file: File): SQLiteDatabase {
        return SQLiteDatabase.openDatabase(
            file.absolutePath,
            null,
            SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS
        )
    }

    private fun readContactNamesMap(waDbFile: File): Map<String, String> {
        val map = mutableMapOf<String, String>()
        runCatching {
            openReadOnly(waDbFile).use { db ->
                val tables = getTables(db)
                if ("wa_contacts" !in tables) return@use
                val cols = getColumns(db, "wa_contacts")
                val nameCol = when {
                    "display_name" in cols -> "display_name"
                    "wa_name" in cols -> "wa_name"
                    else -> null
                }
                if ("jid" in cols && nameCol != null) {
                    val waNameFallback = if ("wa_name" in cols) "NULLIF(wa_name, '')" else "NULL"
                    db.rawQuery(
                        "SELECT jid, COALESCE(NULLIF($nameCol, ''), $waNameFallback) FROM wa_contacts WHERE jid IS NOT NULL",
                        null
                    ).use { c ->
                        while (c.moveToNext()) {
                            val jid = c.getString(0) ?: continue
                            val name = c.getString(1)?.takeIf { it.isNotBlank() && it != jid } ?: continue
                            map[jid] = name
                        }
                    }
                }
            }
        }
        return map
    }

    private fun readModernChatsArray(
        db: SQLiteDatabase,
        tables: Set<String>,
        contactNames: Map<String, String>,
        limit: Int
    ): JSONArray {
        val chatCols = getColumns(db, "chat")
        val jidCols = getColumns(db, "jid")
        val msgTable = if ("message" in tables) "message" else if ("messages" in tables) "messages" else null
        val msgCols = if (msgTable != null) getColumns(db, msgTable) else emptySet()

        val jidExpr = when {
            "raw_string" in jidCols && "user" in jidCols && "server" in jidCols ->
                "COALESCE(NULLIF(j.raw_string, ''), j.user || '@' || j.server)"
            "raw_string" in jidCols -> "j.raw_string"
            else -> "j.user || '@' || j.server"
        }

        val availSortCols = listOf("sort_timestamp", "last_message_timestamp", "created_timestamp")
            .filter { it in chatCols }
        val sortExpr = when {
            availSortCols.size >= 2 -> availSortCols.joinToString(prefix = "COALESCE(", postfix = ", 0)") { "NULLIF(c.$it, 0)" }
            availSortCols.size == 1 -> "COALESCE(c.${availSortCols.first()}, 0)"
            else -> "c._id"
        }

        val subjectCol = if ("subject" in chatCols) "c.subject" else "NULL"
        val lastMsgIdCol = if ("last_message_row_id" in chatCols) "c.last_message_row_id" else null
        val textCol = listOf("text_data", "data").firstOrNull { it in msgCols }
        val msgTypeFilter = if ("message_type" in msgCols) "AND COALESCE(m.message_type, 0) NOT IN (7, 10, 36, 64)" else ""
        val previewSelect = if (msgTable != null && lastMsgIdCol != null && textCol != null) {
            "(SELECT m.$textCol FROM $msgTable m WHERE m._id = $lastMsgIdCol $msgTypeFilter LIMIT 1)"
        } else {
            "''"
        }
        val hiddenFilter = if ("hidden" in chatCols) "AND COALESCE(c.hidden, 0) = 0" else ""

        val lidToPhone = mutableMapOf<String, String>()
        if ("jid_map" in tables) {
            runCatching {
                val jlExpr = jidExpr.replace("j.", "jl.")
                val jpExpr = jidExpr.replace("j.", "jp.")
                db.rawQuery(
                    """
                    SELECT $jlExpr, $jpExpr
                    FROM jid_map jm
                    JOIN jid jl ON jm.lid_row_id = jl._id
                    JOIN jid jp ON jm.jid_row_id = jp._id
                    """.trimIndent(),
                    null
                ).use { c ->
                    while (c.moveToNext()) {
                        val lid = c.getString(0)?.takeIf { it.isNotBlank() } ?: continue
                        val phone = c.getString(1)?.takeIf { it.isNotBlank() } ?: continue
                        lidToPhone[lid] = phone
                    }
                }
            }
        }

        val sql = """
            SELECT $jidExpr AS chat_jid,
                   $subjectCol AS subject,
                   $sortExpr AS sort_ts,
                   $previewSelect AS preview
            FROM chat c
            JOIN jid j ON c.jid_row_id = j._id
            WHERE ($jidExpr LIKE '%@s.whatsapp.net' OR $jidExpr LIKE '%@g.us' OR $jidExpr LIKE '%@lid')
              AND $jidExpr != '0@s.whatsapp.net'
              AND $jidExpr != 'server@s.whatsapp.net'
              $hiddenFilter
            ORDER BY sort_ts DESC
            LIMIT ?
        """.trimIndent()

        data class RawChat(val jid: String, val name: String, val isGroup: Boolean, val preview: String, val ts: Long)
        val rawItems = mutableListOf<RawChat>()
        db.rawQuery(sql, arrayOf(limit.toString())).use { c ->
            while (c.moveToNext()) {
                val jid = c.getString(0) ?: continue
                if (!isValidWhatsAppChatJid(jid)) continue
                val canonical = deviceSuffixRegex.replace(jid, "@")
                val subject = c.getString(1)?.takeIf { it.isNotBlank() }
                val ts = c.getLong(2)
                val preview = sanitizePickerPreview(c.getString(3).orEmpty()).take(140)
                val isGroup = jid.endsWith("@g.us")
                val mappedPhoneJid = if (jid.endsWith("@lid")) {
                    lidToPhone[jid] ?: lidToPhone[canonical]
                } else null
                val resolvedName = subject
                    ?: contactNames[jid]
                    ?: contactNames[canonical]
                    ?: mappedPhoneJid?.let { contactNames[it] ?: contactNames[deviceSuffixRegex.replace(it, "@")] }
                if (ts <= 0L && preview.isBlank() && resolvedName == null) continue
                val name = resolvedName ?: (mappedPhoneJid ?: canonical).substringBefore("@")
                if (isUselessPickerEntry(jid, name, preview, ts, "WHATSAPP_DB")) continue
                rawItems.add(RawChat(jid, name, isGroup, preview, ts))
            }
        }

        val primaryJids = rawItems.filter { it.jid.endsWith("@s.whatsapp.net") }.mapTo(HashSet()) { it.jid }
        val primaryNames = rawItems
            .filter { it.jid.endsWith("@s.whatsapp.net") && it.name != it.jid.substringBefore("@") }
            .mapTo(HashSet()) { it.name.trim().lowercase() }

        val arr = JSONArray()
        for (item in rawItems) {
            if (item.jid.endsWith("@lid") && (lidToPhone[item.jid] in primaryJids || item.name.trim().lowercase() in primaryNames)) {
                continue
            }
            arr.put(
                JSONObject().apply {
                    put("jid", item.jid)
                    put("name", item.name)
                    put("isGroup", item.isGroup)
                    put("preview", item.preview)
                    put("ts", item.ts)
                }
            )
        }
        return arr
    }

    private fun readLegacyChatsArray(
        db: SQLiteDatabase,
        contactNames: Map<String, String>,
        limit: Int
    ): JSONArray {
        val cols = getColumns(db, "chat_list")
        if ("key_remote_jid" !in cols) return JSONArray()
        val sortCol = listOf("sort_timestamp", "creation", "_id").firstOrNull { it in cols } ?: "_id"
        val subjectCol = if ("subject" in cols) "subject" else "NULL"
        val arr = JSONArray()
        db.rawQuery(
            "SELECT key_remote_jid, $subjectCol, $sortCol FROM chat_list WHERE key_remote_jid IS NOT NULL ORDER BY $sortCol DESC LIMIT ?",
            arrayOf(limit.toString())
        ).use { c ->
            while (c.moveToNext()) {
                val jid = c.getString(0) ?: continue
                if (!isValidWhatsAppChatJid(jid)) continue
                val subject = c.getString(1)?.takeIf { it.isNotBlank() }
                val ts = c.getLong(2)
                val name = subject ?: contactNames[jid] ?: jid.substringBefore("@")
                if (isUselessPickerEntry(jid, name, "", ts, "WHATSAPP_DB")) continue
                arr.put(
                    JSONObject().apply {
                        put("jid", jid)
                        put("name", name)
                        put("isGroup", jid.endsWith("@g.us"))
                        put("preview", "")
                        put("ts", ts)
                    }
                )
            }
        }
        return arr
    }

    private fun readModernMessagesArray(
        db: SQLiteDatabase,
        chatJid: String,
        tables: Set<String>,
        contactNames: Map<String, String>,
        limit: Int
    ): JSONArray {
        val mCols = getColumns(db, "message")
        val jCols = getColumns(db, "jid")
        val jidExpr = when {
            "raw_string" in jCols && "user" in jCols && "server" in jCols ->
                "COALESCE(NULLIF(j.raw_string, ''), j.user || '@' || j.server)"
            "raw_string" in jCols -> "j.raw_string"
            else -> "j.user || '@' || j.server"
        }

        val textCol = listOf("text_data", "data").firstOrNull { it in mCols } ?: "''"
        val typeCol = if ("message_type" in mCols) "m.message_type" else "0"
        val fromMeCol = if ("from_me" in mCols) "m.from_me" else "0"
        val tsCol = if ("timestamp" in mCols) "m.timestamp" else "0"
        val keyIdCol = if ("key_id" in mCols) "m.key_id" else "CAST(m._id AS TEXT)"
        val senderJoin = if ("sender_jid_row_id" in mCols) "LEFT JOIN jid sj ON m.sender_jid_row_id = sj._id" else ""
        val senderExpr = if ("sender_jid_row_id" in mCols) {
            if ("raw_string" in jCols) "sj.raw_string" else "sj.user || '@' || sj.server"
        } else "NULL"
        val statusCol = if ("status" in mCols) "m.status" else "4"
        val mediaJoin = if ("message_media" in tables) "LEFT JOIN message_media mm ON mm.message_row_id = m._id" else ""
        val mediaCols = if ("message_media" in tables) getColumns(db, "message_media") else emptySet()
        val sizeExpr = if ("file_size" in mediaCols) "mm.file_size" else "NULL"
        val captionCol = if ("media_caption" in mCols) "m.media_caption" else "NULL"

        val ruCols = if ("receipt_user" in tables) getColumns(db, "receipt_user") else emptySet()
        val ruHasRowId = "message_row_id" in ruCols
        val ruReceiptCol = if (ruHasRowId) listOf("receipt_timestamp", "receipt_device_timestamp").firstOrNull { it in ruCols } else null
        val ruReadCol = if (ruHasRowId) listOf("read_timestamp", "read_device_timestamp").firstOrNull { it in ruCols } else null
        val ruPlayedCol = if (ruHasRowId) listOf("played_timestamp", "played_device_timestamp").firstOrNull { it in ruCols } else null

        val rdCols = if ("receipt_device" in tables) getColumns(db, "receipt_device") else emptySet()
        val rdHasRowId = "message_row_id" in rdCols
        val rdReceiptCol = if (rdHasRowId) listOf("receipt_device_timestamp", "receipt_timestamp").firstOrNull { it in rdCols } else null

        val ruReceiptExpr = if (ruReceiptCol != null) "COALESCE((SELECT MAX(ru.$ruReceiptCol) FROM receipt_user ru WHERE ru.message_row_id = m._id), 0)" else "0"
        val ruReadExpr = if (ruReadCol != null) "COALESCE((SELECT MAX(ru.$ruReadCol) FROM receipt_user ru WHERE ru.message_row_id = m._id), 0)" else "0"
        val ruPlayedExpr = if (ruPlayedCol != null) "COALESCE((SELECT MAX(ru.$ruPlayedCol) FROM receipt_user ru WHERE ru.message_row_id = m._id), 0)" else "0"
        val rdReceiptExpr = if (rdReceiptCol != null) "COALESCE((SELECT MAX(rd.$rdReceiptCol) FROM receipt_device rd WHERE rd.message_row_id = m._id), 0)" else "0"

        val matchedChatRowIds = resolveMatchingModernChatIds(db, chatJid, jidExpr, tables)
        val whereClause: String
        val queryArgs: Array<String>
        if (matchedChatRowIds.isNotEmpty()) {
            val placeholders = matchedChatRowIds.joinToString(",") { "?" }
            whereClause = "WHERE m.chat_row_id IN ($placeholders)"
            queryArgs = (matchedChatRowIds.map { it.toString() } + limit.toString()).toTypedArray()
        } else {
            whereClause = "WHERE $jidExpr = ?"
            queryArgs = arrayOf(chatJid, limit.toString())
        }

        val sql = """
            SELECT $keyIdCol, $fromMeCol, $tsCol, m.$textCol, $typeCol, $senderExpr, $captionCol, $sizeExpr,
                   $statusCol, $ruReceiptExpr, $ruReadExpr, $ruPlayedExpr, $rdReceiptExpr
            FROM message m
            JOIN chat c ON m.chat_row_id = c._id
            JOIN jid j ON c.jid_row_id = j._id
            $senderJoin
            $mediaJoin
            $whereClause
            ORDER BY $tsCol DESC
            LIMIT ?
        """.trimIndent()

        val rows = mutableListOf<JSONObject>()
        db.rawQuery(sql, queryArgs).use { c ->
            while (c.moveToNext()) {
                val msgId = c.getString(0) ?: continue
                val fromMe = c.getInt(1) == 1
                val ts = c.getLong(2)
                val text = c.getString(3).orEmpty().take(1200)
                val waType = c.getInt(4)
                val senderJid = c.getString(5)?.takeIf { it.isNotBlank() } ?: if (fromMe) "me" else chatJid
                val caption = c.getString(6)?.takeIf { it.isNotBlank() }?.take(300)
                val sizeBytes = if (!c.isNull(7)) c.getLong(7) else -1L
                val waStatus = if (!c.isNull(8)) c.getInt(8) else 4
                val ruReceiptTs = if (!c.isNull(9)) c.getLong(9) else 0L
                val ruReadTs = if (!c.isNull(10)) c.getLong(10) else 0L
                val ruPlayedTs = if (!c.isNull(11)) c.getLong(11) else 0L
                val rdReceiptTs = if (!c.isNull(12)) c.getLong(12) else 0L
                val isDeleted = waType == 15
                val status = resolveDeliveryStatus(fromMe, waStatus, ruReceiptTs, ruReadTs, ruPlayedTs, rdReceiptTs)

                rows.add(
                    JSONObject().apply {
                        put("id", msgId)
                        put("fromMe", fromMe)
                        put("ts", ts)
                        put("text", if (isDeleted) "This message was deleted" else text)
                        put("type", mapWaTypeCode(waType).name)
                        put("senderJid", senderJid)
                        put("senderName", if (fromMe) "You" else contactNames[senderJid] ?: senderJid.substringBefore("@"))
                        if (caption != null) put("caption", caption)
                        if (sizeBytes >= 0L) put("size", sizeBytes)
                        put("status", status)
                        put("deleted", isDeleted)
                    }
                )
            }
        }
        val arr = JSONArray()
        rows.sortedBy { it.optLong("ts", 0L) }.forEach { arr.put(it) }
        return arr
    }

    private fun readLegacyMessagesArray(
        db: SQLiteDatabase,
        chatJid: String,
        contactNames: Map<String, String>,
        limit: Int
    ): JSONArray {
        val cols = getColumns(db, "messages")
        if ("key_remote_jid" !in cols || "key_id" !in cols) return JSONArray()
        val textCol = if ("data" in cols) "data" else "''"
        val typeCol = if ("media_wa_type" in cols) "media_wa_type" else "0"
        val statusCol = if ("status" in cols) "status" else "4"
        val rows = mutableListOf<JSONObject>()
        db.rawQuery(
            "SELECT key_id, key_from_me, timestamp, $textCol, $typeCol, $statusCol FROM messages WHERE key_remote_jid = ? ORDER BY timestamp DESC LIMIT ?",
            arrayOf(chatJid, limit.toString())
        ).use { c ->
            while (c.moveToNext()) {
                val msgId = c.getString(0) ?: continue
                val fromMe = c.getInt(1) == 1
                val ts = c.getLong(2)
                val text = c.getString(3).orEmpty().take(1200)
                val waType = c.getInt(4)
                val waStatus = if (!c.isNull(5)) c.getInt(5) else 4
                val isDeleted = waType == 15
                rows.add(
                    JSONObject().apply {
                        put("id", msgId)
                        put("fromMe", fromMe)
                        put("ts", ts)
                        put("text", if (isDeleted) "This message was deleted" else text)
                        put("type", mapWaTypeCode(waType).name)
                        put("senderJid", if (fromMe) "me" else chatJid)
                        put("senderName", if (fromMe) "You" else contactNames[chatJid] ?: chatJid.substringBefore("@"))
                        put("status", resolveDeliveryStatus(fromMe, waStatus, 0L, 0L, 0L, 0L))
                        put("deleted", isDeleted)
                    }
                )
            }
        }
        val arr = JSONArray()
        rows.sortedBy { it.optLong("ts", 0L) }.forEach { arr.put(it) }
        return arr
    }

    private fun resolveMatchingModernChatIds(
        db: SQLiteDatabase,
        chatJid: String,
        jidExpr: String,
        tables: Set<String>
    ): List<Long> {
        val canonical = deviceSuffixRegex.replace(chatJid, "@")
        val baseUser = canonical.substringBefore("@")
        val server = canonical.substringAfter("@", "")
        val jidIds = LinkedHashSet<Long>()
        runCatching {
            val likePattern = if (baseUser.isNotBlank() && server.isNotBlank()) "$baseUser:%@$server" else chatJid
            db.rawQuery(
                "SELECT j._id FROM jid j WHERE $jidExpr = ? OR $jidExpr = ? OR $jidExpr LIKE ?",
                arrayOf(chatJid, canonical, likePattern)
            ).use { c ->
                while (c.moveToNext()) jidIds.add(c.getLong(0))
            }
            if (jidIds.isNotEmpty() && "jid_map" in tables) {
                val placeholders = jidIds.joinToString(",") { "?" }
                val args = jidIds.map { it.toString() }.toTypedArray()
                val linked = mutableListOf<Long>()
                db.rawQuery(
                    "SELECT lid_row_id, jid_row_id FROM jid_map WHERE lid_row_id IN ($placeholders) OR jid_row_id IN ($placeholders)",
                    args + args
                ).use { c ->
                    while (c.moveToNext()) {
                        if (!c.isNull(0)) linked.add(c.getLong(0))
                        if (!c.isNull(1)) linked.add(c.getLong(1))
                    }
                }
                jidIds.addAll(linked)
            }
        }
        if (jidIds.isEmpty()) return emptyList()
        val chatRowIds = LinkedHashSet<Long>()
        runCatching {
            val placeholders = jidIds.joinToString(",") { "?" }
            db.rawQuery(
                "SELECT _id FROM chat WHERE jid_row_id IN ($placeholders)",
                jidIds.map { it.toString() }.toTypedArray()
            ).use { c ->
                while (c.moveToNext()) chatRowIds.add(c.getLong(0))
            }
        }
        return chatRowIds.toList()
    }

    private fun resolveDeliveryStatus(
        fromMe: Boolean,
        waStatus: Int,
        ruReceiptTs: Long,
        ruReadTs: Long,
        ruPlayedTs: Long,
        rdReceiptTs: Long
    ): String {
        if (!fromMe) return "NONE"
        if (ruReadTs > 0L || ruPlayedTs > 0L || waStatus in setOf(8, 13, 17)) return "READ"
        if (ruReceiptTs > 0L || rdReceiptTs > 0L || waStatus == 5) return "DELIVERED"
        return if (waStatus == 0) "SENDING" else "SENT"
    }

    private fun mapWaTypeCode(code: Int): MessageType = when (code) {
        0 -> MessageType.TEXT
        1 -> MessageType.IMAGE
        2 -> MessageType.VOICE
        3 -> MessageType.VIDEO
        4 -> MessageType.CONTACT
        5 -> MessageType.LOCATION
        9 -> MessageType.DOCUMENT
        20 -> MessageType.STICKER
        10, 15 -> MessageType.SYSTEM
        else -> MessageType.TEXT
    }

    private fun getTables(db: SQLiteDatabase): Set<String> {
        val tables = mutableSetOf<String>()
        db.rawQuery("SELECT name FROM sqlite_master WHERE type='table'", null).use { c ->
            while (c.moveToNext()) c.getString(0)?.let { tables.add(it) }
        }
        return tables
    }

    private fun getColumns(db: SQLiteDatabase, table: String): Set<String> {
        val cols = mutableSetOf<String>()
        db.rawQuery("PRAGMA table_info($table)", null).use { c ->
            while (c.moveToNext()) c.getString(1)?.let { cols.add(it) }
        }
        return cols
    }
}

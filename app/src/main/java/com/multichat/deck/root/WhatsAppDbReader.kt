package com.multichat.deck.root

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.multichat.deck.data.db.ChatMessageEntity
import com.multichat.deck.data.db.SeenChatEntity
import com.multichat.deck.data.model.MessageType
import com.multichat.deck.data.model.buildChatKey
import com.multichat.deck.data.model.buildMessageKey
import com.multichat.deck.data.model.isUselessPickerEntry
import com.multichat.deck.data.model.isValidWhatsAppChatJid
import com.multichat.deck.data.model.sanitizePickerPreview
import com.multichat.deck.data.repo.PhoneContactItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

sealed interface DbReadResult<out T> {
    data class Success<T>(val data: T, val schemaInfo: String) : DbReadResult<T>
    data class Error(val userMessage: String, val diagnosticDetail: String) : DbReadResult<Nothing>
}

class WhatsAppDbReader(private val context: Context) {

    suspend fun prepareSnapshotDir(pkg: String): DbReadResult<File> = withContext(Dispatchers.IO) {
        copyDatabasesReadOnly(pkg)
    }

    suspend fun readRecentChats(pkg: String, limit: Int = 150): DbReadResult<List<SeenChatEntity>> =
        withContext(Dispatchers.IO) {
            val copyResult = copyDatabasesReadOnly(pkg)
            if (copyResult is DbReadResult.Error) return@withContext copyResult
            val dir = (copyResult as DbReadResult.Success).data
            val msgstore = File(dir, "msgstore.db")
            val waDb = File(dir, "wa.db")

            val contactNames = if (waDb.exists()) {
                readContactNamesMap(waDb)
            } else {
                emptyMap()
            }
            readChatsFromMsgstoreCopy(msgstore, pkg, contactNames, limit)
        }

    suspend fun readChatHistory(
        pkg: String,
        chatJid: String,
        limit: Int = 100
    ): DbReadResult<List<ChatMessageEntity>> = withContext(Dispatchers.IO) {
        val copyResult = copyDatabasesReadOnly(pkg)
        if (copyResult is DbReadResult.Error) return@withContext copyResult
        val dir = (copyResult as DbReadResult.Success).data
        readChatHistoryFromSnapshotDir(dir, pkg, chatJid, limit)
    }

    fun readChatHistoryFromSnapshotDir(
        dir: File,
        pkg: String,
        chatJid: String,
        limit: Int = 100
    ): DbReadResult<List<ChatMessageEntity>> {
        val msgstore = File(dir, "msgstore.db")
        val waDb = File(dir, "wa.db")
        val contactNames = if (waDb.exists()) readContactNamesMap(waDb) else emptyMap()
        return readMessagesFromMsgstoreCopy(msgstore, pkg, chatJid, contactNames, limit)
    }

    private suspend fun copyDatabasesReadOnly(pkg: String): DbReadResult<File> {
        if (!RootShellHelper.isRootGranted()) {
            return DbReadResult.Error(
                userMessage = "Root access not granted. Showing chats seen by the bridge/notifications.",
                diagnosticDetail = "Shell.getShell().isRoot == false"
            )
        }

        val candidates = listOf(
            "/data/user/0/$pkg/databases",
            "/data/data/$pkg/databases",
            "/data/user/999/$pkg/databases"
        )
        var srcDir: String? = null
        var lastCheckErr = ""
        for (candidate in candidates) {
            val check = RootShellHelper.runSu("[ -f \"$candidate/msgstore.db\" ] && echo OK")
            if (check.ok && check.stdout.contains("OK")) {
                srcDir = candidate
                break
            }
            lastCheckErr = check.stderr.ifBlank { "msgstore.db missing in $candidate" }
        }
        if (srcDir == null) {
            val probe = RootShellHelper.runSu(
                "for d in /data/user/*/$pkg/databases /data/data/$pkg/databases; do if [ -f \"\$d/msgstore.db\" ]; then echo \"\$d\"; break; fi; done"
            )
            val discovered = probe.stdout.lines().firstOrNull { it.trim().startsWith("/") }?.trim()
            if (!discovered.isNullOrBlank()) {
                srcDir = discovered
            }
        }
        if (srcDir == null) {
            return DbReadResult.Error(
                userMessage = "WhatsApp database not found for $pkg. Showing chats seen by the bridge.",
                diagnosticDetail = lastCheckErr
            )
        }

        val destDir = File(context.cacheDir, "wa_ro/$pkg").apply {
            if (!exists()) mkdirs()
        }
        val uid = android.os.Process.myUid()
        // Use cat > dest instead of cp -f so the copied file inherits our app's SELinux context on MIUI/HyperOS
        val copyCmd = buildString {
            append("rm -f \"${destDir.absolutePath}/\"msgstore.db* \"${destDir.absolutePath}/\"wa.db*; ")
            for (name in listOf("msgstore.db", "msgstore.db-wal", "msgstore.db-shm", "wa.db", "wa.db-wal", "wa.db-shm")) {
                append("if [ -f \"$srcDir/$name\" ]; then cat \"$srcDir/$name\" > \"${destDir.absolutePath}/$name\" && ((chown $uid:$uid \"${destDir.absolutePath}/$name\" && chmod 600 \"${destDir.absolutePath}/$name\") || chmod 644 \"${destDir.absolutePath}/$name\"); fi; ")
            }
        }
        val res = RootShellHelper.runSu(copyCmd)
        val copiedMsgstore = File(destDir, "msgstore.db")
        if (!copiedMsgstore.exists() || copiedMsgstore.length() == 0L) {
            return DbReadResult.Error(
                userMessage = "Could not copy WhatsApp database to read-only cache.",
                diagnosticDetail = res.stderr.ifBlank { "snapshot copy empty or failed" }
            )
        }
        return DbReadResult.Success(destDir, "Copied read-only snapshot")
    }

    private fun openSnapshotDatabase(dbFile: File): SQLiteDatabase {
        val walFile = File("${dbFile.absolutePath}-wal")
        val shmFile = File("${dbFile.absolutePath}-shm")
        // If WAL exists with uncheckpointed pages in our isolated cache snapshot,
        // opening our cache copy read-write briefly allows SQLite to merge WAL cleanly.
        if (walFile.exists() && walFile.length() > 0L) {
            runCatching {
                SQLiteDatabase.openDatabase(
                    dbFile.absolutePath,
                    null,
                    SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.NO_LOCALIZED_COLLATORS
                ).use { rw ->
                    rw.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).close()
                }
            }
        }
        return runCatching {
            SQLiteDatabase.openDatabase(
                dbFile.absolutePath,
                null,
                SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS
            )
        }.getOrElse {
            walFile.delete()
            shmFile.delete()
            SQLiteDatabase.openDatabase(
                dbFile.absolutePath,
                null,
                SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS
            )
        }
    }

    fun readContactNamesMap(waDbFile: File): Map<String, String> {
        val map = mutableMapOf<String, String>()
        runCatching {
            openSnapshotDatabase(waDbFile).use { db ->
                val tables = getTables(db)
                if ("wa_contacts" in tables) {
                    val cols = getColumns(db, "wa_contacts")
                    val nameCol = when {
                        "display_name" in cols -> "display_name"
                        "wa_name" in cols -> "wa_name"
                        else -> null
                    }
                    if ("jid" in cols && nameCol != null) {
                        db.rawQuery(
                            "SELECT jid, COALESCE(NULLIF($nameCol, ''), NULLIF(wa_name, '')) FROM wa_contacts WHERE jid IS NOT NULL",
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
        }
        return map
    }

    suspend fun readWhatsAppContacts(pkg: String): DbReadResult<List<PhoneContactItem>> =
        withContext(Dispatchers.IO) {
            val copyResult = copyDatabasesReadOnly(pkg)
            if (copyResult is DbReadResult.Error) return@withContext copyResult
            val dir = (copyResult as DbReadResult.Success).data
            val waDb = File(dir, "wa.db")
            val fromWaDb = if (waDb.exists() && waDb.length() > 0L) {
                readContactsFromWaDbCopy(waDb)
            } else {
                emptyList()
            }
            if (fromWaDb.isNotEmpty()) {
                return@withContext DbReadResult.Success(fromWaDb, "wa.db(${fromWaDb.size})")
            }
            // Fallback: extract 1-on-1 contacts from msgstore.db chats if wa.db is absent
            val msgstore = File(dir, "msgstore.db")
            val chatsRes = readChatsFromMsgstoreCopy(msgstore, pkg, emptyMap(), limit = 200)
            if (chatsRes is DbReadResult.Success) {
                val fromChats = chatsRes.data
                    .filter { !it.isGroup && it.chatJid.endsWith("@s.whatsapp.net") }
                    .mapNotNull { chat ->
                        val digits = chat.chatJid.substringBefore("@").replace(Regex(":[0-9]+$"), "").filter { it.isDigit() }
                        if (digits.length < 7) null
                        else PhoneContactItem(
                            id = "wa_chat_$digits",
                            displayName = chat.displayName.ifBlank { "+$digits" },
                            phoneNumber = "+$digits"
                        )
                    }
                    .distinctBy { it.phoneNumber }
                    .sortedBy { it.displayName.lowercase() }
                DbReadResult.Success(fromChats, "msgstore_contacts(${fromChats.size})")
            } else {
                DbReadResult.Success(emptyList(), "empty")
            }
        }

    fun readContactsFromWaDbCopy(waDbFile: File): List<PhoneContactItem> {
        val result = mutableListOf<PhoneContactItem>()
        val seenDigits = HashSet<String>()
        runCatching {
            openSnapshotDatabase(waDbFile).use { db ->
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
                """.trimIndent()

                db.rawQuery(sql, null).use { c ->
                    while (c.moveToNext()) {
                        val jid = c.getString(0) ?: continue
                        val jidDigits = jid.substringBefore("@").replace(Regex(":[0-9]+$"), "").filter { it.isDigit() }
                        val rawNum = c.getString(3)?.trim().orEmpty()
                        val digits = if (jidDigits.length in 7..15) jidDigits else rawNum.filter { it.isDigit() }
                        if (digits.length < 7) continue
                        if (!seenDigits.add(digits)) continue

                        val displayName = c.getString(1)?.trim()?.takeIf { it.isNotBlank() && it != jid }
                        val waName = c.getString(2)?.trim()?.takeIf { it.isNotBlank() && it != jid }
                        val bestName = displayName ?: waName ?: "+$digits"
                        val formattedPhone = "+$digits"
                        result.add(
                            PhoneContactItem(
                                id = "wadb_$digits",
                                displayName = bestName,
                                phoneNumber = formattedPhone
                            )
                        )
                    }
                }
            }
        }
        return result
    }

    suspend fun findChatByNameOrNumber(pkg: String, chatTitle: String): SeenChatEntity? =
        withContext(Dispatchers.IO) {
            val cleanTitle = chatTitle.trim()
            if (cleanTitle.isBlank()) return@withContext null
            val lowerTitle = cleanTitle.lowercase()
            val titleDigits = cleanTitle.filter { it.isDigit() }

            // 1. Check recent chats from msgstore.db first (covers both 1-on-1 & groups)
            val recentRes = readRecentChats(pkg, limit = 250)
            if (recentRes is DbReadResult.Success) {
                val exact = recentRes.data.firstOrNull { it.displayName.trim().equals(cleanTitle, ignoreCase = true) }
                if (exact != null) return@withContext exact

                if (titleDigits.length >= 7) {
                    val tail = titleDigits.takeLast(10)
                    val byDigits = recentRes.data.firstOrNull {
                        it.chatJid.substringBefore("@").filter { ch -> ch.isDigit() }.endsWith(tail) ||
                            it.displayName.filter { ch -> ch.isDigit() }.endsWith(tail)
                    }
                    if (byDigits != null) return@withContext byDigits
                }

                val fuzzy = recentRes.data.firstOrNull {
                    val dn = it.displayName.trim().lowercase()
                    dn.length >= 3 && (dn.contains(lowerTitle) || lowerTitle.contains(dn))
                }
                if (fuzzy != null) return@withContext fuzzy
            }

            // 2. Check wa.db contacts (covers contacts with no recent chat rows yet)
            val contactsRes = readWhatsAppContacts(pkg)
            if (contactsRes is DbReadResult.Success) {
                val match = contactsRes.data.firstOrNull {
                    it.displayName.trim().equals(cleanTitle, ignoreCase = true)
                } ?: if (titleDigits.length >= 7) {
                    val tail = titleDigits.takeLast(10)
                    contactsRes.data.firstOrNull { it.phoneNumber.filter { ch -> ch.isDigit() }.endsWith(tail) }
                } else {
                    null
                }
                if (match != null) {
                    val digits = match.phoneNumber.filter { it.isDigit() }
                    val jid = "${digits}@s.whatsapp.net"
                    return@withContext SeenChatEntity(
                        chatKey = buildChatKey(pkg, jid),
                        packageName = pkg,
                        chatJid = jid,
                        displayName = match.displayName,
                        isGroup = false,
                        lastMessagePreview = match.phoneNumber,
                        lastTimestamp = System.currentTimeMillis(),
                        source = "WHATSAPP_DB"
                    )
                }
            }
            null
        }

    fun readChatsFromMsgstoreCopy(
        msgstoreFile: File,
        pkg: String,
        contactNames: Map<String, String>,
        limit: Int = 150
    ): DbReadResult<List<SeenChatEntity>> {
        return runCatching {
            openSnapshotDatabase(msgstoreFile).use { db ->
                val tables = getTables(db)
                when {
                    "chat" in tables && "jid" in tables -> readModernChats(db, pkg, tables, contactNames, limit)
                    "chat_list" in tables -> readLegacyChats(db, pkg, tables, contactNames, limit)
                    else -> DbReadResult.Error(
                        userMessage = "Unrecognized WhatsApp msgstore schema.",
                        diagnosticDetail = "Tables found: ${tables.sorted().joinToString()}"
                    )
                }
            }
        }.getOrElse { err ->
            DbReadResult.Error(
                userMessage = "Failed opening msgstore copy read-only: ${err.message}",
                diagnosticDetail = err.stackTraceToString().take(400)
            )
        }
    }

    private fun readModernChats(
        db: SQLiteDatabase,
        pkg: String,
        tables: Set<String>,
        contactNames: Map<String, String>,
        limit: Int
    ): DbReadResult<List<SeenChatEntity>> {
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
            availSortCols.size >= 2 -> availSortCols.joinToString(
                prefix = "COALESCE(",
                postfix = ", 0)"
            ) { "NULLIF(c.$it, 0)" }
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

        // Map @lid -> canonical phone JID when jid_map exists in modern WhatsApp
        val lidToPhone = mutableMapOf<String, String>()
        if ("jid_map" in tables) {
            runCatching {
                val lidExpr = if ("raw_string" in jidCols && "user" in jidCols && "server" in jidCols) {
                    "COALESCE(NULLIF(jl.raw_string, ''), jl.user || '@' || jl.server)"
                } else if ("raw_string" in jidCols) {
                    "jl.raw_string"
                } else {
                    "jl.user || '@' || jl.server"
                }
                val phoneExpr = if ("raw_string" in jidCols && "user" in jidCols && "server" in jidCols) {
                    "COALESCE(NULLIF(jp.raw_string, ''), jp.user || '@' || jp.server)"
                } else if ("raw_string" in jidCols) {
                    "jp.raw_string"
                } else {
                    "jp.user || '@' || jp.server"
                }
                db.rawQuery(
                    """
                    SELECT $lidExpr, $phoneExpr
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

        val deviceSuffixRegex = Regex(":[0-9]+@")
        val rawItems = mutableListOf<SeenChatEntity>()
        db.rawQuery(sql, arrayOf(limit.toString())).use { c ->
            while (c.moveToNext()) {
                val jid = c.getString(0) ?: continue
                if (!isValidWhatsAppChatJid(jid)) continue
                val canonicalLookupJid = deviceSuffixRegex.replace(jid, "@")
                val subject = c.getString(1)?.takeIf { it.isNotBlank() }
                val ts = c.getLong(2)
                val preview = sanitizePickerPreview(c.getString(3).orEmpty())
                val isGroup = jid.endsWith("@g.us")
                val mappedPhoneJid = if (jid.endsWith("@lid")) {
                    lidToPhone[jid] ?: lidToPhone[canonicalLookupJid]
                } else {
                    null
                }
                val resolvedName = subject
                    ?: contactNames[jid]
                    ?: contactNames[canonicalLookupJid]
                    ?: mappedPhoneJid?.let { contactNames[it] ?: contactNames[deviceSuffixRegex.replace(it, "@")] }
                if (ts <= 0L && preview.isBlank() && resolvedName == null) continue
                val name = resolvedName ?: (mappedPhoneJid ?: canonicalLookupJid).substringBefore("@")
                if (isUselessPickerEntry(jid, name, preview, ts, "WHATSAPP_DB")) continue
                rawItems.add(
                    SeenChatEntity(
                        chatKey = buildChatKey(pkg, jid),
                        packageName = pkg,
                        chatJid = jid,
                        displayName = name,
                        isGroup = isGroup,
                        lastMessagePreview = preview,
                        lastTimestamp = ts,
                        source = "WHATSAPP_DB"
                    )
                )
            }
        }
        // Drop @lid rows that duplicate a canonical @s.whatsapp.net contact chat
        val primaryJids = rawItems.filter { it.chatJid.endsWith("@s.whatsapp.net") }.mapTo(HashSet()) { it.chatJid }
        val primaryNames = rawItems
            .filter { it.chatJid.endsWith("@s.whatsapp.net") && it.displayName != it.chatJid.substringBefore("@") }
            .mapTo(HashSet()) { it.displayName.trim().lowercase() }
        val items = rawItems.filterNot { item ->
            item.chatJid.endsWith("@lid") && (
                lidToPhone[item.chatJid] in primaryJids ||
                    item.displayName.trim().lowercase() in primaryNames
                )
        }
        return DbReadResult.Success(items, "modern(chat+jid+${msgTable ?: "none"})")
    }

    private fun readLegacyChats(
        db: SQLiteDatabase,
        pkg: String,
        tables: Set<String>,
        contactNames: Map<String, String>,
        limit: Int
    ): DbReadResult<List<SeenChatEntity>> {
        val cols = getColumns(db, "chat_list")
        if ("key_remote_jid" !in cols) {
            return DbReadResult.Error(
                userMessage = "Legacy chat_list missing key_remote_jid.",
                diagnosticDetail = "chat_list cols=${cols.joinToString()}"
            )
        }
        val sortCol = listOf("sort_timestamp", "creation", "_id").firstOrNull { it in cols } ?: "_id"
        val subjectCol = if ("subject" in cols) "subject" else "NULL"

        val items = mutableListOf<SeenChatEntity>()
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
                items.add(
                    SeenChatEntity(
                        chatKey = buildChatKey(pkg, jid),
                        packageName = pkg,
                        chatJid = jid,
                        displayName = name,
                        isGroup = jid.endsWith("@g.us"),
                        lastMessagePreview = "",
                        lastTimestamp = ts,
                        source = "WHATSAPP_DB"
                    )
                )
            }
        }
        return DbReadResult.Success(items, "legacy(chat_list)")
    }

    fun readMessagesFromMsgstoreCopy(
        msgstoreFile: File,
        pkg: String,
        chatJid: String,
        contactNames: Map<String, String>,
        limit: Int = 100
    ): DbReadResult<List<ChatMessageEntity>> {
        return runCatching {
            openSnapshotDatabase(msgstoreFile).use { db ->
                val tables = getTables(db)
                when {
                    "message" in tables && "chat" in tables && "jid" in tables ->
                        readModernMessages(db, pkg, chatJid, tables, contactNames, limit)
                    "messages" in tables ->
                        readLegacyMessages(db, pkg, chatJid, contactNames, limit)
                    else -> DbReadResult.Error(
                        userMessage = "Message table not found in msgstore copy.",
                        diagnosticDetail = "Tables: ${tables.sorted().joinToString()}"
                    )
                }
            }
        }.getOrElse { err ->
            DbReadResult.Error(
                userMessage = "Error reading chat history from msgstore copy: ${err.message}",
                diagnosticDetail = err.stackTraceToString().take(400)
            )
        }
    }

    private fun readModernMessages(
        db: SQLiteDatabase,
        pkg: String,
        chatJid: String,
        tables: Set<String>,
        contactNames: Map<String, String>,
        limit: Int
    ): DbReadResult<List<ChatMessageEntity>> {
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
        val senderJoin = if ("sender_jid_row_id" in mCols) {
            "LEFT JOIN jid sj ON m.sender_jid_row_id = sj._id"
        } else {
            ""
        }
        val senderExpr = if ("sender_jid_row_id" in mCols) {
            if ("raw_string" in jCols) "sj.raw_string" else "sj.user || '@' || sj.server"
        } else {
            "NULL"
        }
        val statusCol = if ("status" in mCols) "m.status" else "4"
        val mediaJoin = if ("message_media" in tables) "LEFT JOIN message_media mm ON mm.message_row_id = m._id" else ""
        val mediaCols = if ("message_media" in tables) getColumns(db, "message_media") else emptySet()
        val sizeExpr = if ("file_size" in mediaCols) "mm.file_size" else "NULL"
        val captionCol = if ("media_caption" in mCols) "m.media_caption" else "NULL"

        // Modern WhatsApp (2.23–2.26+) stores delivery/read/played receipts in receipt_user and receipt_device
        val ruCols = if ("receipt_user" in tables) getColumns(db, "receipt_user") else emptySet()
        val ruHasRowId = "message_row_id" in ruCols
        val ruReceiptCol = if (ruHasRowId) {
            listOf("receipt_timestamp", "receipt_device_timestamp").firstOrNull { it in ruCols }
        } else null
        val ruReadCol = if (ruHasRowId) {
            listOf("read_timestamp", "read_device_timestamp").firstOrNull { it in ruCols }
        } else null
        val ruPlayedCol = if (ruHasRowId) {
            listOf("played_timestamp", "played_device_timestamp").firstOrNull { it in ruCols }
        } else null

        val rdCols = if ("receipt_device" in tables) getColumns(db, "receipt_device") else emptySet()
        val rdHasRowId = "message_row_id" in rdCols
        val rdReceiptCol = if (rdHasRowId) {
            listOf("receipt_device_timestamp", "receipt_timestamp").firstOrNull { it in rdCols }
        } else null

        val ruReceiptExpr = if (ruReceiptCol != null) {
            "COALESCE((SELECT MAX(ru.$ruReceiptCol) FROM receipt_user ru WHERE ru.message_row_id = m._id), 0)"
        } else "0"
        val ruReadExpr = if (ruReadCol != null) {
            "COALESCE((SELECT MAX(ru.$ruReadCol) FROM receipt_user ru WHERE ru.message_row_id = m._id), 0)"
        } else "0"
        val ruPlayedExpr = if (ruPlayedCol != null) {
            "COALESCE((SELECT MAX(ru.$ruPlayedCol) FROM receipt_user ru WHERE ru.message_row_id = m._id), 0)"
        } else "0"
        val rdReceiptExpr = if (rdReceiptCol != null) {
            "COALESCE((SELECT MAX(rd.$rdReceiptCol) FROM receipt_device rd WHERE rd.message_row_id = m._id), 0)"
        } else "0"

        // Resolve matching chat._id rows including :device suffix and jid_map (@lid <-> @s.whatsapp.net)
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
            SELECT $keyIdCol,
                   $fromMeCol,
                   $tsCol,
                   m.$textCol,
                   $typeCol,
                   $senderExpr,
                   $captionCol,
                   $sizeExpr,
                   $statusCol,
                   $ruReceiptExpr,
                   $ruReadExpr,
                   $ruPlayedExpr,
                   $rdReceiptExpr
            FROM message m
            JOIN chat c ON m.chat_row_id = c._id
            JOIN jid j ON c.jid_row_id = j._id
            $senderJoin
            $mediaJoin
            $whereClause
            ORDER BY $tsCol DESC
            LIMIT ?
        """.trimIndent()

        val list = mutableListOf<ChatMessageEntity>()
        val chatKey = buildChatKey(pkg, chatJid)
        db.rawQuery(sql, queryArgs).use { c ->
            while (c.moveToNext()) {
                val msgId = c.getString(0) ?: continue
                val fromMe = c.getInt(1) == 1
                val ts = c.getLong(2)
                val text = c.getString(3).orEmpty()
                val waType = c.getInt(4)
                val senderJid = c.getString(5)?.takeIf { it.isNotBlank() }
                    ?: if (fromMe) "me" else chatJid
                val caption = c.getString(6)?.takeIf { it.isNotBlank() }
                val sizeBytes = if (!c.isNull(7)) c.getLong(7) else null
                val waStatus = if (!c.isNull(8)) c.getInt(8) else 4
                val ruReceiptTs = if (!c.isNull(9)) c.getLong(9) else 0L
                val ruReadTs = if (!c.isNull(10)) c.getLong(10) else 0L
                val ruPlayedTs = if (!c.isNull(11)) c.getLong(11) else 0L
                val rdReceiptTs = if (!c.isNull(12)) c.getLong(12) else 0L
                val mappedType = mapWaTypeCode(waType)
                val isDeleted = waType == 15
                list.add(
                    ChatMessageEntity(
                        messageKey = buildMessageKey(pkg, chatJid, msgId),
                        chatKey = chatKey,
                        packageName = pkg,
                        chatJid = chatJid,
                        messageId = msgId,
                        senderJid = senderJid,
                        senderName = if (fromMe) "You" else contactNames[senderJid] ?: senderJid.substringBefore("@"),
                        text = if (isDeleted) "This message was deleted" else text,
                        messageType = mappedType.name,
                        caption = caption,
                        mediaSizeBytes = sizeBytes,
                        timestamp = ts,
                        fromMe = fromMe,
                        deliveryStatus = resolveModernDeliveryStatus(
                            fromMe = fromMe,
                            waStatus = waStatus,
                            receiptUserTs = ruReceiptTs,
                            readUserTs = ruReadTs,
                            playedUserTs = ruPlayedTs,
                            receiptDeviceTs = rdReceiptTs
                        ),
                        isDeleted = isDeleted,
                        whatsappMessageId = msgId
                    )
                )
            }
        }
        return DbReadResult.Success(list.sortedBy { it.timestamp }, "modern(message+receipts)")
    }

    private fun resolveMatchingModernChatIds(
        db: SQLiteDatabase,
        chatJid: String,
        jidExpr: String,
        tables: Set<String>
    ): List<Long> {
        val deviceSuffixRegex = Regex(":[0-9]+@")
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
                while (c.moveToNext()) {
                    jidIds.add(c.getLong(0))
                }
            }

            if (jidIds.isNotEmpty() && "jid_map" in tables) {
                val idPlaceholders = jidIds.joinToString(",") { "?" }
                val idArgs = jidIds.map { it.toString() }.toTypedArray()
                val linked = mutableListOf<Long>()
                db.rawQuery(
                    "SELECT lid_row_id, jid_row_id FROM jid_map WHERE lid_row_id IN ($idPlaceholders) OR jid_row_id IN ($idPlaceholders)",
                    idArgs + idArgs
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
                while (c.moveToNext()) {
                    chatRowIds.add(c.getLong(0))
                }
            }
        }
        return chatRowIds.toList()
    }

    private fun resolveModernDeliveryStatus(
        fromMe: Boolean,
        waStatus: Int,
        receiptUserTs: Long,
        readUserTs: Long,
        playedUserTs: Long,
        receiptDeviceTs: Long
    ): String {
        if (!fromMe) return "NONE"
        if (readUserTs > 0L || playedUserTs > 0L || waStatus in setOf(8, 13, 17)) {
            return "READ"
        }
        if (receiptUserTs > 0L || receiptDeviceTs > 0L || waStatus == 5) {
            return "DELIVERED"
        }
        return when (waStatus) {
            0 -> "SENDING"
            else -> "SENT"
        }
    }

    private fun readLegacyMessages(
        db: SQLiteDatabase,
        pkg: String,
        chatJid: String,
        contactNames: Map<String, String>,
        limit: Int
    ): DbReadResult<List<ChatMessageEntity>> {
        val cols = getColumns(db, "messages")
        if ("key_remote_jid" !in cols || "key_id" !in cols) {
            return DbReadResult.Error(
                userMessage = "Legacy messages table schema mismatch.",
                diagnosticDetail = "cols=${cols.joinToString()}"
            )
        }
        val textCol = if ("data" in cols) "data" else "''"
        val typeCol = if ("media_wa_type" in cols) "media_wa_type" else "0"
        val captionCol = if ("media_caption" in cols) "media_caption" else "NULL"
        val sizeCol = if ("media_size" in cols) "media_size" else "NULL"
        val resourceCol = if ("remote_resource" in cols) "remote_resource" else "NULL"
        val statusCol = if ("status" in cols) "status" else "4"

        val sql = """
            SELECT key_id, key_from_me, timestamp, $textCol, $typeCol, $resourceCol, $captionCol, $sizeCol, $statusCol
            FROM messages
            WHERE key_remote_jid = ?
            ORDER BY timestamp DESC
            LIMIT ?
        """.trimIndent()

        val list = mutableListOf<ChatMessageEntity>()
        val chatKey = buildChatKey(pkg, chatJid)
        db.rawQuery(sql, arrayOf(chatJid, limit.toString())).use { c ->
            while (c.moveToNext()) {
                val msgId = c.getString(0) ?: continue
                val fromMe = c.getInt(1) == 1
                val ts = c.getLong(2)
                val text = c.getString(3).orEmpty()
                val waType = c.getInt(4)
                val senderJid = c.getString(5)?.takeIf { it.isNotBlank() }
                    ?: if (fromMe) "me" else chatJid
                val caption = c.getString(6)?.takeIf { it.isNotBlank() }
                val sizeBytes = if (!c.isNull(7)) c.getLong(7) else null
                val waStatus = if (!c.isNull(8)) c.getInt(8) else 4
                val mappedType = mapWaTypeCode(waType)
                val isDeleted = waType == 15
                list.add(
                    ChatMessageEntity(
                        messageKey = buildMessageKey(pkg, chatJid, msgId),
                        chatKey = chatKey,
                        packageName = pkg,
                        chatJid = chatJid,
                        messageId = msgId,
                        senderJid = senderJid,
                        senderName = if (fromMe) "You" else contactNames[senderJid] ?: senderJid.substringBefore("@"),
                        text = if (isDeleted) "This message was deleted" else text,
                        messageType = mappedType.name,
                        caption = caption,
                        mediaSizeBytes = sizeBytes,
                        timestamp = ts,
                        fromMe = fromMe,
                        deliveryStatus = mapWaStatusCode(waStatus, fromMe),
                        isDeleted = isDeleted,
                        whatsappMessageId = msgId
                    )
                )
            }
        }
        return DbReadResult.Success(list.sortedBy { it.timestamp }, "legacy(messages)")
    }

    private fun mapWaStatusCode(code: Int, fromMe: Boolean): String {
        if (!fromMe) return "NONE"
        return when (code) {
            0 -> "SENDING"
            5 -> "DELIVERED"
            8, 13, 17 -> "READ"
            else -> "SENT"
        }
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
            while (c.moveToNext()) {
                c.getString(0)?.let { tables.add(it) }
            }
        }
        return tables
    }

    private fun getColumns(db: SQLiteDatabase, table: String): Set<String> {
        val cols = mutableSetOf<String>()
        db.rawQuery("PRAGMA table_info($table)", null).use { c ->
            while (c.moveToNext()) {
                c.getString(1)?.let { cols.add(it) }
            }
        }
        return cols
    }
}

package com.multichat.deck

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.multichat.deck.root.DbReadResult
import com.multichat.deck.root.WhatsAppDbReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class WhatsAppDbReaderTest {

    @Test
    fun `modern msgstore and wa_db schema detection reads chats and messages read-only`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val tempDir = File(context.cacheDir, "test_modern_wa_${System.nanoTime()}").apply { mkdirs() }
        val waDbFile = File(tempDir, "wa.db")
        val msgstoreFile = File(tempDir, "msgstore.db")

        SQLiteDatabase.openOrCreateDatabase(waDbFile, null).use { db ->
            db.execSQL("CREATE TABLE wa_contacts (jid TEXT PRIMARY KEY, display_name TEXT, wa_name TEXT)")
            db.execSQL("INSERT INTO wa_contacts VALUES ('923001112233@s.whatsapp.net', 'Zainab Khan', 'Zainab')")
        }

        SQLiteDatabase.openOrCreateDatabase(msgstoreFile, null).use { db ->
            db.execSQL("CREATE TABLE jid (_id INTEGER PRIMARY KEY, raw_string TEXT, user TEXT, server TEXT)")
            db.execSQL("CREATE TABLE chat (_id INTEGER PRIMARY KEY, jid_row_id INTEGER, subject TEXT, sort_timestamp INTEGER, last_message_row_id INTEGER)")
            db.execSQL("CREATE TABLE message (_id INTEGER PRIMARY KEY, key_id TEXT, chat_row_id INTEGER, sender_jid_row_id INTEGER, from_me INTEGER, timestamp INTEGER, text_data TEXT, message_type INTEGER, media_caption TEXT)")
            db.execSQL("CREATE TABLE message_media (message_row_id INTEGER, file_size INTEGER)")

            db.execSQL("INSERT INTO jid VALUES (1, '923001112233@s.whatsapp.net', '923001112233', 's.whatsapp.net')")
            db.execSQL("INSERT INTO jid VALUES (2, '120363000999@g.us', '120363000999', 'g.us')")

            db.execSQL("INSERT INTO chat VALUES (10, 1, NULL, 1733875200000, 102)")
            db.execSQL("INSERT INTO chat VALUES (11, 2, 'Family Group', 1733875100000, 103)")

            db.execSQL("INSERT INTO message VALUES (101, 'K1', 10, 1, 0, 1733875150000, 'جی بالکل', 0, NULL)")
            db.execSQL("INSERT INTO message VALUES (102, 'K2', 10, NULL, 1, 1733875200000, 'Invoice attached', 9, 'invoice.pdf')")
            db.execSQL("INSERT INTO message_media VALUES (102, 45120)")
            db.execSQL("INSERT INTO message VALUES (103, 'K3', 11, 1, 0, 1733875100000, '', 15, NULL)")
        }

        val reader = WhatsAppDbReader(context)
        val contacts = reader.readContactNamesMap(waDbFile)
        assertEquals("Zainab Khan", contacts["923001112233@s.whatsapp.net"])

        val chatsRes = reader.readChatsFromMsgstoreCopy(msgstoreFile, "com.whatsapp", contacts)
        assertTrue(chatsRes is DbReadResult.Success)
        val chats = (chatsRes as DbReadResult.Success).data
        assertEquals(2, chats.size)
        assertEquals("Zainab Khan", chats[0].displayName)
        assertEquals("Family Group", chats[1].displayName)
        assertTrue(chats[1].isGroup)

        val msgsRes = reader.readMessagesFromMsgstoreCopy(msgstoreFile, "com.whatsapp", "923001112233@s.whatsapp.net", contacts)
        assertTrue(msgsRes is DbReadResult.Success)
        val msgs = (msgsRes as DbReadResult.Success).data
        assertEquals(2, msgs.size)
        assertEquals("جی بالکل", msgs[0].text)
        assertEquals("DOCUMENT", msgs[1].messageType)
        assertEquals(45120L, msgs[1].mediaSizeBytes)

        tempDir.deleteRecursively()
    }

    @Test
    fun `legacy chat_list and messages schema is detected at runtime`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val tempDir = File(context.cacheDir, "test_legacy_wa_${System.nanoTime()}").apply { mkdirs() }
        val msgstoreFile = File(tempDir, "msgstore.db")

        SQLiteDatabase.openOrCreateDatabase(msgstoreFile, null).use { db ->
            db.execSQL("CREATE TABLE chat_list (_id INTEGER PRIMARY KEY, key_remote_jid TEXT, subject TEXT, sort_timestamp INTEGER)")
            db.execSQL("CREATE TABLE messages (_id INTEGER PRIMARY KEY, key_id TEXT, key_remote_jid TEXT, remote_resource TEXT, key_from_me INTEGER, timestamp INTEGER, data TEXT, media_wa_type INTEGER, media_caption TEXT, media_size INTEGER)")

            db.execSQL("INSERT INTO chat_list VALUES (1, '923009998877@s.whatsapp.net', NULL, 1733875000000)")
            db.execSQL("INSERT INTO messages VALUES (1, 'LEG_1', '923009998877@s.whatsapp.net', NULL, 0, 1733875000000, 'Legacy hello', 0, NULL, NULL)")
        }

        val reader = WhatsAppDbReader(context)
        val chatsRes = reader.readChatsFromMsgstoreCopy(msgstoreFile, "com.whatsapp.w4b", emptyMap())
        assertTrue(chatsRes is DbReadResult.Success)
        assertEquals(1, (chatsRes as DbReadResult.Success).data.size)

        val msgsRes = reader.readMessagesFromMsgstoreCopy(msgstoreFile, "com.whatsapp.w4b", "923009998877@s.whatsapp.net", emptyMap())
        assertTrue(msgsRes is DbReadResult.Success)
        assertEquals("Legacy hello", (msgsRes as DbReadResult.Success).data.first().text)

        tempDir.deleteRecursively()
    }

    @Test
    fun `modern reader filters hidden system chats duplicate lid and maps delivered read ticks`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val tempDir = File(context.cacheDir, "test_ticks_filter_${System.nanoTime()}").apply { mkdirs() }
        val waDbFile = File(tempDir, "wa.db")
        val msgstoreFile = File(tempDir, "msgstore.db")

        SQLiteDatabase.openOrCreateDatabase(waDbFile, null).use { db ->
            db.execSQL("CREATE TABLE wa_contacts (jid TEXT PRIMARY KEY, display_name TEXT, wa_name TEXT)")
            db.execSQL("INSERT INTO wa_contacts VALUES ('923001112233@s.whatsapp.net', 'Sara', 'Sara')")
            db.execSQL("INSERT INTO wa_contacts VALUES ('111222333444@lid', 'Sara', 'Sara')")
        }

        SQLiteDatabase.openOrCreateDatabase(msgstoreFile, null).use { db ->
            db.execSQL("CREATE TABLE jid (_id INTEGER PRIMARY KEY, raw_string TEXT, user TEXT, server TEXT)")
            db.execSQL("CREATE TABLE chat (_id INTEGER PRIMARY KEY, jid_row_id INTEGER, subject TEXT, sort_timestamp INTEGER, last_message_row_id INTEGER, hidden INTEGER)")
            db.execSQL("CREATE TABLE message (_id INTEGER PRIMARY KEY, key_id TEXT, chat_row_id INTEGER, sender_jid_row_id INTEGER, from_me INTEGER, timestamp INTEGER, text_data TEXT, message_type INTEGER, media_caption TEXT, status INTEGER)")

            db.execSQL("INSERT INTO jid VALUES (1, '923001112233@s.whatsapp.net', '923001112233', 's.whatsapp.net')")
            db.execSQL("INSERT INTO jid VALUES (2, '0@s.whatsapp.net', '0', 's.whatsapp.net')")
            db.execSQL("INSERT INTO jid VALUES (3, 'status@broadcast', 'status', 'broadcast')")
            db.execSQL("INSERT INTO jid VALUES (4, '923009999999@s.whatsapp.net', '923009999999', 's.whatsapp.net')")
            db.execSQL("INSERT INTO jid VALUES (5, '111222333444@lid', '111222333444', 'lid')")

            db.execSQL("INSERT INTO chat VALUES (10, 1, NULL, 1733875200000, 102, 0)")
            db.execSQL("INSERT INTO chat VALUES (11, 2, 'WhatsApp', 1733875300000, 103, 0)")
            db.execSQL("INSERT INTO chat VALUES (12, 3, NULL, 1733875350000, 104, 0)")
            db.execSQL("INSERT INTO chat VALUES (13, 4, 'Hidden Chat', 1733875400000, 105, 1)")
            db.execSQL("INSERT INTO chat VALUES (14, 5, NULL, 1733875100000, 106, 0)")

            db.execSQL("INSERT INTO message VALUES (101, 'K1', 10, NULL, 1, 1733875150000, 'Delivered msg', 0, NULL, 5)")
            db.execSQL("INSERT INTO message VALUES (102, 'K2', 10, NULL, 1, 1733875200000, 'Read msg', 0, NULL, 13)")
            db.execSQL("INSERT INTO message VALUES (103, 'K3', 11, 2, 0, 1733875300000, 'Official update', 0, NULL, 4)")
            db.execSQL("INSERT INTO message VALUES (104, 'K4', 12, 1, 0, 1733875350000, 'Status text', 0, NULL, 4)")
            db.execSQL("INSERT INTO message VALUES (105, 'K5', 13, 4, 0, 1733875400000, 'Hidden', 0, NULL, 4)")
            db.execSQL("INSERT INTO message VALUES (106, 'K6', 14, 5, 0, 1733875100000, 'Dup lid', 0, NULL, 4)")
        }

        val reader = WhatsAppDbReader(context)
        val contacts = reader.readContactNamesMap(waDbFile)
        val chatsRes = reader.readChatsFromMsgstoreCopy(msgstoreFile, "com.whatsapp", contacts)
        assertTrue(chatsRes is DbReadResult.Success)
        val chats = (chatsRes as DbReadResult.Success).data
        assertEquals(1, chats.size)
        assertEquals("923001112233@s.whatsapp.net", chats.first().chatJid)

        val msgsRes = reader.readMessagesFromMsgstoreCopy(msgstoreFile, "com.whatsapp", "923001112233@s.whatsapp.net", contacts)
        assertTrue(msgsRes is DbReadResult.Success)
        val msgs = (msgsRes as DbReadResult.Success).data
        assertEquals(2, msgs.size)
        assertEquals("DELIVERED", msgs[0].deliveryStatus)
        assertEquals("READ", msgs[1].deliveryStatus)

        tempDir.deleteRecursively()
    }

    @Test
    fun `wal mode msgstore with null raw_string device suffix and jid_map resolves all real chats`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val tempDir = File(context.cacheDir, "test_wal_wa_${System.nanoTime()}").apply { mkdirs() }
        val waDbFile = File(tempDir, "wa.db")
        val msgstoreFile = File(tempDir, "msgstore.db")

        SQLiteDatabase.openOrCreateDatabase(waDbFile, null).use { db ->
            db.execSQL("CREATE TABLE wa_contacts (jid TEXT PRIMARY KEY, display_name TEXT, wa_name TEXT)")
            db.execSQL("INSERT INTO wa_contacts VALUES ('923005556677@s.whatsapp.net', 'Bilal', 'Bilal')")
            db.execSQL("INSERT INTO wa_contacts VALUES ('923007778899@s.whatsapp.net', 'Umar', 'Umar')")
        }

        SQLiteDatabase.openOrCreateDatabase(msgstoreFile, null).use { db ->
            db.enableWriteAheadLogging()
            db.execSQL("CREATE TABLE jid (_id INTEGER PRIMARY KEY, raw_string TEXT, user TEXT, server TEXT)")
            db.execSQL("CREATE TABLE jid_map (lid_row_id INTEGER, jid_row_id INTEGER)")
            db.execSQL("CREATE TABLE chat (_id INTEGER PRIMARY KEY, jid_row_id INTEGER, subject TEXT, sort_timestamp INTEGER, last_message_timestamp INTEGER, last_message_row_id INTEGER)")
            db.execSQL("CREATE TABLE message (_id INTEGER PRIMARY KEY, key_id TEXT, chat_row_id INTEGER, sender_jid_row_id INTEGER, from_me INTEGER, timestamp INTEGER, text_data TEXT, message_type INTEGER, media_caption TEXT, status INTEGER)")

            // Device suffix + NULL raw_string
            db.execSQL("INSERT INTO jid VALUES (1, '923005556677:0@s.whatsapp.net', '923005556677', 's.whatsapp.net')")
            db.execSQL("INSERT INTO jid VALUES (2, NULL, '923007778899', 's.whatsapp.net')")
            // Standalone @lid mapped via jid_map where contact has no direct chat row
            db.execSQL("INSERT INTO jid VALUES (3, '222333444555@lid', '222333444555', 'lid')")
            db.execSQL("INSERT INTO jid VALUES (4, '923008889900@s.whatsapp.net', '923008889900', 's.whatsapp.net')")
            db.execSQL("INSERT INTO jid_map VALUES (3, 4)")

            db.execSQL("INSERT INTO chat VALUES (10, 1, NULL, 1733875200000, 1733875200000, 101)")
            db.execSQL("INSERT INTO chat VALUES (11, 2, NULL, 0, 1733875100000, 102)")
            db.execSQL("INSERT INTO chat VALUES (12, 3, NULL, 1733875000000, 1733875000000, 103)")

            db.execSQL("INSERT INTO message VALUES (101, 'W1', 10, 1, 0, 1733875200000, 'From device suffix', 0, NULL, 4)")
            db.execSQL("INSERT INTO message VALUES (102, 'W2', 11, 2, 0, 1733875100000, 'From null raw_string', 0, NULL, 4)")
            db.execSQL("INSERT INTO message VALUES (103, 'W3', 12, 3, 0, 1733875000000, 'From lid chat', 0, NULL, 4)")
        }

        val reader = WhatsAppDbReader(context)
        val contacts = reader.readContactNamesMap(waDbFile)
        val chatsRes = reader.readChatsFromMsgstoreCopy(msgstoreFile, "com.whatsapp", contacts)
        assertTrue(chatsRes is DbReadResult.Success)
        val chats = (chatsRes as DbReadResult.Success).data
        assertEquals(3, chats.size)
        assertEquals("Bilal", chats.first { it.chatJid.startsWith("923005556677") }.displayName)
        assertEquals("Umar", chats.first { it.chatJid == "923007778899@s.whatsapp.net" }.displayName)
        assertEquals("923008889900", chats.first { it.chatJid == "222333444555@lid" }.displayName)

        val msgsRes = reader.readMessagesFromMsgstoreCopy(msgstoreFile, "com.whatsapp", "923007778899@s.whatsapp.net", contacts)
        assertTrue(msgsRes is DbReadResult.Success)
        assertEquals("From null raw_string", (msgsRes as DbReadResult.Success).data.first().text)

        tempDir.deleteRecursively()
    }

    @Test
    fun `modern whatsapp 2_26 receipt_user and receipt_device tables drive delivered and blue read ticks`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val tempDir = File(context.cacheDir, "test_wa226_receipts_${System.nanoTime()}").apply { mkdirs() }
        val msgstoreFile = File(tempDir, "msgstore.db")

        SQLiteDatabase.openOrCreateDatabase(msgstoreFile, null).use { db ->
            db.execSQL("CREATE TABLE jid (_id INTEGER PRIMARY KEY, raw_string TEXT, user TEXT, server TEXT)")
            db.execSQL("CREATE TABLE jid_map (lid_row_id INTEGER, jid_row_id INTEGER)")
            db.execSQL("CREATE TABLE chat (_id INTEGER PRIMARY KEY, jid_row_id INTEGER, subject TEXT, sort_timestamp INTEGER, last_message_row_id INTEGER)")
            db.execSQL("CREATE TABLE message (_id INTEGER PRIMARY KEY, key_id TEXT, chat_row_id INTEGER, sender_jid_row_id INTEGER, from_me INTEGER, timestamp INTEGER, text_data TEXT, message_type INTEGER, media_caption TEXT, status INTEGER)")
            db.execSQL("CREATE TABLE receipt_user (_id INTEGER PRIMARY KEY, message_row_id INTEGER, receipt_timestamp INTEGER, read_timestamp INTEGER, played_timestamp INTEGER)")
            db.execSQL("CREATE TABLE receipt_device (_id INTEGER PRIMARY KEY, message_row_id INTEGER, receipt_device_timestamp INTEGER)")

            // Chat stored under :0 device suffix + linked @lid
            db.execSQL("INSERT INTO jid VALUES (1, '923001112233:0@s.whatsapp.net', '923001112233', 's.whatsapp.net')")
            db.execSQL("INSERT INTO jid VALUES (2, '555666777888@lid', '555666777888', 'lid')")
            db.execSQL("INSERT INTO jid_map VALUES (2, 1)")
            db.execSQL("INSERT INTO chat VALUES (10, 1, NULL, 1733875400000, 104)")

            // All four messages keep message.status = 4 (SENT), like WhatsApp 2.26
            db.execSQL("INSERT INTO message VALUES (101, 'M_SENT', 10, NULL, 1, 1733875100000, 'Single tick', 0, NULL, 4)")
            db.execSQL("INSERT INTO message VALUES (102, 'M_DEV_DELIV', 10, NULL, 1, 1733875200000, 'Double grey via receipt_device', 0, NULL, 4)")
            db.execSQL("INSERT INTO message VALUES (103, 'M_USR_DELIV', 10, NULL, 1, 1733875300000, 'Double grey via receipt_user', 0, NULL, 4)")
            db.execSQL("INSERT INTO message VALUES (104, 'M_USR_READ', 10, NULL, 1, 1733875400000, 'Double blue via receipt_user', 0, NULL, 4)")

            db.execSQL("INSERT INTO receipt_device VALUES (1, 102, 1733875205000)")
            db.execSQL("INSERT INTO receipt_user VALUES (1, 103, 1733875305000, 0, 0)")
            db.execSQL("INSERT INTO receipt_user VALUES (2, 104, 1733875405000, 1733875410000, 0)")
        }

        val reader = WhatsAppDbReader(context)
        // Query using canonical JID without :0 suffix
        val msgsRes = reader.readMessagesFromMsgstoreCopy(
            msgstoreFile,
            "com.whatsapp",
            "923001112233@s.whatsapp.net",
            emptyMap()
        )
        assertTrue(msgsRes is DbReadResult.Success)
        val msgs = (msgsRes as DbReadResult.Success).data
        assertEquals(4, msgs.size)
        assertEquals("SENT", msgs[0].deliveryStatus)
        assertEquals("DELIVERED", msgs[1].deliveryStatus)
        assertEquals("DELIVERED", msgs[2].deliveryStatus)
        assertEquals("READ", msgs[3].deliveryStatus)

        tempDir.deleteRecursively()
    }

    @Test
    fun `readContactsFromWaDbCopy loads WhatsApp contacts cleanly and filters non-user rows`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val tempDir = File(context.cacheDir, "test_wadb_contacts_${System.nanoTime()}").apply { mkdirs() }
        val waDbFile = File(tempDir, "wa.db")

        SQLiteDatabase.openOrCreateDatabase(waDbFile, null).use { db ->
            db.execSQL("CREATE TABLE wa_contacts (jid TEXT PRIMARY KEY, display_name TEXT, wa_name TEXT, number TEXT, is_whatsapp_user INTEGER)")
            db.execSQL("INSERT INTO wa_contacts VALUES ('923001112233@s.whatsapp.net', 'Ahmed Ali', 'Ahmed', '+92 300 1112233', 1)")
            db.execSQL("INSERT INTO wa_contacts VALUES ('923004445566@s.whatsapp.net', NULL, 'Bilal Shop', '03004445566', 1)")
            db.execSQL("INSERT INTO wa_contacts VALUES ('923009998877@s.whatsapp.net', 'Offline User', NULL, '03009998877', 0)")
            db.execSQL("INSERT INTO wa_contacts VALUES ('0@s.whatsapp.net', 'WhatsApp', 'WhatsApp', NULL, 1)")
            db.execSQL("INSERT INTO wa_contacts VALUES ('120363000999@g.us', 'Group Row', NULL, NULL, 1)")
        }

        val reader = WhatsAppDbReader(context)
        val contacts = reader.readContactsFromWaDbCopy(waDbFile)
        assertEquals(2, contacts.size)
        assertEquals("Ahmed Ali", contacts[0].displayName)
        assertEquals("+923001112233", contacts[0].phoneNumber)
        assertEquals("Bilal Shop", contacts[1].displayName)
        assertEquals("+923004445566", contacts[1].phoneNumber)

        tempDir.deleteRecursively()
    }

    @Test
    fun `in-process bridge db reader returns chats contacts and blue-tick history JSON`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val waDbFile = context.getDatabasePath("wa.db")
        val msgstoreFile = context.getDatabasePath("msgstore.db")
        waDbFile.parentFile?.mkdirs()
        waDbFile.delete()
        msgstoreFile.delete()

        SQLiteDatabase.openOrCreateDatabase(waDbFile, null).use { db ->
            db.execSQL("CREATE TABLE wa_contacts (jid TEXT PRIMARY KEY, display_name TEXT, wa_name TEXT, number TEXT, is_whatsapp_user INTEGER)")
            db.execSQL("INSERT INTO wa_contacts VALUES ('923001234567@s.whatsapp.net', 'Tariq', 'Tariq', '+923001234567', 1)")
        }

        SQLiteDatabase.openOrCreateDatabase(msgstoreFile, null).use { db ->
            db.execSQL("CREATE TABLE jid (_id INTEGER PRIMARY KEY, raw_string TEXT, user TEXT, server TEXT)")
            db.execSQL("CREATE TABLE chat (_id INTEGER PRIMARY KEY, jid_row_id INTEGER, subject TEXT, sort_timestamp INTEGER, last_message_row_id INTEGER)")
            db.execSQL("CREATE TABLE message (_id INTEGER PRIMARY KEY, key_id TEXT, chat_row_id INTEGER, sender_jid_row_id INTEGER, from_me INTEGER, timestamp INTEGER, text_data TEXT, message_type INTEGER, media_caption TEXT, status INTEGER)")
            db.execSQL("CREATE TABLE receipt_user (_id INTEGER PRIMARY KEY, message_row_id INTEGER, receipt_timestamp INTEGER, read_timestamp INTEGER, played_timestamp INTEGER)")
            db.execSQL("INSERT INTO jid VALUES (1, '923001234567@s.whatsapp.net', '923001234567', 's.whatsapp.net')")
            db.execSQL("INSERT INTO chat VALUES (10, 1, NULL, 1733875500000, 101)")
            db.execSQL("INSERT INTO message VALUES (101, 'BR_1', 10, NULL, 1, 1733875500000, 'Silent bridge msg', 0, NULL, 4)")
            db.execSQL("INSERT INTO receipt_user VALUES (1, 101, 1733875505000, 1733875510000, 0)")
        }

        val chatsJson = com.multichat.deck.xposed.InProcessWhatsAppDbReader.readChatsJson(context, 50).getOrThrow()
        assertTrue(chatsJson.contains("Tariq"))
        assertTrue(chatsJson.contains("923001234567@s.whatsapp.net"))

        val contactsJson = com.multichat.deck.xposed.InProcessWhatsAppDbReader.readContactsJson(context, 50).getOrThrow()
        assertTrue(contactsJson.contains("Tariq"))
        assertTrue(contactsJson.contains("+923001234567"))

        val historyJson = com.multichat.deck.xposed.InProcessWhatsAppDbReader.readHistoryJson(
            context,
            "923001234567@s.whatsapp.net",
            20
        ).getOrThrow()
        assertTrue(historyJson.contains("Silent bridge msg"))
        assertTrue(historyJson.contains("\"status\":\"READ\""))

        waDbFile.delete()
        msgstoreFile.delete()
    }
}

package com.multichat.deck

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.multichat.deck.bridge.BridgeEvent
import com.multichat.deck.bridge.DeckEventIngestor
import com.multichat.deck.bridge.SendResponse
import com.multichat.deck.data.db.AppDatabase
import com.multichat.deck.data.db.DeckChatEntity
import com.multichat.deck.data.db.TaggedReplyEntity
import com.multichat.deck.data.prefs.SettingsRepository
import com.multichat.deck.domain.BatchValidationResult
import com.multichat.deck.domain.SendQueueManager
import com.multichat.deck.domain.SendTransport
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SendQueueManagerTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var settingsRepo: SettingsRepository

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        settingsRepo = SettingsRepository(context)
    }

    @After
    fun teardown() {
        db.close()
    }

    @Test
    fun `send all rejects empty tagged fields and sends nothing`() = runBlocking {
        var sendCalls = 0
        val transport = SendTransport { _, _, _, _, _, _, _ ->
            sendCalls++
            SendResponse(ok = true)
        }
        val queue = SendQueueManager(db, settingsRepo, transport)

        val chat = DeckChatEntity(
            chatKey = "com.whatsapp:923001112233@s.whatsapp.net",
            packageName = "com.whatsapp",
            chatJid = "923001112233@s.whatsapp.net",
            displayName = "Test"
        )
        db.deckChatDao().upsert(chat)

        val t1 = TaggedReplyEntity(
            tagKey = "${chat.chatKey}:M1",
            chatKey = chat.chatKey,
            quotedMessageId = "M1",
            quotedFromMe = false,
            quotedParticipantJid = chat.chatJid,
            quotedSenderName = "Test",
            quotedText = "First",
            draftText = "Reply 1"
        )
        val t2 = TaggedReplyEntity(
            tagKey = "${chat.chatKey}:M2",
            chatKey = chat.chatKey,
            quotedMessageId = "M2",
            quotedFromMe = false,
            quotedParticipantJid = chat.chatJid,
            quotedSenderName = "Test",
            quotedText = "Second",
            draftText = "   "
        )
        db.taggedReplyDao().upsert(t1)
        db.taggedReplyDao().upsert(t2)

        val result = queue.enqueueSendAllTags(chat, listOf(t1, t2))
        assertTrue(result is BatchValidationResult.EmptyFields)
        assertEquals(setOf(t2.tagKey), (result as BatchValidationResult.EmptyFields).emptyTagKeys)
        assertEquals(0, sendCalls)

        val savedTags = db.taggedReplyDao().getTagsForChat(chat.chatKey)
        assertEquals(2, savedTags.size)
        assertTrue(savedTags.first { it.tagKey == t2.tagKey }.errorText != null)
    }

    @Test
    fun `send all dispatches multiple quoted messages sequentially with delay`() = runBlocking {
        val sendTimes = mutableListOf<Long>()
        val sentQuotes = mutableListOf<String?>()

        val transport = SendTransport { _, _, _, _, quotedId, _, _ ->
            sendTimes.add(System.currentTimeMillis())
            sentQuotes.add(quotedId)
            SendResponse(ok = true, messageId = "wa_$quotedId")
        }
        val queue = SendQueueManager(db, settingsRepo, transport)

        val chat = DeckChatEntity(
            chatKey = "com.whatsapp:923001112233@s.whatsapp.net",
            packageName = "com.whatsapp",
            chatJid = "923001112233@s.whatsapp.net",
            displayName = "Test"
        )
        db.deckChatDao().upsert(chat)

        val t1 = TaggedReplyEntity(
            tagKey = "${chat.chatKey}:M1",
            chatKey = chat.chatKey,
            quotedMessageId = "M1",
            quotedFromMe = false,
            quotedParticipantJid = chat.chatJid,
            quotedSenderName = "Test",
            quotedText = "Q1",
            draftText = "A1"
        )
        val t2 = TaggedReplyEntity(
            tagKey = "${chat.chatKey}:M2",
            chatKey = chat.chatKey,
            quotedMessageId = "M2",
            quotedFromMe = false,
            quotedParticipantJid = chat.chatJid,
            quotedSenderName = "Test",
            quotedText = "Q2",
            draftText = "A2"
        )
        db.taggedReplyDao().upsert(t1)
        db.taggedReplyDao().upsert(t2)

        val res = queue.enqueueSendAllTags(chat, listOf(t1, t2))
        assertTrue(res is BatchValidationResult.Valid)

        // Wait for async per-chat queue to finish 2 sends (~750ms apart)
        delay(1600L)

        assertEquals(listOf("M1", "M2"), sentQuotes)
        assertTrue((sendTimes[1] - sendTimes[0]) >= 580L)
        assertEquals(0, db.taggedReplyDao().getTagsForChat(chat.chatKey).size)
    }

    @Test
    fun `duplicate incoming bridge events are idempotent by messageId`() = runBlocking {
        val ingestor = DeckEventIngestor(db, settingsRepo)
        val chat = DeckChatEntity(
            chatKey = "com.whatsapp:923001112233@s.whatsapp.net",
            packageName = "com.whatsapp",
            chatJid = "923001112233@s.whatsapp.net",
            displayName = "Test"
        )
        db.deckChatDao().upsert(chat)

        val event = BridgeEvent.IncomingMessage(
            pkg = "com.whatsapp",
            chatJid = "923001112233@s.whatsapp.net",
            isGroup = false,
            senderJid = "923001112233@s.whatsapp.net",
            senderName = "Test",
            messageId = "DUP_1",
            text = "Hello once",
            timestamp = 1733875200000L
        )

        ingestor.ingest(event, "XPOSED")
        ingestor.ingest(event, "NOTIFICATION")

        val messages = db.chatMessageDao().getMessagesForChat(chat.chatKey)
        assertEquals(1, messages.size)
        assertEquals(1, db.deckChatDao().getByKey(chat.chatKey)!!.unreadCount)
    }

    @Test
    fun `single tagged reply removes tag immediately even when transport fails`() = runBlocking {
        val transport = SendTransport { _, _, _, _, _, _, _ ->
            SendResponse(ok = false, error = "Socket timeout")
        }
        val queue = SendQueueManager(db, settingsRepo, transport)

        val chat = DeckChatEntity(
            chatKey = "com.whatsapp:923001112233@s.whatsapp.net",
            packageName = "com.whatsapp",
            chatJid = "923001112233@s.whatsapp.net",
            displayName = "Test"
        )
        db.deckChatDao().upsert(chat)

        val tag = TaggedReplyEntity(
            tagKey = "${chat.chatKey}:M9",
            chatKey = chat.chatKey,
            quotedMessageId = "M9",
            quotedFromMe = false,
            quotedParticipantJid = chat.chatJid,
            quotedSenderName = "Test",
            quotedText = "Question?",
            draftText = "Answer!"
        )
        db.taggedReplyDao().upsert(tag)

        queue.enqueueSingleTag(chat, tag)
        delay(500L)

        // Tag must be removed from Room immediately so it never gets stuck
        assertEquals(0, db.taggedReplyDao().getTagsForChat(chat.chatKey).size)
        // Bubble remains in chat_messages with FAILED status and quote metadata for Retry
        val messages = db.chatMessageDao().getMessagesForChat(chat.chatKey)
        assertEquals(1, messages.size)
        assertEquals("FAILED", messages.first().deliveryStatus)
        assertEquals("M9", messages.first().quotedMessageId)
    }

    @Test
    fun `outgoing bridge event reconciles local message and upgrades ticks without downgrading READ`() = runBlocking {
        val transport = SendTransport { _, _, _, _, _, _, _ ->
            SendResponse(ok = true, messageId = "local_ack")
        }
        val queue = SendQueueManager(db, settingsRepo, transport)
        val ingestor = DeckEventIngestor(db, settingsRepo)

        val chat = DeckChatEntity(
            chatKey = "com.whatsapp:923001112233@s.whatsapp.net",
            packageName = "com.whatsapp",
            chatJid = "923001112233@s.whatsapp.net",
            displayName = "Test"
        )
        db.deckChatDao().upsert(chat)

        queue.enqueuePlainReply(chat, "Hello ticks")
        delay(400L)

        val now = System.currentTimeMillis()
        ingestor.ingest(
            BridgeEvent.OutgoingMessage(
                pkg = "com.whatsapp",
                chatJid = chat.chatJid,
                isGroup = false,
                senderJid = "me",
                senderName = "You",
                messageId = "WA_REAL_123",
                text = "Hello ticks",
                timestamp = now,
                status = "SENT"
            ),
            source = "XPOSED"
        )

        var msgs = db.chatMessageDao().getMessagesForChat(chat.chatKey)
        assertEquals(1, msgs.size)
        assertEquals("WA_REAL_123", msgs.first().whatsappMessageId)
        assertEquals("SENT", msgs.first().deliveryStatus)

        ingestor.ingest(
            BridgeEvent.MessageStatusUpdate(
                pkg = "com.whatsapp",
                chatJid = chat.chatJid,
                messageId = "WA_REAL_123",
                status = "DELIVERED",
                timestamp = now + 100
            ),
            source = "XPOSED"
        )
        assertEquals("DELIVERED", db.chatMessageDao().getMessagesForChat(chat.chatKey).first().deliveryStatus)

        ingestor.ingest(
            BridgeEvent.MessageStatusUpdate(
                pkg = "com.whatsapp",
                chatJid = chat.chatJid,
                messageId = "WA_REAL_123",
                status = "READ",
                timestamp = now + 200
            ),
            source = "XPOSED"
        )
        assertEquals("READ", db.chatMessageDao().getMessagesForChat(chat.chatKey).first().deliveryStatus)

        // Late SENT event must not downgrade READ back to SENT
        ingestor.ingest(
            BridgeEvent.MessageStatusUpdate(
                pkg = "com.whatsapp",
                chatJid = chat.chatJid,
                messageId = "WA_REAL_123",
                status = "SENT",
                timestamp = now + 300
            ),
            source = "XPOSED"
        )
        msgs = db.chatMessageDao().getMessagesForChat(chat.chatKey)
        assertEquals(1, msgs.size)
        assertEquals("READ", msgs.first().deliveryStatus)
    }

    @Test
    fun `notification spam and synthetic duplicates are filtered and resolved to real chat`() = runBlocking {
        val ingestor = DeckEventIngestor(db, settingsRepo)
        val chat = DeckChatEntity(
            chatKey = "com.whatsapp:923001112233@s.whatsapp.net",
            packageName = "com.whatsapp",
            chatJid = "923001112233@s.whatsapp.net",
            displayName = "Ali Khan"
        )
        db.deckChatDao().upsert(chat)

        val now = 1733875200000L
        // 1. Real Xposed message arrives
        ingestor.ingest(
            BridgeEvent.IncomingMessage(
                pkg = "com.whatsapp",
                chatJid = chat.chatJid,
                isGroup = false,
                senderJid = chat.chatJid,
                senderName = "Ali Khan",
                messageId = "X_100",
                text = "Bhai kahan ho",
                timestamp = now
            ),
            source = "XPOSED"
        )

        // 2. Notification fallback for same message with synthetic JID resolves to real chat & is deduplicated
        ingestor.ingest(
            BridgeEvent.IncomingMessage(
                pkg = "com.whatsapp",
                chatJid = "alikhan@s.whatsapp.net",
                isGroup = false,
                senderJid = "alikhan@s.whatsapp.net",
                senderName = "Ali Khan",
                messageId = "notif_1_999",
                text = "Bhai kahan ho",
                timestamp = now + 1500L
            ),
            source = "NOTIFICATION"
        )

        // 3. Useless system summary notification & status@broadcast must not create seen_chats or messages
        ingestor.ingest(
            BridgeEvent.IncomingMessage(
                pkg = "com.whatsapp",
                chatJid = "whatsapp@s.whatsapp.net",
                isGroup = false,
                senderJid = "whatsapp@s.whatsapp.net",
                senderName = "WhatsApp",
                messageId = "notif_2_111",
                text = "Checking for new messages",
                timestamp = now + 2000L
            ),
            source = "NOTIFICATION"
        )
        ingestor.ingest(
            BridgeEvent.IncomingMessage(
                pkg = "com.whatsapp",
                chatJid = "status@broadcast",
                isGroup = false,
                senderJid = "923001112233@s.whatsapp.net",
                senderName = "Ali Khan",
                messageId = "STATUS_1",
                text = "Status update",
                timestamp = now + 3000L
            ),
            source = "XPOSED"
        )

        assertEquals(1, db.chatMessageDao().getMessagesForChat(chat.chatKey).size)
        val seenChats = db.seenChatDao().getByPackage("com.whatsapp")
        assertEquals(1, seenChats.size)
        assertEquals(chat.chatJid, seenChats.first().chatJid)
    }

    @Test
    fun `notification bridged contact without existing DB chat stays in seen_chats`() = runBlocking {
        val ingestor = DeckEventIngestor(db, settingsRepo)
        val now = 1733875200000L

        ingestor.ingest(
            BridgeEvent.IncomingMessage(
                pkg = "com.whatsapp",
                chatJid = "rahulsharma@s.whatsapp.net",
                isGroup = false,
                senderJid = "rahulsharma@s.whatsapp.net",
                senderName = "Rahul Sharma",
                messageId = "notif_55_1",
                text = "Bhai kab milenge?",
                timestamp = now
            ),
            source = "NOTIFICATION"
        )

        val seenChats = db.seenChatDao().getByPackage("com.whatsapp")
        assertEquals(1, seenChats.size)
        assertEquals("Rahul Sharma", seenChats.first().displayName)
        assertEquals("NOTIFICATION", seenChats.first().source)
    }

    @Test
    fun `notification reply bridge matches count suffix formatted phone and upgrades sent_without_quote to read`() = runBlocking {
        com.multichat.deck.service.NotificationReplyBridge.clearTargetsForTest()
        val remoteInput = android.app.RemoteInput.Builder("reply_key").build()
        val pendingIntent = android.app.PendingIntent.getBroadcast(
            context,
            0,
            android.content.Intent("com.multichat.deck.TEST_REPLY"),
            android.app.PendingIntent.FLAG_IMMUTABLE
        )
        val action = android.app.Notification.Action.Builder(0, "Reply", pendingIntent)
            .addRemoteInput(remoteInput)
            .build()

        // 1. Registered with WhatsApp's "(3 messages)" suffix
        com.multichat.deck.service.NotificationReplyBridge.registerTarget(
            pkg = "com.whatsapp",
            title = "\u200EAli Khan (3 messages)",
            action = action,
            remoteInput = remoteInput
        )
        // 2. Registered with formatted international phone number
        com.multichat.deck.service.NotificationReplyBridge.registerTarget(
            pkg = "com.whatsapp.w4b",
            title = "+92 300 555-6677",
            action = action,
            remoteInput = remoteInput
        )

        val matchedByName = com.multichat.deck.service.NotificationReplyBridge.findBestTarget(
            pkg = "com.whatsapp",
            chatJid = "923001112233@s.whatsapp.net",
            displayName = "Ali Khan"
        )
        assertTrue(matchedByName != null)

        val matchedByPhone = com.multichat.deck.service.NotificationReplyBridge.findBestTarget(
            pkg = "com.whatsapp.w4b",
            chatJid = "923005556677@s.whatsapp.net",
            displayName = "Unknown Customer"
        )
        assertTrue(matchedByPhone != null)

        // Verify SENT_WITHOUT_QUOTE upgrades cleanly to DELIVERED -> READ
        val transport = SendTransport { _, _, _, _, _, _, _ ->
            SendResponse(ok = true, sentWithoutQuote = true, messageId = "notif_reply_1")
        }
        val queue = SendQueueManager(db, settingsRepo, transport)
        val ingestor = DeckEventIngestor(db, settingsRepo)
        val chat = DeckChatEntity(
            chatKey = "com.whatsapp:923001112233@s.whatsapp.net",
            packageName = "com.whatsapp",
            chatJid = "923001112233@s.whatsapp.net",
            displayName = "Ali Khan"
        )
        db.deckChatDao().upsert(chat)

        queue.enqueuePlainReply(chat, "Fallback reply")
        delay(400L)
        assertEquals("SENT_WITHOUT_QUOTE", db.chatMessageDao().getMessagesForChat(chat.chatKey).first().deliveryStatus)

        ingestor.ingest(
            BridgeEvent.OutgoingMessage(
                pkg = "com.whatsapp",
                chatJid = chat.chatJid,
                isGroup = false,
                senderJid = "me",
                senderName = "You",
                messageId = "WA_FB_99",
                text = "Fallback reply",
                timestamp = System.currentTimeMillis(),
                status = "READ"
            ),
            source = "XPOSED"
        )
        assertEquals("READ", db.chatMessageDao().getMessagesForChat(chat.chatKey).first().deliveryStatus)
        com.multichat.deck.service.NotificationReplyBridge.clearTargetsForTest()
    }

    @Test
    fun `accessibility auto-sender extracts phone digits and shared contact parser parses vcard and links`() {
        assertEquals(
            "923001112233",
            com.multichat.deck.service.AccessibilityAutoSender.extractPhoneDigitsForSend(
                "923001112233:0@s.whatsapp.net",
                "Ali"
            )
        )
        assertEquals(
            null,
            com.multichat.deck.service.AccessibilityAutoSender.extractPhoneDigitsForSend(
                "120363000999@g.us",
                "Family Group"
            )
        )
        assertEquals(
            "923005556677",
            com.multichat.deck.service.AccessibilityAutoSender.extractPhoneDigitsForSend(
                "wa_name_unsaved@s.whatsapp.net",
                "0300-555-6677"
            )
        )

        val vcard = """
            BEGIN:VCARD
            VERSION:3.0
            FN:Usman Tariq
            TEL;TYPE=CELL:+92 321 765-4321
            END:VCARD
        """.trimIndent()
        val parsedVcard = com.multichat.deck.util.SharedContactParser.parseVCard(vcard)
        assertTrue(parsedVcard != null)
        assertEquals("Usman Tariq", parsedVcard!!.displayName)
        assertEquals("923217654321@s.whatsapp.net", parsedVcard.chatJid)

        val parsedLink = com.multichat.deck.util.SharedContactParser.parseSharedText(
            "Contact me at https://wa.me/923451234567",
            subject = "Support Desk"
        )
        assertTrue(parsedLink != null)
        assertEquals("Support Desk", parsedLink!!.displayName)
        assertEquals("923451234567@s.whatsapp.net", parsedLink.chatJid)
    }

    @Test
    fun `distinct incoming messages with identical text are preserved and failed retry updates chat state`() = runBlocking {
        val ingestor = DeckEventIngestor(db, settingsRepo)
        val now = 1733875200000L
        val chat = DeckChatEntity(
            chatKey = com.multichat.deck.data.model.buildChatKey("com.whatsapp", "923009998877@s.whatsapp.net"),
            packageName = "com.whatsapp",
            chatJid = "923009998877@s.whatsapp.net",
            displayName = "Ami Telenor"
        )
        db.deckChatDao().upsert(chat)

        // Two separate real WhatsApp messages with the exact same text "Acha" 2 seconds apart must BOTH appear
        ingestor.ingest(
            BridgeEvent.IncomingMessage(
                pkg = "com.whatsapp",
                chatJid = chat.chatJid,
                isGroup = false,
                senderJid = chat.chatJid,
                senderName = chat.displayName,
                messageId = "WA_REAL_1",
                text = "Acha",
                timestamp = now
            ),
            source = "XPOSED"
        )
        ingestor.ingest(
            BridgeEvent.IncomingMessage(
                pkg = "com.whatsapp",
                chatJid = chat.chatJid,
                isGroup = false,
                senderJid = chat.chatJid,
                senderName = chat.displayName,
                messageId = "WA_REAL_2",
                text = "Acha",
                timestamp = now + 2000L
            ),
            source = "XPOSED"
        )

        val msgs = db.chatMessageDao().getMessagesForChat(chat.chatKey)
        assertEquals(2, msgs.size)
        assertEquals(2, db.deckChatDao().getByKey(chat.chatKey)?.unreadCount)

        // Failed send then retry succeeds -> clears needsReply and unreadCount
        var shouldSucceed = false
        val transport = SendTransport { _, _, _, _, _, _, _ ->
            if (shouldSucceed) SendResponse(ok = true, messageId = "mcd_ok")
            else SendResponse(ok = false, error = "temp_err")
        }
        val queue = SendQueueManager(db, settingsRepo, transport)
        queue.enqueuePlainReply(chat, "ji")
        var failedMsg: com.multichat.deck.data.db.ChatMessageEntity? = null
        repeat(20) {
            failedMsg = db.chatMessageDao().getMessagesForChat(chat.chatKey)
                .firstOrNull { it.fromMe && it.deliveryStatus == "FAILED" }
            if (failedMsg != null) return@repeat
            kotlinx.coroutines.delay(50L)
        }
        assertTrue(failedMsg != null)

        shouldSucceed = true
        queue.retryFailedMessage(chat, failedMsg!!)
        val updatedChat = db.deckChatDao().getByKey(chat.chatKey)!!
        assertEquals(false, updatedChat.needsReply)
        assertEquals(0, updatedChat.unreadCount)
        assertEquals("ji", updatedChat.lastMessageText)

        queue.deleteFailedMessage(failedMsg!!.messageKey)
        assertEquals(2, db.chatMessageDao().getMessagesForChat(chat.chatKey).size)
    }
}

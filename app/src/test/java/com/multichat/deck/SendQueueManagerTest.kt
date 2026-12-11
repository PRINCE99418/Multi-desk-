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
}

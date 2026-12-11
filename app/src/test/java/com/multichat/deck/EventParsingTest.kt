package com.multichat.deck

import com.multichat.deck.bridge.BridgeEvent
import com.multichat.deck.bridge.SendCommand
import com.multichat.deck.bridge.SendResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class EventParsingTest {

    @Test
    fun `incoming message json round-trip preserves rtl text and quote`() {
        val original = BridgeEvent.IncomingMessage(
            pkg = "com.whatsapp",
            chatJid = "923001234567@s.whatsapp.net",
            isGroup = false,
            senderJid = "923001234567@s.whatsapp.net",
            senderName = "Ali",
            messageId = "MSG_001",
            text = "السلام علیکم کیا حال ہے؟",
            type = "TEXT",
            timestamp = 1733875200000L,
            quotedMessageId = "MSG_000",
            quotedSenderName = "You",
            quotedText = "Hello!"
        )

        val parsed = BridgeEvent.fromJson(original.toJson())
        assertTrue(parsed is BridgeEvent.IncomingMessage)
        val incoming = parsed as BridgeEvent.IncomingMessage
        assertEquals("com.whatsapp", incoming.pkg)
        assertEquals("923001234567@s.whatsapp.net", incoming.chatJid)
        assertEquals("MSG_001", incoming.messageId)
        assertEquals("السلام علیکم کیا حال ہے؟", incoming.text)
        assertEquals("MSG_000", incoming.quotedMessageId)
        assertEquals("You", incoming.quotedSenderName)
        assertFalse(incoming.isGroup)
    }

    @Test
    fun `flat payload with fromMe parses as outgoing message`() {
        val raw = """
            {
              "pkg": "com.whatsapp.w4b",
              "chatJid": "120363000123@g.us",
              "messageId": "OUT_99",
              "text": "Order confirmed",
              "fromMe": true,
              "timestamp": 1733875205000
            }
        """.trimIndent()

        val parsed = BridgeEvent.fromJson(raw)
        assertTrue(parsed is BridgeEvent.OutgoingMessage)
        val out = parsed as BridgeEvent.OutgoingMessage
        assertEquals("com.whatsapp.w4b", out.pkg)
        assertTrue(out.isGroup)
        assertEquals("Order confirmed", out.text)
    }

    @Test
    fun `hook status report preserves missing and found hooks`() {
        val report = BridgeEvent.HookStatusReport(
            pkg = "com.whatsapp",
            moduleActive = true,
            versionName = "2.24.24.78",
            versionCode = 24247800L,
            dexkitCacheVersion = "schema1_vc24247800",
            hooks = mapOf(
                "incoming_message" to "found",
                "send_quoted_text" to "missing:quote_param_fallback_plain"
            ),
            timestamp = 1733875300000L
        )
        val parsed = BridgeEvent.fromJson(report.toJson()) as? BridgeEvent.HookStatusReport
        assertNotNull(parsed)
        assertEquals("found", parsed!!.hooks["incoming_message"])
        assertEquals("missing:quote_param_fallback_plain", parsed.hooks["send_quoted_text"])
        assertEquals(24247800L, parsed.versionCode)
    }

    @Test
    fun `send command and response serialize and parse cleanly`() {
        val cmd = SendCommand(
            action = "send",
            token = "abc123",
            requestId = "req-1",
            chatJid = "923001112233@s.whatsapp.net",
            text = "Reply text",
            quotedMessageId = "Q_1",
            quotedFromMe = false,
            quotedParticipantJid = "923001112233@s.whatsapp.net"
        )
        val parsedCmd = SendCommand.fromJson(cmd.toJson())
        assertNotNull(parsedCmd)
        assertEquals("send", parsedCmd!!.action)
        assertEquals("Q_1", parsedCmd.quotedMessageId)

        val report = BridgeEvent.HookStatusReport(
            pkg = "com.whatsapp",
            moduleActive = true,
            versionName = "2.24.24.78",
            versionCode = 24247800L,
            dexkitCacheVersion = "schema1_vc24247800",
            hooks = mapOf("incoming_message" to "found"),
            timestamp = 1733875300000L
        )
        val resp = SendResponse(
            ok = true,
            sentWithoutQuote = true,
            messageId = "M_9",
            statusJson = report.toJson()
        )
        val parsedResp = SendResponse.fromJson(resp.toJson())
        assertTrue(parsedResp.ok)
        assertTrue(parsedResp.sentWithoutQuote)
        assertEquals("M_9", parsedResp.messageId)
        assertNotNull(parsedResp.statusJson)
        val parsedStatus = BridgeEvent.fromJson(parsedResp.statusJson!!) as? BridgeEvent.HookStatusReport
        assertNotNull(parsedStatus)
        assertEquals("com.whatsapp", parsedStatus!!.pkg)
        assertTrue(parsedStatus.moduleActive)
        assertEquals("found", parsedStatus.hooks["incoming_message"])
    }

    @Test
    fun `bridge status store preserves scope across sleep ping failures`() {
        val pkg = "com.whatsapp"
        val report = BridgeEvent.HookStatusReport(
            pkg = pkg,
            moduleActive = true,
            versionName = "2.24.24.78",
            versionCode = 24247800L,
            dexkitCacheVersion = "schema1_vc24247800",
            hooks = mapOf("incoming_message" to "found"),
            timestamp = 1733875300000L
        )
        com.multichat.deck.bridge.BridgeStatusStore.updateFromReport(report)
        com.multichat.deck.bridge.BridgeStatusStore.markPingFailure(
            pkg = pkg,
            error = "Sleeping",
            scopeDetected = null,
            processRunning = false
        )
        val afterSleep = com.multichat.deck.bridge.BridgeStatusStore.statuses.value[pkg]!!
        assertFalse(afterSleep.moduleActive)
        assertEquals(true, afterSleep.scopeDetected)
        assertEquals("found", afterSleep.hooks["incoming_message"])
    }

    @Test
    fun `binder bridge registry completes handshake and ping round-trip`() {
        val pkg = "com.whatsapp"
        val report = BridgeEvent.HookStatusReport(
            pkg = pkg,
            moduleActive = true,
            versionName = "2.26.47.82",
            versionCode = 264708214L,
            dexkitCacheVersion = "schema2_vc264708214",
            hooks = mapOf("incoming_message" to "found"),
            timestamp = 1796977615610L
        )
        val queue = com.multichat.deck.xposed.ModuleEventQueue { null }
        val server = com.multichat.deck.xposed.ModuleSocketServer(
            pkg = pkg,
            contextProvider = { null },
            classLoader = this.javaClass.classLoader!!,
            hookResultProvider = { com.multichat.deck.xposed.HookSearchResult() },
            statusReportProvider = { report },
            eventQueue = queue
        )
        com.multichat.deck.bridge.BridgeBinderRegistry.register(pkg, server.commandBinder)

        val hs = com.multichat.deck.bridge.BridgeBinderRegistry.transactCommand(
            pkg,
            SendCommand(action = "handshake", token = "secret_token_1234", requestId = "r1")
        )
        assertNotNull(hs)
        assertTrue(hs!!.ok)
        assertNotNull(hs.statusJson)

        val ping = com.multichat.deck.bridge.BridgeBinderRegistry.transactCommand(
            pkg,
            SendCommand(action = "ping", token = "secret_token_1234", requestId = "r2")
        )
        assertNotNull(ping)
        assertTrue(ping!!.ok)
        val parsed = BridgeEvent.fromJson(ping.statusJson!!) as? BridgeEvent.HookStatusReport
        assertNotNull(parsed)
        assertEquals("2.26.47.82", parsed!!.versionName)

        com.multichat.deck.bridge.BridgeBinderRegistry.clear(pkg)
    }
}

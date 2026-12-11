package com.multichat.deck.bridge

import android.net.LocalSocket
import android.net.LocalSocketAddress
import com.multichat.deck.data.model.WhatsAppPackages
import com.multichat.deck.data.prefs.SettingsRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.util.UUID

object BridgeSockets {
    const val SOCKET_WA = "multichat_deck_wa"
    const val SOCKET_W4B = "multichat_deck_w4b"

    fun socketNameFor(pkg: String): String = when (pkg) {
        WhatsAppPackages.WHATSAPP_BUSINESS -> SOCKET_W4B
        else -> SOCKET_WA
    }
}

class SocketBridgeClient(
    private val settingsRepository: SettingsRepository
) {
    private val handshakenPackages = java.util.Collections.synchronizedSet(mutableSetOf<String>())

    suspend fun pingPackage(pkg: String): SendResponse = withContext(Dispatchers.IO) {
        val token = settingsRepository.getOrCreateBridgeToken()
        ensureHandshake(pkg, token)

        val cmd = SendCommand(
            action = "ping",
            token = token,
            requestId = UUID.randomUUID().toString()
        )
        val response = sendRaw(pkg, cmd)
        if (!response.ok && response.error?.contains("auth", ignoreCase = true) == true) {
            handshakenPackages.remove(pkg)
            ensureHandshake(pkg, token)
            return@withContext sendRaw(pkg, cmd)
        }
        response
    }

    suspend fun pingAndSyncStatus(pkg: String): SendResponse {
        val res = pingPackage(pkg)
        if (res.ok) {
            val synced = syncStatusFromResponse(res)
            if (!synced) {
                BridgeStatusStore.markHeartbeat(pkg)
            }
        } else {
            BridgeStatusStore.markPingFailure(pkg, res.error ?: "Ping failed")
        }
        return res
    }

    suspend fun sendTextWithQuote(
        pkg: String,
        chatJid: String,
        text: String,
        quotedMessageId: String? = null,
        quotedFromMe: Boolean = false,
        quotedParticipantJid: String? = null
    ): SendResponse = withContext(Dispatchers.IO) {
        val token = settingsRepository.getOrCreateBridgeToken()
        ensureHandshake(pkg, token)

        val cmd = SendCommand(
            action = "send",
            token = token,
            requestId = UUID.randomUUID().toString(),
            chatJid = chatJid,
            text = text,
            quotedMessageId = quotedMessageId,
            quotedFromMe = quotedFromMe,
            quotedParticipantJid = quotedParticipantJid
        )
        val response = sendRaw(pkg, cmd)
        if (!response.ok && response.error?.contains("auth", ignoreCase = true) == true) {
            handshakenPackages.remove(pkg)
            ensureHandshake(pkg, token)
            return@withContext sendRaw(pkg, cmd)
        }
        response
    }

    suspend fun markChatRead(pkg: String, chatJid: String): SendResponse = withContext(Dispatchers.IO) {
        val token = settingsRepository.getOrCreateBridgeToken()
        ensureHandshake(pkg, token)
        val cmd = SendCommand(
            action = "mark_read",
            token = token,
            requestId = UUID.randomUUID().toString(),
            chatJid = chatJid
        )
        val response = sendRaw(pkg, cmd)
        if (!response.ok && response.error?.contains("auth", ignoreCase = true) == true) {
            handshakenPackages.remove(pkg)
            ensureHandshake(pkg, token)
            return@withContext sendRaw(pkg, cmd)
        }
        response
    }

    private fun ensureHandshake(pkg: String, token: String) {
        if (handshakenPackages.contains(pkg)) return
        val resp = sendRaw(
            pkg,
            command = SendCommand(
                action = "handshake",
                token = token,
                requestId = UUID.randomUUID().toString()
            )
        )
        if (resp.ok) {
            handshakenPackages.add(pkg)
            syncStatusFromResponse(resp)
        }
    }

    private fun syncStatusFromResponse(resp: SendResponse): Boolean {
        val json = resp.statusJson ?: return false
        val report = BridgeEvent.fromJson(json) as? BridgeEvent.HookStatusReport ?: return false
        BridgeStatusStore.updateFromReport(report)
        return true
    }

    private fun sendRaw(pkg: String, command: SendCommand): SendResponse {
        val socketName = BridgeSockets.socketNameFor(pkg)
        return runCatching {
            LocalSocket().use { socket ->
                socket.connect(LocalSocketAddress(socketName, LocalSocketAddress.Namespace.ABSTRACT))
                socket.soTimeout = 4000
                val writer = OutputStreamWriter(socket.outputStream, Charsets.UTF_8)
                writer.write(command.toJson())
                writer.write("\n")
                writer.flush()

                val reader = BufferedReader(InputStreamReader(socket.inputStream, Charsets.UTF_8))
                val line = reader.readLine()
                    ?: return SendResponse(ok = false, error = "Empty response from module socket")
                SendResponse.fromJson(line)
            }
        }.getOrElse { err ->
            handshakenPackages.remove(pkg)
            SendResponse(
                ok = false,
                error = "Socket unavailable (${socketName}): ${err.message ?: "not listening"}"
            )
        }
    }
}

package com.multichat.deck.bridge

import android.content.Context
import android.content.Intent
import android.net.LocalSocket
import android.net.LocalSocketAddress
import com.multichat.deck.data.db.ChatMessageEntity
import com.multichat.deck.data.db.SeenChatEntity
import com.multichat.deck.data.model.WhatsAppPackages
import com.multichat.deck.data.model.buildChatKey
import com.multichat.deck.data.model.buildMessageKey
import com.multichat.deck.data.prefs.SettingsRepository
import com.multichat.deck.data.repo.PhoneContactItem
import com.multichat.deck.root.RootShellHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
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
    private val context: Context,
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

    suspend fun fetchRecentChatsViaBridge(pkg: String, limit: Int = 120): List<SeenChatEntity>? =
        withContext(Dispatchers.IO) {
            val resp = executeAuthorizedCommand(
                pkg = pkg,
                action = "list_chats",
                limit = limit
            )
            if (!resp.ok || resp.dataJson.isNullOrBlank()) return@withContext null
            runCatching {
                val arr = JSONArray(resp.dataJson)
                val list = ArrayList<SeenChatEntity>(arr.length())
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val jid = o.optString("jid", "")
                    if (jid.isBlank()) continue
                    list.add(
                        SeenChatEntity(
                            chatKey = buildChatKey(pkg, jid),
                            packageName = pkg,
                            chatJid = jid,
                            displayName = o.optString("name", jid.substringBefore("@")),
                            isGroup = o.optBoolean("isGroup", jid.endsWith("@g.us")),
                            lastMessagePreview = o.optString("preview", ""),
                            lastTimestamp = o.optLong("ts", 0L),
                            source = "WHATSAPP_DB"
                        )
                    )
                }
                list
            }.getOrNull()
        }

    suspend fun fetchContactsViaBridge(pkg: String, limit: Int = 600): List<PhoneContactItem>? =
        withContext(Dispatchers.IO) {
            val resp = executeAuthorizedCommand(
                pkg = pkg,
                action = "list_contacts",
                limit = limit
            )
            if (!resp.ok || resp.dataJson.isNullOrBlank()) return@withContext null
            runCatching {
                val arr = JSONArray(resp.dataJson)
                val list = ArrayList<PhoneContactItem>(arr.length())
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val phone = o.optString("phone", "")
                    if (phone.isBlank()) continue
                    list.add(
                        PhoneContactItem(
                            id = o.optString("id", "bridge_$i"),
                            displayName = o.optString("name", phone).ifBlank { phone },
                            phoneNumber = phone
                        )
                    )
                }
                list
            }.getOrNull()
        }

    suspend fun fetchChatHistoryViaBridge(
        pkg: String,
        chatJid: String,
        limit: Int = 60
    ): List<ChatMessageEntity>? = withContext(Dispatchers.IO) {
        val resp = executeAuthorizedCommand(
            pkg = pkg,
            action = "get_history",
            chatJid = chatJid,
            limit = limit
        )
        if (!resp.ok || resp.dataJson.isNullOrBlank()) return@withContext null
        runCatching {
            val arr = JSONArray(resp.dataJson)
            val chatKey = buildChatKey(pkg, chatJid)
            val list = ArrayList<ChatMessageEntity>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val msgId = o.optString("id", "")
                if (msgId.isBlank()) continue
                val fromMe = o.optBoolean("fromMe", false)
                list.add(
                    ChatMessageEntity(
                        messageKey = buildMessageKey(pkg, chatJid, msgId),
                        chatKey = chatKey,
                        packageName = pkg,
                        chatJid = chatJid,
                        messageId = msgId,
                        senderJid = o.optString("senderJid", if (fromMe) "me" else chatJid),
                        senderName = o.optString("senderName", if (fromMe) "You" else chatJid.substringBefore("@")),
                        text = o.optString("text", ""),
                        messageType = o.optString("type", "TEXT"),
                        caption = o.optString("caption").takeIf { o.has("caption") && it.isNotEmpty() },
                        mediaSizeBytes = if (o.has("size")) o.optLong("size") else null,
                        timestamp = o.optLong("ts", 0L),
                        fromMe = fromMe,
                        deliveryStatus = o.optString("status", if (fromMe) "SENT" else "NONE"),
                        isDeleted = o.optBoolean("deleted", false),
                        whatsappMessageId = msgId
                    )
                )
            }
            list
        }.getOrNull()
    }

    private suspend fun executeAuthorizedCommand(
        pkg: String,
        action: String,
        chatJid: String = "",
        limit: Int = 0
    ): SendResponse {
        val token = settingsRepository.getOrCreateBridgeToken()
        ensureHandshake(pkg, token)
        val cmd = SendCommand(
            action = action,
            token = token,
            requestId = UUID.randomUUID().toString(),
            chatJid = chatJid,
            limit = limit
        )
        val response = sendRaw(pkg, cmd)
        if (!response.ok && response.error?.contains("auth", ignoreCase = true) == true) {
            handshakenPackages.remove(pkg)
            ensureHandshake(pkg, token)
            return sendRaw(pkg, cmd)
        }
        return response
    }

    suspend fun requestBinderRegistration(pkg: String, timeoutMs: Long = 1000L): Boolean = withContext(Dispatchers.IO) {
        if (BridgeBinderRegistry.getAlive(pkg) != null) return@withContext true

        // 1. Standard explicit-package broadcast (fast path, ~10ms)
        runCatching {
            val intent = Intent(BridgeBinderProtocol.ACTION_BINDER_REQUEST).setPackage(pkg)
            context.sendBroadcast(intent)
        }
        if (BridgeBinderRegistry.awaitBinder(pkg, timeoutMs.coerceAtMost(500L)) != null) {
            return@withContext true
        }

        // 2. Root am broadcast fallback (bypasses MIUI background broadcast throttling)
        if (RootShellHelper.sendBinderRequestBroadcastViaRoot(pkg)) {
            if (BridgeBinderRegistry.awaitBinder(pkg, timeoutMs) != null) {
                return@withContext true
            }
        }
        BridgeBinderRegistry.getAlive(pkg) != null
    }

    private suspend fun ensureHandshake(pkg: String, token: String) {
        if (handshakenPackages.contains(pkg) && BridgeBinderRegistry.getAlive(pkg) != null) return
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

    private suspend fun sendRaw(pkg: String, command: SendCommand): SendResponse {
        // Primary transport: SELinux-safe Android Binder IPC registered via BridgeContentProvider
        BridgeBinderRegistry.transactCommand(pkg, command)?.let { return it }

        if (requestBinderRegistration(pkg, timeoutMs = 900L)) {
            BridgeBinderRegistry.transactCommand(pkg, command)?.let { return it }
        }

        // Secondary fallback: legacy abstract LocalSocket (for older Android/permissive SELinux)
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
            val msg = err.message ?: "not listening"
            val userMsg = if (msg.contains("Permission denied", ignoreCase = true)) {
                "Binder bridge not registered yet (SELinux blocks direct socket). Force-stop and reopen ${WhatsAppPackages.label(pkg)} once after updating APK."
            } else {
                "Bridge unavailable (${socketName}): $msg"
            }
            SendResponse(ok = false, error = userMsg)
        }
    }
}

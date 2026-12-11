package com.multichat.deck.xposed

import android.content.Context
import android.net.LocalServerSocket
import android.os.Binder
import android.os.Handler
import android.os.Looper
import android.os.Parcel
import com.multichat.deck.bridge.BridgeBinderProtocol
import com.multichat.deck.bridge.BridgeSockets
import com.multichat.deck.bridge.SendCommand
import com.multichat.deck.bridge.SendResponse
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class ModuleSocketServer(
    private val pkg: String,
    private val contextProvider: () -> Context?,
    private val classLoader: ClassLoader,
    private val hookResultProvider: () -> HookSearchResult,
    private val statusReportProvider: () -> com.multichat.deck.bridge.BridgeEvent.HookStatusReport?,
    private val eventQueue: ModuleEventQueue
) {
    private val started = AtomicBoolean(false)
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var activeToken: String? = null

    val commandBinder: Binder = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code == BridgeBinderProtocol.TRANSACTION_EXECUTE) {
                data.enforceInterface(BridgeBinderProtocol.DESCRIPTOR)
                val line = data.readString()
                val response = executeCommandJson(line)
                reply?.writeNoException()
                reply?.writeString(response.toJson())
                return true
            }
            return super.onTransact(code, data, reply, flags)
        }
    }

    fun start() {
        if (!started.compareAndSet(false, true)) return
        val thread = Thread({
            val socketName = BridgeSockets.socketNameFor(pkg)
            var attempt = 0
            while (!Thread.currentThread().isInterrupted) {
                attempt++
                val err = runCatching {
                    LocalServerSocket(socketName).use { server ->
                        XposedBridge.log("MultiChatDeck socket listening on @$socketName")
                        attempt = 0
                        while (!Thread.currentThread().isInterrupted) {
                            val client = server.accept()
                            runCatching {
                                client.use { sock ->
                                    sock.soTimeout = 4000
                                    val reader = BufferedReader(InputStreamReader(sock.inputStream, Charsets.UTF_8))
                                    val writer = OutputStreamWriter(sock.outputStream, Charsets.UTF_8)
                                    val line = reader.readLine()
                                    val response = handleLine(line)
                                    writer.write(response.toJson())
                                    writer.write("\n")
                                    writer.flush()
                                }
                            }
                        }
                    }
                }.exceptionOrNull()
                if (err != null) {
                    if (attempt <= 3 || attempt % 15 == 0) {
                        XposedBridge.log("MultiChatDeck socket bind attempt $attempt failed ($socketName): ${err.message}")
                    }
                    val backoffMs = (attempt * 450L).coerceIn(450L, 2500L)
                    runCatching { Thread.sleep(backoffMs) }
                } else {
                    break
                }
            }
        }, "MultiChatDeck-Socket-$pkg")
        thread.isDaemon = true
        thread.start()
    }

    internal fun executeCommandJson(line: String?): SendResponse = handleLine(line)

    private fun handleLine(line: String?): SendResponse {
        if (line.isNullOrBlank()) {
            return SendResponse(ok = false, error = "Empty command")
        }
        val cmd = SendCommand.fromJson(line)
            ?: return SendResponse(ok = false, error = "Malformed command JSON")

        if (cmd.action == "handshake") {
            if (cmd.token.isBlank()) {
                return SendResponse(ok = false, error = "auth_missing_token")
            }
            // Verify token matches deck ContentProvider token when reachable
            eventQueue.refreshHandshakeSettings()
            val expected = eventQueue.cachedBridgeToken
            if (expected != null && expected != cmd.token) {
                return SendResponse(ok = false, error = "auth_invalid_token")
            }
            activeToken = cmd.token
            eventQueue.requeueLatestStatus()
            return SendResponse(
                ok = true,
                statusJson = statusReportProvider()?.toJson()
            )
        }

        if (!isTokenAuthorized(cmd.token, allowBootstrapOnNull = (cmd.action == "ping" || cmd.action == "status"))) {
            return SendResponse(ok = false, error = "auth_unauthorized")
        }

        return when (cmd.action) {
            "ping", "status" -> {
                eventQueue.requeueLatestStatus()
                SendResponse(
                    ok = true,
                    statusJson = statusReportProvider()?.toJson()
                )
            }
            "send" -> dispatchSend(cmd)
            "mark_read" -> dispatchMarkRead(cmd.chatJid)
            else -> SendResponse(ok = false, error = "Unknown action: ${cmd.action}")
        }
    }

    private fun isTokenAuthorized(token: String, allowBootstrapOnNull: Boolean = false): Boolean {
        if (token.isBlank()) return false
        val known = activeToken ?: eventQueue.cachedBridgeToken
        if (known == null) {
            eventQueue.refreshHandshakeSettings()
            val refreshed = eventQueue.cachedBridgeToken
            if (refreshed != null) {
                activeToken = refreshed
                return refreshed == token
            }
            if (allowBootstrapOnNull && token.length >= 8) {
                activeToken = token
                return true
            }
            return false
        }
        return known == token
    }

    private fun dispatchSend(cmd: SendCommand): SendResponse {
        val hooks = hookResultProvider()
        val quotedHook = hooks.sendQuotedText
        val plainHook = hooks.sendPlainText

        if (quotedHook == null && plainHook == null) {
            return SendResponse(
                ok = false,
                error = "hook_missing:send_quoted_text"
            )
        }

        val latch = CountDownLatch(1)
        var outcome = SendResponse(ok = false, error = "Send dispatch timeout")

        mainHandler.post {
            outcome = runCatching {
                val targetHook = if (!cmd.quotedMessageId.isNullOrBlank() && quotedHook != null) {
                    quotedHook
                } else {
                    plainHook ?: quotedHook!!
                }
                val usedQuote = targetHook == quotedHook && !cmd.quotedMessageId.isNullOrBlank()
                val cls = XposedHelpers.findClass(targetHook.className, classLoader)
                val jidObj = buildJidObject(cmd.chatJid)
                val quotedObj = if (usedQuote) buildQuotedFMessage(cmd) else null

                val method = cls.declaredMethods.firstOrNull {
                    it.name == targetHook.methodName && it.parameterTypes.size == targetHook.paramTypes.size
                }
                if (method == null) {
                    SendResponse(ok = false, error = "hook_missing:send_method_resolution")
                } else {
                    method.isAccessible = true
                    val args = buildSendArgs(method.parameterTypes, jidObj, cmd.text, quotedObj)
                    val instance = resolveSingletonOrNull(cls)
                    method.invoke(instance, *args)
                    val msgId = "mcd_${System.currentTimeMillis()}"
                    SendResponse(
                        ok = true,
                        sentWithoutQuote = !cmd.quotedMessageId.isNullOrBlank() && !usedQuote,
                        messageId = msgId
                    )
                }
            }.getOrElse { err ->
                SendResponse(ok = false, error = "send_invoke_failed: ${err.message}")
            }
            latch.countDown()
        }

        latch.await(3500, TimeUnit.MILLISECONDS)
        return outcome
    }

    private fun dispatchMarkRead(chatJid: String): SendResponse {
        val hook = hookResultProvider().markChatRead
            ?: return SendResponse(ok = false, error = "hook_missing:mark_read")

        val latch = CountDownLatch(1)
        var outcome = SendResponse(ok = false, error = "Mark-read timeout")
        mainHandler.post {
            outcome = runCatching {
                val cls = XposedHelpers.findClass(hook.className, classLoader)
                val jidObj = buildJidObject(chatJid)
                val method = cls.declaredMethods.firstOrNull { it.name == hook.methodName }
                if (method != null && jidObj != null) {
                    method.isAccessible = true
                    val instance = resolveSingletonOrNull(cls)
                    if (method.parameterTypes.size == 1) {
                        method.invoke(instance, jidObj)
                    } else if (method.parameterTypes.size == 2) {
                        method.invoke(instance, jidObj, true)
                    }
                    SendResponse(ok = true)
                } else {
                    SendResponse(ok = false, error = "hook_missing:mark_read_params")
                }
            }.getOrElse { err ->
                SendResponse(ok = false, error = "mark_read_failed: ${err.message}")
            }
            latch.countDown()
        }
        latch.await(2500, TimeUnit.MILLISECONDS)
        return outcome
    }

    private fun buildJidObject(rawJid: String): Any? {
        return runCatching {
            val jidClass = XposedHelpers.findClassIfExists("com.whatsapp.jid.Jid", classLoader)
                ?: return@runCatching rawJid
            val method = jidClass.methods.firstOrNull {
                java.lang.reflect.Modifier.isStatic(it.modifiers) &&
                    it.parameterTypes.size == 1 &&
                    it.parameterTypes[0] == String::class.java
            }
            method?.invoke(null, rawJid) ?: rawJid
        }.getOrDefault(rawJid)
    }

    private fun buildQuotedFMessage(cmd: SendCommand): Any? {
        // Attempt to construct/lookup minimal FMessage key wrapper when available in WhatsApp classLoader
        return runCatching {
            val ctx = contextProvider() ?: return@runCatching null
            val keyCls = XposedHelpers.findClassIfExists("X.1JB", classLoader) // fallback only if present; primary path uses reflection over loaded FMessage classes
            if (keyCls != null && cmd.quotedMessageId != null) {
                XposedHelpers.newInstance(keyCls, buildJidObject(cmd.chatJid), cmd.quotedMessageId, cmd.quotedFromMe)
            } else {
                null
            }
        }.getOrNull()
    }

    private fun buildSendArgs(
        paramTypes: Array<Class<*>>,
        jidObj: Any?,
        text: String,
        quotedObj: Any?
    ): Array<Any?> {
        return Array(paramTypes.size) { index ->
            val p = paramTypes[index]
            when {
                p == String::class.java -> text
                p.name.contains("Jid", ignoreCase = true) -> jidObj
                p == Boolean::class.javaPrimitiveType || p == Boolean::class.java -> false
                p == Int::class.javaPrimitiveType || p == Int::class.java -> 0
                p == Long::class.javaPrimitiveType || p == Long::class.java -> System.currentTimeMillis()
                quotedObj != null && p.isAssignableFrom(quotedObj.javaClass) -> quotedObj
                else -> null
            }
        }
    }

    private fun resolveSingletonOrNull(cls: Class<*>): Any? {
        return runCatching {
            cls.declaredFields.firstOrNull {
                java.lang.reflect.Modifier.isStatic(it.modifiers) && cls.isAssignableFrom(it.type)
            }?.apply { isAccessible = true }?.get(null)
        }.getOrNull()
    }
}

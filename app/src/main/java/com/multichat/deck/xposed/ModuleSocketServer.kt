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
import java.lang.ref.WeakReference
import java.lang.reflect.Modifier
import java.lang.reflect.ParameterizedType
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class ModuleSocketServer(
    private val pkg: String,
    private val contextProvider: () -> Context?,
    private val classLoader: ClassLoader,
    private val hookResultProvider: () -> HookSearchResult,
    private val statusReportProvider: () -> com.multichat.deck.bridge.BridgeEvent.HookStatusReport?,
    private val eventQueue: ModuleEventQueue,
    private val liveInstances: ConcurrentHashMap<String, WeakReference<Any>> = ConcurrentHashMap(),
    private val recentFMessages: MutableMap<String, WeakReference<Any>> = ConcurrentHashMap(),
    private val capturedSendTemplates: ConcurrentHashMap<String, Array<Any?>> = ConcurrentHashMap()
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
            "list_chats" -> handleListChats(cmd.limit)
            "list_contacts" -> handleListContacts(cmd.limit)
            "get_history" -> handleGetHistory(cmd.chatJid, cmd.limit)
            "send" -> dispatchSend(cmd)
            "mark_read" -> dispatchMarkRead(cmd.chatJid)
            else -> SendResponse(ok = false, error = "Unknown action: ${cmd.action}")
        }
    }

    private fun handleListChats(limit: Int): SendResponse {
        val ctx = contextProvider() ?: return SendResponse(ok = false, error = "WhatsApp context unavailable")
        val res = InProcessWhatsAppDbReader.readChatsJson(ctx, if (limit > 0) limit else 120)
        return res.fold(
            onSuccess = { json -> SendResponse(ok = true, dataJson = json) },
            onFailure = { err -> SendResponse(ok = false, error = "list_chats_failed: ${err.message}") }
        )
    }

    private fun handleListContacts(limit: Int): SendResponse {
        val ctx = contextProvider() ?: return SendResponse(ok = false, error = "WhatsApp context unavailable")
        val res = InProcessWhatsAppDbReader.readContactsJson(ctx, if (limit > 0) limit else 600)
        return res.fold(
            onSuccess = { json -> SendResponse(ok = true, dataJson = json) },
            onFailure = { err -> SendResponse(ok = false, error = "list_contacts_failed: ${err.message}") }
        )
    }

    private fun handleGetHistory(chatJid: String, limit: Int): SendResponse {
        val ctx = contextProvider() ?: return SendResponse(ok = false, error = "WhatsApp context unavailable")
        if (chatJid.isBlank()) return SendResponse(ok = false, error = "Empty chatJid")
        val res = InProcessWhatsAppDbReader.readHistoryJson(ctx, chatJid, if (limit > 0) limit else 60)
        return res.fold(
            onSuccess = { json -> SendResponse(ok = true, dataJson = json) },
            onFailure = { err -> SendResponse(ok = false, error = "get_history_failed: ${err.message}") }
        )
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
        val orderedCandidates = buildList {
            if (!cmd.quotedMessageId.isNullOrBlank()) {
                hooks.sendQuotedText?.let { add(it) }
                hooks.sendPlainText?.let { add(it) }
            } else {
                hooks.sendPlainText?.let { add(it) }
                hooks.sendQuotedText?.let { add(it) }
            }
            addAll(hooks.sendFallbackCandidates)
        }.distinctBy { it.serialize() }

        if (orderedCandidates.isEmpty()) {
            return SendResponse(
                ok = false,
                error = "hook_missing:send_quoted_text"
            )
        }

        val latch = CountDownLatch(1)
        var outcome = SendResponse(ok = false, error = "Send dispatch timeout")

        mainHandler.post {
            val jidObj = buildJidObject(cmd.chatJid)
            val quotedObj = if (!cmd.quotedMessageId.isNullOrBlank()) buildQuotedFMessage(cmd) else null
            var lastError = "send_failed"
            var succeeded: SendResponse? = null

            for (targetHook in orderedCandidates) {
                val attempt = runCatching {
                    val cls = XposedHelpers.findClass(targetHook.className, classLoader)
                    val method = cls.declaredMethods.firstOrNull {
                        it.name == targetHook.methodName && it.parameterTypes.size == targetHook.paramTypes.size
                    } ?: return@runCatching SendResponse(ok = false, error = "method_not_found:${targetHook.shortLabel()}")

                    method.isAccessible = true
                    val isStatic = Modifier.isStatic(method.modifiers)
                    val instance = if (isStatic) null else resolveInstanceOrNull(cls)
                    if (!isStatic && instance == null) {
                        return@runCatching SendResponse(
                            ok = false,
                            error = "instance_not_ready:${targetHook.shortLabel()} (send 1 message in WhatsApp once to initialize)"
                        )
                    }
                    val templateKey = "${targetHook.className}#${targetHook.methodName}#${method.parameterTypes.size}"
                    val template = capturedSendTemplates[templateKey]
                    val (args, quoteBound) = buildSendArgs(method.parameterTypes, jidObj, cmd.text, quotedObj, template)
                    method.invoke(instance, *args)
                    SendResponse(
                        ok = true,
                        sentWithoutQuote = !cmd.quotedMessageId.isNullOrBlank() && !quoteBound,
                        messageId = "mcd_${System.currentTimeMillis()}"
                    )
                }.getOrElse { err ->
                    val cause = err.cause?.message ?: err.message ?: "unknown"
                    SendResponse(ok = false, error = "invoke_${targetHook.shortLabel()}: $cause")
                }

                if (attempt.ok) {
                    succeeded = attempt
                    break
                } else {
                    lastError = attempt.error ?: lastError
                }
            }

            outcome = succeeded ?: SendResponse(ok = false, error = lastError)
            latch.countDown()
        }

        latch.await(4000, TimeUnit.MILLISECONDS)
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
                    val isStatic = Modifier.isStatic(method.modifiers)
                    val instance = if (isStatic) null else resolveInstanceOrNull(cls)
                    if (!isStatic && instance == null) {
                        SendResponse(ok = false, error = "mark_read_instance_not_ready")
                    } else {
                        when (method.parameterTypes.size) {
                            1 -> method.invoke(instance, jidObj)
                            2 -> method.invoke(instance, jidObj, true)
                            else -> return@runCatching SendResponse(ok = false, error = "hook_missing:mark_read_params")
                        }
                        SendResponse(ok = true)
                    }
                } else {
                    SendResponse(ok = false, error = "hook_missing:mark_read_params")
                }
            }.getOrElse { err ->
                SendResponse(ok = false, error = "mark_read_failed: ${err.cause?.message ?: err.message}")
            }
            latch.countDown()
        }
        latch.await(2500, TimeUnit.MILLISECONDS)
        return outcome
    }

    private fun buildJidObject(rawJid: String): Any? {
        val cleanJid = Regex(":[0-9]+@").replace(rawJid, "@")
        // WhatsApp 2.25–2.26 moved JID classes to com.whatsapp.infra.core.jid.*
        val candidateClasses = when {
            cleanJid.endsWith("@g.us") -> listOf(
                "com.whatsapp.infra.core.jid.GroupJid",
                "com.whatsapp.infra.core.jid.Jid",
                "com.whatsapp.jid.GroupJid",
                "com.whatsapp.jid.Jid"
            )
            cleanJid.endsWith("@lid") -> listOf(
                "com.whatsapp.infra.core.jid.LidUserJid",
                "com.whatsapp.infra.core.jid.UserJid",
                "com.whatsapp.infra.core.jid.Jid",
                "com.whatsapp.jid.LidUserJid",
                "com.whatsapp.jid.UserJid",
                "com.whatsapp.jid.Jid"
            )
            else -> listOf(
                "com.whatsapp.infra.core.jid.PhoneUserJid",
                "com.whatsapp.infra.core.jid.UserJid",
                "com.whatsapp.infra.core.jid.Jid",
                "com.whatsapp.jid.PhoneUserJid",
                "com.whatsapp.jid.UserJid",
                "com.whatsapp.jid.Jid"
            )
        }
        for (className in candidateClasses) {
            val parsed = runCatching {
                val cls = XposedHelpers.findClassIfExists(className, classLoader) ?: return@runCatching null
                // 1. Static Java/JvmStatic factory method taking (String) -> *Jid
                val staticFactory = (cls.methods + cls.declaredMethods).firstOrNull { m ->
                    Modifier.isStatic(m.modifiers) &&
                        m.parameterTypes.size == 1 &&
                        m.parameterTypes[0] == String::class.java &&
                        m.returnType != Void.TYPE &&
                        m.returnType != String::class.java &&
                        m.returnType.name.contains("Jid", ignoreCase = true)
                }
                if (staticFactory != null) {
                    staticFactory.isAccessible = true
                    staticFactory.invoke(null, cleanJid)?.let { return@runCatching it }
                }

                // 2. Kotlin Companion object factory method taking (String) -> *Jid (WhatsApp 2.26 Kotlin migration)
                val companionField = cls.declaredFields.firstOrNull {
                    Modifier.isStatic(it.modifiers) &&
                        (it.name.equals("Companion", ignoreCase = true) || it.type.name.endsWith("\$Companion"))
                }
                if (companionField != null) {
                    companionField.isAccessible = true
                    val companionObj = companionField.get(null)
                    if (companionObj != null) {
                        val compMethod = (companionObj.javaClass.methods + companionObj.javaClass.declaredMethods)
                            .firstOrNull { m ->
                                !Modifier.isStatic(m.modifiers) &&
                                    m.parameterTypes.size == 1 &&
                                    m.parameterTypes[0] == String::class.java &&
                                    m.returnType != Void.TYPE &&
                                    m.returnType != String::class.java &&
                                    m.returnType.name.contains("Jid", ignoreCase = true)
                            }
                        if (compMethod != null) {
                            compMethod.isAccessible = true
                            compMethod.invoke(companionObj, cleanJid)?.let { return@runCatching it }
                        }
                    }
                }
                null
            }.getOrNull()
            if (parsed != null) return parsed
        }
        return cleanJid
    }

    private fun buildQuotedFMessage(cmd: SendCommand): Any? {
        val quotedId = cmd.quotedMessageId ?: return null
        recentFMessages[quotedId]?.get()?.let { return it }
        return runCatching {
            val keyCls = XposedHelpers.findClassIfExists("X.1JB", classLoader)
            if (keyCls != null) {
                XposedHelpers.newInstance(keyCls, buildJidObject(cmd.chatJid), quotedId, cmd.quotedFromMe)
            } else {
                null
            }
        }.getOrNull()
    }

    private fun buildSendArgs(
        paramTypes: Array<Class<*>>,
        jidObj: Any?,
        text: String,
        quotedObj: Any?,
        template: Array<Any?>? = null
    ): Pair<Array<Any?>, Boolean> {
        var usedListForJid = false
        var usedStringForText = false
        var quoteBound = false

        val args = Array<Any?>(paramTypes.size) { index ->
            val p = paramTypes[index]
            val templateVal = if (template != null && index < template.size) template[index] else null
            when {
                p == String::class.java || p == CharSequence::class.java -> {
                    if (!usedStringForText) {
                        usedStringForText = true
                        text
                    } else {
                        null
                    }
                }
                p == java.util.List::class.java || p == java.util.Collection::class.java -> {
                    if (!usedListForJid) {
                        usedListForJid = true
                        if (jidObj != null) arrayListOf(jidObj) else arrayListOf<Any>()
                    } else {
                        arrayListOf<Any>()
                    }
                }
                p == java.util.Set::class.java -> {
                    if (!usedListForJid && jidObj != null) {
                        usedListForJid = true
                        linkedSetOf(jidObj)
                    } else {
                        emptySet<Any>()
                    }
                }
                p == java.util.Map::class.java -> emptyMap<Any, Any>()
                p.name.contains("Jid", ignoreCase = true) -> {
                    if (jidObj != null && p.isInstance(jidObj)) jidObj else null
                }
                quotedObj != null && !quoteBound && p.isInstance(quotedObj) -> {
                    quoteBound = true
                    quotedObj
                }
                p == Boolean::class.javaPrimitiveType || p == Boolean::class.java -> (templateVal as? Boolean) ?: false
                p == Int::class.javaPrimitiveType || p == Int::class.java -> (templateVal as? Int) ?: 0
                p == Long::class.javaPrimitiveType || p == Long::class.java -> (templateVal as? Long) ?: 0L
                p == Float::class.javaPrimitiveType || p == Float::class.java -> (templateVal as? Float) ?: 0f
                p == Double::class.javaPrimitiveType || p == Double::class.java -> (templateVal as? Double) ?: 0.0
                templateVal != null && p.isInstance(templateVal) -> templateVal
                else -> null
            }
        }
        return args to quoteBound
    }

    private fun resolveInstanceOrNull(cls: Class<*>): Any? {
        // 1. Live instance captured via constructor/method hook
        liveInstances[cls.name]?.get()?.let { return it }
        // 2. Static singleton field on the class itself
        resolveSingletonOrNull(cls)?.let {
            liveInstances[cls.name] = WeakReference(it)
            return it
        }
        // 3. Deep read-only scan of Application & Dagger/Hilt SingletonComponent graph (up to depth 4)
        val app = contextProvider() ?: return null
        return runCatching {
            val queue = ArrayDeque<Pair<Any, Int>>()
            val visited = HashSet<Int>()
            queue.add(app to 0)
            visited.add(System.identityHashCode(app))
            var inspected = 0

            while (queue.isNotEmpty() && inspected < 750) {
                val (current, depth) = queue.removeFirst()
                if (cls.isInstance(current)) {
                    liveInstances[cls.name] = WeakReference(current)
                    return@runCatching current
                }
                if (depth >= 4) continue
                var c: Class<*>? = current.javaClass
                while (c != null && c != Any::class.java && inspected < 750) {
                    for (field in c.declaredFields) {
                        if (Modifier.isStatic(field.modifiers)) continue
                        if (field.type.isPrimitive) continue
                        inspected++
                        val value = runCatching {
                            field.isAccessible = true
                            field.get(current)
                        }.getOrNull() ?: continue

                        if (cls.isInstance(value)) {
                            liveInstances[cls.name] = WeakReference(value)
                            return@runCatching value
                        }

                        // If field is a Dagger Provider<T> / Lazy<T> whose generic argument matches cls, call get() safely!
                        val gType = field.genericType
                        if (gType is ParameterizedType && gType.actualTypeArguments.any { it == cls }) {
                            val provided = runCatching {
                                val getMethod = value.javaClass.methods.firstOrNull {
                                    it.name == "get" && it.parameterTypes.isEmpty()
                                }
                                getMethod?.invoke(value)
                            }.getOrNull()
                            if (provided != null && cls.isInstance(provided)) {
                                liveInstances[cls.name] = WeakReference(provided)
                                return@runCatching provided
                            }
                        }

                        val id = System.identityHashCode(value)
                        if (depth < 3 && visited.add(id)) {
                            val name = value.javaClass.name
                            if (!name.startsWith("java.") && !name.startsWith("android.") && !name.startsWith("androidx.")) {
                                queue.add(value to (depth + 1))
                            }
                        }
                    }
                    c = c.superclass
                }
            }
            null
        }.getOrNull()
    }

    private fun resolveSingletonOrNull(cls: Class<*>): Any? {
        return runCatching {
            cls.declaredFields.firstOrNull {
                Modifier.isStatic(it.modifiers) && cls.isAssignableFrom(it.type)
            }?.apply { isAccessible = true }?.get(null)
        }.getOrNull()
    }
}

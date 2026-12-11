package com.multichat.deck.xposed

import android.content.Context
import de.robv.android.xposed.XposedBridge
import org.luckypray.dexkit.DexKitBridge
import org.luckypray.dexkit.query.FindClass
import org.luckypray.dexkit.query.FindMethod
import org.luckypray.dexkit.query.enums.StringMatchType
import org.luckypray.dexkit.query.matchers.ClassMatcher
import org.luckypray.dexkit.query.matchers.MethodMatcher
import org.luckypray.dexkit.result.MethodData
import java.io.File
import java.util.zip.ZipFile

data class DiscoveredMethod(
    val className: String,
    val methodName: String,
    val paramTypes: List<String>
) {
    fun serialize(): String = "$className|$methodName|${paramTypes.joinToString(",")}"

    companion object {
        fun deserialize(raw: String?): DiscoveredMethod? {
            if (raw.isNullOrBlank()) return null
            val parts = raw.split("|")
            if (parts.size < 2) return null
            val params = if (parts.size >= 3 && parts[2].isNotEmpty()) {
                parts[2].split(",")
            } else {
                emptyList()
            }
            return DiscoveredMethod(parts[0], parts[1], params)
        }
    }
}

data class HookSearchResult(
    val incomingMessage: DiscoveredMethod? = null,
    val outgoingStatus: DiscoveredMethod? = null,
    val sendQuotedText: DiscoveredMethod? = null,
    val sendPlainText: DiscoveredMethod? = null,
    val markChatRead: DiscoveredMethod? = null,
    val chatListMenu: DiscoveredMethod? = null,
    val hookStatuses: Map<String, String> = emptyMap(),
    val dexkitCacheVersion: String = "v1"
)

class DexKitHookFinder(
    private val context: Context,
    private val pkg: String,
    private val apkPath: String,
    private val versionCode: Long,
    private val moduleApkPath: String? = null
) {
    companion object {
        const val CACHE_SCHEMA_VERSION = 4
        private const val PREFS_NAME = "multichat_deck_dexkit_cache"

        const val HOOK_INCOMING = "incoming_message"
        const val HOOK_OUTGOING_STATUS = "outgoing_and_status"
        const val HOOK_SEND_QUOTED = "send_quoted_text"
        const val HOOK_CHAT_LIST = "chat_list_and_contacts"
        const val HOOK_CONTEXT_MENU = "whatsapp_context_menu"
    }

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val cacheTag = "schema${CACHE_SCHEMA_VERSION}_vc${versionCode}"

    fun findOrLoadHooks(): HookSearchResult {
        val cachedVersion = prefs.getString("cache_tag_$pkg", null)
        if (cachedVersion == cacheTag) {
            val loaded = loadFromPrefs()
            if (loaded != null) {
                return loaded
            }
        }

        val statuses = linkedMapOf<String, String>()
        if (!ensureDexKitNativeLoaded()) {
            statuses[HOOK_INCOMING] = "missing:dexkit_native_load_failed"
            statuses[HOOK_OUTGOING_STATUS] = "missing:dexkit_native_load_failed"
            statuses[HOOK_SEND_QUOTED] = "missing:dexkit_native_load_failed"
            statuses[HOOK_CHAT_LIST] = "missing:dexkit_native_load_failed"
            statuses[HOOK_CONTEXT_MENU] = "missing:dexkit_native_load_failed"
            return HookSearchResult(
                hookStatuses = statuses,
                dexkitCacheVersion = "$cacheTag (native-unavailable)"
            )
        }

        return runCatching {
            DexKitBridge.create(apkPath).use { bridge ->
                val incoming = findIncomingMessageMethod(bridge)
                statuses[HOOK_INCOMING] = if (incoming != null) "found" else "missing:no_incoming_signature"

                val outgoing = findOutgoingStatusMethod(bridge)
                statuses[HOOK_OUTGOING_STATUS] = if (outgoing != null) "found" else "missing:no_status_signature"

                val sendQuoted = findSendQuotedMethod(bridge)
                val sendPlain = findSendPlainMethod(bridge) ?: sendQuoted
                statuses[HOOK_SEND_QUOTED] = when {
                    sendQuoted != null -> "found"
                    sendPlain != null -> "found"
                    else -> "missing:no_send_signature"
                }

                val markRead = findMarkReadMethod(bridge)
                statuses[HOOK_CHAT_LIST] = if (markRead != null) "found" else "missing:no_mark_read_signature"

                val contextMenu = findChatListContextMenuMethod(bridge)
                statuses[HOOK_CONTEXT_MENU] = if (contextMenu != null) "found" else "missing:no_context_menu_signature"

                val result = HookSearchResult(
                    incomingMessage = incoming,
                    outgoingStatus = outgoing,
                    sendQuotedText = sendQuoted ?: sendPlain,
                    sendPlainText = sendPlain,
                    markChatRead = markRead,
                    chatListMenu = contextMenu,
                    hookStatuses = statuses,
                    dexkitCacheVersion = cacheTag
                )
                saveToPrefs(result)
                result
            }
        }.getOrElse { err ->
            XposedBridge.log("MultiChatDeck DexKit scan failed for $pkg: ${err.message}")
            statuses[HOOK_INCOMING] = "missing:dexkit_error"
            statuses[HOOK_OUTGOING_STATUS] = "missing:dexkit_error"
            statuses[HOOK_SEND_QUOTED] = "missing:dexkit_error"
            statuses[HOOK_CHAT_LIST] = "missing:dexkit_error"
            statuses[HOOK_CONTEXT_MENU] = "missing:dexkit_error"
            HookSearchResult(hookStatuses = statuses, dexkitCacheVersion = "$cacheTag (error)")
        }
    }

    private fun findIncomingMessageMethod(bridge: DexKitBridge): DiscoveredMethod? = runCatching {
        val methods = bridge.findMethod(
            FindMethod.create().matcher(
                MethodMatcher.create()
                    .usingStrings("msgstore/add", "incoming")
            )
        )
        methods.firstOrNull()?.toDiscovered()
            ?: bridge.findMethod(
                FindMethod.create().matcher(
                    MethodMatcher.create().usingStrings("MessageHandlerCallback")
                )
            ).firstOrNull()?.toDiscovered()
            ?: bridge.findMethod(
                FindMethod.create().matcher(
                    MethodMatcher.create()
                        .addUsingString("msgstore/add", StringMatchType.Contains, true)
                        .paramCount(1..5)
                )
            ).firstOrNull()?.toDiscovered()
    }.getOrNull()

    private fun findOutgoingStatusMethod(bridge: DexKitBridge): DiscoveredMethod? = runCatching {
        bridge.findMethod(
            FindMethod.create().matcher(
                MethodMatcher.create().usingStrings("msgstore/updateMessageStatus")
            )
        ).firstOrNull()?.toDiscovered()
            ?: bridge.findMethod(
                FindMethod.create().matcher(
                    MethodMatcher.create().usingStrings("msgstore/update")
                )
            ).firstOrNull { it.paramCount in 1..4 }?.toDiscovered()
            ?: bridge.findMethod(
                FindMethod.create().matcher(
                    MethodMatcher.create().usingStrings("ack", "receipt", "msg_status")
                )
            ).firstOrNull()?.toDiscovered()
            ?: bridge.findMethod(
                FindMethod.create().matcher(
                    MethodMatcher.create().usingStrings("receipt_device_timestamp")
                )
            ).firstOrNull()?.toDiscovered()
            ?: bridge.findMethod(
                FindMethod.create().matcher(
                    MethodMatcher.create()
                        .addUsingString("msgstore/update", StringMatchType.Contains, true)
                        .paramCount(1..5)
                )
            ).firstOrNull()?.toDiscovered()
            ?: bridge.findMethod(
                FindMethod.create().matcher(
                    MethodMatcher.create()
                        .addUsingString("receipt_device_timestamp", StringMatchType.Contains, true)
                        .paramCount(1..5)
                )
            ).firstOrNull()?.toDiscovered()
    }.getOrNull()

    private fun isPlausibleSendMethod(method: MethodData, requireQuoteSlot: Boolean): Boolean {
        if (method.methodName == "<init>" || method.methodName == "<clinit>") return false
        val clsName = method.className
        if (clsName.startsWith("android.") || clsName.startsWith("androidx.") || clsName.startsWith("java.") || clsName.startsWith("kotlin.")) {
            return false
        }
        val params = method.paramTypeNames
        val minParams = if (requireQuoteSlot) 4 else 2
        if (params.size !in minParams..18) return false
        if (method.returnTypeName == "java.lang.String" || method.returnTypeName == "boolean") return false
        val hasText = params.any { it == "java.lang.String" || it == "java.lang.CharSequence" }
        val hasRecipient = params.any {
            it == "java.util.List" ||
                it == "java.util.Collection" ||
                it == "java.util.Set" ||
                it.contains("Jid", ignoreCase = true)
        }
        if (!hasText || !hasRecipient) return false
        if (requireQuoteSlot) {
            val hasNonTrivialObj = params.any { p ->
                p != "java.lang.String" &&
                    p != "java.lang.CharSequence" &&
                    p != "java.util.List" &&
                    p != "java.util.Collection" &&
                    p != "java.util.Set" &&
                    !p.contains("Jid", ignoreCase = true) &&
                    p !in PRIMITIVE_AND_BOXED
            }
            if (!hasNonTrivialObj) return false
        }
        return true
    }

    private fun scoreSendCandidate(method: MethodData): Int {
        var score = 0
        val params = method.paramTypeNames
        if (params.any { it == "java.util.List" }) score += 20
        if (params.any { it.contains("Jid", ignoreCase = true) }) score += 15
        if (params.any { it == "java.lang.String" }) score += 10
        if (method.returnTypeName == "void") score += 10
        if (params.size in 5..12) score += 12
        val clsLower = method.className.lowercase()
        if (clsLower.contains("useractions") || clsLower.contains("sendmessage")) score += 30
        return score
    }

    private fun findSendViaDirectReplyCallGraph(
        bridge: DexKitBridge,
        requireQuoteSlot: Boolean
    ): DiscoveredMethod? = runCatching {
        // Android framework RemoteInput.getResultsFromIntent cannot be obfuscated:
        // WhatsApp's DirectReplyService calls it and immediately dispatches to UserActions.sendTextMessage(...)
        val replyHandlers = mutableListOf<MethodData>()
        runCatching {
            replyHandlers.addAll(
                bridge.findMethod(
                    FindMethod.create().matcher(
                        MethodMatcher.create().addInvoke(
                            MethodMatcher.create().name("getResultsFromIntent")
                        )
                    )
                )
            )
        }
        if (replyHandlers.isEmpty()) {
            for (tag in listOf("DIRECT_REPLY", "remote_reply", "DirectReplyService", "direct_reply")) {
                runCatching {
                    replyHandlers.addAll(
                        bridge.findMethod(
                            FindMethod.create().matcher(
                                MethodMatcher.create().addUsingString(tag, StringMatchType.Contains, true)
                            )
                        )
                    )
                }
            }
        }

        val candidates = mutableListOf<MethodData>()
        for (handler in replyHandlers.take(12)) {
            val firstHop = runCatching { handler.invokes }.getOrDefault(emptyList())
            for (inv in firstHop) {
                if (isPlausibleSendMethod(inv, requireQuoteSlot)) {
                    candidates.add(inv)
                } else if (!inv.className.startsWith("android.") && !inv.className.startsWith("java.") && inv.paramCount in 1..14) {
                    // Check one hop deeper (DirectReply -> helper -> UserActions.sendTextMessage)
                    val secondHop = runCatching { inv.invokes }.getOrDefault(emptyList())
                    for (deep in secondHop) {
                        if (isPlausibleSendMethod(deep, requireQuoteSlot)) {
                            candidates.add(deep)
                        }
                    }
                }
            }
        }
        candidates.maxByOrNull { scoreSendCandidate(it) }?.toDiscovered()
    }.getOrNull()

    private fun findSendQuotedMethod(bridge: DexKitBridge): DiscoveredMethod? = runCatching {
        // Strategy 1: Direct method-level substring signatures used by WhatsApp UserActions across 2.24–2.26+
        val directPatterns = listOf(
            "UserActions/sendTextMessage",
            "useractions/useractionsendmessage",
            "useractions/sendmessage",
            "UserActions/sendMessage",
            "sendTextMessage",
            "Conversation/sendTextMessage",
            "sendMessage/quoted",
            "send_text_message",
            "sendMessage/"
        )
        for (pattern in directPatterns) {
            val hit = bridge.findMethod(
                FindMethod.create().matcher(
                    MethodMatcher.create()
                        .addUsingString(pattern, StringMatchType.Contains, true)
                        .paramCount(4..18)
                )
            ).filter { isPlausibleSendMethod(it, requireQuoteSlot = true) }
                .maxByOrNull { scoreSendCandidate(it) }
            if (hit != null) return@runCatching hit.toDiscovered()
        }

        // Strategy 2: Unobfuscatable DirectReplyService -> RemoteInput.getResultsFromIntent call-graph trace
        findSendViaDirectReplyCallGraph(bridge, requireQuoteSlot = true)?.let { return@runCatching it }

        // Strategy 3: Class-level UserActions discovery (even when send method itself has no literal string)
        val classPatterns = listOf(
            "useractions/",
            "UserActions/",
            "sendTextMessage",
            "sendMessage/",
            "cannot send empty message",
            "send_text_message",
            "quoted_message"
        )
        for (pattern in classPatterns) {
            val sendClasses = bridge.findClass(
                FindClass.create().matcher(
                    ClassMatcher.create().addUsingString(pattern, StringMatchType.Contains, true)
                )
            )
            val candidates = mutableListOf<MethodData>()
            for (cls in sendClasses.take(20)) {
                val methods = cls.findMethod(
                    FindMethod.create().matcher(
                        MethodMatcher.create().paramCount(4..18)
                    )
                )
                candidates.addAll(methods.filter { isPlausibleSendMethod(it, requireQuoteSlot = true) })
            }
            val best = candidates.maxByOrNull { scoreSendCandidate(it) }
            if (best != null) return@runCatching best.toDiscovered()
        }

        // Strategy 4: DirectReply call-graph with relaxed param count (plain send)
        findSendViaDirectReplyCallGraph(bridge, requireQuoteSlot = false)
    }.getOrNull()

    private fun findSendPlainMethod(bridge: DexKitBridge): DiscoveredMethod? = runCatching {
        val directPatterns = listOf(
            "sendTextMessage",
            "useractions/useractionsendmessage",
            "useractions/send",
            "UserActions/sendMessage",
            "Conversation/sendTextMessage",
            "sendMessage/",
            "send_text_message"
        )
        for (pattern in directPatterns) {
            val hit = bridge.findMethod(
                FindMethod.create().matcher(
                    MethodMatcher.create()
                        .addUsingString(pattern, StringMatchType.Contains, true)
                        .paramCount(2..18)
                )
            ).filter { isPlausibleSendMethod(it, requireQuoteSlot = false) }
                .maxByOrNull { scoreSendCandidate(it) }
            if (hit != null) return@runCatching hit.toDiscovered()
        }
        findSendViaDirectReplyCallGraph(bridge, requireQuoteSlot = false)
    }.getOrNull()

    private fun findMarkReadMethod(bridge: DexKitBridge): DiscoveredMethod? = runCatching {
        bridge.findMethod(
            FindMethod.create().matcher(
                MethodMatcher.create().usingStrings("markChatAsRead")
            )
        ).firstOrNull()?.toDiscovered()
            ?: bridge.findMethod(
                FindMethod.create().matcher(
                    MethodMatcher.create()
                        .addUsingString("markChatAsRead", StringMatchType.Contains, true)
                        .paramCount(1..4)
                )
            ).firstOrNull()?.toDiscovered()
    }.getOrNull()

    private val PRIMITIVE_AND_BOXED = setOf(
        "boolean", "byte", "short", "int", "long", "float", "double", "char",
        "java.lang.Boolean", "java.lang.Integer", "java.lang.Long"
    )

    private fun findChatListContextMenuMethod(bridge: DexKitBridge): DiscoveredMethod? = runCatching {
        val classes = bridge.findClass(
            FindClass.create().matcher(
                ClassMatcher.create().usingStrings("ConversationsFragment")
            )
        )
        for (cls in classes) {
            val m = cls.findMethod(
                FindMethod.create().matcher(
                    MethodMatcher.create().name("onCreateContextMenu")
                )
            ).firstOrNull()
            if (m != null) return@runCatching m.toDiscovered()
        }
        null
    }.getOrNull()

    private fun MethodData.toDiscovered(): DiscoveredMethod = DiscoveredMethod(
        className = className,
        methodName = methodName,
        paramTypes = paramTypeNames
    )

    private fun saveToPrefs(res: HookSearchResult) {
        prefs.edit().apply {
            putString("cache_tag_$pkg", res.dexkitCacheVersion)
            putString("m_in_$pkg", res.incomingMessage?.serialize())
            putString("m_out_$pkg", res.outgoingStatus?.serialize())
            putString("m_sq_$pkg", res.sendQuotedText?.serialize())
            putString("m_sp_$pkg", res.sendPlainText?.serialize())
            putString("m_mr_$pkg", res.markChatRead?.serialize())
            putString("m_cm_$pkg", res.chatListMenu?.serialize())
            res.hookStatuses.forEach { (k, v) -> putString("st_${pkg}_$k", v) }
            apply()
        }
    }

    private fun loadFromPrefs(): HookSearchResult? {
        val statuses = linkedMapOf<String, String>()
        listOf(
            HOOK_INCOMING,
            HOOK_OUTGOING_STATUS,
            HOOK_SEND_QUOTED,
            HOOK_CHAT_LIST,
            HOOK_CONTEXT_MENU
        ).forEach { key ->
            val st = prefs.getString("st_${pkg}_$key", null) ?: return null
            statuses[key] = st
        }
        return HookSearchResult(
            incomingMessage = DiscoveredMethod.deserialize(prefs.getString("m_in_$pkg", null)),
            outgoingStatus = DiscoveredMethod.deserialize(prefs.getString("m_out_$pkg", null)),
            sendQuotedText = DiscoveredMethod.deserialize(prefs.getString("m_sq_$pkg", null)),
            sendPlainText = DiscoveredMethod.deserialize(prefs.getString("m_sp_$pkg", null)),
            markChatRead = DiscoveredMethod.deserialize(prefs.getString("m_mr_$pkg", null)),
            chatListMenu = DiscoveredMethod.deserialize(prefs.getString("m_cm_$pkg", null)),
            hookStatuses = statuses,
            dexkitCacheVersion = cacheTag
        )
    }

    private fun ensureDexKitNativeLoaded(): Boolean {
        val direct = runCatching {
            System.loadLibrary("dexkit")
            true
        }.getOrDefault(false)
        if (direct) return true

        // Fallback: extract libdexkit.so from our own module APK into WhatsApp's codeCacheDir
        return runCatching {
            val modApk = moduleApkPath
                ?.takeIf { it.isNotBlank() }
                ?.let { File(it) }
                ?.takeIf { it.exists() }
                ?: run {
                    val modulePkg = "com.multichat.deck"
                    val modInfo = context.packageManager.getApplicationInfo(modulePkg, 0)
                    File(modInfo.sourceDir)
                }
            if (!modApk.exists()) return@runCatching false

            val abi = android.os.Build.SUPPORTED_ABIS.firstOrNull() ?: "arm64-v8a"
            val entryName = "lib/$abi/libdexkit.so"
            val outFile = File(context.codeCacheDir, "multichat_libdexkit_${abi}.so")
            ZipFile(modApk).use { zip ->
                val entry = zip.getEntry(entryName) ?: zip.getEntry("lib/arm64-v8a/libdexkit.so")
                    ?: zip.getEntry("lib/armeabi-v7a/libdexkit.so") ?: return@runCatching false
                zip.getInputStream(entry).use { input ->
                    outFile.outputStream().use { output -> input.copyTo(output) }
                }
            }
            System.load(outFile.absolutePath)
            true
        }.getOrDefault(false)
    }
}

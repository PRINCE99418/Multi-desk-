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
    fun shortLabel(): String = "${className.substringAfterLast('.')}.$methodName(${paramTypes.size})"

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
    val sendFallbackCandidates: List<DiscoveredMethod> = emptyList(),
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
        const val CACHE_SCHEMA_VERSION = 6
        private const val PREFS_NAME = "multichat_deck_dexkit_cache"

        const val HOOK_INCOMING = "incoming_message"
        const val HOOK_OUTGOING_STATUS = "outgoing_and_status"
        const val HOOK_SEND_QUOTED = "send_quoted_text"
        const val HOOK_CHAT_LIST = "chat_list_and_contacts"
        const val HOOK_CONTEXT_MENU = "whatsapp_context_menu"

        private val BLOCKED_CLASS_TOKENS = listOf(
            "voip", "calling", "signaling", "webrtc", "ringtone", "calllog", "callactivity",
            "status", "newsletter", "channel", "payment", "upi", "catalog", "commerce", "product",
            "order", "cart", "poll", "location", "sticker", "avatar", "reaction", "backup",
            "restore", "migration", "gdrive", "analytics", "telemetry", "spam", "report", "abuse",
            "privacy", "settings", "registration", "auth", "companion", "syncd", "historysync",
            "genai", "metaai", "community", "invite", "linkpreview", "media", "photo", "video",
            "audio", "ptt", "voice", "document", "vcard", "gallery", "camera", "transcode",
            "upload", "download", "mms", "revoke", "delete", "schedule", "broadcast", "wamsys",
            "iq", "xmpp", "protocol", "network", "socket", "ping", "presence", "typing"
        )

        private val BLOCKED_STRING_TOKENS = listOf(
            "voip", "signaling", "call_id", "sdp", "preaccept", "newsletter", "status_psa"
        )

        private val PRIMITIVE_AND_BOXED = setOf(
            "boolean", "byte", "short", "int", "long", "float", "double", "char",
            "java.lang.Boolean", "java.lang.Integer", "java.lang.Long"
        )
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

                val sendCandidates = discoverAllSendCandidates(bridge, incoming)
                val sendQuoted = sendCandidates.firstOrNull { it.paramTypes.size >= 4 } ?: sendCandidates.firstOrNull()
                val sendPlain = sendCandidates.firstOrNull { it.paramTypes.size in 2..12 } ?: sendQuoted
                val fallbacks = sendCandidates
                    .filter { it != sendQuoted && it != sendPlain }
                    .take(6)

                statuses[HOOK_SEND_QUOTED] = when {
                    sendQuoted != null -> "found (${sendQuoted.shortLabel()})"
                    sendPlain != null -> "found (${sendPlain.shortLabel()})"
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
                    sendFallbackCandidates = fallbacks,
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

    private fun isBlockedClass(className: String): Boolean {
        if (className.startsWith("android.") ||
            className.startsWith("androidx.") ||
            className.startsWith("java.") ||
            className.startsWith("javax.") ||
            className.startsWith("kotlin.") ||
            className.startsWith("kotlinx.") ||
            className.startsWith("com.google.") ||
            className.startsWith("com.facebook.") ||
            className.startsWith("org.")
        ) {
            return true
        }
        val lower = className.lowercase()
        return BLOCKED_CLASS_TOKENS.any { token -> lower.contains(token) }
    }

    private fun isPlausibleSendMethod(method: MethodData, requireQuoteSlot: Boolean): Boolean {
        val mName = method.methodName
        // Reject constructors, static initializers, Java/Kotlin synthetic lambdas & accessors
        if (mName == "<init>" || mName == "<clinit>" || mName.contains("$")) return false
        val clsName = method.className
        if (isBlockedClass(clsName)) return false

        val params = method.paramTypeNames
        val minParams = if (requireQuoteSlot) 4 else 2
        if (params.size !in minParams..24) return false
        if (method.returnTypeName == "java.lang.String") return false

        // Reject methods with VoIP/signaling/newsletter string literals
        val usedStrings = runCatching { method.usingStrings }.getOrDefault(emptyList())
        if (usedStrings.any { s -> BLOCKED_STRING_TOKENS.any { tok -> s.contains(tok, ignoreCase = true) } }) {
            return false
        }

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

    private fun scoreSendCandidate(
        method: MethodData,
        fmsgTypes: Set<String>,
        bonus: Int = 0
    ): Int {
        var score = bonus
        val params = method.paramTypeNames
        if (params.any { it == "java.util.List" }) score += 26
        if (params.any { it.contains("Jid", ignoreCase = true) }) score += 16
        if (params.any { it == "java.lang.String" }) score += 12
        if (fmsgTypes.isNotEmpty() && params.any { it in fmsgTypes }) score += 45
        if (method.returnTypeName == "void") score += 14
        if (params.size in 5..16) score += 20
        val clsLower = method.className.lowercase()
        if (clsLower.contains("useractions") || clsLower.contains("sendmessage")) score += 40
        // Obfuscated core classes in X.* or com.whatsapp.* are the real UserActions singletons in 2.26
        if (method.className.startsWith("X.")) score += 10
        val usedStrings = runCatching { method.usingStrings }.getOrDefault(emptyList())
        if (usedStrings.any {
                it.contains("UserActions", ignoreCase = true) ||
                    it.contains("sendTextMessage", ignoreCase = true) ||
                    it.contains("cannot send empty message", ignoreCase = true)
            }
        ) {
            score += 45
        }
        return score
    }

    /**
     * Multi-strategy send discovery engineered for WhatsApp 2.24–2.26+ obfuscation:
     * 1) Manifest-anchored DirectReplyService / AndroidWear / Conversation + Runnable/Lambda 4-hop call-graph BFS
     *    (traversing THROUGH synthetic lambdas & Runnables while never picking a lambda itself!)
     * 2) Structural FMessage signature using incomingMessage's verified FMessage class & superclass chain
     * 3) Precise UserActions / Conversation send string anchors (strictly excluding VoIP/signaling/media)
     */
    private fun discoverAllSendCandidates(
        bridge: DexKitBridge,
        incomingMethod: DiscoveredMethod?
    ): List<DiscoveredMethod> {
        val fmsgTypes = resolveFMessageHierarchy(bridge, incomingMethod)
        val scored = LinkedHashMap<String, Pair<DiscoveredMethod, Int>>()

        fun record(m: MethodData, bonus: Int) {
            val disc = m.toDiscovered()
            val key = disc.serialize()
            val sc = scoreSendCandidate(m, fmsgTypes, bonus)
            val prev = scored[key]
            if (prev == null || sc > prev.second) {
                scored[key] = disc to sc
            }
        }

        // Strategy 1: Manifest-anchored DirectReplyService & AndroidWear + 4-hop BFS (following Runnables & lambdas)
        runCatching {
            val entryMethods = mutableListOf<MethodData>()
            for (namePattern in listOf("DirectReplyService", "DirectReply", "AndroidWear", "ReplyService")) {
                runCatching {
                    val classes = bridge.findClass(
                        FindClass.create().matcher(
                            ClassMatcher.create().className(namePattern, StringMatchType.Contains, true)
                        )
                    )
                    for (cls in classes.take(10)) {
                        if (!isBlockedClass(cls.name)) {
                            entryMethods.addAll(cls.methods)
                        }
                    }
                }
            }
            runCatching {
                entryMethods.addAll(
                    bridge.findMethod(
                        FindMethod.create().matcher(
                            MethodMatcher.create().addInvoke(
                                MethodMatcher.create().name("getResultsFromIntent")
                            )
                        )
                    )
                )
            }
            for (tag in listOf("DIRECT_REPLY", "remote_reply", "DirectReplyService", "direct_reply", "direct_reply_input")) {
                runCatching {
                    entryMethods.addAll(
                        bridge.findMethod(
                            FindMethod.create().matcher(
                                MethodMatcher.create().addUsingString(tag, StringMatchType.Contains, true)
                            )
                        )
                    )
                }
            }

            val queue = ArrayDeque<Pair<MethodData, Int>>()
            val visited = HashSet<String>()
            entryMethods.take(60).forEach { m ->
                val id = "${m.className}#${m.methodName}#${m.paramCount}"
                if (visited.add(id)) queue.add(m to 0)
            }

            var expanded = 0
            while (queue.isNotEmpty() && expanded < 550) {
                val (cur, depth) = queue.removeFirst()
                expanded++
                val invokes = runCatching { cur.invokes }.getOrDefault(emptyList())
                for (inv in invokes) {
                    val invCls = inv.className
                    if (isBlockedClass(invCls)) continue

                    if (isPlausibleSendMethod(inv, requireQuoteSlot = true)) {
                        record(inv, bonus = 100 - depth * 12)
                    } else if (isPlausibleSendMethod(inv, requireQuoteSlot = false)) {
                        record(inv, bonus = 60 - depth * 10)
                    }

                    if (depth >= 4) continue

                    // Follow Runnable / Callable / Lambda constructors -> run() / call() / invoke()!
                    if (inv.methodName == "<init>") {
                        runCatching {
                            val targetCls = bridge.getClassData(invCls)
                            targetCls?.methods
                                ?.filter { it.methodName in setOf("run", "call", "invoke", "accept", "apply") }
                                ?.forEach { runMethod ->
                                    val rid = "${runMethod.className}#${runMethod.methodName}#${runMethod.paramCount}"
                                    if (visited.add(rid)) {
                                        queue.add(runMethod to (depth + 1))
                                    }
                                }
                        }
                    } else if (inv.paramCount in 0..22) {
                        // Traverse THROUGH lambda$/access$ bridges so we reach the real UserActions method they call!
                        val iid = "${inv.className}#${inv.methodName}#${inv.paramCount}"
                        if (visited.add(iid)) {
                            queue.add(inv to (depth + 1))
                        }
                    }
                }
            }
        }

        // Strategy 2: Structural FMessage signature using incomingMessage's verified FMessage class & superclasses
        if (fmsgTypes.isNotEmpty()) {
            runCatching {
                for (fmsgType in fmsgTypes) {
                    val listAndFmsg = runCatching {
                        bridge.findMethod(
                            FindMethod.create().matcher(
                                MethodMatcher.create()
                                    .paramCount(4..24)
                                    .addParamType("java.util.List")
                                    .addParamType("java.lang.String")
                                    .addParamType(fmsgType)
                            )
                        )
                    }.getOrDefault(emptyList())
                    for (m in listAndFmsg.take(35)) {
                        if (isPlausibleSendMethod(m, requireQuoteSlot = true)) {
                            record(m, bonus = 75)
                        }
                    }
                }
            }
        }

        // Strategy 3: Precise UserActions / Conversation text-send string anchors
        runCatching {
            val directPatterns = listOf(
                "UserActions/sendTextMessage",
                "useractions/useractionsendmessage",
                "useractions/sendmessage",
                "UserActions/sendMessage",
                "Conversation/sendTextMessage",
                "cannot send empty message",
                "sendTextMessage",
                "send_text_message"
            )
            for (pattern in directPatterns) {
                val hits = bridge.findMethod(
                    FindMethod.create().matcher(
                        MethodMatcher.create()
                            .addUsingString(pattern, StringMatchType.Contains, true)
                            .paramCount(2..24)
                    )
                )
                for (m in hits.take(25)) {
                    if (isPlausibleSendMethod(m, requireQuoteSlot = true)) {
                        record(m, bonus = 90)
                    } else if (isPlausibleSendMethod(m, requireQuoteSlot = false)) {
                        record(m, bonus = 55)
                    }
                }
            }

            val classPatterns = listOf(
                "useractions/",
                "UserActions/",
                "cannot send empty message",
                "sendTextMessage",
                "send_text_message"
            )
            for (pattern in classPatterns) {
                val sendClasses = bridge.findClass(
                    FindClass.create().matcher(
                        ClassMatcher.create().addUsingString(pattern, StringMatchType.Contains, true)
                    )
                )
                for (cls in sendClasses.take(20)) {
                    if (isBlockedClass(cls.name)) continue
                    val methods = cls.findMethod(
                        FindMethod.create().matcher(
                            MethodMatcher.create().paramCount(4..24)
                        )
                    )
                    for (m in methods) {
                        if (isPlausibleSendMethod(m, requireQuoteSlot = true)) {
                            record(m, bonus = 65)
                        }
                    }
                }
            }
        }

        return scored.values
            .sortedByDescending { it.second }
            .map { it.first }
            .distinctBy { it.serialize() }
            .take(8)
    }

    private fun resolveFMessageHierarchy(
        bridge: DexKitBridge,
        incomingMethod: DiscoveredMethod?
    ): Set<String> {
        val fmsgTypes = linkedSetOf<String>()
        if (incomingMethod == null) return fmsgTypes
        runCatching {
            val candidates = incomingMethod.paramTypes.filter { p ->
                !p.startsWith("java.") &&
                    !p.startsWith("android.") &&
                    !p.contains("Jid", ignoreCase = true) &&
                    p !in PRIMITIVE_AND_BOXED
            }
            for (candName in candidates) {
                var curName: String? = candName
                repeat(4) {
                    val name = curName ?: return@repeat
                    if (name == "java.lang.Object") {
                        curName = null
                        return@repeat
                    }
                    fmsgTypes.add(name)
                    val clsData = runCatching { bridge.getClassData(name) }.getOrNull()
                    curName = clsData?.superClass?.name?.takeIf { it.isNotBlank() && it != "java.lang.Object" }
                }
            }
        }
        return fmsgTypes
    }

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
            putString("m_sf_$pkg", res.sendFallbackCandidates.joinToString("\n") { it.serialize() })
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
        val fallbacks = prefs.getString("m_sf_$pkg", null)
            ?.lines()
            ?.mapNotNull { DiscoveredMethod.deserialize(it) }
            ?: emptyList()
        return HookSearchResult(
            incomingMessage = DiscoveredMethod.deserialize(prefs.getString("m_in_$pkg", null)),
            outgoingStatus = DiscoveredMethod.deserialize(prefs.getString("m_out_$pkg", null)),
            sendQuotedText = DiscoveredMethod.deserialize(prefs.getString("m_sq_$pkg", null)),
            sendPlainText = DiscoveredMethod.deserialize(prefs.getString("m_sp_$pkg", null)),
            sendFallbackCandidates = fallbacks,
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

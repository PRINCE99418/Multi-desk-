package com.multichat.deck.xposed

import android.app.Application
import android.app.Instrumentation
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.view.MenuItem
import com.multichat.deck.bridge.BridgeBinderProtocol
import com.multichat.deck.bridge.BridgeEvent
import com.multichat.deck.data.model.WhatsAppPackages
import com.multichat.deck.data.model.isValidWhatsAppChatJid
import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.IXposedHookZygoteInit
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
import java.lang.ref.WeakReference
import java.lang.reflect.Modifier
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

class XposedEntry : IXposedHookZygoteInit, IXposedHookLoadPackage {

    companion object {
        @Volatile
        private var moduleApkPath: String? = null
    }

    override fun initZygote(startupParam: IXposedHookZygoteInit.StartupParam?) {
        moduleApkPath = startupParam?.modulePath
    }

    override fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        val pkg = lpparam.packageName ?: return
        if (!WhatsAppPackages.isSupported(pkg)) return
        val processName = lpparam.processName ?: pkg
        if (processName != pkg) return

        runCatching {
            val appContextRef = AtomicReference<Context?>(null)
            val hookSearchResultRef = AtomicReference(HookSearchResult())
            val liveInstances = ConcurrentHashMap<String, WeakReference<Any>>()
            val capturedSendTemplates = ConcurrentHashMap<String, Array<Any?>>()
            val liveJidClasses = ConcurrentHashMap<String, Class<*>>()
            val recentFMessages: MutableMap<String, WeakReference<Any>> = Collections.synchronizedMap(
                object : LinkedHashMap<String, WeakReference<Any>>(64, 0.75f, true) {
                    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, WeakReference<Any>>?): Boolean {
                        return size > 120
                    }
                }
            )
            val latestStatusReportRef = AtomicReference(
                BridgeEvent.HookStatusReport(
                    pkg = pkg,
                    moduleActive = true,
                    versionName = "loading...",
                    versionCode = 0L,
                    dexkitCacheVersion = "initializing...",
                    hooks = mapOf("module_loaded" to "found")
                )
            )
            val initStarted = AtomicBoolean(false)

            val eventQueue = ModuleEventQueue { appContextRef.get() }
            val socketServer = ModuleSocketServer(
                pkg = pkg,
                contextProvider = { appContextRef.get() },
                classLoader = lpparam.classLoader,
                hookResultProvider = { hookSearchResultRef.get() },
                statusReportProvider = { latestStatusReportRef.get() },
                eventQueue = eventQueue,
                liveInstances = liveInstances,
                recentFMessages = recentFMessages,
                capturedSendTemplates = capturedSendTemplates,
                liveJidClasses = liveJidClasses
            )
            eventQueue.attachCommandBinder(socketServer.commandBinder)
            // Keep legacy socket server as secondary fallback for older SELinux policies
            socketServer.start()

            fun registerRebindReceiver(ctx: Context) {
                runCatching {
                    val filter = IntentFilter(BridgeBinderProtocol.ACTION_BINDER_REQUEST)
                    val receiver = object : BroadcastReceiver() {
                        override fun onReceive(context: Context?, intent: Intent?) {
                            eventQueue.registerBinderAsync(pkg, latestStatusReportRef.get())
                        }
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        ctx.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
                    } else {
                        @Suppress("UnspecifiedRegisterReceiverFlag")
                        ctx.registerReceiver(receiver, filter)
                    }
                }.onFailure { err ->
                    XposedBridge.log("MultiChatDeck rebind receiver registration failed ($pkg): ${err.message}")
                }
            }

            fun startHooksInit(app: Application) {
                if (app.packageName != pkg) return
                if (!initStarted.compareAndSet(false, true)) return
                val ctx = app.applicationContext ?: app
                appContextRef.set(ctx)
                registerRebindReceiver(ctx)

                Executors.newSingleThreadExecutor { r ->
                    Thread(r, "MultiChatDeck-Init-$pkg").apply { isDaemon = true }
                }.execute {
                    val pkgInfo = runCatching { ctx.packageManager.getPackageInfo(pkg, 0) }.getOrNull()
                    @Suppress("DEPRECATION")
                    val versionCode = if (pkgInfo != null) {
                        if (Build.VERSION.SDK_INT >= 28) {
                            pkgInfo.longVersionCode
                        } else {
                            pkgInfo.versionCode.toLong()
                        }
                    } else {
                        0L
                    }
                    val versionName = pkgInfo?.versionName ?: "unknown"

                    val scanningReport = BridgeEvent.HookStatusReport(
                        pkg = pkg,
                        moduleActive = true,
                        versionName = versionName,
                        versionCode = versionCode,
                        dexkitCacheVersion = "scanning...",
                        hooks = mapOf("module_loaded" to "found")
                    )
                    latestStatusReportRef.set(scanningReport)

                    runCatching {
                        if (!eventQueue.registerBinder(pkg, scanningReport)) {
                            eventQueue.refreshHandshakeSettings()
                            eventQueue.enqueueHookStatus(scanningReport)
                        }

                        val targetApkPath = lpparam.appInfo?.sourceDir
                            ?: ctx.applicationInfo.sourceDir
                        val finder = DexKitHookFinder(
                            context = ctx,
                            pkg = pkg,
                            apkPath = targetApkPath,
                            versionCode = versionCode,
                            moduleApkPath = moduleApkPath
                        )
                        val result = finder.findOrLoadHooks()
                        hookSearchResultRef.set(result)

                        installHooks(
                            pkg = pkg,
                            contextProvider = { appContextRef.get() },
                            classLoader = lpparam.classLoader,
                            result = result,
                            eventQueue = eventQueue,
                            liveInstances = liveInstances,
                            recentFMessages = recentFMessages,
                            capturedSendTemplates = capturedSendTemplates,
                            liveJidClasses = liveJidClasses
                        )

                        val finalReport = BridgeEvent.HookStatusReport(
                            pkg = pkg,
                            moduleActive = true,
                            versionName = versionName,
                            versionCode = versionCode,
                            dexkitCacheVersion = result.dexkitCacheVersion,
                            hooks = result.hookStatuses
                        )
                        latestStatusReportRef.set(finalReport)
                        if (!eventQueue.registerBinder(pkg, finalReport)) {
                            eventQueue.enqueueHookStatus(finalReport)
                        }
                    }.onFailure { err ->
                        XposedBridge.log("MultiChatDeck init failure in $pkg: ${err.message}")
                        val errReport = BridgeEvent.HookStatusReport(
                            pkg = pkg,
                            moduleActive = true,
                            versionName = versionName,
                            versionCode = versionCode,
                            dexkitCacheVersion = "init_error",
                            hooks = mapOf("init_error" to (err.message ?: "unknown"))
                        )
                        latestStatusReportRef.set(errReport)
                        if (!eventQueue.registerBinder(pkg, errReport)) {
                            eventQueue.enqueueHookStatus(errReport)
                        }
                    }
                }
            }

            XposedHelpers.findAndHookMethod(
                Application::class.java,
                "onCreate",
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val app = param.thisObject as? Application ?: return
                        startHooksInit(app)
                    }
                }
            )

            runCatching {
                XposedHelpers.findAndHookMethod(
                    Instrumentation::class.java,
                    "callApplicationOnCreate",
                    Application::class.java,
                    object : XC_MethodHook() {
                        override fun afterHookedMethod(param: MethodHookParam) {
                            val app = param.args?.firstOrNull() as? Application ?: return
                            startHooksInit(app)
                        }
                    }
                )
            }
        }.onFailure { err ->
            XposedBridge.log("MultiChatDeck handleLoadPackage failure ($pkg): ${err.message}")
        }
    }

    private fun installHooks(
        pkg: String,
        contextProvider: () -> Context?,
        classLoader: ClassLoader,
        result: HookSearchResult,
        eventQueue: ModuleEventQueue,
        liveInstances: ConcurrentHashMap<String, WeakReference<Any>>,
        recentFMessages: MutableMap<String, WeakReference<Any>>,
        capturedSendTemplates: ConcurrentHashMap<String, Array<Any?>>,
        liveJidClasses: ConcurrentHashMap<String, Class<*>>
    ) {
        // 0. Capture live DI instances & real argument templates for send & mark-read classes
        val allSendTargets = (listOfNotNull(result.sendQuotedText, result.sendPlainText) + result.sendFallbackCandidates)
            .distinctBy { it.className to it.methodName }
        val sendClassNames = allSendTargets.mapTo(HashSet()) { it.className }

        allSendTargets.forEach { target ->
            runCatching {
                val cls = XposedHelpers.findClass(target.className, classLoader)
                val ctorHook = object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val obj = param.thisObject ?: return
                        liveInstances[cls.name] = WeakReference(obj)
                    }
                }
                val methodHook = object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val obj = param.thisObject
                        if (obj != null) {
                            liveInstances[cls.name] = WeakReference(obj)
                        }
                        val args = param.args
                        if (args != null && args.isNotEmpty()) {
                            val key = "${target.className}#${target.methodName}#${args.size}"
                            capturedSendTemplates[key] = args.copyOf()
                        }
                    }
                }
                runCatching { XposedBridge.hookAllConstructors(cls, ctorHook) }
                runCatching { XposedBridge.hookAllMethods(cls, target.methodName, methodHook) }
            }.onFailure {
                XposedBridge.log("MultiChatDeck send capture hook skipped (${target.className}): ${it.message}")
            }
        }

        // Also harvest live send-class instances from DirectReplyService / Conversation when they instantiate
        if (sendClassNames.isNotEmpty()) {
            val hostClasses = listOf(
                "com.whatsapp.notification.DirectReplyService",
                "com.whatsapp.notification.AndroidWear",
                "com.whatsapp.Conversation"
            )
            for (hostName in hostClasses) {
                runCatching {
                    val hostCls = XposedHelpers.findClassIfExists(hostName, classLoader) ?: return@runCatching
                    val harvestHook = object : XC_MethodHook() {
                        override fun afterHookedMethod(param: MethodHookParam) {
                            val hostObj = param.thisObject ?: return
                            harvestMatchingFieldInstances(hostObj, sendClassNames, liveInstances)
                        }
                    }
                    runCatching { XposedBridge.hookAllMethods(hostCls, "onCreate", harvestHook) }
                }
            }
        }

        result.markChatRead?.let { target ->
            runCatching {
                val cls = XposedHelpers.findClass(target.className, classLoader)
                val captureHook = object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val obj = param.thisObject ?: return
                        liveInstances[cls.name] = WeakReference(obj)
                    }
                }
                runCatching { XposedBridge.hookAllConstructors(cls, captureHook) }
                runCatching { XposedBridge.hookAllMethods(cls, target.methodName, captureHook) }
            }.onFailure {
                XposedBridge.log("MultiChatDeck markRead capture hook skipped (${target.className}): ${it.message}")
            }
        }

        // 1. Incoming / inserted message hook
        result.incomingMessage?.let { target ->
            runCatching {
                val cls = XposedHelpers.findClass(target.className, classLoader)
                XposedBridge.hookAllMethods(
                    cls,
                    target.methodName,
                    object : XC_MethodHook() {
                        override fun afterHookedMethod(param: MethodHookParam) {
                            runCatching {
                                val fmsg = param.args?.firstOrNull { arg ->
                                    arg != null && !arg.javaClass.name.startsWith("java.")
                                } ?: return
                                val event = extractMessageEvent(
                                    pkg = pkg,
                                    fmsg = fmsg,
                                    context = contextProvider(),
                                    liveJidClasses = liveJidClasses
                                ) ?: return
                                when (event) {
                                    is BridgeEvent.IncomingMessage -> recentFMessages[event.messageId] = WeakReference(fmsg)
                                    is BridgeEvent.OutgoingMessage -> recentFMessages[event.messageId] = WeakReference(fmsg)
                                    else -> Unit
                                }
                                eventQueue.enqueueEvent(event)
                            }
                        }
                    }
                )
            }.onFailure {
                XposedBridge.log("MultiChatDeck hook_missing:incoming_message -> ${it.message}")
            }
        }

        // 2. Outgoing / status update hook (single tick 4, double grey tick 5, double blue tick 8/13/17)
        result.outgoingStatus?.let { target ->
            runCatching {
                val cls = XposedHelpers.findClass(target.className, classLoader)
                XposedBridge.hookAllMethods(
                    cls,
                    target.methodName,
                    object : XC_MethodHook() {
                        override fun afterHookedMethod(param: MethodHookParam) {
                            runCatching {
                                val fmsg = param.args?.firstOrNull { arg ->
                                    arg != null && !arg.javaClass.name.startsWith("java.")
                                } ?: return
                                val argStatus = param.args?.firstOrNull { arg ->
                                    arg is Int && arg in setOf(0, 4, 5, 8, 13, 17)
                                } as? Int
                                val event = extractMessageEvent(
                                    pkg = pkg,
                                    fmsg = fmsg,
                                    context = contextProvider(),
                                    liveJidClasses = liveJidClasses,
                                    overrideStatusInt = argStatus
                                ) ?: return
                                when (event) {
                                    is BridgeEvent.IncomingMessage -> recentFMessages[event.messageId] = WeakReference(fmsg)
                                    is BridgeEvent.OutgoingMessage -> recentFMessages[event.messageId] = WeakReference(fmsg)
                                    else -> Unit
                                }
                                eventQueue.enqueueEvent(event)
                                if (event is BridgeEvent.OutgoingMessage &&
                                    (event.status == "DELIVERED" || event.status == "READ")
                                ) {
                                    eventQueue.enqueueEvent(
                                        BridgeEvent.MessageStatusUpdate(
                                            pkg = pkg,
                                            chatJid = event.chatJid,
                                            messageId = event.messageId,
                                            status = event.status,
                                            timestamp = event.timestamp
                                        )
                                    )
                                }
                            }
                        }
                    }
                )
            }.onFailure {
                XposedBridge.log("MultiChatDeck hook_missing:outgoing_and_status -> ${it.message}")
            }
        }

        // 3. Optional WhatsApp chat-list long-press context menu hook (off by default)
        if (eventQueue.waMenuHookEnabled) {
            result.chatListMenu?.let { target ->
                runCatching {
                    val cls = XposedHelpers.findClass(target.className, classLoader)
                    XposedBridge.hookAllMethods(
                        cls,
                        target.methodName,
                        object : XC_MethodHook() {
                            override fun afterHookedMethod(param: MethodHookParam) {
                                runCatching {
                                    val menu = param.args?.firstOrNull { it is android.view.ContextMenu }
                                        as? android.view.ContextMenu ?: return
                                    val item = menu.add("Add to MultiChat Deck")
                                    item.setOnMenuItemClickListener { _: MenuItem ->
                                        runCatching {
                                            val chatJid = extractSelectedChatJid(param.thisObject) ?: return@runCatching true
                                            eventQueue.enqueueEvent(
                                                BridgeEvent.AddChatFromWhatsAppMenu(
                                                    pkg = pkg,
                                                    chatJid = chatJid,
                                                    displayName = chatJid.substringBefore("@"),
                                                    isGroup = chatJid.endsWith("@g.us")
                                                )
                                            )
                                        }
                                        true
                                    }
                                }
                            }
                        }
                    )
                }.onFailure {
                    XposedBridge.log("MultiChatDeck optional context menu hook skipped: ${it.message}")
                }
            }
        }
    }

    private fun harvestMatchingFieldInstances(
        hostObj: Any,
        targetClassNames: Set<String>,
        liveInstances: ConcurrentHashMap<String, WeakReference<Any>>
    ) {
        runCatching {
            var cls: Class<*>? = hostObj.javaClass
            while (cls != null && cls != Any::class.java) {
                for (f in cls.declaredFields) {
                    if (Modifier.isStatic(f.modifiers) || f.type.isPrimitive) continue
                    val value = runCatching {
                        f.isAccessible = true
                        f.get(hostObj)
                    }.getOrNull() ?: continue
                    val vName = value.javaClass.name
                    if (vName in targetClassNames) {
                        liveInstances[vName] = WeakReference(value)
                    }
                }
                cls = cls.superclass
            }
        }
    }

    private data class ParsedFMessageKey(
        val messageId: String,
        val fromMe: Boolean,
        val chatJid: String,
        val jidObj: Any
    )

    private fun findFMessageKey(fmsg: Any): ParsedFMessageKey? {
        var cls: Class<*>? = fmsg.javaClass
        while (cls != null && cls != Any::class.java) {
            for (field in cls.declaredFields) {
                if (Modifier.isStatic(field.modifiers) || field.type.isPrimitive) continue
                val fTypeName = field.type.name
                if (fTypeName.startsWith("java.") || fTypeName.startsWith("android.")) continue
                val candidate = runCatching {
                    field.isAccessible = true
                    field.get(fmsg)
                }.getOrNull() ?: continue

                val parsed = parseKeyObject(candidate)
                if (parsed != null) return parsed
            }
            cls = cls.superclass
        }
        return null
    }

    private fun parseKeyObject(candidate: Any): ParsedFMessageKey? {
        var msgId: String? = null
        var fromMe: Boolean? = null
        var jidObj: Any? = null
        var chatJid: String? = null

        var cls: Class<*>? = candidate.javaClass
        while (cls != null && cls != Any::class.java) {
            for (f in cls.declaredFields) {
                if (Modifier.isStatic(f.modifiers)) continue
                when {
                    f.type == String::class.java -> {
                        if (msgId == null) {
                            val s = runCatching { f.isAccessible = true; f.get(candidate) as? String }.getOrNull()
                            if (!s.isNullOrBlank() && !s.contains("@")) {
                                msgId = s
                            }
                        }
                    }
                    f.type == Boolean::class.javaPrimitiveType -> {
                        if (fromMe == null) {
                            fromMe = runCatching { f.isAccessible = true; f.getBoolean(candidate) }.getOrNull()
                        }
                    }
                    f.type.name.contains("Jid", ignoreCase = true) -> {
                        if (jidObj == null) {
                            val j = runCatching { f.isAccessible = true; f.get(candidate) }.getOrNull()
                            val jStr = j?.toString()
                            if (j != null && !jStr.isNullOrBlank() && isValidWhatsAppChatJid(jStr)) {
                                jidObj = j
                                chatJid = jStr
                            }
                        }
                    }
                }
            }
            cls = cls.superclass
        }

        if (msgId != null && fromMe != null && jidObj != null && chatJid != null) {
            return ParsedFMessageKey(
                messageId = msgId,
                fromMe = fromMe,
                chatJid = chatJid,
                jidObj = jidObj
            )
        }
        return null
    }

    private fun extractFMessageTimestamp(fmsg: Any): Long {
        var cls: Class<*>? = fmsg.javaClass
        while (cls != null && cls != Any::class.java) {
            for (field in cls.declaredFields) {
                if (Modifier.isStatic(field.modifiers)) continue
                if (field.type == Long::class.javaPrimitiveType) {
                    val v = runCatching { field.isAccessible = true; field.getLong(fmsg) }.getOrDefault(0L)
                    if (v in 1_500_000_000_000L..4_000_000_000_000L) {
                        return v
                    }
                }
            }
            cls = cls.superclass
        }
        return System.currentTimeMillis()
    }

    private fun extractFMessageText(fmsg: Any, messageId: String, context: Context?): String {
        // 1. Check String fields on fmsg and its superclasses (skipping messageId, JIDs, MIME types)
        var cls: Class<*>? = fmsg.javaClass
        while (cls != null && cls != Any::class.java) {
            for (field in cls.declaredFields) {
                if (Modifier.isStatic(field.modifiers) || field.type != String::class.java) continue
                val fName = field.name.lowercase()
                if (fName.contains("jid") || fName.contains("mime") || fName.contains("hash") || fName.contains("key")) {
                    continue
                }
                val s = runCatching { field.isAccessible = true; field.get(fmsg) as? String }.getOrNull()
                if (!s.isNullOrBlank() &&
                    s != messageId &&
                    !s.contains("@s.whatsapp.net") &&
                    !s.contains("@g.us") &&
                    !s.contains("@lid") &&
                    !s.startsWith("image/") &&
                    !s.startsWith("video/") &&
                    !s.startsWith("audio/") &&
                    !s.startsWith("application/")
                ) {
                    return s
                }
            }
            cls = cls.superclass
        }

        // 2. Fallback: read directly from WhatsApp's own msgstore.db by key_id
        if (context != null) {
            InProcessWhatsAppDbReader.readMessageTextByKeyId(context, messageId)?.let { return it }
        }
        return ""
    }

    private fun extractMessageEvent(
        pkg: String,
        fmsg: Any,
        context: Context?,
        liveJidClasses: ConcurrentHashMap<String, Class<*>>,
        overrideStatusInt: Int? = null
    ): BridgeEvent? {
        return runCatching {
            val key = findFMessageKey(fmsg) ?: return@runCatching null

            // Capture live runtime JID class so ModuleSocketServer can always build valid WhatsApp 2.26 JIDs!
            val jidCls = key.jidObj.javaClass
            val suffix = when {
                key.chatJid.endsWith("@g.us") -> "@g.us"
                key.chatJid.endsWith("@lid") -> "@lid"
                else -> "@s.whatsapp.net"
            }
            liveJidClasses[suffix] = jidCls
            jidCls.superclass?.takeIf { it.name.contains("Jid", ignoreCase = true) }?.let {
                liveJidClasses["base"] = it
            }

            val isGroup = key.chatJid.endsWith("@g.us")
            val timestamp = extractFMessageTimestamp(fmsg)
            val text = extractFMessageText(fmsg, key.messageId, context)

            if (key.fromMe) {
                val detectedInt = overrideStatusInt ?: detectFMessageStatusInt(fmsg)
                val mappedStatus = when (detectedInt) {
                    0 -> "SENDING"
                    5 -> "DELIVERED"
                    8, 13, 17 -> "READ"
                    else -> "SENT"
                }
                BridgeEvent.OutgoingMessage(
                    pkg = pkg,
                    chatJid = key.chatJid,
                    isGroup = isGroup,
                    senderJid = "me",
                    senderName = "You",
                    messageId = key.messageId,
                    text = text,
                    timestamp = timestamp,
                    status = mappedStatus
                )
            } else {
                BridgeEvent.IncomingMessage(
                    pkg = pkg,
                    chatJid = key.chatJid,
                    isGroup = isGroup,
                    senderJid = key.chatJid,
                    senderName = key.chatJid.substringBefore("@"),
                    messageId = key.messageId,
                    text = text,
                    timestamp = timestamp
                )
            }
        }.getOrNull()
    }

    private fun detectFMessageStatusInt(fmsg: Any): Int? {
        return runCatching {
            val statusCodes = setOf(4, 5, 8, 13, 17)
            var cls: Class<*>? = fmsg.javaClass
            while (cls != null && cls != Any::class.java) {
                for (field in cls.declaredFields) {
                    if (field.type == Int::class.javaPrimitiveType) {
                        field.isAccessible = true
                        val value = field.getInt(fmsg)
                        if (field.name.contains("status", ignoreCase = true) && value in setOf(0, 4, 5, 8, 13, 17)) {
                            return@runCatching value
                        }
                        if (value in statusCodes) {
                            return@runCatching value
                        }
                    }
                }
                cls = cls.superclass
            }
            null
        }.getOrNull()
    }

    private fun extractSelectedChatJid(fragmentObj: Any?): String? {
        if (fragmentObj == null) return null
        return runCatching {
            var cls: Class<*>? = fragmentObj.javaClass
            while (cls != null && cls != Any::class.java) {
                for (field in cls.declaredFields) {
                    if (field.type.name.contains("Jid", ignoreCase = true)) {
                        field.isAccessible = true
                        val value = field.get(fragmentObj)?.toString()
                        if (!value.isNullOrBlank() && isValidWhatsAppChatJid(value)) {
                            return@runCatching value
                        }
                    } else if (Collection::class.java.isAssignableFrom(field.type)) {
                        field.isAccessible = true
                        val col = field.get(fragmentObj) as? Collection<*> ?: continue
                        val jid = col.firstOrNull {
                            it != null && it.javaClass.name.contains("Jid", ignoreCase = true)
                        }?.toString()
                        if (!jid.isNullOrBlank() && isValidWhatsAppChatJid(jid)) {
                            return@runCatching jid
                        }
                    }
                }
                cls = cls.superclass
            }
            null
        }.getOrNull()
    }
}

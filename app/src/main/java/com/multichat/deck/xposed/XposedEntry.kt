package com.multichat.deck.xposed

import android.app.Application
import android.content.Context
import android.view.MenuItem
import com.multichat.deck.bridge.BridgeEvent
import com.multichat.deck.data.model.WhatsAppPackages
import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
import java.lang.ref.WeakReference
import java.util.concurrent.Executors

class XposedEntry : IXposedHookLoadPackage {

    @Volatile
    private var appContextRef: WeakReference<Context>? = null

    @Volatile
    private var hookSearchResult: HookSearchResult = HookSearchResult()

    override fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        val pkg = lpparam.packageName ?: return
        if (!WhatsAppPackages.isSupported(pkg)) return

        runCatching {
            val eventQueue = ModuleEventQueue { appContextRef?.get() }
            val socketServer = ModuleSocketServer(
                pkg = pkg,
                contextProvider = { appContextRef?.get() },
                classLoader = lpparam.classLoader,
                hookResultProvider = { hookSearchResult },
                eventQueue = eventQueue
            )

            XposedHelpers.findAndHookMethod(
                Application::class.java,
                "onCreate",
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val app = param.thisObject as? Application ?: return
                        if (appContextRef?.get() != null) return
                        appContextRef = WeakReference(app.applicationContext)

                        Executors.newSingleThreadExecutor().execute {
                            runCatching {
                                eventQueue.refreshHandshakeSettings()
                                socketServer.start()

                                val pkgInfo = app.packageManager.getPackageInfo(pkg, 0)
                                @Suppress("DEPRECATION")
                                val versionCode = if (android.os.Build.VERSION.SDK_INT >= 28) {
                                    pkgInfo.longVersionCode
                                } else {
                                    pkgInfo.versionCode.toLong()
                                }
                                val versionName = pkgInfo.versionName ?: "unknown"

                                val finder = DexKitHookFinder(
                                    context = app.applicationContext,
                                    pkg = pkg,
                                    apkPath = lpparam.appInfo.sourceDir,
                                    versionCode = versionCode
                                )
                                val result = finder.findOrLoadHooks()
                                hookSearchResult = result

                                installHooks(pkg, lpparam.classLoader, result, eventQueue)

                                eventQueue.enqueueHookStatus(
                                    BridgeEvent.HookStatusReport(
                                        pkg = pkg,
                                        moduleActive = true,
                                        versionName = versionName,
                                        versionCode = versionCode,
                                        dexkitCacheVersion = result.dexkitCacheVersion,
                                        hooks = result.hookStatuses
                                    )
                                )
                            }.onFailure { err ->
                                XposedBridge.log("MultiChatDeck init failure in $pkg: ${err.message}")
                            }
                        }
                    }
                }
            )
        }.onFailure { err ->
            XposedBridge.log("MultiChatDeck handleLoadPackage failure ($pkg): ${err.message}")
        }
    }

    private fun installHooks(
        pkg: String,
        classLoader: ClassLoader,
        result: HookSearchResult,
        eventQueue: ModuleEventQueue
    ) {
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
                                val event = extractMessageEvent(pkg, fmsg) ?: return
                                eventQueue.enqueueEvent(event)
                            }
                        }
                    }
                )
            }.onFailure {
                XposedBridge.log("MultiChatDeck hook_missing:incoming_message -> ${it.message}")
            }
        }

        // 2. Outgoing / status update hook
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
                                val event = extractMessageEvent(pkg, fmsg) ?: return
                                eventQueue.enqueueEvent(event)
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
                    // Silently skip if hook fails per spec
                    XposedBridge.log("MultiChatDeck optional context menu hook skipped: ${it.message}")
                }
            }
        }
    }

    private fun extractMessageEvent(pkg: String, fmsg: Any): BridgeEvent? {
        return runCatching {
            val keyField = fmsg.javaClass.fields.firstOrNull { f ->
                f.type.declaredFields.any { it.name.contains("id", ignoreCase = true) || it.type == String::class.java }
            } ?: return@runCatching null
            val keyObj = keyField.get(fmsg) ?: return@runCatching null

            val messageId = keyObj.javaClass.declaredFields
                .firstOrNull { it.type == String::class.java }
                ?.apply { isAccessible = true }
                ?.get(keyObj) as? String
                ?: return@runCatching null

            val fromMe = keyObj.javaClass.declaredFields
                .firstOrNull { it.type == Boolean::class.javaPrimitiveType }
                ?.apply { isAccessible = true }
                ?.getBoolean(keyObj)
                ?: false

            val remoteJidObj = keyObj.javaClass.declaredFields
                .firstOrNull { it.type.name.contains("Jid", ignoreCase = true) }
                ?.apply { isAccessible = true }
                ?.get(keyObj)
            val chatJid = remoteJidObj?.toString()?.takeIf { it.contains("@") } ?: return@runCatching null
            val isGroup = chatJid.endsWith("@g.us")

            val timestamp = fmsg.javaClass.declaredFields
                .firstOrNull { it.type == Long::class.javaPrimitiveType && it.name.contains("time", ignoreCase = true) }
                ?.apply { isAccessible = true }
                ?.getLong(fmsg)
                ?.takeIf { it > 1_000_000_000L }
                ?: System.currentTimeMillis()

            val text = runCatching {
                XposedHelpers.callMethod(fmsg, "A0k") as? String
            }.getOrNull() ?: fmsg.javaClass.declaredFields
                .firstOrNull { it.type == String::class.java && !it.name.contains("jid", ignoreCase = true) }
                ?.apply { isAccessible = true }
                ?.get(fmsg) as? String
                ?: ""

            if (fromMe) {
                BridgeEvent.OutgoingMessage(
                    pkg = pkg,
                    chatJid = chatJid,
                    isGroup = isGroup,
                    senderJid = "me",
                    senderName = "You",
                    messageId = messageId,
                    text = text,
                    timestamp = timestamp,
                    status = "SENT"
                )
            } else {
                BridgeEvent.IncomingMessage(
                    pkg = pkg,
                    chatJid = chatJid,
                    isGroup = isGroup,
                    senderJid = chatJid,
                    senderName = chatJid.substringBefore("@"),
                    messageId = messageId,
                    text = text,
                    timestamp = timestamp
                )
            }
        }.getOrNull()
    }

    private fun extractSelectedChatJid(fragmentObj: Any?): String? {
        if (fragmentObj == null) return null
        return runCatching {
            fragmentObj.javaClass.declaredFields
                .firstOrNull { it.type.name.contains("Jid", ignoreCase = true) }
                ?.apply { isAccessible = true }
                ?.get(fragmentObj)
                ?.toString()
        }.getOrNull()
    }
}

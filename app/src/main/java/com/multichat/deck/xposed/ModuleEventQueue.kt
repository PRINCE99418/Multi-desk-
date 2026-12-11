package com.multichat.deck.xposed

import android.content.Context
import android.net.Uri
import android.os.Bundle
import com.multichat.deck.bridge.BridgeContentProvider
import com.multichat.deck.bridge.BridgeEvent
import de.robv.android.xposed.XposedBridge
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class ModuleEventQueue(private val contextProvider: () -> Context?) {

    private data class QueuedCall(val method: String, val json: String, val attempts: Int = 0)

    private val queue = ArrayBlockingQueue<QueuedCall>(500)
    private val worker = Executors.newSingleThreadExecutor { r ->
        Thread(r, "MultiChatDeck-IPC-Queue").apply { isDaemon = true }
    }
    private val draining = AtomicBoolean(false)

    @Volatile
    var cachedBridgeToken: String? = null
        private set

    @Volatile
    var waMenuHookEnabled: Boolean = false
        private set

    @Volatile
    var latestHookStatus: BridgeEvent.HookStatusReport? = null
        private set

    fun enqueueEvent(event: BridgeEvent) {
        enqueue(BridgeContentProvider.METHOD_EVENT, event.toJson())
    }

    fun enqueueHookStatus(report: BridgeEvent.HookStatusReport) {
        latestHookStatus = report
        enqueue(BridgeContentProvider.METHOD_HOOK_STATUS, report.toJson())
    }

    fun requeueLatestStatus() {
        val report = latestHookStatus ?: return
        val json = report.toJson()
        val alreadyQueued = queue.any { it.method == BridgeContentProvider.METHOD_HOOK_STATUS && it.json == json }
        if (!alreadyQueued) {
            enqueue(BridgeContentProvider.METHOD_HOOK_STATUS, json)
        }
    }

    fun refreshHandshakeSettings(): Boolean {
        val ctx = contextProvider() ?: return false
        return runCatching {
            val result = ctx.contentResolver.call(
                Uri.parse("content://${BridgeContentProvider.AUTHORITY}"),
                BridgeContentProvider.METHOD_PING,
                null,
                null
            )
            if (result != null && result.getBoolean("pong", false)) {
                cachedBridgeToken = result.getString("token")
                waMenuHookEnabled = result.getBoolean("waMenuHook", false)
                true
            } else {
                false
            }
        }.getOrDefault(false)
    }

    private fun enqueue(method: String, json: String) {
        if (!queue.offer(QueuedCall(method, json))) {
            // Drop oldest event when full so WhatsApp memory stays bounded
            queue.poll()
            queue.offer(QueuedCall(method, json))
        }
        scheduleDrain()
    }

    private fun scheduleDrain() {
        if (!draining.compareAndSet(false, true)) return
        worker.execute {
            try {
                while (true) {
                    val item = queue.peek() ?: break
                    val ctx = contextProvider()
                    if (ctx == null) {
                        Thread.sleep(250L)
                        continue
                    }
                    val ok = runCatching {
                        val bundle = Bundle().apply { putString("payload", item.json) }
                        val res = ctx.contentResolver.call(
                            Uri.parse("content://${BridgeContentProvider.AUTHORITY}"),
                            item.method,
                            item.json,
                            bundle
                        )
                        res?.getBoolean("ok", false) == true
                    }.getOrDefault(false)

                    if (ok) {
                        queue.poll()
                    } else {
                        val nextAttempts = item.attempts + 1
                        if (nextAttempts >= 5) {
                            queue.poll()
                        } else {
                            queue.poll()
                            queue.offer(item.copy(attempts = nextAttempts))
                            Thread.sleep((nextAttempts * 300L).coerceAtMost(1500L))
                        }
                    }
                }
            } catch (t: Throwable) {
                XposedBridge.log("MultiChatDeck queue error: ${t.message}")
            } finally {
                draining.set(false)
                if (queue.isNotEmpty()) {
                    scheduleDrain()
                }
            }
        }
    }
}

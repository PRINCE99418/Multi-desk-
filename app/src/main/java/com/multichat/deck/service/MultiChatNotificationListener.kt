package com.multichat.deck.service

import android.app.Notification
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.multichat.deck.bridge.BridgeEvent
import com.multichat.deck.bridge.DeckEventIngestor
import com.multichat.deck.data.model.WhatsAppPackages
import com.multichat.deck.data.model.isUselessNotificationText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

data class FallbackReplyTarget(
    val pkg: String,
    val title: String,
    val action: Notification.Action,
    val remoteInput: RemoteInput,
    val updatedAtMs: Long
)

object NotificationReplyBridge {
    private val _listenerConnected = MutableStateFlow(false)
    val listenerConnected: StateFlow<Boolean> = _listenerConnected.asStateFlow()

    private val targets = ConcurrentHashMap<String, FallbackReplyTarget>()

    fun setConnected(connected: Boolean) {
        _listenerConnected.value = connected
    }

    fun registerTarget(pkg: String, title: String, action: Notification.Action, remoteInput: RemoteInput) {
        val key = "${pkg}:${title.trim().lowercase()}"
        targets[key] = FallbackReplyTarget(pkg, title, action, remoteInput, System.currentTimeMillis())
    }

    fun sendViaRemoteInput(context: Context, pkg: String, displayName: String, text: String): Boolean {
        val key = "${pkg}:${displayName.trim().lowercase()}"
        val target = targets[key] ?: return false
        return runCatching {
            val intent = Intent()
            val bundle = Bundle().apply {
                putCharSequence(target.remoteInput.resultKey, text)
            }
            RemoteInput.addResultsToIntent(arrayOf(target.remoteInput), intent, bundle)
            target.action.actionIntent.send(context, 0, intent)
            true
        }.getOrDefault(false)
    }
}

class MultiChatNotificationListener : NotificationListenerService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val recentNotifications = ConcurrentHashMap<String, Long>()

    override fun onListenerConnected() {
        super.onListenerConnected()
        NotificationReplyBridge.setConnected(true)
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        NotificationReplyBridge.setConnected(false)
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val notification = sbn?.notification ?: return
        val pkg = sbn.packageName ?: return
        if (!WhatsAppPackages.isSupported(pkg)) return

        // Ignore summary bundles and ongoing service notifications (calls, backups, WhatsApp Web)
        if ((notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return
        if ((notification.flags and Notification.FLAG_ONGOING_EVENT) != 0) return

        val extras = notification.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString()
            ?: extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()
            ?: return
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString() ?: ""

        // Capture RemoteInput action for fallback reply without quote
        notification.actions?.forEach { action ->
            val remoteInput = action.remoteInputs?.firstOrNull()
            if (remoteInput != null) {
                NotificationReplyBridge.registerTarget(pkg, title, action, remoteInput)
            }
        }

        // Only skip notification body when Xposed module is actively heartbeating (not stale from a killed session)
        val pkgStatus = com.multichat.deck.bridge.BridgeStatusStore.statuses.value[pkg]
        val xposedActiveForPkg = pkgStatus?.moduleActive == true &&
            (System.currentTimeMillis() - pkgStatus.lastHeartbeatMs) < 90_000L
        if (xposedActiveForPkg) return

        val trimmedText = text.trim()
        if (trimmedText.isEmpty()) return
        if (isUselessNotificationText(title, trimmedText)) return

        val now = System.currentTimeMillis()
        val dedupKey = "$pkg|${title.trim()}|$trimmedText"
        val prevTs = recentNotifications.put(dedupKey, now)
        if (prevTs != null && (now - prevTs) < 60_000L) return
        if (recentNotifications.size > 200) {
            recentNotifications.entries.removeIf { (now - it.value) > 120_000L }
        }

        val isGroup = extras.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION, false)
        val sender = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()
            ?: extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()
            ?: title

        // Derive fallback JID (DeckEventIngestor resolves to real JID if chat name already exists)
        val cleanKey = title.filter { it.isLetterOrDigit() }.lowercase().ifBlank { "chat" }
        val syntheticJid = if (isGroup) "${cleanKey}@g.us" else "${cleanKey}@s.whatsapp.net"
        val timestamp = sbn.postTime
        val stableHash = (trimmedText.hashCode() and 0x7fffffff)
        val messageId = "notif_${sbn.id}_${stableHash}"

        scope.launch {
            DeckEventIngestor.create(applicationContext).ingest(
                BridgeEvent.IncomingMessage(
                    pkg = pkg,
                    chatJid = syntheticJid,
                    isGroup = isGroup,
                    senderJid = syntheticJid,
                    senderName = sender,
                    messageId = messageId,
                    text = trimmedText,
                    timestamp = timestamp
                ),
                source = "NOTIFICATION"
            )
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        NotificationReplyBridge.setConnected(false)
        scope.cancel()
    }
}

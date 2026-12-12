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
    val normalizedTitle: String,
    val digits: String,
    val action: Notification.Action,
    val remoteInput: RemoteInput,
    val updatedAtMs: Long
)

object NotificationReplyBridge {
    private val _listenerConnected = MutableStateFlow(false)
    val listenerConnected: StateFlow<Boolean> = _listenerConnected.asStateFlow()

    private val targets = ConcurrentHashMap<String, FallbackReplyTarget>()
    private val countSuffixRegex = Regex("\\s*\\(\\d+\\s+[^)]*\\)\\s*$")
    private val bidiRegex = Regex("[\\u200E\\u200F\\u202A-\\u202E\\u2066-\\u2069]")

    fun setConnected(connected: Boolean) {
        _listenerConnected.value = connected
    }

    internal fun normalizeTitle(raw: String): String {
        return bidiRegex.replace(raw, "")
            .replace(countSuffixRegex, "")
            .trim()
            .replace(Regex("\\s+"), " ")
            .lowercase()
    }

    internal fun extractDigits(raw: String): String {
        return raw.substringBefore("@").substringBefore(":").filter { it.isDigit() }
    }

    fun registerTarget(pkg: String, title: String, action: Notification.Action, remoteInput: RemoteInput) {
        val norm = normalizeTitle(title)
        if (norm.isBlank()) return
        val now = System.currentTimeMillis()
        val key = "${pkg}:${norm}"
        targets[key] = FallbackReplyTarget(
            pkg = pkg,
            title = title,
            normalizedTitle = norm,
            digits = extractDigits(title),
            action = action,
            remoteInput = remoteInput,
            updatedAtMs = now
        )
        if (targets.size > 150) {
            targets.entries.removeIf { (now - it.value.updatedAtMs) > 24L * 60 * 60 * 1000 }
        }
    }

    internal fun findBestTarget(pkg: String, chatJid: String, displayName: String): FallbackReplyTarget? {
        val pkgTargets = targets.values
            .filter { it.pkg == pkg }
            .sortedByDescending { it.updatedAtMs }
        if (pkgTargets.isEmpty()) return null

        val normName = normalizeTitle(displayName)
        if (normName.isNotEmpty()) {
            pkgTargets.firstOrNull { it.normalizedTitle == normName }?.let { return it }
        }

        val jidDigits = extractDigits(chatJid)
        val nameDigits = extractDigits(displayName)
        val phoneCandidates = listOf(jidDigits, nameDigits).filter { it.length >= 7 }
        if (phoneCandidates.isNotEmpty()) {
            pkgTargets.firstOrNull { target ->
                val td = target.digits
                td.length >= 7 && phoneCandidates.any { cand ->
                    td == cand ||
                        (td.length >= 10 && cand.length >= 10 && td.takeLast(10) == cand.takeLast(10)) ||
                        td.endsWith(cand) || cand.endsWith(td)
                }
            }?.let { return it }
        }

        if (normName.length >= 3) {
            pkgTargets.firstOrNull { target ->
                target.normalizedTitle.length >= 3 &&
                    (target.normalizedTitle.contains(normName) || normName.contains(target.normalizedTitle))
            }?.let { return it }
        }
        return null
    }

    internal fun clearTargetsForTest() {
        targets.clear()
    }

    fun sendViaRemoteInput(
        context: Context,
        pkg: String,
        chatJid: String = "",
        displayName: String,
        text: String
    ): Boolean {
        val target = findBestTarget(pkg, chatJid, displayName) ?: return false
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
        // Seed existing active WhatsApp notifications so RemoteInput fallback works immediately
        runCatching {
            activeNotifications?.forEach { sbn ->
                registerNotificationReplyActions(sbn)
            }
        }
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        NotificationReplyBridge.setConnected(false)
    }

    private fun registerNotificationReplyActions(sbn: StatusBarNotification?) {
        val notification = sbn?.notification ?: return
        val pkg = sbn.packageName ?: return
        if (!WhatsAppPackages.isSupported(pkg)) return
        if ((notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return
        if ((notification.flags and Notification.FLAG_ONGOING_EVENT) != 0) return

        val extras = notification.extras ?: return
        val convTitle = extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString()
        val extraTitle = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()
        val titles = listOfNotNull(convTitle, extraTitle).filter { it.isNotBlank() }.distinct()
        if (titles.isEmpty()) return

        val allActions = buildList {
            notification.actions?.let { addAll(it) }
            runCatching { Notification.WearableExtender(notification).actions }.getOrNull()?.let { addAll(it) }
        }
        allActions.forEach { action ->
            val remoteInput = action.remoteInputs?.firstOrNull()
            if (remoteInput != null) {
                titles.forEach { t ->
                    NotificationReplyBridge.registerTarget(pkg, t, action, remoteInput)
                }
            }
        }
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

        // Capture RemoteInput action under both conversation title & notification title (plus WearableExtender)
        registerNotificationReplyActions(sbn)

        // Always wake DeckViewModel to pull latest messages from WhatsApp's live DB over Binder (<150ms)
        com.multichat.deck.bridge.BridgeEventBus.requestImmediateSync(pkg)

        // Only skip direct notification ingestion if Xposed's incoming-message hook itself recently delivered a real-time message
        val pkgStatus = com.multichat.deck.bridge.BridgeStatusStore.statuses.value[pkg]
        val xposedRealtimeFlowing = pkgStatus != null &&
            pkgStatus.lastRealtimeMessageMs > 0L &&
            (System.currentTimeMillis() - pkgStatus.lastRealtimeMessageMs) < 30_000L
        if (xposedRealtimeFlowing) return

        val trimmedText = text.trim()
        if (trimmedText.isEmpty()) return
        if (isUselessNotificationText(title, trimmedText)) return

        val now = System.currentTimeMillis()
        val dedupKey = "$pkg|${title.trim()}|$trimmedText|${sbn.postTime / 1000L}"
        val prevTs = recentNotifications.put(dedupKey, now)
        if (prevTs != null && (now - prevTs) < 5_000L) return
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

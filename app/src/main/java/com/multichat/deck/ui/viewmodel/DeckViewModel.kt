package com.multichat.deck.ui.viewmodel

import android.app.Application
import android.content.Intent
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.multichat.deck.MultiChatApp
import com.multichat.deck.bridge.BridgeEventBus
import com.multichat.deck.data.db.ChatMessageEntity
import com.multichat.deck.data.db.DeckChatEntity
import com.multichat.deck.data.db.QuickReplyEntity
import com.multichat.deck.data.db.TaggedReplyEntity
import com.multichat.deck.data.model.DeckFilter
import com.multichat.deck.data.model.SortMode
import com.multichat.deck.data.model.WhatsAppPackages
import com.multichat.deck.data.prefs.DeckSettings
import com.multichat.deck.data.repo.RemovedChatSnapshot
import com.multichat.deck.data.repo.TagAddResult
import com.multichat.deck.domain.BatchValidationResult
import com.multichat.deck.root.RootShellHelper
import com.multichat.deck.service.FloatingDeckService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

data class DeckCounters(
    val total: Int = 0,
    val unread: Int = 0,
    val needsReply: Int = 0,
    val pinned: Int = 0
)

sealed interface DeckUiNotice {
    data class Info(val message: String) : DeckUiNotice
    data class UndoRemove(val chatName: String, val snapshot: RemovedChatSnapshot) : DeckUiNotice
    data class JumpToChat(val chatKey: String) : DeckUiNotice
}

data class DeckUiState(
    val allChats: List<DeckChatEntity> = emptyList(),
    val visibleChats: List<DeckChatEntity> = emptyList(),
    val filter: DeckFilter = DeckFilter.ALL,
    val counters: DeckCounters = DeckCounters(),
    val tagsByChat: Map<String, List<TaggedReplyEntity>> = emptyMap(),
    val globalQuickReplies: List<QuickReplyEntity> = emptyList(),
    val chatQuickReplies: Map<String, List<QuickReplyEntity>> = emptyMap(),
    val settings: DeckSettings = DeckSettings(),
    val allExpanded: Boolean = false,
    val focusedChatKey: String? = null,
    val reorderMode: Boolean = false
)

class DeckViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as MultiChatApp
    private val repo = app.repository
    private val settingsRepo = app.settingsRepository

    private val activeFilter = MutableStateFlow(DeckFilter.ALL)
    private val focusedChatKey = MutableStateFlow<String?>(null)
    private val reorderMode = MutableStateFlow(false)
    private var frozenOrderKeys: List<String>? = null

    private val _notices = MutableSharedFlow<DeckUiNotice>(extraBufferCapacity = 16)
    val notices: SharedFlow<DeckUiNotice> = _notices.asSharedFlow()
    private val messageFlowCache = ConcurrentHashMap<Pair<String, Int>, Flow<List<ChatMessageEntity>>>()

    val uiState: StateFlow<DeckUiState> = combine(
        repo.deckChatsFlow,
        repo.allTagsFlow,
        repo.quickRepliesFlow,
        settingsRepo.settingsFlow,
        activeFilter,
        focusedChatKey,
        reorderMode
    ) { values ->
        @Suppress("UNCHECKED_CAST")
        val chats = values[0] as List<DeckChatEntity>
        @Suppress("UNCHECKED_CAST")
        val tags = values[1] as List<TaggedReplyEntity>
        @Suppress("UNCHECKED_CAST")
        val quickReplies = values[2] as List<QuickReplyEntity>
        val settings = values[3] as DeckSettings
        val filter = values[4] as DeckFilter
        val focusedKey = values[5] as String?
        val isReorder = values[6] as Boolean

        val now = System.currentTimeMillis()
        val counters = DeckCounters(
            total = chats.size,
            unread = chats.count { it.unreadCount > 0 },
            needsReply = chats.count { it.needsReply && it.snoozedUntilMs <= now },
            pinned = chats.count { it.isPinned }
        )

        val sorted = sortChatsSafely(chats, settings.sortMode, focusedKey)
        val filtered = when (filter) {
            DeckFilter.ALL -> sorted
            DeckFilter.NEEDS_REPLY -> sorted.filter { it.needsReply && it.snoozedUntilMs <= now }
            DeckFilter.WHATSAPP -> sorted.filter { it.packageName == WhatsAppPackages.WHATSAPP }
            DeckFilter.BUSINESS -> sorted.filter { it.packageName == WhatsAppPackages.WHATSAPP_BUSINESS }
            DeckFilter.UNREAD -> sorted.filter { it.unreadCount > 0 }
            DeckFilter.PINNED -> sorted.filter { it.isPinned }
        }

        val tagsMap = tags.groupBy { it.chatKey }
        val globalQr = quickReplies.filter { it.chatKey == null }
        val perChatQr = quickReplies.filter { it.chatKey != null }.groupBy { it.chatKey!! }

        DeckUiState(
            allChats = chats,
            visibleChats = filtered,
            filter = filter,
            counters = counters,
            tagsByChat = tagsMap,
            globalQuickReplies = globalQr,
            chatQuickReplies = perChatQr,
            settings = settings,
            allExpanded = chats.isNotEmpty() && chats.all { it.isExpanded },
            focusedChatKey = focusedKey,
            reorderMode = isReorder
        )
    }.flowOn(Dispatchers.Default).stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = DeckUiState()
    )

    init {
        // React to BridgeEventBus real-time stream (<200ms) and manage floating bubble service
        viewModelScope.launch {
            BridgeEventBus.events.collect { /* Room Flow auto-updates UI on commit */ }
        }
        viewModelScope.launch(Dispatchers.IO) {
            BridgeEventBus.syncTriggers.collect {
                delay(180L)
                runCatching { repo.syncAllDeckChatsFromDb() }
            }
        }
        viewModelScope.launch {
            settingsRepo.settingsFlow.collect { s ->
                syncFloatingBubbleService(s.floatingBubbleEnabled)
            }
        }
        // Keep deck chats and blue/double ticks synced via in-process Binder DB reader even when WhatsApp is closed
        viewModelScope.launch(Dispatchers.IO) {
            while (isActive) {
                runCatching { repo.syncAllDeckChatsFromDb() }
                delay(2_500L)
            }
        }
    }

    private fun sortChatsSafely(
        chats: List<DeckChatEntity>,
        sortMode: SortMode,
        focusedKey: String?
    ): List<DeckChatEntity> {
        if (focusedKey != null && frozenOrderKeys != null) {
            val rank = frozenOrderKeys!!.withIndex().associate { it.value to it.index }
            return chats.sortedWith(compareBy { rank[it.chatKey] ?: Int.MAX_VALUE })
        }

        val result = when (sortMode) {
            SortMode.CUSTOM -> chats.sortedWith(
                compareByDescending<DeckChatEntity> { it.isPinned }
                    .thenBy { it.sortOrder }
                    .thenBy { it.addedAtMs }
            )
            SortMode.NEEDS_REPLY_FIRST -> {
                val now = System.currentTimeMillis()
                chats.sortedWith(
                    compareByDescending<DeckChatEntity> { it.isPinned }
                        .thenByDescending { it.needsReply && it.snoozedUntilMs <= now }
                        .thenByDescending { it.lastMessageTimestamp }
                )
            }
            SortMode.RECENT_ACTIVITY -> chats.sortedWith(
                compareByDescending<DeckChatEntity> { it.isPinned }
                    .thenByDescending { it.lastMessageTimestamp }
            )
        }
        frozenOrderKeys = result.map { it.chatKey }
        return result
    }

    fun onChatInputFocusChanged(chatKey: String, focused: Boolean) {
        if (focused) {
            frozenOrderKeys = uiState.value.visibleChats.map { it.chatKey }
            focusedChatKey.value = chatKey
        } else if (focusedChatKey.value == chatKey) {
            focusedChatKey.value = null
            frozenOrderKeys = null
        }
    }

    fun observeMessages(chatKey: String, limit: Int): Flow<List<ChatMessageEntity>> {
        return messageFlowCache.getOrPut(chatKey to limit) {
            repo.observeMessagesForChat(chatKey, limit)
        }
    }

    fun setFilter(filter: DeckFilter) {
        activeFilter.value = filter
    }

    fun toggleReorderMode() {
        reorderMode.value = !reorderMode.value
    }

    fun toggleExpand(chat: DeckChatEntity) {
        val expanding = !chat.isExpanded
        viewModelScope.launch {
            repo.setExpanded(chat.chatKey, expanding)
            if (expanding) {
                repo.syncRecentDeliveryStatuses(chat)
            }
        }
    }

    fun toggleExpandAll() {
        val target = !uiState.value.allExpanded
        viewModelScope.launch {
            repo.setAllExpanded(target)
        }
    }

    fun moveChat(chatKey: String, delta: Int) {
        val current = uiState.value.allChats.sortedBy { it.sortOrder }
        val index = current.indexOfFirst { it.chatKey == chatKey }
        if (index < 0) return
        val newIndex = (index + delta).coerceIn(0, current.lastIndex)
        if (newIndex == index) return
        val mutable = current.toMutableList()
        val item = mutable.removeAt(index)
        mutable.add(newIndex, item)
        frozenOrderKeys = mutable.map { it.chatKey }
        viewModelScope.launch {
            repo.reorderChats(mutable.map { it.chatKey })
        }
    }

    fun reorderChatDrag(fromIndex: Int, toIndex: Int) {
        val current = uiState.value.visibleChats.toMutableList()
        if (fromIndex !in current.indices || toIndex !in current.indices || fromIndex == toIndex) return
        val item = current.removeAt(fromIndex)
        current.add(toIndex, item)
        frozenOrderKeys = current.map { it.chatKey }
        viewModelScope.launch {
            repo.reorderChats(current.map { it.chatKey })
        }
    }

    fun togglePin(chat: DeckChatEntity) {
        viewModelScope.launch { repo.togglePin(chat) }
    }

    fun toggleMute(chat: DeckChatEntity) {
        viewModelScope.launch { repo.toggleMute(chat) }
    }

    fun setColorLabel(chatKey: String, colorIndex: Int?) {
        viewModelScope.launch { repo.setColorLabel(chatKey, colorIndex) }
    }

    fun snoozeChat(chatKey: String, minutes: Int) {
        viewModelScope.launch { repo.snoozeChat(chatKey, minutes) }
    }

    fun markHandled(chat: DeckChatEntity) {
        viewModelScope.launch { repo.markHandled(chat) }
    }

    fun updateMainDraft(chatKey: String, text: String) {
        viewModelScope.launch { repo.updateMainDraft(chatKey, text) }
    }

    fun tagMessage(chatKey: String, msg: ChatMessageEntity) {
        viewModelScope.launch {
            when (repo.tagMessageForReply(chatKey, msg)) {
                TagAddResult.Added -> Unit
                TagAddResult.LimitReached -> _notices.tryEmit(
                    DeckUiNotice.Info("Max 4 tagged messages per chat reached. Send or clear one first.")
                )
            }
        }
    }

    fun updateTagDraft(tagKey: String, text: String) {
        viewModelScope.launch { repo.updateTagDraft(tagKey, text) }
    }

    fun removeTag(tagKey: String) {
        viewModelScope.launch { repo.removeTag(tagKey) }
    }

    fun sendMainReply(chat: DeckChatEntity, textOverride: String? = null) {
        val text = (textOverride ?: chat.mainDraft).trim()
        if (text.isEmpty()) return
        viewModelScope.launch {
            repo.updateMainDraft(chat.chatKey, "")
        }
        repo.sendMainReply(chat, text)
        if (uiState.value.settings.jumpToNextNeedsReply) {
            val next = uiState.value.visibleChats.firstOrNull {
                it.chatKey != chat.chatKey && it.needsReply
            }
            if (next != null) {
                _notices.tryEmit(DeckUiNotice.JumpToChat(next.chatKey))
            }
        }
    }

    fun sendSingleTag(chat: DeckChatEntity, tag: TaggedReplyEntity, draftOverride: String? = null) {
        val effectiveTag = if (draftOverride != null) tag.copy(draftText = draftOverride) else tag
        repo.sendSingleTag(chat, effectiveTag)
    }

    fun sendAllTags(chat: DeckChatEntity, tags: List<TaggedReplyEntity>) {
        viewModelScope.launch {
            val res = repo.sendAllTags(chat, tags)
            if (res is BatchValidationResult.EmptyFields) {
                _notices.tryEmit(DeckUiNotice.Info("Fill in all tagged reply fields before sending all."))
            } else if (uiState.value.settings.jumpToNextNeedsReply) {
                val next = uiState.value.visibleChats.firstOrNull {
                    it.chatKey != chat.chatKey && it.needsReply
                }
                if (next != null) {
                    _notices.tryEmit(DeckUiNotice.JumpToChat(next.chatKey))
                }
            }
        }
    }

    fun retryFailedMessage(chat: DeckChatEntity, msg: ChatMessageEntity) {
        viewModelScope.launch { repo.retryFailedMessage(chat, msg) }
    }

    fun deleteFailedMessage(msg: ChatMessageEntity) {
        viewModelScope.launch { repo.deleteFailedMessage(msg.messageKey) }
    }

    fun removeChat(chat: DeckChatEntity, deleteHistory: Boolean) {
        viewModelScope.launch {
            val snap = repo.removeChatFromDeck(chat.chatKey, deleteHistory) ?: return@launch
            _notices.tryEmit(DeckUiNotice.UndoRemove(chat.displayName, snap))
        }
    }

    fun undoRemove(snapshot: RemovedChatSnapshot) {
        viewModelScope.launch {
            repo.restoreRemovedChat(snapshot)
        }
    }

    fun addQuickReply(chatKey: String?, label: String, body: String) {
        viewModelScope.launch {
            repo.addQuickReply(chatKey, label, body)
        }
    }

    fun deleteQuickReply(id: Long) {
        viewModelScope.launch {
            repo.deleteQuickReply(id)
        }
    }

    fun insertQuickReplyIntoDraft(chat: DeckChatEntity, body: String) {
        val current = chat.mainDraft
        val updated = if (current.isBlank()) body else "$current $body"
        updateMainDraft(chat.chatKey, updated)
    }

    fun openInWhatsApp(chat: DeckChatEntity) {
        val ok = RootShellHelper.openStandardWhatsAppChat(app, chat.packageName, chat.chatJid)
        if (!ok) {
            _notices.tryEmit(DeckUiNotice.Info("${WhatsAppPackages.label(chat.packageName)} is not installed."))
        }
    }

    fun openFloatingWindowSlot(chat: DeckChatEntity, slotIndex: Int, totalSlots: Int) {
        viewModelScope.launch {
            val res = RootShellHelper.launchFloatingWhatsAppWindow(
                context = app,
                pkg = chat.packageName,
                chatJid = chat.chatJid,
                slotIndex = slotIndex,
                totalSlots = totalSlots
            )
            if (!res.ok) {
                _notices.tryEmit(
                    DeckUiNotice.Info("Freeform launch failed: ${res.stderr.ifBlank { "Root or MIUI freeform blocked" }}")
                )
            }
        }
    }

    private fun syncFloatingBubbleService(enabled: Boolean) {
        val intent = Intent(app, FloatingDeckService::class.java)
        runCatching {
            if (enabled) {
                app.startForegroundService(intent)
            } else {
                app.stopService(intent)
            }
        }
    }
}

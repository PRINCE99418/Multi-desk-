package com.multichat.deck.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.MonitorHeart
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material.icons.filled.UnfoldLess
import androidx.compose.material.icons.filled.UnfoldMore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.multichat.deck.data.db.DeckChatEntity
import com.multichat.deck.data.model.DeckFilter
import com.multichat.deck.ui.components.DeckChatCard
import com.multichat.deck.ui.theme.AmberNeedsReply
import com.multichat.deck.ui.theme.EmeraldPrimary
import com.multichat.deck.ui.viewmodel.DeckUiNotice
import com.multichat.deck.ui.viewmodel.DeckViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DeckScreen(
    viewModel: DeckViewModel,
    onOpenAddChat: () -> Unit,
    onOpenSetup: () -> Unit,
    onOpenDiagnostics: () -> Unit,
    onOpenSettings: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()

    var chatPendingRemoval by remember { mutableStateOf<DeckChatEntity?>(null) }
    var deleteHistoryOnRemove by remember { mutableStateOf(false) }

    var chatForFloatingSlots by remember { mutableStateOf<DeckChatEntity?>(null) }
    var chatForQuickReplies by remember { mutableStateOf<DeckChatEntity?>(null) }

    LaunchedEffect(Unit) {
        viewModel.notices.collect { notice ->
            when (notice) {
                is DeckUiNotice.Info -> {
                    snackbarHostState.showSnackbar(notice.message)
                }
                is DeckUiNotice.UndoRemove -> {
                    val job = scope.launch {
                        val res = snackbarHostState.showSnackbar(
                            message = "Removed ${notice.chatName} from deck",
                            actionLabel = "Undo",
                            duration = SnackbarDuration.Indefinite
                        )
                        if (res == SnackbarResult.ActionPerformed) {
                            viewModel.undoRemove(notice.snapshot)
                        }
                    }
                    // Dismiss after ~5 seconds per requirement
                    scope.launch {
                        delay(5000L)
                        snackbarHostState.currentSnackbarData?.dismiss()
                        job.cancel()
                    }
                }
                is DeckUiNotice.JumpToChat -> {
                    val idx = state.visibleChats.indexOfFirst { it.chatKey == notice.chatKey }
                    if (idx >= 0) {
                        listState.animateScrollToItem(idx)
                    }
                }
            }
        }
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "MultiChat Deck",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1
                    )
                },
                actions = {
                    if (state.allChats.isNotEmpty()) {
                        IconButton(
                            onClick = { viewModel.toggleExpandAll() },
                            modifier = Modifier.testTag("toggle_expand_all")
                        ) {
                            Icon(
                                imageVector = if (state.allExpanded) Icons.Default.UnfoldLess else Icons.Default.UnfoldMore,
                                contentDescription = if (state.allExpanded) "Collapse all" else "Expand all"
                            )
                        }
                        IconButton(
                            onClick = { viewModel.toggleReorderMode() },
                            modifier = Modifier.testTag("toggle_reorder")
                        ) {
                            Icon(
                                imageVector = Icons.Default.SwapVert,
                                contentDescription = "Reorder chats",
                                tint = if (state.reorderMode) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                    IconButton(onClick = onOpenSetup, modifier = Modifier.testTag("open_setup_button")) {
                        Icon(Icons.Default.Build, contentDescription = "Setup Wizard")
                    }
                    IconButton(onClick = onOpenDiagnostics, modifier = Modifier.testTag("open_diagnostics_button")) {
                        Icon(Icons.Default.MonitorHeart, contentDescription = "Diagnostics")
                    }
                    IconButton(onClick = onOpenSettings, modifier = Modifier.testTag("open_settings_button")) {
                        Icon(Icons.Default.Settings, contentDescription = "Settings")
                    }
                }
            )
        },
        floatingActionButton = {
            FloatingActionButton(
                onClick = onOpenAddChat,
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                modifier = Modifier.testTag("fab_add_chat")
            ) {
                Icon(Icons.Default.Add, contentDescription = "Add chat")
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .imePadding()
        ) {
            // Crisp single-line status counters strip (never squeezed by TopAppBar actions)
            Row(
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 2.dp)
            ) {
                CounterText("Unread", state.counters.unread, EmeraldPrimary)
                CounterText("Needs reply", state.counters.needsReply, AmberNeedsReply)
                CounterText("Pinned", state.counters.pinned, MaterialTheme.colorScheme.secondary)
            }

            // Filter chips row
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 6.dp)
            ) {
                DeckFilter.entries.forEach { filter ->
                    val label = when (filter) {
                        DeckFilter.ALL -> "All (${state.counters.total})"
                        DeckFilter.NEEDS_REPLY -> "Needs reply (${state.counters.needsReply})"
                        DeckFilter.WHATSAPP -> "WhatsApp"
                        DeckFilter.BUSINESS -> "Business"
                        DeckFilter.UNREAD -> "Unread (${state.counters.unread})"
                        DeckFilter.PINNED -> "Pinned (${state.counters.pinned})"
                    }
                    FilterChip(
                        selected = state.filter == filter,
                        onClick = { viewModel.setFilter(filter) },
                        label = { Text(label, style = MaterialTheme.typography.labelMedium) },
                        modifier = Modifier.testTag("filter_${filter.name.lowercase()}")
                    )
                }
            }

            if (state.allChats.isEmpty()) {
                // Empty state with "+ Add chat" button
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Forum,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(64.dp)
                        )
                        Text(
                            text = "Your deck is empty",
                            style = MaterialTheme.typography.headlineMedium,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.testTag("empty_deck_title")
                        )
                        Text(
                            text = "Add WhatsApp or WhatsApp Business chats to reply to multiple threads simultaneously from one screen.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(4.dp))
                        Button(
                            onClick = onOpenAddChat,
                            modifier = Modifier.testTag("empty_add_chat_button")
                        ) {
                            Icon(Icons.Default.Add, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text("+ Add chat")
                        }
                    }
                }
            } else if (state.visibleChats.isEmpty()) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "No chats match the selected filter.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                LazyColumn(
                    state = listState,
                    contentPadding = PaddingValues(
                        start = 12.dp,
                        end = 12.dp,
                        top = 4.dp,
                        bottom = 88.dp
                    ),
                    verticalArrangement = Arrangement.spacedBy(
                        if (state.settings.compactDensity) 6.dp else 10.dp
                    ),
                    modifier = Modifier.fillMaxSize()
                ) {
                    items(
                        items = state.visibleChats,
                        key = { it.chatKey },
                        contentType = { "deck_chat_card" }
                    ) { chat ->
                        val tags = state.tagsByChat[chat.chatKey].orEmpty()
                        val mergedQr = state.globalQuickReplies + state.chatQuickReplies[chat.chatKey].orEmpty()
                        DeckChatCard(
                            chat = chat,
                            tags = tags,
                            quickReplies = mergedQr,
                            compactDensity = state.settings.compactDensity,
                            hapticsEnabled = state.settings.hapticsEnabled,
                            reorderMode = state.reorderMode,
                            historyLimit = state.settings.historyLimitPerChat,
                            messagesFlowProvider = viewModel::observeMessages,
                            onToggleExpand = { viewModel.toggleExpand(chat) },
                            onMoveUp = { viewModel.moveChat(chat.chatKey, -1) },
                            onMoveDown = { viewModel.moveChat(chat.chatKey, 1) },
                            onTogglePin = { viewModel.togglePin(chat) },
                            onToggleMute = { viewModel.toggleMute(chat) },
                            onSnooze = { mins -> viewModel.snoozeChat(chat.chatKey, mins) },
                            onSetColorLabel = { idx -> viewModel.setColorLabel(chat.chatKey, idx) },
                            onMarkHandled = { viewModel.markHandled(chat) },
                            onOpenInWhatsApp = { viewModel.openInWhatsApp(chat) },
                            onOpenFloatingSlots = { chatForFloatingSlots = chat },
                            onManageQuickReplies = { chatForQuickReplies = chat },
                            onRequestRemove = {
                                deleteHistoryOnRemove = false
                                chatPendingRemoval = chat
                            },
                            onMainDraftChange = { viewModel.updateMainDraft(chat.chatKey, it) },
                            onSendMainReply = { txt -> viewModel.sendMainReply(chat, txt) },
                            onInputFocusChanged = { focused -> viewModel.onChatInputFocusChanged(chat.chatKey, focused) },
                            onTagMessage = { msg -> viewModel.tagMessage(chat.chatKey, msg) },
                            onUpdateTagDraft = { tagKey, txt -> viewModel.updateTagDraft(tagKey, txt) },
                            onRemoveTag = { tagKey -> viewModel.removeTag(tagKey) },
                            onSendSingleTag = { tag, txt -> viewModel.sendSingleTag(chat, tag, txt) },
                            onSendAllTags = { updatedTags -> viewModel.sendAllTags(chat, updatedTags) },
                            onRetryFailedMessage = { msg -> viewModel.retryFailedMessage(chat, msg) },
                            onDeleteFailedMessage = { msg -> viewModel.deleteFailedMessage(msg) },
                            onInsertQuickReply = { updatedDraft -> viewModel.updateMainDraft(chat.chatKey, updatedDraft) }
                        )
                    }
                }
            }
        }
    }

    // Remove confirmation dialog (asks whether to delete local history, default keep)
    chatPendingRemoval?.let { target ->
        AlertDialog(
            onDismissRequest = { chatPendingRemoval = null },
            title = { Text("Remove ${target.displayName}?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Removing only removes this card from MultiChat Deck. Your WhatsApp chat is never touched.",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(
                            checked = deleteHistoryOnRemove,
                            onCheckedChange = { deleteHistoryOnRemove = it }
                        )
                        Text(
                            text = "Also delete locally stored history for this chat (default: keep)",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.removeChat(target, deleteHistoryOnRemove)
                        chatPendingRemoval = null
                    },
                    modifier = Modifier.testTag("confirm_remove_chat")
                ) {
                    Text("Remove from deck")
                }
            },
            dismissButton = {
                TextButton(onClick = { chatPendingRemoval = null }) {
                    Text("Cancel")
                }
            }
        )
    }

    // Floating window slot picker (2, 3, or 4 slots)
    chatForFloatingSlots?.let { target ->
        var slotCount by remember { mutableIntStateOf(2) }
        AlertDialog(
            onDismissRequest = { chatForFloatingSlots = null },
            title = { Text("Open floating WhatsApp window") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Choose layout slots and tap which slot to open ${target.displayName} in:")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(2, 3, 4).forEach { count ->
                            FilterChip(
                                selected = slotCount == count,
                                onClick = { slotCount = count },
                                label = { Text("$count slots") }
                            )
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (slot in 1..slotCount) {
                            Button(
                                onClick = {
                                    viewModel.openFloatingWindowSlot(target, slot, slotCount)
                                    chatForFloatingSlots = null
                                }
                            ) {
                                Text("Slot $slot")
                            }
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { chatForFloatingSlots = null }) { Text("Close") }
            }
        )
    }

    // Per-chat quick replies dialog
    chatForQuickReplies?.let { target ->
        var label by remember { mutableStateOf("") }
        var body by remember { mutableStateOf("") }
        val existing = state.chatQuickReplies[target.chatKey].orEmpty()
        AlertDialog(
            onDismissRequest = { chatForQuickReplies = null },
            title = { Text("Quick replies for ${target.displayName}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    existing.forEach { qr ->
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 8.dp, vertical = 4.dp)
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(qr.label, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                                    Text(qr.body, style = MaterialTheme.typography.bodySmall)
                                }
                                IconButton(onClick = { viewModel.deleteQuickReply(qr.id) }) {
                                    Icon(Icons.Default.Delete, contentDescription = "Delete quick reply")
                                }
                            }
                        }
                    }
                    OutlinedTextField(
                        value = label,
                        onValueChange = { label = it },
                        label = { Text("Label (e.g. On my way)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = body,
                        onValueChange = { body = it },
                        label = { Text("Text to insert") },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.addQuickReply(target.chatKey, label, body)
                        label = ""
                        body = ""
                    },
                    enabled = body.isNotBlank()
                ) {
                    Text("Add")
                }
            },
            dismissButton = {
                TextButton(onClick = { chatForQuickReplies = null }) { Text("Done") }
            }
        )
    }
}

@Composable
private fun CounterText(label: String, count: Int, color: androidx.compose.ui.graphics.Color) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Box(
            modifier = Modifier
                .size(7.dp)
                .background(color, RoundedCornerShape(4.dp))
        )
        Text(
            text = "$label: $count",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            softWrap = false
        )
    }
}

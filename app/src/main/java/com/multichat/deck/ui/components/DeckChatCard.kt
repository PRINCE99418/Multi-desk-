package com.multichat.deck.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material.icons.filled.OpenInBrowser
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Snooze
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.multichat.deck.data.db.ChatMessageEntity
import com.multichat.deck.data.db.DeckChatEntity
import com.multichat.deck.data.db.QuickReplyEntity
import com.multichat.deck.data.db.TaggedReplyEntity
import com.multichat.deck.data.model.TagSendStatus
import com.multichat.deck.data.model.WhatsAppPackages
import com.multichat.deck.ui.theme.AmberNeedsReply
import com.multichat.deck.ui.theme.CardLabelColors
import com.multichat.deck.ui.theme.CyanBusiness
import com.multichat.deck.ui.theme.EmeraldPrimary
import com.multichat.deck.ui.theme.senderColorFor
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun DeckChatCard(
    chat: DeckChatEntity,
    tags: List<TaggedReplyEntity>,
    quickReplies: List<QuickReplyEntity>,
    compactDensity: Boolean,
    hapticsEnabled: Boolean,
    reorderMode: Boolean,
    historyLimit: Int,
    messagesFlowProvider: (String, Int) -> Flow<List<ChatMessageEntity>>,
    onToggleExpand: () -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onTogglePin: () -> Unit,
    onToggleMute: () -> Unit,
    onSnooze: (Int) -> Unit,
    onSetColorLabel: (Int?) -> Unit,
    onMarkHandled: () -> Unit,
    onOpenInWhatsApp: () -> Unit,
    onOpenFloatingSlots: () -> Unit,
    onManageQuickReplies: () -> Unit,
    onRequestRemove: () -> Unit,
    onMainDraftChange: (String) -> Unit,
    onSendMainReply: (String) -> Unit,
    onInputFocusChanged: (Boolean) -> Unit,
    onTagMessage: (ChatMessageEntity) -> Unit,
    onUpdateTagDraft: (String, String) -> Unit,
    onRemoveTag: (String) -> Unit,
    onSendSingleTag: (TaggedReplyEntity, String) -> Unit,
    onSendAllTags: (List<TaggedReplyEntity>) -> Unit,
    onRetryFailedMessage: (ChatMessageEntity) -> Unit,
    onDeleteFailedMessage: (ChatMessageEntity) -> Unit = {},
    onInsertQuickReply: (String) -> Unit
) {
    var showMenu by remember { mutableStateOf(false) }
    var showSnoozeMenu by remember { mutableStateOf(false) }
    var showColorMenu by remember { mutableStateOf(false) }
    var loadedMessageCount by remember(chat.chatKey) { mutableIntStateOf(20) }

    var localMainDraft by remember(chat.chatKey) { mutableStateOf(chat.mainDraft) }
    var mainFocused by remember(chat.chatKey) { mutableStateOf(false) }
    val tagDrafts = remember(chat.chatKey) { mutableStateMapOf<String, String>() }

    LaunchedEffect(chat.mainDraft, mainFocused) {
        if (!mainFocused && chat.mainDraft != localMainDraft) {
            localMainDraft = chat.mainDraft
        }
    }

    LaunchedEffect(localMainDraft) {
        if (localMainDraft != chat.mainDraft) {
            delay(350L)
            if (localMainDraft != chat.mainDraft) {
                onMainDraftChange(localMainDraft)
            }
        }
    }

    LaunchedEffect(tags) {
        val activeKeys = tags.mapTo(HashSet()) { it.tagKey }
        tagDrafts.keys.retainAll(activeKeys)
        tags.forEach { t ->
            if (!tagDrafts.containsKey(t.tagKey)) {
                tagDrafts[t.tagKey] = t.draftText
            }
        }
    }

    val chevronRotation by animateFloatAsState(
        targetValue = if (chat.isExpanded) 180f else 0f,
        label = "chevron_rotation"
    )
    val isSnoozed = chat.snoozedUntilMs > 0L && chat.snoozedUntilMs > System.currentTimeMillis()
    val isNeedsReply = chat.needsReply && !isSnoozed
    val borderColor = when {
        isNeedsReply -> AmberNeedsReply.copy(alpha = 0.85f)
        chat.colorLabelIndex != null && chat.colorLabelIndex in CardLabelColors.indices ->
            CardLabelColors[chat.colorLabelIndex].copy(alpha = 0.7f)
        else -> MaterialTheme.colorScheme.outline
    }
    val borderWidth = if (isNeedsReply) 1.5.dp else 1.dp

    val verticalPad = if (compactDensity) 6.dp else 10.dp
    val horizontalPad = if (compactDensity) 10.dp else 12.dp

    val bringIntoViewRequester = remember { BringIntoViewRequester() }
    val coroutineScope = rememberCoroutineScope()

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = if (isNeedsReply) 3.dp else 1.dp,
        modifier = Modifier
            .fillMaxWidth()
            .border(borderWidth, borderColor, RoundedCornerShape(14.dp))
            .bringIntoViewRequester(bringIntoViewRequester)
            .testTag("chat_card_${chat.chatJid}")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = horizontalPad, vertical = verticalPad)
        ) {
            // Card Header
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .combinedClickable(
                        onClick = onToggleExpand,
                        onLongClick = { showMenu = true }
                    )
            ) {
                // Optional color label pill bar
                if (chat.colorLabelIndex != null && chat.colorLabelIndex in CardLabelColors.indices) {
                    Box(
                        modifier = Modifier
                            .width(4.dp)
                            .height(if (compactDensity) 28.dp else 36.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(CardLabelColors[chat.colorLabelIndex])
                    )
                    Spacer(Modifier.width(6.dp))
                }

                // Avatar initials
                val avatarSize = if (compactDensity) 32.dp else 40.dp
                Box(
                    modifier = Modifier
                        .size(avatarSize)
                        .clip(CircleShape)
                        .background(senderColorFor(chat.chatJid).copy(alpha = 0.22f)),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = initialsOf(chat.displayName),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = senderColorFor(chat.chatJid)
                    )
                }

                Spacer(Modifier.width(8.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Text(
                            text = chat.displayName,
                            style = MaterialTheme.typography.titleMedium.copy(textDirection = TextDirection.Content),
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        SourceBadge(packageName = chat.packageName)
                        if (chat.isPinned) {
                            Icon(
                                imageVector = Icons.Default.PushPin,
                                contentDescription = "Pinned",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(13.dp)
                            )
                        }
                        if (chat.isMuted) {
                            Icon(
                                imageVector = Icons.Default.NotificationsOff,
                                contentDescription = "Muted",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(13.dp)
                            )
                        }
                        if (isSnoozed) {
                            Icon(
                                imageVector = Icons.Default.Snooze,
                                contentDescription = "Snoozed",
                                tint = AmberNeedsReply,
                                modifier = Modifier.size(13.dp)
                            )
                        }
                    }

                    Text(
                        text = chat.lastMessageText.ifBlank { "No messages yet" },
                        style = MaterialTheme.typography.bodySmall.copy(textDirection = TextDirection.Content),
                        color = if (isNeedsReply) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                if (chat.unreadCount > 0) {
                    Surface(
                        shape = CircleShape,
                        color = if (isNeedsReply) AmberNeedsReply else EmeraldPrimary
                    ) {
                        Text(
                            text = chat.unreadCount.toString(),
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                    Spacer(Modifier.width(4.dp))
                }

                if (reorderMode) {
                    IconButton(onClick = onMoveUp, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Default.ArrowUpward, contentDescription = "Move up", modifier = Modifier.size(18.dp))
                    }
                    IconButton(onClick = onMoveDown, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Default.ArrowDownward, contentDescription = "Move down", modifier = Modifier.size(18.dp))
                    }
                }

                Box {
                    IconButton(
                        onClick = { showMenu = true },
                        modifier = Modifier
                            .size(36.dp)
                            .testTag("card_menu_${chat.chatJid}")
                    ) {
                        Icon(
                            imageVector = Icons.Default.MoreVert,
                            contentDescription = "Card options",
                            modifier = Modifier.size(19.dp)
                        )
                    }
                    CardActionsDropdown(
                        expanded = showMenu,
                        chat = chat,
                        onDismiss = { showMenu = false },
                        onTogglePin = { showMenu = false; onTogglePin() },
                        onToggleMute = { showMenu = false; onToggleMute() },
                        onMarkHandled = { showMenu = false; onMarkHandled() },
                        onOpenSnooze = { showMenu = false; showSnoozeMenu = true },
                        onOpenColor = { showMenu = false; showColorMenu = true },
                        onOpenInWhatsApp = { showMenu = false; onOpenInWhatsApp() },
                        onOpenFloatingSlots = { showMenu = false; onOpenFloatingSlots() },
                        onManageQuickReplies = { showMenu = false; onManageQuickReplies() },
                        onRemove = { showMenu = false; onRequestRemove() }
                    )
                    DropdownMenu(expanded = showSnoozeMenu, onDismissRequest = { showSnoozeMenu = false }) {
                        DropdownMenuItem(text = { Text("Snooze 15 min") }, onClick = { showSnoozeMenu = false; onSnooze(15) })
                        DropdownMenuItem(text = { Text("Snooze 1 hour") }, onClick = { showSnoozeMenu = false; onSnooze(60) })
                        DropdownMenuItem(text = { Text("Snooze 4 hours") }, onClick = { showSnoozeMenu = false; onSnooze(240) })
                        DropdownMenuItem(text = { Text("Clear snooze") }, onClick = { showSnoozeMenu = false; onSnooze(0) })
                    }
                    DropdownMenu(expanded = showColorMenu, onDismissRequest = { showColorMenu = false }) {
                        DropdownMenuItem(text = { Text("No color label") }, onClick = { showColorMenu = false; onSetColorLabel(null) })
                        listOf("Emerald", "Sky", "Amber", "Rose", "Violet", "Coral").forEachIndexed { idx, label ->
                            DropdownMenuItem(
                                text = {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Box(
                                            Modifier
                                                .size(12.dp)
                                                .clip(CircleShape)
                                                .background(CardLabelColors[idx])
                                        )
                                        Spacer(Modifier.width(8.dp))
                                        Text(label)
                                    }
                                },
                                onClick = { showColorMenu = false; onSetColorLabel(idx) }
                            )
                        }
                    }
                }

                IconButton(
                    onClick = onToggleExpand,
                    modifier = Modifier
                        .size(36.dp)
                        .testTag("expand_chevron_${chat.chatJid}")
                ) {
                    Icon(
                        imageVector = Icons.Default.ExpandMore,
                        contentDescription = if (chat.isExpanded) "Collapse chat" else "Expand chat",
                        modifier = Modifier.rotate(chevronRotation)
                    )
                }
            }

            // Expanded thread area
            AnimatedVisibility(
                visible = chat.isExpanded,
                enter = expandVertically(),
                exit = shrinkVertically()
            ) {
                val messagesFlow = remember(chat.chatKey, loadedMessageCount) {
                    messagesFlowProvider(chat.chatKey, loadedMessageCount)
                }
                val recentMessagesDesc by messagesFlow.collectAsStateWithLifecycle(initialValue = emptyList())
                val chronological = remember(recentMessagesDesc) { recentMessagesDesc.asReversed() }
                val listState = rememberLazyListState()

                val lastMsg = chronological.lastOrNull()
                LaunchedEffect(chronological.size, lastMsg?.messageKey, lastMsg?.deliveryStatus, lastMsg?.errorMessage) {
                    if (chronological.isNotEmpty()) {
                        listState.scrollToItem(chronological.lastIndex)
                    }
                }

                Column(modifier = Modifier.padding(top = 6.dp)) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.4f))
                    Spacer(Modifier.height(6.dp))

                    if (chronological.isEmpty()) {
                        Text(
                            text = "No messages loaded yet. Incoming & outgoing messages appear here in real time.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 12.dp)
                        )
                    } else {
                        if (chronological.size >= loadedMessageCount && loadedMessageCount < historyLimit) {
                            TextButton(
                                onClick = {
                                    loadedMessageCount = (loadedMessageCount + 25).coerceAtMost(historyLimit)
                                },
                                modifier = Modifier.align(Alignment.CenterHorizontally)
                            ) {
                                Text("Load older messages")
                            }
                        }
                        LazyColumn(
                            state = listState,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 120.dp, max = if (compactDensity) 260.dp else 320.dp)
                        ) {
                            items(
                                items = chronological,
                                key = { it.messageKey },
                                contentType = { "message_bubble" }
                            ) { msg ->
                                MessageBubble(
                                    message = msg,
                                    isGroup = chat.isGroup,
                                    hapticsEnabled = hapticsEnabled,
                                    onSwipeTag = onTagMessage,
                                    onOpenInWhatsApp = onOpenInWhatsApp,
                                    onRetrySend = onRetryFailedMessage,
                                    onDeleteFailed = onDeleteFailedMessage
                                )
                            }
                        }
                    }
                }
            }

            // Tagged Quote Reply Rows (up to 4)
            if (tags.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    tags.forEach { tag ->
                        TaggedReplyRow(
                            tag = tag,
                            initialDraft = tagDrafts[tag.tagKey] ?: tag.draftText,
                            onLocalDraftChanged = { draftText -> tagDrafts[tag.tagKey] = draftText },
                            onPersistDraft = { draftText -> onUpdateTagDraft(tag.tagKey, draftText) },
                            onSend = { draftText ->
                                if (draftText.isNotBlank()) {
                                    tagDrafts.remove(tag.tagKey)
                                }
                                onSendSingleTag(tag, draftText)
                            },
                            onRemove = {
                                tagDrafts.remove(tag.tagKey)
                                onRemoveTag(tag.tagKey)
                            },
                            onFocusChanged = { focused ->
                                onInputFocusChanged(focused)
                                if (focused) {
                                    coroutineScope.launch { bringIntoViewRequester.bringIntoView() }
                                }
                            }
                        )
                    }
                    if (tags.size >= 2) {
                        Button(
                            onClick = {
                                val mergedTags = tags.map { t ->
                                    val live = tagDrafts[t.tagKey] ?: t.draftText
                                    if (live != t.draftText) t.copy(draftText = live) else t
                                }
                                onSendAllTags(mergedTags)
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("send_all_${chat.chatJid}")
                        ) {
                            Icon(Icons.AutoMirrored.Filled.Send, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Send all (${tags.size})")
                        }
                    }
                }
            }

            // Quick Replies Chip Strip (tap inserts into draft, never auto-sends)
            if (quickReplies.isNotEmpty() && chat.isExpanded) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(top = 6.dp)
                ) {
                    quickReplies.forEach { qr ->
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier.clickable {
                                val updated = if (localMainDraft.isBlank()) qr.body else "$localMainDraft ${qr.body}"
                                localMainDraft = updated
                                onInsertQuickReply(updated)
                            }
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.FlashOn,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(12.dp)
                                )
                                Spacer(Modifier.width(4.dp))
                                Text(qr.label, style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }
            }

            // Always-visible 1-line Reply Box
            val submitMainReply = {
                val txt = localMainDraft.trim()
                if (txt.isNotEmpty()) {
                    localMainDraft = ""
                    onSendMainReply(txt)
                }
            }
            Spacer(Modifier.height(if (compactDensity) 4.dp else 6.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(22.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp)
            ) {
                BasicTextField(
                    value = localMainDraft,
                    onValueChange = { localMainDraft = it },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(
                        color = MaterialTheme.colorScheme.onSurface,
                        textDirection = TextDirection.Content
                    ),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = { submitMainReply() }),
                    modifier = Modifier
                        .weight(1f)
                        .onFocusChanged { state ->
                            mainFocused = state.isFocused
                            if (!state.isFocused && localMainDraft != chat.mainDraft) {
                                onMainDraftChange(localMainDraft)
                            }
                            onInputFocusChanged(state.isFocused)
                            if (state.isFocused) {
                                coroutineScope.launch { bringIntoViewRequester.bringIntoView() }
                            }
                        }
                        .testTag("reply_input_${chat.chatJid}"),
                    decorationBox = { innerTextField ->
                        if (localMainDraft.isEmpty()) {
                            Text(
                                text = "Reply to ${chat.displayName}...",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        innerTextField()
                    }
                )
                IconButton(
                    onClick = submitMainReply,
                    enabled = localMainDraft.isNotBlank(),
                    modifier = Modifier
                        .size(36.dp)
                        .testTag("send_reply_${chat.chatJid}")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.Send,
                        contentDescription = "Send reply",
                        tint = if (localMainDraft.isNotBlank()) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
                        },
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun TaggedReplyRow(
    tag: TaggedReplyEntity,
    initialDraft: String,
    onLocalDraftChanged: (String) -> Unit,
    onPersistDraft: (String) -> Unit,
    onSend: (String) -> Unit,
    onRemove: () -> Unit,
    onFocusChanged: (Boolean) -> Unit
) {
    val status = TagSendStatus.fromString(tag.sendStatus)
    var localDraft by remember(tag.tagKey) { mutableStateOf(initialDraft) }
    var isFocused by remember(tag.tagKey) { mutableStateOf(false) }

    LaunchedEffect(tag.draftText, isFocused) {
        if (!isFocused && tag.draftText != localDraft) {
            localDraft = tag.draftText
            onLocalDraftChanged(tag.draftText)
        }
    }

    LaunchedEffect(localDraft) {
        onLocalDraftChanged(localDraft)
        if (localDraft != tag.draftText) {
            delay(250L)
            if (localDraft != tag.draftText) {
                onPersistDraft(localDraft)
            }
        }
    }

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f),
        modifier = Modifier
            .fillMaxWidth()
            .border(0.8.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.5f), RoundedCornerShape(10.dp))
    ) {
        Column(modifier = Modifier.padding(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .width(3.dp)
                        .height(26.dp)
                        .background(EmeraldPrimary, RoundedCornerShape(2.dp))
                )
                Spacer(Modifier.width(6.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = tag.quotedSenderName,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = EmeraldPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = tag.quotedText,
                        style = MaterialTheme.typography.bodySmall.copy(textDirection = TextDirection.Content),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                IconButton(
                    onClick = onRemove,
                    modifier = Modifier
                        .size(28.dp)
                        .testTag("remove_tag_${tag.quotedMessageId}")
                ) {
                    Icon(Icons.Default.Close, contentDescription = "Remove quote", modifier = Modifier.size(16.dp))
                }
            }

            Spacer(Modifier.height(4.dp))

            Row(verticalAlignment = Alignment.CenterVertically) {
                BasicTextField(
                    value = localDraft,
                    onValueChange = { localDraft = it },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodySmall.copy(
                        color = MaterialTheme.colorScheme.onSurface,
                        textDirection = TextDirection.Content
                    ),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = { onSend(localDraft) }),
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(8.dp))
                        .background(MaterialTheme.colorScheme.surface)
                        .padding(horizontal = 10.dp, vertical = 8.dp)
                        .onFocusChanged {
                            isFocused = it.isFocused
                            if (!it.isFocused && localDraft != tag.draftText) {
                                onPersistDraft(localDraft)
                            }
                            onFocusChanged(it.isFocused)
                        }
                        .testTag("tag_input_${tag.quotedMessageId}"),
                    decorationBox = { inner ->
                        if (localDraft.isEmpty()) {
                            Text(
                                text = "Reply to this quoted message...",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        inner()
                    }
                )
                Spacer(Modifier.width(4.dp))
                IconButton(
                    onClick = { onSend(localDraft) },
                    modifier = Modifier
                        .size(34.dp)
                        .testTag("send_tag_${tag.quotedMessageId}")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.Send,
                        contentDescription = "Send quoted reply",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(17.dp)
                    )
                }
            }

            if (status == TagSendStatus.SENDING || status == TagSendStatus.QUEUED) {
                Text(
                    text = if (status == TagSendStatus.QUEUED) "Queued..." else "Sending...",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(top = 2.dp)
                )
            }
            if (!tag.errorText.isNullOrBlank()) {
                Text(
                    text = tag.errorText,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(top = 2.dp)
                )
            }
        }
    }
}

@Composable
private fun SourceBadge(packageName: String) {
    val isBiz = packageName == WhatsAppPackages.WHATSAPP_BUSINESS
    val bg = if (isBiz) CyanBusiness.copy(alpha = 0.16f) else EmeraldPrimary.copy(alpha = 0.16f)
    val fg = if (isBiz) CyanBusiness else EmeraldPrimary
    Surface(shape = RoundedCornerShape(6.dp), color = bg) {
        Text(
            text = WhatsAppPackages.shortLabel(packageName),
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = fg,
            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
        )
    }
}

@Composable
private fun CardActionsDropdown(
    expanded: Boolean,
    chat: DeckChatEntity,
    onDismiss: () -> Unit,
    onTogglePin: () -> Unit,
    onToggleMute: () -> Unit,
    onMarkHandled: () -> Unit,
    onOpenSnooze: () -> Unit,
    onOpenColor: () -> Unit,
    onOpenInWhatsApp: () -> Unit,
    onOpenFloatingSlots: () -> Unit,
    onManageQuickReplies: () -> Unit,
    onRemove: () -> Unit
) {
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        DropdownMenuItem(
            text = { Text(if (chat.isPinned) "Unpin" else "Pin to top") },
            leadingIcon = { Icon(Icons.Default.PushPin, contentDescription = null) },
            onClick = onTogglePin
        )
        DropdownMenuItem(
            text = { Text("Mark as handled") },
            leadingIcon = { Icon(Icons.Default.CheckCircle, contentDescription = null) },
            onClick = onMarkHandled
        )
        DropdownMenuItem(
            text = { Text(if (chat.isMuted) "Unmute" else "Mute") },
            leadingIcon = { Icon(Icons.Default.NotificationsOff, contentDescription = null) },
            onClick = onToggleMute
        )
        DropdownMenuItem(
            text = { Text("Snooze...") },
            leadingIcon = { Icon(Icons.Default.Snooze, contentDescription = null) },
            onClick = onOpenSnooze
        )
        DropdownMenuItem(
            text = { Text("Color label...") },
            leadingIcon = { Icon(Icons.Default.Palette, contentDescription = null) },
            onClick = onOpenColor
        )
        DropdownMenuItem(
            text = { Text("Quick replies...") },
            leadingIcon = { Icon(Icons.Default.FlashOn, contentDescription = null) },
            onClick = onManageQuickReplies
        )
        DropdownMenuItem(
            text = { Text("Open in WhatsApp") },
            leadingIcon = { Icon(Icons.Default.OpenInBrowser, contentDescription = null) },
            onClick = onOpenInWhatsApp
        )
        DropdownMenuItem(
            text = { Text("Open floating window...") },
            leadingIcon = { Icon(Icons.Default.OpenInBrowser, contentDescription = null) },
            onClick = onOpenFloatingSlots
        )
        HorizontalDivider()
        DropdownMenuItem(
            text = { Text("Remove from deck", color = MaterialTheme.colorScheme.error) },
            leadingIcon = { Icon(Icons.Default.Delete, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
            onClick = onRemove
        )
    }
}

private fun initialsOf(name: String): String {
    val parts = name.trim().split(" ").filter { it.isNotBlank() }
    return when {
        parts.isEmpty() -> "?"
        parts.size == 1 -> parts[0].take(2).uppercase()
        else -> "${parts[0].first()}${parts[1].first()}".uppercase()
    }
}

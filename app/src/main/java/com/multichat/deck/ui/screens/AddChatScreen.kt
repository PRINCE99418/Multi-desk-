package com.multichat.deck.ui.screens

import android.Manifest
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.multichat.deck.data.db.SeenChatEntity
import com.multichat.deck.data.model.WhatsAppPackages
import com.multichat.deck.data.model.buildChatKey
import com.multichat.deck.data.model.contactToJid
import com.multichat.deck.ui.theme.EmeraldPrimary
import com.multichat.deck.ui.viewmodel.AddChatViewModel

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun AddChatScreen(
    viewModel: AddChatViewModel,
    onBack: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    var chatPendingDelete by remember { mutableStateOf<SeenChatEntity?>(null) }

    BackHandler { onBack() }

    LaunchedEffect(Unit) {
        viewModel.refreshWhatsAppLists()
        viewModel.refreshContacts()
    }

    val contactsPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) viewModel.refreshContacts()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Add chats to Deck") },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("add_chat_back")) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    IconButton(
                        onClick = {
                            viewModel.refreshWhatsAppLists()
                            viewModel.refreshContacts()
                        }
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = "Refresh chats & contacts")
                    }
                }
            )
        },
        bottomBar = {
            if (state.selectedChatKeys.isNotEmpty()) {
                Surface(tonalElevation = 6.dp, modifier = Modifier.fillMaxWidth()) {
                    Button(
                        onClick = { viewModel.addSelectedChats(onBack) },
                        enabled = !state.addingInProgress,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp)
                            .testTag("add_selected_button")
                    ) {
                        Text("Add (${state.selectedChatKeys.size})")
                    }
                }
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .imePadding()
        ) {
            val tabs = listOf("WhatsApp", "Business", "Contacts", "Enter number")
            TabRow(selectedTabIndex = state.selectedTab) {
                tabs.forEachIndexed { idx, title ->
                    Tab(
                        selected = state.selectedTab == idx,
                        onClick = { viewModel.selectTab(idx) },
                        text = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        modifier = Modifier.testTag("picker_tab_$idx")
                    )
                }
            }

            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp)
            ) {
                Text(
                    text = "Tip: You can also open any chat inside WhatsApp and tap the green '+ Deck' button (or Share Contact -> MultiChat Deck).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
                )
            }

            if (state.selectedTab in 0..2) {
                OutlinedTextField(
                    value = state.searchQuery,
                    onValueChange = { viewModel.updateSearch(it) },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    trailingIcon = {
                        if (state.searchQuery.isNotEmpty()) {
                            IconButton(onClick = { viewModel.updateSearch("") }) {
                                Icon(Icons.Default.Close, contentDescription = "Clear search")
                            }
                        }
                    },
                    placeholder = { Text("Search name, number, or group...") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp)
                        .testTag("picker_search_input")
                )
            }

            when (state.selectedTab) {
                0 -> PackageChatsList(
                    chats = state.waChats,
                    query = state.searchQuery,
                    notice = state.waNotice,
                    loading = state.waLoading,
                    selectedKeys = state.selectedChatKeys,
                    existingDeckKeys = state.existingDeckKeys,
                    onToggle = { viewModel.toggleChatSelection(it) },
                    onRequestDelete = { chatPendingDelete = it },
                    onRefresh = { viewModel.refreshWhatsAppLists() }
                )

                1 -> PackageChatsList(
                    chats = state.w4bChats,
                    query = state.searchQuery,
                    notice = state.w4bNotice,
                    loading = state.w4bLoading,
                    selectedKeys = state.selectedChatKeys,
                    existingDeckKeys = state.existingDeckKeys,
                    onToggle = { viewModel.toggleChatSelection(it) },
                    onRequestDelete = { chatPendingDelete = it },
                    onRefresh = { viewModel.refreshWhatsAppLists() }
                )

                2 -> {
                    Column(modifier = Modifier.fillMaxSize()) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                        ) {
                            FilterChip(
                                selected = state.contactsTargetPkg == WhatsAppPackages.WHATSAPP,
                                onClick = { viewModel.setContactsTargetPkg(WhatsAppPackages.WHATSAPP) },
                                label = { Text("WhatsApp") }
                            )
                            FilterChip(
                                selected = state.contactsTargetPkg == WhatsAppPackages.WHATSAPP_BUSINESS,
                                onClick = { viewModel.setContactsTargetPkg(WhatsAppPackages.WHATSAPP_BUSINESS) },
                                label = { Text("Business") }
                            )
                        }
                        if (!state.hasContactsPermission) {
                            Surface(
                                color = MaterialTheme.colorScheme.tertiaryContainer,
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 4.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                                ) {
                                    Text(
                                        text = "Grant Contacts access to also include phonebook numbers.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onTertiaryContainer,
                                        modifier = Modifier.weight(1f)
                                    )
                                    TextButton(
                                        onClick = { contactsPermissionLauncher.launch(Manifest.permission.READ_CONTACTS) },
                                        modifier = Modifier.testTag("grant_contacts_button")
                                    ) {
                                        Text("Grant")
                                    }
                                }
                            }
                        }

                        if (!state.contactsNotice.isNullOrBlank()) {
                            Surface(
                                color = MaterialTheme.colorScheme.tertiaryContainer,
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 4.dp)
                            ) {
                                Text(
                                    text = state.contactsNotice.orEmpty(),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                                    modifier = Modifier.padding(10.dp)
                                )
                            }
                        }

                        val filteredContacts = remember(state.contacts, state.searchQuery) {
                            val q = state.searchQuery.trim().lowercase()
                            if (q.isEmpty()) state.contacts
                            else state.contacts.filter {
                                it.displayName.lowercase().contains(q) || it.phoneNumber.contains(q)
                            }
                        }

                        if (state.contactsLoading) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(16.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                CircularProgressIndicator()
                            }
                        } else if (filteredContacts.isEmpty()) {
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
                                    Text(
                                        text = if (state.contacts.isNotEmpty() && state.searchQuery.isNotBlank()) {
                                            "No contacts match \"${state.searchQuery.trim()}\"."
                                        } else {
                                            "No contacts loaded yet. Tap Retry, or open any chat inside WhatsApp and tap '+ Deck'."
                                        },
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Button(
                                        onClick = { viewModel.refreshContacts() },
                                        modifier = Modifier.testTag("retry_load_contacts")
                                    ) {
                                        Icon(Icons.Default.Refresh, contentDescription = null)
                                        Spacer(Modifier.width(6.dp))
                                        Text("Retry / Refresh")
                                    }
                                }
                            }
                        } else {
                            LazyColumn(modifier = Modifier.fillMaxSize()) {
                                items(
                                    items = filteredContacts,
                                    key = { "${it.id}_${it.phoneNumber}" },
                                    contentType = { "contact_picker_item" }
                                ) { c ->
                                    val jid = contactToJid(state.manualCountryCode, c.phoneNumber)
                                    val key = buildChatKey(state.contactsTargetPkg, jid)
                                    val alreadyAdded = key in state.existingDeckKeys
                                    val checked = key in state.selectedChatKeys
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable(enabled = !alreadyAdded) {
                                                viewModel.toggleContactSelection(c)
                                            }
                                            .padding(horizontal = 14.dp, vertical = 10.dp)
                                    ) {
                                        Checkbox(
                                            checked = checked || alreadyAdded,
                                            enabled = !alreadyAdded,
                                            onCheckedChange = { viewModel.toggleContactSelection(c) }
                                        )
                                        Spacer(Modifier.width(8.dp))
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(c.displayName, style = MaterialTheme.typography.titleMedium)
                                            Text(
                                                c.phoneNumber,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        if (alreadyAdded) {
                                            AddedMark()
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                3 -> {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(16.dp)
                    ) {
                        Text(
                            "Open or create a chat by phone number:",
                            style = MaterialTheme.typography.titleMedium
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = state.manualCountryCode,
                                onValueChange = { viewModel.updateManualCountryCode(it) },
                                label = { Text("Code") },
                                prefix = { Text("+") },
                                singleLine = true,
                                modifier = Modifier.width(100.dp)
                            )
                            OutlinedTextField(
                                value = state.manualPhoneNumber,
                                onValueChange = { viewModel.updateManualPhone(it) },
                                label = { Text("Phone number") },
                                singleLine = true,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("manual_phone_input")
                            )
                        }
                        OutlinedTextField(
                            value = state.manualDisplayName,
                            onValueChange = { viewModel.updateManualName(it) },
                            label = { Text("Label / Name (optional)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(
                                selected = state.manualTargetPkg == WhatsAppPackages.WHATSAPP,
                                onClick = { viewModel.setManualTargetPkg(WhatsAppPackages.WHATSAPP) },
                                label = { Text("WhatsApp") }
                            )
                            FilterChip(
                                selected = state.manualTargetPkg == WhatsAppPackages.WHATSAPP_BUSINESS,
                                onClick = { viewModel.setManualTargetPkg(WhatsAppPackages.WHATSAPP_BUSINESS) },
                                label = { Text("Business") }
                            )
                        }
                        Button(
                            onClick = { viewModel.addManualNumber(onBack) },
                            enabled = state.manualPhoneNumber.filter { it.isDigit() }.length >= 6,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("add_manual_number_button")
                        ) {
                            Text("Add to Deck")
                        }
                    }
                }
            }
        }
    }

    chatPendingDelete?.let { target ->
        AlertDialog(
            onDismissRequest = { chatPendingDelete = null },
            icon = {
                Icon(
                    imageVector = Icons.Default.DeleteOutline,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error
                )
            },
            title = { Text("Delete chat from list?") },
            text = {
                Text(
                    "Remove \"${target.displayName}\" from the Add Chat list? Your actual WhatsApp chat will not be affected."
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.deletePickerChat(target)
                        chatPendingDelete = null
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    ),
                    modifier = Modifier.testTag("confirm_delete_picker_chat")
                ) {
                    Text("Delete")
                }
            },
            dismissButton = {
                TextButton(onClick = { chatPendingDelete = null }) {
                    Text("Cancel")
                }
            }
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PackageChatsList(
    chats: List<SeenChatEntity>,
    query: String,
    notice: String?,
    loading: Boolean,
    selectedKeys: Set<String>,
    existingDeckKeys: Set<String>,
    onToggle: (SeenChatEntity) -> Unit,
    onRequestDelete: (SeenChatEntity) -> Unit,
    onRefresh: () -> Unit
) {
    val haptic = LocalHapticFeedback.current
    val filtered = remember(chats, query) {
        val q = query.trim().lowercase()
        if (q.isEmpty()) chats
        else chats.filter {
            it.displayName.lowercase().contains(q) ||
                it.chatJid.lowercase().contains(q) ||
                it.lastMessagePreview.lowercase().contains(q)
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        if (!notice.isNullOrBlank()) {
            Surface(
                color = MaterialTheme.colorScheme.tertiaryContainer,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp)
            ) {
                Text(
                    text = notice,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                    modifier = Modifier.padding(10.dp)
                )
            }
        }
        if (loading) {
            Box(modifier = Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
        }
        if (!loading && filtered.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    val emptyMsg = if (chats.isNotEmpty() && query.isNotBlank()) {
                        "No chats match \"${query.trim()}\"."
                    } else {
                        "No chats found yet. Grant root for full WhatsApp DB reading or receive a message via notifications/bridge."
                    }
                    Text(
                        text = emptyMsg,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Button(onClick = onRefresh, modifier = Modifier.testTag("retry_load_chats")) {
                        Icon(Icons.Default.Refresh, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("Retry / Refresh")
                    }
                }
            }
        } else {
            Text(
                text = "Tap to select • Long press a chat to delete from this list",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 2.dp)
            )
            LazyColumn(modifier = Modifier.fillMaxSize()) {
                items(
                    items = filtered,
                    key = { it.chatKey },
                    contentType = { "picker_chat_item" }
                ) { item ->
                    val alreadyAdded = item.chatKey in existingDeckKeys
                    val selected = item.chatKey in selectedKeys
                    val subtitle = item.lastMessagePreview.ifBlank {
                        if (item.isGroup) "WhatsApp Group" else "+${item.chatJid.substringBefore("@")}"
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .combinedClickable(
                                onClick = { if (!alreadyAdded) onToggle(item) },
                                onLongClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    onRequestDelete(item)
                                }
                            )
                            .padding(horizontal = 12.dp, vertical = 8.dp)
                            .testTag("picker_item_${item.chatJid}")
                    ) {
                        Checkbox(
                            checked = selected || alreadyAdded,
                            enabled = !alreadyAdded,
                            onCheckedChange = { onToggle(item) }
                        )
                        Spacer(Modifier.width(8.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = item.displayName,
                                    style = MaterialTheme.typography.titleMedium.copy(textDirection = TextDirection.Content),
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false)
                                )
                                if (item.isGroup) {
                                    Spacer(Modifier.width(6.dp))
                                    Surface(
                                        shape = RoundedCornerShape(6.dp),
                                        color = MaterialTheme.colorScheme.secondaryContainer
                                    ) {
                                        Text(
                                            text = "Group",
                                            style = MaterialTheme.typography.labelSmall,
                                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                                        )
                                    }
                                }
                            }
                            Text(
                                text = subtitle,
                                style = MaterialTheme.typography.bodySmall.copy(textDirection = TextDirection.Content),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (alreadyAdded) {
                            AddedMark()
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AddedMark() {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        Icon(Icons.Default.CheckCircle, contentDescription = "Added", tint = EmeraldPrimary)
        Text("Added", style = MaterialTheme.typography.labelSmall, color = EmeraldPrimary)
    }
}

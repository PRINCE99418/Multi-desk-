package com.multichat.deck.ui.screens

import android.Manifest
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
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
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.multichat.deck.data.db.SeenChatEntity
import com.multichat.deck.data.model.WhatsAppPackages
import com.multichat.deck.data.model.buildChatKey
import com.multichat.deck.data.model.normalizePhoneToJid
import com.multichat.deck.ui.theme.EmeraldPrimary
import com.multichat.deck.ui.viewmodel.AddChatViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddChatScreen(
    viewModel: AddChatViewModel,
    onBack: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    BackHandler { onBack() }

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
                    IconButton(onClick = { viewModel.refreshWhatsAppLists() }) {
                        Icon(Icons.Default.Refresh, contentDescription = "Refresh chats")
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

            if (state.selectedTab in 0..2) {
                OutlinedTextField(
                    value = state.searchQuery,
                    onValueChange = { viewModel.updateSearch(it) },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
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
                    onToggle = { viewModel.toggleChatSelection(it) }
                )

                1 -> PackageChatsList(
                    chats = state.w4bChats,
                    query = state.searchQuery,
                    notice = state.w4bNotice,
                    loading = state.w4bLoading,
                    selectedKeys = state.selectedChatKeys,
                    existingDeckKeys = state.existingDeckKeys,
                    onToggle = { viewModel.toggleChatSelection(it) }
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
                            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(10.dp),
                                    modifier = Modifier.padding(24.dp)
                                ) {
                                    Text("Contacts permission is required to pick phone numbers.")
                                    Button(
                                        onClick = { contactsPermissionLauncher.launch(Manifest.permission.READ_CONTACTS) },
                                        modifier = Modifier.testTag("grant_contacts_button")
                                    ) {
                                        Text("Grant Contacts Access")
                                    }
                                }
                            }
                        } else {
                            val filteredContacts = remember(state.contacts, state.searchQuery) {
                                val q = state.searchQuery.trim().lowercase()
                                if (q.isEmpty()) state.contacts
                                else state.contacts.filter {
                                    it.displayName.lowercase().contains(q) || it.phoneNumber.contains(q)
                                }
                            }
                            LazyColumn(modifier = Modifier.fillMaxSize()) {
                                items(filteredContacts, key = { "${it.id}_${it.phoneNumber}" }) { c ->
                                    val jid = normalizePhoneToJid("", c.phoneNumber)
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
}

@Composable
private fun PackageChatsList(
    chats: List<SeenChatEntity>,
    query: String,
    notice: String?,
    loading: Boolean,
    selectedKeys: Set<String>,
    existingDeckKeys: Set<String>,
    onToggle: (SeenChatEntity) -> Unit
) {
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
                Text(
                    text = "No chats found yet. Grant root for full WhatsApp DB reading or receive a message via the bridge.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            LazyColumn(modifier = Modifier.fillMaxSize()) {
                items(filtered, key = { it.chatKey }) { item ->
                    val alreadyAdded = item.chatKey in existingDeckKeys
                    val selected = item.chatKey in selectedKeys
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = !alreadyAdded) { onToggle(item) }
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
                                text = item.lastMessagePreview.ifBlank { item.chatJid },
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

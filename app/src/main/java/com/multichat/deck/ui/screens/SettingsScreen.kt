package com.multichat.deck.ui.screens

import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.multichat.deck.MultiChatApp
import com.multichat.deck.data.model.SortMode
import com.multichat.deck.data.model.ThemeMode
import com.multichat.deck.data.prefs.DeckSettings
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val app = context.applicationContext as MultiChatApp
    val settingsRepo = app.settingsRepository
    val repo = app.repository

    val settings by settingsRepo.settingsFlow.collectAsStateWithLifecycle(initialValue = DeckSettings())
    val quickReplies by repo.quickRepliesFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val globalReplies = remember(quickReplies) { quickReplies.filter { it.chatKey == null } }

    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    var showRemoveAllDialog by remember { mutableStateOf(false) }
    var removeAllDeleteHistory by remember { mutableStateOf(false) }
    var newQrLabel by remember { mutableStateOf("") }
    var newQrBody by remember { mutableStateOf("") }

    BackHandler { onBack() }

    val exportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                runCatching {
                    val json = repo.exportDeckJson()
                    context.contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(json.toByteArray(Charsets.UTF_8))
                    }
                }.onSuccess {
                    snackbarHostState.showSnackbar("Deck exported to JSON")
                }.onFailure {
                    snackbarHostState.showSnackbar("Export failed: ${it.message}")
                }
            }
        }
    }

    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                runCatching {
                    val raw = context.contentResolver.openInputStream(uri)
                        ?.bufferedReader(Charsets.UTF_8)
                        ?.use { it.readText() }
                        ?: throw IllegalStateException("Cannot read file")
                    repo.importDeckJson(raw).getOrThrow()
                }.onSuccess { count ->
                    snackbarHostState.showSnackbar("Imported $count chat(s) into Deck")
                }.onFailure {
                    snackbarHostState.showSnackbar("Import failed: ${it.message}")
                }
            }
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = { Text("Settings") },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("settings_back")) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        }
    ) { innerPadding ->
        LazyColumn(
            contentPadding = PaddingValues(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            // Appearance
            item {
                SettingsSectionCard(title = "Appearance & Density") {
                    Text("Theme", style = MaterialTheme.typography.labelMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        ThemeMode.entries.forEach { mode ->
                            FilterChip(
                                selected = settings.themeMode == mode,
                                onClick = { scope.launch { settingsRepo.setThemeMode(mode) } },
                                label = { Text(mode.name.lowercase().replaceFirstChar { it.uppercase() }) }
                            )
                        }
                    }

                    SettingsToggleRow(
                        title = "Dynamic theme (Material You)",
                        subtitle = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                            "Adapt accent colors from your device wallpaper"
                        } else {
                            "Requires Android 12+ (uses built-in palette on older versions)"
                        },
                        checked = settings.dynamicTheme,
                        onCheckedChange = { scope.launch { settingsRepo.setDynamicTheme(it) } }
                    )

                    Text(
                        text = "Font size: ${(settings.fontScale * 100).roundToInt()}%",
                        style = MaterialTheme.typography.labelMedium
                    )
                    Slider(
                        value = settings.fontScale,
                        onValueChange = { scope.launch { settingsRepo.setFontScale(it) } },
                        valueRange = 0.85f..1.30f
                    )

                    SettingsToggleRow(
                        title = "Compact card density",
                        subtitle = "Fit 6-8 collapsed cards on one screen",
                        checked = settings.compactDensity,
                        onCheckedChange = { scope.launch { settingsRepo.setCompactDensity(it) } }
                    )
                    SettingsToggleRow(
                        title = "Haptic feedback",
                        subtitle = "Subtle tick when swipe-to-quote triggers",
                        checked = settings.hapticsEnabled,
                        onCheckedChange = { scope.launch { settingsRepo.setHapticsEnabled(it) } }
                    )
                }
            }

            // Deck Behavior & Queue
            item {
                SettingsSectionCard(title = "Reply Queue & Sorting") {
                    Text("Sort mode", style = MaterialTheme.typography.labelMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(
                            SortMode.CUSTOM to "Custom",
                            SortMode.NEEDS_REPLY_FIRST to "Needs reply first",
                            SortMode.RECENT_ACTIVITY to "Recent"
                        ).forEach { (mode, label) ->
                            FilterChip(
                                selected = settings.sortMode == mode,
                                onClick = { scope.launch { settingsRepo.setSortMode(mode) } },
                                label = { Text(label) }
                            )
                        }
                    }

                    Text(
                        text = "Delay between quoted sends: ${settings.sendDelayMs} ms",
                        style = MaterialTheme.typography.labelMedium
                    )
                    Slider(
                        value = settings.sendDelayMs.toFloat(),
                        onValueChange = { scope.launch { settingsRepo.setSendDelayMs(it.toLong()) } },
                        valueRange = 600f..1200f
                    )

                    Text(
                        text = "Stored history per chat: ${settings.historyLimitPerChat} messages",
                        style = MaterialTheme.typography.labelMedium
                    )
                    Slider(
                        value = settings.historyLimitPerChat.toFloat(),
                        onValueChange = { scope.launch { settingsRepo.setHistoryLimit((it / 50f).roundToInt() * 50) } },
                        valueRange = 100f..1500f
                    )

                    SettingsToggleRow(
                        title = "Jump to next needs-reply card",
                        subtitle = "Scroll to the next unanswered card after sending",
                        checked = settings.jumpToNextNeedsReply,
                        onCheckedChange = { scope.launch { settingsRepo.setJumpToNextNeedsReply(it) } }
                    )
                }
            }

            // Security & Privacy
            item {
                SettingsSectionCard(title = "Privacy & Security") {
                    SettingsToggleRow(
                        title = "App lock (Biometric / PIN)",
                        subtitle = "Require device unlock when opening MultiChat Deck",
                        checked = settings.appLockEnabled,
                        onCheckedChange = { scope.launch { settingsRepo.setAppLockEnabled(it) } }
                    )
                    SettingsToggleRow(
                        title = "Hide content in recents",
                        subtitle = "Enables FLAG_SECURE to blank task switcher previews",
                        checked = settings.hideContentInRecents,
                        onCheckedChange = { scope.launch { settingsRepo.setHideContentInRecents(it) } }
                    )
                    SettingsToggleRow(
                        title = "Hide message text in notifications",
                        subtitle = "Mask message previews in any notifications shown by MultiChat Deck",
                        checked = settings.hideNotificationPreview,
                        onCheckedChange = { scope.launch { settingsRepo.setHideNotificationPreview(it) } }
                    )
                }
            }

            // Experimental Module & Overlay Hooks
            item {
                SettingsSectionCard(title = "Overlay & WhatsApp Hook Options") {
                    SettingsToggleRow(
                        title = "Floating bubble overlay",
                        subtitle = "Show a draggable bubble above other apps to jump into the Deck",
                        checked = settings.floatingBubbleEnabled,
                        onCheckedChange = { enabled ->
                            if (enabled && !Settings.canDrawOverlays(context)) {
                                scope.launch {
                                    snackbarHostState.showSnackbar("Grant Overlay permission in Setup Wizard first.")
                                }
                            } else {
                                scope.launch { settingsRepo.setFloatingBubbleEnabled(enabled) }
                            }
                        }
                    )
                    SettingsToggleRow(
                        title = "In-WhatsApp '+ Deck' button",
                        subtitle = "Show a compact '+ Deck' pill when you open any chat in WhatsApp to add it with one tap",
                        checked = settings.inWhatsAppAddButtonEnabled,
                        onCheckedChange = { enabled ->
                            if (enabled && !Settings.canDrawOverlays(context)) {
                                scope.launch {
                                    snackbarHostState.showSnackbar("Grant Overlay permission in Setup Wizard first.")
                                }
                            } else {
                                scope.launch { settingsRepo.setInWhatsAppAddButtonEnabled(enabled) }
                            }
                        }
                    )
                    SettingsToggleRow(
                        title = "WhatsApp long-press menu entry",
                        subtitle = "Add 'Add to MultiChat Deck' inside WhatsApp chat list context menu",
                        checked = settings.whatsappContextMenuHookEnabled,
                        onCheckedChange = { scope.launch { settingsRepo.setWhatsappContextMenuHookEnabled(it) } }
                    )
                    SettingsToggleRow(
                        title = "UI auto-send fallback (opens WhatsApp)",
                        subtitle = "Off by default: only enable if silent background bridge send is unavailable",
                        checked = settings.accessibilityAutoSendFallbackEnabled,
                        onCheckedChange = { scope.launch { settingsRepo.setAccessibilityAutoSendFallbackEnabled(it) } }
                    )
                }
            }

            // Global Quick Replies
            item {
                SettingsSectionCard(title = "Global Quick Replies") {
                    globalReplies.forEach { qr ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(qr.label, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                                Text(qr.body, style = MaterialTheme.typography.bodySmall)
                            }
                            IconButton(onClick = { scope.launch { repo.deleteQuickReply(qr.id) } }) {
                                Icon(Icons.Default.Delete, contentDescription = "Delete quick reply")
                            }
                        }
                    }
                    OutlinedTextField(
                        value = newQrLabel,
                        onValueChange = { newQrLabel = it },
                        label = { Text("Label") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = newQrBody,
                        onValueChange = { newQrBody = it },
                        label = { Text("Quick reply text") },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Button(
                        onClick = {
                            scope.launch {
                                repo.addQuickReply(null, newQrLabel, newQrBody)
                                newQrLabel = ""
                                newQrBody = ""
                            }
                        },
                        enabled = newQrBody.isNotBlank()
                    ) {
                        Text("Add global quick reply")
                    }
                }
            }

            // Backup & Danger Zone
            item {
                SettingsSectionCard(title = "Backup & Deck Management") {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = { exportLauncher.launch("multichat_deck_backup.json") },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.Upload, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text("Export JSON")
                        }
                        OutlinedButton(
                            onClick = { importLauncher.launch(arrayOf("application/json", "*/*")) },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.Download, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text("Import JSON")
                        }
                    }

                    Button(
                        onClick = {
                            removeAllDeleteHistory = false
                            showRemoveAllDialog = true
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("remove_all_button")
                    ) {
                        Text("Remove all chats from Deck")
                    }
                }
            }
        }
    }

    if (showRemoveAllDialog) {
        AlertDialog(
            onDismissRequest = { showRemoveAllDialog = false },
            title = { Text("Remove all chats from Deck?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("This clears your MultiChat Deck cards. WhatsApp data is never modified.")
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(
                            checked = removeAllDeleteHistory,
                            onCheckedChange = { removeAllDeleteHistory = it }
                        )
                        Text(
                            "Also delete locally cached message history",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        scope.launch {
                            repo.removeAllChats(removeAllDeleteHistory)
                            showRemoveAllDialog = false
                            snackbarHostState.showSnackbar("All deck cards removed")
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    Text("Remove all")
                }
            },
            dismissButton = {
                TextButton(onClick = { showRemoveAllDialog = false }) { Text("Cancel") }
            }
        )
    }
}

@Composable
private fun SettingsSectionCard(
    title: String,
    content: @Composable () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 1.dp,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(14.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary
            )
            content()
        }
    }
}

@Composable
private fun SettingsToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(8.dp))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

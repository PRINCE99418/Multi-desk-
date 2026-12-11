package com.multichat.deck.ui.screens

import android.Manifest
import android.content.Intent
import android.net.Uri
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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.multichat.deck.root.RootShellHelper
import com.multichat.deck.ui.theme.AmberNeedsReply
import com.multichat.deck.ui.theme.EmeraldPrimary
import com.multichat.deck.ui.viewmodel.SetupDiagnosticsViewModel

private data class WizardRow(
    val id: String,
    val title: String,
    val subtitle: String,
    val ok: Boolean,
    val fixLabel: String,
    val onFix: () -> Unit
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SetupWizardScreen(
    viewModel: SetupDiagnosticsViewModel,
    onBack: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current

    BackHandler { onBack() }

    LaunchedEffect(Unit) {
        viewModel.refreshAllChecks()
    }

    val contactsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) {
        viewModel.refreshAllChecks()
    }

    val rows = listOf(
        WizardRow(
            id = "root",
            title = "Root granted (Magisk / libsu)",
            subtitle = "Needed for read-only msgstore.db snapshot, appops, and MIUI freeform commands.",
            ok = state.rootGranted,
            fixLabel = "Check Root",
            onFix = { viewModel.fixRootAccess() }
        ),
        WizardRow(
            id = "restricted",
            title = "Allow restricted settings",
            subtitle = "Runs root: appops set com.multichat.deck ACCESS_RESTRICTED_SETTINGS allow",
            ok = state.restrictedSettingsAllowed,
            fixLabel = "Fix",
            onFix = { viewModel.fixRestrictedSettings() }
        ),
        WizardRow(
            id = "notif",
            title = "Notification access (fallback)",
            subtitle = "Allows MultiChatNotificationListener to bridge notifications & RemoteInput.",
            ok = state.notificationAccessEnabled,
            fixLabel = "Open",
            onFix = {
                context.startActivity(
                    Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        ),
        WizardRow(
            id = "accessibility",
            title = "Accessibility service (fallback)",
            subtitle = "Enables ChatWatcherService for fallback chat tracking.",
            ok = state.accessibilityServiceEnabled,
            fixLabel = "Open",
            onFix = {
                context.startActivity(
                    Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        ),
        WizardRow(
            id = "module_active",
            title = "LSPosed module active",
            subtitle = buildString {
                val waSt = state.bridgeStatuses[com.multichat.deck.data.model.WhatsAppPackages.WHATSAPP]
                val w4bSt = state.bridgeStatuses[com.multichat.deck.data.model.WhatsAppPackages.WHATSAPP_BUSINESS]
                val parts = mutableListOf<String>()
                if (state.waInfo.installed) {
                    parts += if (waSt?.moduleActive == true) "WA: Active" else "WA: ${waSt?.lastError ?: "Inactive"}"
                }
                if (state.w4bInfo.installed) {
                    parts += if (w4bSt?.moduleActive == true) "Business: Active" else "Business: ${w4bSt?.lastError ?: "Inactive"}"
                }
                if (parts.isEmpty()) {
                    append("Enable MultiChat Deck in LSPosed Manager; Ping auto-wakes WhatsApp in background when Root is granted.")
                } else {
                    append(parts.joinToString("\n"))
                }
            },
            ok = state.moduleActive,
            fixLabel = "Ping",
            onFix = { viewModel.pingAndVerifyModule() }
        ),
        WizardRow(
            id = "scope",
            title = "LSPosed scope selected",
            subtitle = buildString {
                val waSt = state.bridgeStatuses[com.multichat.deck.data.model.WhatsAppPackages.WHATSAPP]
                val w4bSt = state.bridgeStatuses[com.multichat.deck.data.model.WhatsAppPackages.WHATSAPP_BUSINESS]
                val activeList = mutableListOf<String>()
                if (waSt?.moduleActive == true || waSt?.scopeDetected == true) activeList += "com.whatsapp"
                if (w4bSt?.moduleActive == true || w4bSt?.scopeDetected == true) activeList += "com.whatsapp.w4b"
                if (activeList.isNotEmpty()) {
                    append("Hooked scope confirmed: ${activeList.joinToString(", ")}")
                } else {
                    append("Select com.whatsapp / com.whatsapp.w4b in LSPosed module scope, force stop WhatsApp, and tap Verify.")
                }
            },
            ok = state.scopeDetected,
            fixLabel = "Verify",
            onFix = { viewModel.pingAndVerifyModule() }
        ),
        WizardRow(
            id = "overlay",
            title = "Display over other apps (overlay)",
            subtitle = "Required for optional floating MultiChat Deck bubble.",
            ok = state.overlayGranted,
            fixLabel = "Grant",
            onFix = {
                context.startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:${context.packageName}")
                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        ),
        WizardRow(
            id = "contacts",
            title = "Contacts permission",
            subtitle = "Used only for the Contacts tab in the Add Chat picker.",
            ok = state.contactsGranted,
            fixLabel = "Grant",
            onFix = { contactsLauncher.launch(Manifest.permission.READ_CONTACTS) }
        ),
        WizardRow(
            id = "battery",
            title = "Battery optimization off",
            subtitle = "Prevents MIUI from killing the real-time bridge and queue.",
            ok = state.batteryOptimizationOff,
            fixLabel = "Fix",
            onFix = {
                if (state.rootGranted) {
                    viewModel.fixBatteryOptimizationViaRoot()
                } else {
                    context.startActivity(
                        Intent(
                            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                            Uri.parse("package:${context.packageName}")
                        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }
            }
        ),
        WizardRow(
            id = "autostart",
            title = "MIUI Autostart enabled",
            subtitle = "Allows background IPC and floating overlay across reboots on MIUI 14.",
            ok = state.miuiAutostartOk,
            fixLabel = "Fix",
            onFix = { viewModel.fixMiuiAutostart() }
        ),
        WizardRow(
            id = "recents",
            title = "App locked in MIUI Recents",
            subtitle = "Open Recents, long-press MultiChat Deck card, and tap the Lock icon.",
            ok = state.recentsLockedHintSeen,
            fixLabel = "Confirm",
            onFix = {
                RootShellHelper.openMiuiAutostartIntent(context)
                viewModel.markRecentsLockedConfirmed()
            }
        )
    )

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Setup Wizard") },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("setup_back")) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    IconButton(onClick = { viewModel.refreshAllChecks() }, modifier = Modifier.testTag("setup_refresh")) {
                        Icon(Icons.Default.Refresh, contentDescription = "Refresh checks")
                    }
                }
            )
        }
    ) { innerPadding ->
        LazyColumn(
            contentPadding = PaddingValues(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            if (!state.lastActionError.isNullOrBlank()) {
                item {
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = state.lastActionError ?: "",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                }
            }

            items(rows, key = { it.id }) { row ->
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surface,
                    tonalElevation = 1.dp,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp)
                    ) {
                        Icon(
                            imageVector = if (row.ok) Icons.Default.CheckCircle else Icons.Default.Cancel,
                            contentDescription = if (row.ok) "Passed" else "Pending",
                            tint = if (row.ok) EmeraldPrimary else AmberNeedsReply,
                            modifier = Modifier.size(24.dp)
                        )
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = row.title,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = row.subtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        Column(
                            horizontalAlignment = Alignment.End,
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            if (row.ok) {
                                OutlinedButton(onClick = row.onFix) {
                                    Text("Recheck")
                                }
                            } else {
                                Button(
                                    onClick = row.onFix,
                                    modifier = Modifier.testTag("wizard_fix_${row.id}")
                                ) {
                                    Text(row.fixLabel)
                                }
                            }
                            if (row.id == "module_active" && state.rootGranted && (state.waInfo.installed || state.w4bInfo.installed)) {
                                OutlinedButton(
                                    onClick = { viewModel.restartWhatsAppBridge() },
                                    enabled = !state.restartingBridge,
                                    modifier = Modifier.testTag("wizard_restart_wa")
                                ) {
                                    Text(if (state.restartingBridge) "Restarting..." else "Restart WA")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

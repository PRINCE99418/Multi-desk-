package com.multichat.deck.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import com.multichat.deck.data.model.WhatsAppPackages
import com.multichat.deck.ui.theme.AmberNeedsReply
import com.multichat.deck.ui.theme.EmeraldPrimary
import com.multichat.deck.ui.viewmodel.SetupDiagnosticsViewModel
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DiagnosticsScreen(
    viewModel: SetupDiagnosticsViewModel,
    onBack: () -> Unit
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    var ownPhone by remember { mutableStateOf("") }
    var testPkg by remember { mutableStateOf(WhatsAppPackages.WHATSAPP) }

    BackHandler { onBack() }

    LaunchedEffect(Unit) {
        viewModel.refreshAllChecks()
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = { Text("Bridge Diagnostics") },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("diag_back")) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    IconButton(onClick = { viewModel.pingAndVerifyModule() }) {
                        Icon(Icons.Default.Refresh, contentDescription = "Refresh")
                    }
                    IconButton(onClick = {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        val dump = buildString {
                            appendLine("=== MultiChat Deck v${com.multichat.deck.BuildConfig.VERSION_NAME} (${com.multichat.deck.BuildConfig.VERSION_CODE}) Diagnostics ===")
                            appendLine("Module active: ${state.moduleActive}")
                            appendLine("WA: ${state.waInfo.versionName} (${state.waInfo.versionCode})")
                            appendLine("W4B: ${state.w4bInfo.versionName} (${state.w4bInfo.versionCode})")
                            state.bridgeStatuses.forEach { (pkg, st) ->
                                appendLine("[$pkg] active=${st.moduleActive} cache=${st.dexkitCacheVersion} error=${st.lastError ?: "none"}")
                                st.hooks.forEach { (k, v) -> appendLine("  hook $k = $v") }
                            }
                            appendLine("=== Last ${state.bridgeLogs.size} events ===")
                            state.bridgeLogs.forEach { log ->
                                appendLine("${log.timestamp} [${log.source}] ${log.eventType}: ${log.summary}")
                            }
                        }
                        cm.setPrimaryClip(ClipData.newPlainText("MultiChat Deck Logs", dump))
                        scope.launch { snackbarHostState.showSnackbar("Copied diagnostics & logs to clipboard") }
                    }, modifier = Modifier.testTag("copy_logs_button")) {
                        Icon(Icons.Default.ContentCopy, contentDescription = "Copy logs")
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
            // Module & App Versions Card
            item {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surface,
                    tonalElevation = 1.dp,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.padding(12.dp)
                    ) {
                        Text(
                            text = "Module & Target Apps · v${com.multichat.deck.BuildConfig.VERSION_NAME}",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "Module Status: ${if (state.moduleActive) "ACTIVE" else "INACTIVE (enable in LSPosed & reopen WA)"}",
                            style = MaterialTheme.typography.bodySmall,
                            color = if (state.moduleActive) EmeraldPrimary else AmberNeedsReply
                        )
                        Text(
                            text = "WhatsApp: ${state.waInfo.versionName} (code ${state.waInfo.versionCode})",
                            style = MaterialTheme.typography.labelMedium
                        )
                        Text(
                            text = "WhatsApp Business: ${state.w4bInfo.versionName} (code ${state.w4bInfo.versionCode})",
                            style = MaterialTheme.typography.labelMedium
                        )
                        if (state.rootGranted && (state.waInfo.installed || state.w4bInfo.installed)) {
                            Spacer(Modifier.height(4.dp))
                            OutlinedButton(
                                onClick = { viewModel.restartWhatsAppBridge() },
                                enabled = !state.restartingBridge,
                                modifier = Modifier.testTag("diag_restart_all_wa")
                            ) {
                                Text(
                                    if (state.restartingBridge) "Restarting WhatsApp..." else "Restart WA & Reload Hooks (Root)"
                                )
                            }
                        }
                    }
                }
            }

            // Per-package DexKit Hook Matrix
            items(state.bridgeStatuses.values.toList(), key = { it.packageName }) { pkgStatus ->
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surface,
                    tonalElevation = 1.dp,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier.padding(12.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = "${WhatsAppPackages.label(pkgStatus.packageName)} (${pkgStatus.packageName})",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.weight(1f)
                            )
                            if (state.rootGranted) {
                                OutlinedButton(
                                    onClick = { viewModel.restartWhatsAppBridge(pkgStatus.packageName) },
                                    enabled = !state.restartingBridge,
                                    modifier = Modifier.testTag("diag_restart_${pkgStatus.packageName}")
                                ) {
                                    Text(if (state.restartingBridge) "..." else "Restart")
                                }
                            }
                        }
                        Text(
                            text = if (pkgStatus.moduleActive) {
                                "Bridge: CONNECTED · DexKit Cache: ${pkgStatus.dexkitCacheVersion}"
                            } else {
                                "Bridge: INACTIVE · ${pkgStatus.lastError ?: "Not pinged yet"}"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = if (pkgStatus.moduleActive) EmeraldPrimary else MaterialTheme.colorScheme.error
                        )
                        if (pkgStatus.hooks.isEmpty()) {
                            Text(
                                text = "No hook report received yet.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else {
                            pkgStatus.hooks.forEach { (hookName, status) ->
                                val ok = status.startsWith("found")
                                Row(
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(hookName, style = MaterialTheme.typography.labelMedium)
                                    Text(
                                        text = status,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = if (ok) EmeraldPrimary else MaterialTheme.colorScheme.error
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Test Actions
            item {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surface,
                    tonalElevation = 1.dp,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.padding(12.dp)
                    ) {
                        Text("Diagnostic Tests", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(
                                selected = testPkg == WhatsAppPackages.WHATSAPP,
                                onClick = { testPkg = WhatsAppPackages.WHATSAPP },
                                label = { Text("WhatsApp") }
                            )
                            FilterChip(
                                selected = testPkg == WhatsAppPackages.WHATSAPP_BUSINESS,
                                onClick = { testPkg = WhatsAppPackages.WHATSAPP_BUSINESS },
                                label = { Text("Business") }
                            )
                        }
                        OutlinedTextField(
                            value = ownPhone,
                            onValueChange = { ownPhone = it },
                            label = { Text("Own number with country code (e.g. 923001234567)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = { viewModel.runTestSend(testPkg, ownPhone) },
                                modifier = Modifier.testTag("test_send_own_button")
                            ) {
                                Text("Test send")
                            }
                            OutlinedButton(
                                onClick = { viewModel.runFreeformCapabilityTest() },
                                modifier = Modifier.testTag("test_freeform_button")
                            ) {
                                Text("Test MIUI freeform")
                            }
                        }
                        if (!state.testSendOutput.isNullOrBlank()) {
                            Text(state.testSendOutput!!, style = MaterialTheme.typography.labelMedium)
                        }
                        if (!state.freeformProbeOutput.isNullOrBlank()) {
                            Text(state.freeformProbeOutput!!, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }

            // Last 50 Bridge Events Header
            item {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "Last ${state.bridgeLogs.size} Bridge Events",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    IconButton(onClick = { viewModel.clearLogs() }) {
                        Icon(Icons.Default.DeleteSweep, contentDescription = "Clear logs")
                    }
                }
            }

            if (state.bridgeLogs.isEmpty()) {
                item {
                    Text(
                        text = "No bridge events recorded yet.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                items(state.bridgeLogs, key = { it.id }) { log ->
                    val ts = remember(log.timestamp) {
                        SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(log.timestamp))
                    }
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(8.dp)) {
                            Text(
                                text = "$ts · ${log.source} · ${log.eventType}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(log.summary, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }
    }
}

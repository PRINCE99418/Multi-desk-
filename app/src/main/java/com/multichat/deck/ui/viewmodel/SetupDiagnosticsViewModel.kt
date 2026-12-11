package com.multichat.deck.ui.viewmodel

import android.app.Application
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.multichat.deck.MultiChatApp
import com.multichat.deck.bridge.BridgeSockets
import com.multichat.deck.bridge.BridgeStatusStore
import com.multichat.deck.bridge.PackageBridgeStatus
import com.multichat.deck.data.db.BridgeLogEntity
import com.multichat.deck.data.model.WhatsAppPackages
import com.multichat.deck.data.repo.ContactsHelper
import com.multichat.deck.root.RootShellHelper
import com.multichat.deck.service.AccessibilityBridgeStatus
import com.multichat.deck.service.NotificationReplyBridge
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class WizardItemStatus(
    val id: String,
    val title: String,
    val description: String,
    val passed: Boolean,
    val errorText: String? = null
)

data class InstalledWaInfo(
    val packageName: String,
    val installed: Boolean,
    val versionName: String,
    val versionCode: Long
)

data class SetupDiagnosticsUiState(
    val rootGranted: Boolean = false,
    val restrictedSettingsAllowed: Boolean = false,
    val notificationAccessEnabled: Boolean = false,
    val accessibilityServiceEnabled: Boolean = false,
    val moduleActive: Boolean = false,
    val scopeDetected: Boolean = false,
    val overlayGranted: Boolean = false,
    val contactsGranted: Boolean = false,
    val batteryOptimizationOff: Boolean = false,
    val miuiAutostartOk: Boolean = false,
    val recentsLockedHintSeen: Boolean = false,
    val lastActionError: String? = null,
    val waInfo: InstalledWaInfo = InstalledWaInfo(WhatsAppPackages.WHATSAPP, false, "Not installed", 0L),
    val w4bInfo: InstalledWaInfo = InstalledWaInfo(WhatsAppPackages.WHATSAPP_BUSINESS, false, "Not installed", 0L),
    val bridgeStatuses: Map<String, PackageBridgeStatus> = emptyMap(),
    val bridgeLogs: List<BridgeLogEntity> = emptyList(),
    val testSendOutput: String? = null,
    val freeformProbeOutput: String? = null,
    val restartingBridge: Boolean = false
)

class SetupDiagnosticsViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as MultiChatApp
    private val repo = app.repository

    private val _baseState = MutableStateFlow(SetupDiagnosticsUiState())
    val uiState: StateFlow<SetupDiagnosticsUiState> = combine(
        _baseState,
        BridgeStatusStore.statuses,
        repo.bridgeLogsFlow,
        NotificationReplyBridge.listenerConnected,
        AccessibilityBridgeStatus.connected
    ) { base, statuses, logs, notifConnected, accConnected ->
        val waSt = statuses[WhatsAppPackages.WHATSAPP]
        val w4bSt = statuses[WhatsAppPackages.WHATSAPP_BUSINESS]
        val waActive = waSt?.moduleActive == true
        val w4bActive = w4bSt?.moduleActive == true
        val scopeOk = waActive || w4bActive ||
            waSt?.scopeDetected == true || w4bSt?.scopeDetected == true
        base.copy(
            moduleActive = waActive || w4bActive,
            scopeDetected = scopeOk,
            notificationAccessEnabled = base.notificationAccessEnabled || notifConnected,
            accessibilityServiceEnabled = base.accessibilityServiceEnabled || accConnected,
            bridgeStatuses = statuses,
            bridgeLogs = logs
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = SetupDiagnosticsUiState()
    )

    init {
        refreshAllChecks()
    }

    fun refreshAllChecks(showPingDiagnosticBanner: Boolean = false) {
        viewModelScope.launch {
            val root = RootShellHelper.isRootGranted()
            val restricted = if (root) RootShellHelper.isRestrictedSettingsAllowed() else false
            val notif = isNotificationListenerEnabled()
            val acc = AccessibilityBridgeStatus.connected.value || isAccessibilitySettingEnabled()
            val overlay = Settings.canDrawOverlays(app)
            val contacts = ContactsHelper.hasContactsPermission(app)
            val batteryOff = RootShellHelper.isBatteryOptimizationDisabled(app)
            val autostart = if (root) {
                val r = RootShellHelper.checkMiuiAutostartStatus(app)
                r.ok && r.stdout.contains("allow", ignoreCase = true)
            } else {
                false
            }
            val waInfo = queryPackageInfo(WhatsAppPackages.WHATSAPP)
            val w4bInfo = queryPackageInfo(WhatsAppPackages.WHATSAPP_BUSINESS)

            val pingErrors = mutableListOf<String>()
            if (waInfo.installed) {
                probeAndSyncPackage(WhatsAppPackages.WHATSAPP, root)?.let { pingErrors.add(it) }
            }
            if (w4bInfo.installed) {
                probeAndSyncPackage(WhatsAppPackages.WHATSAPP_BUSINESS, root)?.let { pingErrors.add(it) }
            }

            _baseState.update { prev ->
                val bannerError = if (showPingDiagnosticBanner) {
                    if (pingErrors.isEmpty() && (waInfo.installed || w4bInfo.installed)) {
                        null
                    } else if (!waInfo.installed && !w4bInfo.installed) {
                        "Neither WhatsApp nor WhatsApp Business is installed."
                    } else {
                        pingErrors.joinToString("\n")
                    }
                } else {
                    prev.lastActionError
                }
                prev.copy(
                    rootGranted = root,
                    restrictedSettingsAllowed = restricted,
                    notificationAccessEnabled = notif,
                    accessibilityServiceEnabled = acc,
                    overlayGranted = overlay,
                    contactsGranted = contacts,
                    batteryOptimizationOff = batteryOff,
                    miuiAutostartOk = autostart,
                    waInfo = waInfo,
                    w4bInfo = w4bInfo,
                    lastActionError = bannerError
                )
            }
        }
    }

    fun pingAndVerifyModule() {
        refreshAllChecks(showPingDiagnosticBanner = true)
    }

    fun restartWhatsAppBridge(targetPkg: String? = null) {
        viewModelScope.launch {
            if (!RootShellHelper.isRootGranted()) {
                _baseState.update {
                    it.copy(lastActionError = "Root access is required to restart WhatsApp automatically.")
                }
                return@launch
            }
            _baseState.update { it.copy(restartingBridge = true, lastActionError = null) }
            val waInfo = queryPackageInfo(WhatsAppPackages.WHATSAPP)
            val w4bInfo = queryPackageInfo(WhatsAppPackages.WHATSAPP_BUSINESS)
            val targets = if (targetPkg != null) {
                listOf(targetPkg)
            } else {
                buildList {
                    if (waInfo.installed) add(WhatsAppPackages.WHATSAPP)
                    if (w4bInfo.installed) add(WhatsAppPackages.WHATSAPP_BUSINESS)
                }
            }

            for (pkg in targets) {
                RootShellHelper.forceRestartWhatsAppBackground(pkg)
                repeat(12) {
                    delay(350L)
                    val ping = repo.socketBridgeClient.pingAndSyncStatus(pkg)
                    if (ping.ok) {
                        val report = ping.statusJson?.let {
                            com.multichat.deck.bridge.BridgeEvent.fromJson(it) as? com.multichat.deck.bridge.BridgeEvent.HookStatusReport
                        }
                        if (report?.dexkitCacheVersion !in setOf("initializing...", "scanning...")) {
                            return@repeat
                        }
                    }
                }
            }
            _baseState.update { it.copy(restartingBridge = false) }
            refreshAllChecks(showPingDiagnosticBanner = true)
        }
    }

    fun launchTargetApp(pkg: String) {
        val intent = app.packageManager.getLaunchIntentForPackage(pkg)?.apply {
            addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        } ?: return
        runCatching { app.startActivity(intent) }
    }

    private suspend fun probeAndSyncPackage(pkg: String, rootGranted: Boolean): String? {
        val label = WhatsAppPackages.label(pkg)
        var ping = repo.socketBridgeClient.pingAndSyncStatus(pkg)
        if (ping.ok) return null

        if (rootGranted) {
            var pid = RootShellHelper.getProcessPid(pkg)
            if (pid == null) {
                if (RootShellHelper.wakeWhatsAppBackground(pkg)) {
                    repeat(7) {
                        delay(250L)
                        ping = repo.socketBridgeClient.pingAndSyncStatus(pkg)
                        if (ping.ok) return null
                    }
                    pid = RootShellHelper.getProcessPid(pkg)
                }
            } else {
                // Process might be finishing Application.onCreate; quick retry once
                delay(250L)
                ping = repo.socketBridgeClient.pingAndSyncStatus(pkg)
                if (ping.ok) return null
            }

            val kernelSock = RootShellHelper.isBridgeSocketListeningInKernel(BridgeSockets.socketNameFor(pkg))
            val mapped = if (pid != null) RootShellHelper.isModuleMappedInProcess(pid) else false
            val lspdScope = RootShellHelper.isScopeConfiguredInLspd(pkg)
            val prevScope = BridgeStatusStore.statuses.value[pkg]?.scopeDetected

            val resolvedScope: Boolean? = when {
                mapped || kernelSock -> true
                lspdScope != null -> lspdScope
                pid == null && prevScope == true -> true
                pid != null && !mapped -> false
                else -> prevScope
            }

            val detailedError = when {
                pid == null -> "$label process is sleeping (could not auto-wake in background). Open $label once or keep Root DB sync active."
                kernelSock || mapped -> "$label has MultiChat Deck injected (PID $pid) but Binder bridge has not registered yet — force-stop $label once and reopen (or tap Ping again)."
                lspdScope == false -> "$label is running (PID $pid) WITHOUT MultiChat Deck — enable MultiChat Deck + $pkg scope in LSPosed Manager & force-stop $label."
                else -> "$label is running (PID $pid) without bridge active — check LSPosed scope for $pkg, force-stop $label, and reopen it."
            }
            BridgeStatusStore.markPingFailure(
                pkg = pkg,
                error = detailedError,
                scopeDetected = resolvedScope,
                processRunning = (pid != null)
            )
            return detailedError
        }

        val fallbackErr = "$label: ${ping.error ?: "Not active (grant root or open $label after enabling LSPosed scope)"}"
        BridgeStatusStore.markPingFailure(pkg, fallbackErr)
        return fallbackErr
    }

    fun fixRootAccess() {
        viewModelScope.launch {
            val ok = RootShellHelper.isRootGranted()
            _baseState.update {
                it.copy(
                    rootGranted = ok,
                    lastActionError = if (ok) null else "Root denied. Grant superuser access to MultiChat Deck in Magisk."
                )
            }
            refreshAllChecks()
        }
    }

    fun fixRestrictedSettings() {
        viewModelScope.launch {
            val res = RootShellHelper.allowRestrictedSettings()
            _baseState.update {
                it.copy(
                    lastActionError = if (res.ok) null else "appops failed: ${res.stderr.ifBlank { res.stdout }}"
                )
            }
            refreshAllChecks()
        }
    }

    fun fixBatteryOptimizationViaRoot() {
        viewModelScope.launch {
            val res = RootShellHelper.disableBatteryOptimizationViaRoot(app)
            _baseState.update {
                it.copy(
                    lastActionError = if (res.ok) null else "Battery whitelist failed: ${res.stderr}"
                )
            }
            refreshAllChecks()
        }
    }

    fun fixMiuiAutostart() {
        viewModelScope.launch {
            val res = RootShellHelper.enableMiuiAutostartViaRoot(app)
            if (!res.ok) {
                RootShellHelper.openMiuiAutostartIntent(app)
                _baseState.update {
                    it.copy(lastActionError = "Opened MIUI Autostart settings (root op code fallback: ${res.stderr})")
                }
            } else {
                _baseState.update { it.copy(lastActionError = null) }
            }
            refreshAllChecks()
        }
    }

    fun markRecentsLockedConfirmed() {
        _baseState.update { it.copy(recentsLockedHintSeen = true) }
    }

    fun runTestSend(pkg: String, ownPhone: String) {
        viewModelScope.launch {
            _baseState.update { it.copy(testSendOutput = "Sending test message...") }
            val out = repo.sendTestMessageToOwnNumber(pkg, ownPhone)
            _baseState.update { it.copy(testSendOutput = out) }
        }
    }

    fun runFreeformCapabilityTest() {
        viewModelScope.launch {
            _baseState.update { it.copy(freeformProbeOutput = "Probing MIUI freeform windowing...") }
            val report = RootShellHelper.testMiuiFreeformSupport()
            _baseState.update { it.copy(freeformProbeOutput = report) }
        }
    }

    fun clearLogs() {
        viewModelScope.launch { repo.clearBridgeLogs() }
    }

    private fun isNotificationListenerEnabled(): Boolean {
        val enabled = Settings.Secure.getString(
            app.contentResolver,
            "enabled_notification_listeners"
        ) ?: return false
        return enabled.contains(app.packageName)
    }

    private fun isAccessibilitySettingEnabled(): Boolean {
        val enabled = Settings.Secure.getString(
            app.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: return false
        return enabled.contains(app.packageName)
    }

    private fun queryPackageInfo(pkg: String): InstalledWaInfo {
        return runCatching {
            val info = app.packageManager.getPackageInfo(pkg, 0)
            @Suppress("DEPRECATION")
            val vc = if (android.os.Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
            InstalledWaInfo(pkg, true, info.versionName ?: "unknown", vc)
        }.getOrElse {
            InstalledWaInfo(pkg, false, "Not installed", 0L)
        }
    }
}

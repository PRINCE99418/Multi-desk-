package com.multichat.deck.bridge

import com.multichat.deck.data.model.WhatsAppPackages
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

data class PackageBridgeStatus(
    val packageName: String,
    val moduleActive: Boolean = false,
    val scopeDetected: Boolean? = null,
    val processRunning: Boolean = false,
    val versionName: String = "Not detected",
    val versionCode: Long = 0L,
    val dexkitCacheVersion: String = "none",
    val hooks: Map<String, String> = emptyMap(),
    val lastHeartbeatMs: Long = 0L,
    val lastRealtimeMessageMs: Long = 0L,
    val lastError: String? = null
)

object BridgeEventBus {
    private val _events = MutableSharedFlow<BridgeEvent>(extraBufferCapacity = 128)
    val events: SharedFlow<BridgeEvent> = _events.asSharedFlow()

    private val _syncTriggers = MutableSharedFlow<String>(extraBufferCapacity = 32)
    val syncTriggers: SharedFlow<String> = _syncTriggers.asSharedFlow()

    fun tryEmit(event: BridgeEvent) {
        _events.tryEmit(event)
    }

    fun requestImmediateSync(pkg: String) {
        _syncTriggers.tryEmit(pkg)
    }
}

object BridgeStatusStore {
    private val _statuses = MutableStateFlow(
        mapOf(
            WhatsAppPackages.WHATSAPP to PackageBridgeStatus(WhatsAppPackages.WHATSAPP),
            WhatsAppPackages.WHATSAPP_BUSINESS to PackageBridgeStatus(WhatsAppPackages.WHATSAPP_BUSINESS)
        )
    )
    val statuses: StateFlow<Map<String, PackageBridgeStatus>> = _statuses.asStateFlow()

    fun updateFromReport(report: BridgeEvent.HookStatusReport) {
        val current = _statuses.value.toMutableMap()
        val prev = current[report.pkg] ?: PackageBridgeStatus(report.pkg)
        current[report.pkg] = prev.copy(
            moduleActive = report.moduleActive,
            scopeDetected = if (report.moduleActive) true else prev.scopeDetected,
            processRunning = if (report.moduleActive) true else prev.processRunning,
            versionName = report.versionName,
            versionCode = report.versionCode,
            dexkitCacheVersion = report.dexkitCacheVersion,
            hooks = report.hooks,
            lastHeartbeatMs = report.timestamp,
            lastError = null
        )
        _statuses.value = current
    }

    fun hydrateHistoricalReport(report: BridgeEvent.HookStatusReport) {
        val current = _statuses.value.toMutableMap()
        val prev = current[report.pkg] ?: PackageBridgeStatus(report.pkg)
        if (prev.lastHeartbeatMs >= report.timestamp) return
        current[report.pkg] = prev.copy(
            scopeDetected = prev.scopeDetected ?: true,
            versionName = report.versionName,
            versionCode = report.versionCode,
            dexkitCacheVersion = report.dexkitCacheVersion,
            hooks = if (prev.hooks.isEmpty()) report.hooks else prev.hooks,
            lastHeartbeatMs = report.timestamp
        )
        _statuses.value = current
    }

    fun updateDiagnostics(pkg: String, scopeDetected: Boolean?, processRunning: Boolean) {
        val current = _statuses.value.toMutableMap()
        val prev = current[pkg] ?: PackageBridgeStatus(pkg)
        current[pkg] = prev.copy(
            scopeDetected = scopeDetected ?: prev.scopeDetected,
            processRunning = processRunning
        )
        _statuses.value = current
    }

    fun markHeartbeat(pkg: String) {
        val current = _statuses.value.toMutableMap()
        val prev = current[pkg] ?: PackageBridgeStatus(pkg)
        current[pkg] = prev.copy(
            moduleActive = true,
            scopeDetected = true,
            processRunning = true,
            lastHeartbeatMs = System.currentTimeMillis(),
            lastError = null
        )
        _statuses.value = current
    }

    fun markRealtimeMessage(pkg: String) {
        val now = System.currentTimeMillis()
        val current = _statuses.value.toMutableMap()
        val prev = current[pkg] ?: PackageBridgeStatus(pkg)
        current[pkg] = prev.copy(
            moduleActive = true,
            scopeDetected = true,
            processRunning = true,
            lastHeartbeatMs = now,
            lastRealtimeMessageMs = now,
            lastError = null
        )
        _statuses.value = current
    }

    fun markPingFailure(
        pkg: String,
        error: String,
        scopeDetected: Boolean? = null,
        processRunning: Boolean = false
    ) {
        val current = _statuses.value.toMutableMap()
        val prev = current[pkg] ?: PackageBridgeStatus(pkg)
        current[pkg] = prev.copy(
            moduleActive = false,
            scopeDetected = scopeDetected ?: prev.scopeDetected,
            processRunning = processRunning,
            lastError = error
        )
        _statuses.value = current
    }

    fun isAnyModuleActive(): Boolean {
        return _statuses.value.values.any { it.moduleActive }
    }
}

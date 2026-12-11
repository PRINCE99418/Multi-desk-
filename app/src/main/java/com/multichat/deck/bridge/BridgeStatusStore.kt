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
    val versionName: String = "Not detected",
    val versionCode: Long = 0L,
    val dexkitCacheVersion: String = "none",
    val hooks: Map<String, String> = emptyMap(),
    val lastHeartbeatMs: Long = 0L,
    val lastError: String? = null
)

object BridgeEventBus {
    private val _events = MutableSharedFlow<BridgeEvent>(extraBufferCapacity = 128)
    val events: SharedFlow<BridgeEvent> = _events.asSharedFlow()

    fun tryEmit(event: BridgeEvent) {
        _events.tryEmit(event)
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
        current[report.pkg] = PackageBridgeStatus(
            packageName = report.pkg,
            moduleActive = report.moduleActive,
            versionName = report.versionName,
            versionCode = report.versionCode,
            dexkitCacheVersion = report.dexkitCacheVersion,
            hooks = report.hooks,
            lastHeartbeatMs = report.timestamp,
            lastError = null
        )
        _statuses.value = current
    }

    fun markHeartbeat(pkg: String) {
        val current = _statuses.value.toMutableMap()
        val prev = current[pkg] ?: PackageBridgeStatus(pkg)
        current[pkg] = prev.copy(
            moduleActive = true,
            lastHeartbeatMs = System.currentTimeMillis(),
            lastError = null
        )
        _statuses.value = current
    }

    fun markPingFailure(pkg: String, error: String) {
        val current = _statuses.value.toMutableMap()
        val prev = current[pkg] ?: PackageBridgeStatus(pkg)
        current[pkg] = prev.copy(
            moduleActive = false,
            lastError = error
        )
        _statuses.value = current
    }

    fun isAnyModuleActive(): Boolean {
        return _statuses.value.values.any { it.moduleActive }
    }
}

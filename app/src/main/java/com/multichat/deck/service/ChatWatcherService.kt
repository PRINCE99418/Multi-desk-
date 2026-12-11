package com.multichat.deck.service

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent
import com.multichat.deck.data.model.WhatsAppPackages
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

object AccessibilityBridgeStatus {
    private val _connected = MutableStateFlow(false)
    val connected: StateFlow<Boolean> = _connected.asStateFlow()

    private val _lastObservedPackage = MutableStateFlow<String?>(null)
    val lastObservedPackage: StateFlow<String?> = _lastObservedPackage.asStateFlow()

    fun setConnected(value: Boolean) {
        _connected.value = value
    }

    fun setLastPackage(pkg: String?) {
        _lastObservedPackage.value = pkg
    }
}

class ChatWatcherService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        AccessibilityBridgeStatus.setConnected(true)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val pkg = event?.packageName?.toString() ?: return
        if (!WhatsAppPackages.isSupported(pkg)) return
        AccessibilityBridgeStatus.setLastPackage(pkg)
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        super.onDestroy()
        AccessibilityBridgeStatus.setConnected(false)
    }
}

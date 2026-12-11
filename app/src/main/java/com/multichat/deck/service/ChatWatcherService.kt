package com.multichat.deck.service

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView
import android.widget.Toast
import com.multichat.deck.MainActivity
import com.multichat.deck.MultiChatApp
import com.multichat.deck.bridge.SendResponse
import com.multichat.deck.data.model.WhatsAppPackages
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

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

    companion object {
        @Volatile
        var instance: ChatWatcherService? = null
            private set

        private val SEND_LABELS = setOf("send", "بھیجیں", "भेजें", "enviar", "envoyer", "senden", "إرسال")
        private val SEARCH_LABELS = setOf("search", "تلاش", "खोजें", "buscar", "rechercher", "suchen", "بحث")
        private val IGNORED_TITLES = setOf(
            "whatsapp",
            "whatsapp business",
            "chats",
            "updates",
            "status",
            "calls",
            "communities",
            "settings",
            "tools",
            "archived",
            "search",
            "select contact",
            "new chat",
            "linked devices"
        )
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val sendStepLock = AtomicBoolean(false)

    @Volatile
    private var inWhatsAppAddButtonEnabled = true

    private var windowManager: WindowManager? = null
    private var addPillView: TextView? = null
    private var addPillParams: WindowManager.LayoutParams? = null
    private var currentPillPkg: String? = null
    private var currentPillChatTitle: String? = null
    private var currentPillAlreadyInDeck: Boolean = false
    private var lastTitleCheckAtMs: Long = 0L

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        AccessibilityBridgeStatus.setConnected(true)
        windowManager = getSystemService(Context.WINDOW_SERVICE) as? WindowManager

        val app = applicationContext as? MultiChatApp
        if (app != null) {
            serviceScope.launch {
                app.settingsRepository.settingsFlow.collect { settings ->
                    inWhatsAppAddButtonEnabled = settings.inWhatsAppAddButtonEnabled
                    if (!settings.inWhatsAppAddButtonEnabled) {
                        hideInWhatsAppAddPill()
                    }
                }
            }
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val pkg = event?.packageName?.toString() ?: return

        // 1. If an AccessibilityAutoSender job is active, prioritize completing the send cleanly
        val activeJob = AccessibilityAutoSender.activeJob
        if (activeJob != null) {
            hideInWhatsAppAddPill()
            if (pkg == activeJob.pkg) {
                inspectActiveSendJobNow()
            }
            return
        }

        // 2. When user leaves WhatsApp / WhatsApp Business, immediately hide the "+ Deck" button
        if (!WhatsAppPackages.isSupported(pkg)) {
            if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && pkg != packageName) {
                hideInWhatsAppAddPill()
            } else if (pkg == packageName) {
                hideInWhatsAppAddPill()
            }
            return
        }

        AccessibilityBridgeStatus.setLastPackage(pkg)

        // 3. Inside WhatsApp / Business: detect if a conversation is open and show "+ Deck" pill
        if (!inWhatsAppAddButtonEnabled || !Settings.canDrawOverlays(this)) {
            hideInWhatsAppAddPill()
            return
        }

        val now = System.currentTimeMillis()
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED && now - lastTitleCheckAtMs < 350L) {
            return
        }
        lastTitleCheckAtMs = now
        detectOpenConversationAndShowPill(pkg)
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        super.onDestroy()
        hideInWhatsAppAddPill()
        if (instance === this) {
            instance = null
        }
        AccessibilityBridgeStatus.setConnected(false)
        serviceScope.cancel()
    }

    fun inspectActiveSendJobNow() {
        val job = AccessibilityAutoSender.activeJob ?: return
        if (job.result.isCompleted || job.step == AccessibilityAutoSender.Step.SENT) return
        if (!sendStepLock.compareAndSet(false, true)) return

        mainHandler.post {
            try {
                processAutoSendStep(job)
            } finally {
                sendStepLock.set(false)
            }
        }
    }

    private fun processAutoSendStep(job: AccessibilityAutoSender.PendingAutoSendJob) {
        if (job.result.isCompleted || job.step == AccessibilityAutoSender.Step.SENT) return
        val root = rootInActiveWindow ?: return
        val activePkg = root.packageName?.toString() ?: return
        if (activePkg != job.pkg) return

        val now = System.currentTimeMillis()
        if (now - job.lastActionAtMs < 220L) return

        // Detect WhatsApp "phone number isn't on WhatsApp" alert dialog
        val dialogError = detectWhatsAppErrorDialog(root, job.pkg)
        if (dialogError != null) {
            clickOkOnDialog(root)
            job.step = AccessibilityAutoSender.Step.SENT
            bringMultiChatDeckToFront()
            job.result.complete(SendResponse(ok = false, error = dialogError))
            return
        }

        // Direct conversation screen check (deep link OR after search opened the chat)
        if (job.usesDeepLink || job.step == AccessibilityAutoSender.Step.CHAT_OPENED || job.step == AccessibilityAutoSender.Step.TEXT_FILLED) {
            val entryNode = findMessageEntryNode(root, job.pkg)
            if (entryNode != null) {
                val currentText = entryNode.text?.toString()?.trim().orEmpty()
                val desiredText = job.text.trim()
                val entryIsHint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    entryNode.isShowingHintText
                } else {
                    false
                }
                val hasDesiredText = !entryIsHint && currentText.isNotEmpty() &&
                    (currentText == desiredText || currentText.contains(desiredText))

                if (!hasDesiredText && job.step != AccessibilityAutoSender.Step.TEXT_FILLED) {
                    val args = Bundle().apply {
                        putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, job.text)
                    }
                    entryNode.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                    if (entryNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
                        job.step = AccessibilityAutoSender.Step.TEXT_FILLED
                        job.lastActionAtMs = now
                    }
                    return
                }

                val sendBtn = findSendButton(root, job.pkg)
                if (sendBtn != null) {
                    job.step = AccessibilityAutoSender.Step.SENT
                    job.lastActionAtMs = now
                    val clicked = performClickUpTree(sendBtn)
                    if (clicked) {
                        serviceScope.launch {
                            delay(420L)
                            withContext(Dispatchers.Main) {
                                bringMultiChatDeckToFront()
                            }
                            job.result.complete(
                                SendResponse(
                                    ok = true,
                                    sentWithoutQuote = true,
                                    messageId = "acc_${System.currentTimeMillis()}"
                                )
                            )
                            // Trigger background DB sync shortly after send so real WhatsApp ID + ticks link immediately
                            delay(1500L)
                            runCatching {
                                (applicationContext as? MultiChatApp)?.repository?.syncAllDeckChatsFromDb()
                            }
                        }
                    } else {
                        job.step = AccessibilityAutoSender.Step.TEXT_FILLED
                    }
                    return
                }
            }
            return
        }

        // Non-deep-link path (Group chats or name-based chats): search by displayName
        val openTitle = extractOpenConversationTitle(root, job.pkg)
        if (openTitle != null && openTitle.equals(job.displayName, ignoreCase = true) && findMessageEntryNode(root, job.pkg) != null) {
            job.step = AccessibilityAutoSender.Step.CHAT_OPENED
            job.lastActionAtMs = now
            return
        }

        when (job.step) {
            AccessibilityAutoSender.Step.LAUNCHED -> {
                // If WhatsApp opened inside a DIFFERENT chat, go back to chat list first
                if (openTitle != null && findMessageEntryNode(root, job.pkg) != null) {
                    performGlobalAction(GLOBAL_ACTION_BACK)
                    job.lastActionAtMs = now + 200L
                    return
                }
                val searchBtn = findSearchTrigger(root, job.pkg)
                if (searchBtn != null && performClickUpTree(searchBtn)) {
                    job.step = AccessibilityAutoSender.Step.SEARCH_OPENED
                    job.lastActionAtMs = now
                }
            }

            AccessibilityAutoSender.Step.SEARCH_OPENED -> {
                val searchInput = findSearchInputNode(root, job.pkg)
                if (searchInput != null) {
                    val args = Bundle().apply {
                        putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, job.displayName)
                    }
                    searchInput.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                    if (searchInput.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
                        job.step = AccessibilityAutoSender.Step.SEARCH_TYPED
                        job.lastActionAtMs = now + 250L
                    }
                }
            }

            AccessibilityAutoSender.Step.SEARCH_TYPED -> {
                val chatRow = findMatchingSearchResultRow(root, job.pkg, job.displayName)
                if (chatRow != null && performClickUpTree(chatRow)) {
                    job.step = AccessibilityAutoSender.Step.CHAT_OPENED
                    job.lastActionAtMs = now + 250L
                }
            }

            else -> Unit
        }
    }

    private fun detectOpenConversationAndShowPill(pkg: String) {
        val root = rootInActiveWindow
        if (root == null || root.packageName?.toString() != pkg) {
            hideInWhatsAppAddPill()
            return
        }
        val title = extractOpenConversationTitle(root, pkg)
        val hasEntry = findMessageEntryNode(root, pkg) != null
        if (title == null || !hasEntry) {
            hideInWhatsAppAddPill()
            return
        }

        if (pkg == currentPillPkg && title == currentPillChatTitle && addPillView != null) {
            return
        }

        currentPillPkg = pkg
        currentPillChatTitle = title

        val app = applicationContext as? MultiChatApp
        serviceScope.launch {
            val alreadyInDeck = runCatching {
                app?.repository?.isChatTitleInDeck(pkg, title) ?: false
            }.getOrDefault(false)
            withContext(Dispatchers.Main) {
                // Verify we are still on the same chat before drawing
                if (currentPillPkg == pkg && currentPillChatTitle == title && AccessibilityAutoSender.activeJob == null) {
                    currentPillAlreadyInDeck = alreadyInDeck
                    showOrUpdateInWhatsAppAddPill(title, alreadyInDeck)
                }
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun showOrUpdateInWhatsAppAddPill(chatTitle: String, alreadyInDeck: Boolean) {
        val wm = windowManager ?: return
        if (!Settings.canDrawOverlays(this)) return

        val density = resources.displayMetrics.density
        val existing = addPillView
        if (existing != null) {
            styleAddPill(existing, alreadyInDeck, density)
            return
        }

        val pill = TextView(this).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            val hPad = (12 * density).toInt()
            val vPad = (8 * density).toInt()
            setPadding(hPad, vPad, hPad, vPad)
            elevation = 8 * density
            styleAddPill(this, alreadyInDeck, density)
        }

        val layoutType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            layoutType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = (10 * density).toInt()
            y = (130 * density).toInt()
        }

        var startY = 0
        var touchY = 0f
        var moved = false

        pill.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    startY = params.y
                    touchY = event.rawY
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dy = (event.rawY - touchY).toInt()
                    if (abs(dy) > 10) moved = true
                    params.y = (startY + dy).coerceAtLeast((50 * density).toInt())
                    runCatching { wm.updateViewLayout(pill, params) }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) {
                        val pkg = currentPillPkg
                        val title = currentPillChatTitle
                        if (!pkg.isNullOrBlank() && !title.isNullOrBlank()) {
                            onAddPillClicked(pkg, title)
                        }
                    }
                    true
                }
                else -> false
            }
        }

        addPillView = pill
        addPillParams = params
        runCatching { wm.addView(pill, params) }.onFailure {
            addPillView = null
            addPillParams = null
        }
    }

    private fun styleAddPill(tv: TextView, alreadyInDeck: Boolean, density: Float) {
        tv.text = if (alreadyInDeck) "✓ In Deck" else "+ Deck"
        tv.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 24 * density
            setColor(
                if (alreadyInDeck) Color.parseColor("#065F46")
                else Color.parseColor("#10B981")
            )
            setStroke((1.5f * density).toInt(), Color.parseColor("#D1FAE5"))
        }
    }

    private fun onAddPillClicked(pkg: String, chatTitle: String) {
        val app = applicationContext as? MultiChatApp ?: return
        val density = resources.displayMetrics.density
        addPillView?.text = "Adding..."

        serviceScope.launch {
            val (addedNew, resolvedName) = runCatching {
                app.repository.addChatFromWhatsAppScreen(pkg, chatTitle)
            }.getOrElse { false to chatTitle }

            withContext(Dispatchers.Main) {
                currentPillAlreadyInDeck = true
                addPillView?.let { styleAddPill(it, true, density) }
                val label = resolvedName.ifBlank { chatTitle }
                val msg = if (addedNew) {
                    "Added \"$label\" to MultiChat Deck"
                } else {
                    "\"$label\" is already in MultiChat Deck"
                }
                Toast.makeText(applicationContext, msg, Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun hideInWhatsAppAddPill() {
        mainHandler.post {
            addPillView?.let { v ->
                runCatching { windowManager?.removeView(v) }
            }
            addPillView = null
            addPillParams = null
            currentPillPkg = null
            currentPillChatTitle = null
            currentPillAlreadyInDeck = false
        }
    }

    private fun bringMultiChatDeckToFront() {
        runCatching {
            val backIntent = Intent(this, MainActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP
                )
            }
            startActivity(backIntent)
        }
    }

    private fun extractOpenConversationTitle(root: AccessibilityNodeInfo, pkg: String): String? {
        val idCandidates = listOf(
            "$pkg:id/conversation_contact_name",
            "$pkg:id/contact_name",
            "$pkg:id/toolbar_title"
        )
        for (id in idCandidates) {
            val nodes = root.findAccessibilityNodeInfosByViewId(id)
            val txt = nodes?.firstOrNull()?.text?.toString()?.trim()
            if (!txt.isNullOrBlank() && txt.lowercase() !in IGNORED_TITLES) {
                return txt
            }
        }
        return null
    }

    private fun findMessageEntryNode(root: AccessibilityNodeInfo, pkg: String): AccessibilityNodeInfo? {
        val byId = root.findAccessibilityNodeInfosByViewId("$pkg:id/entry")?.firstOrNull()
        if (byId != null) return byId
        return findFirstNode(root) { node ->
            node.isEditable &&
                node.className?.toString()?.contains("EditText", ignoreCase = true) == true &&
                node.viewIdResourceName?.contains("search", ignoreCase = true) != true
        }
    }

    private fun findSendButton(root: AccessibilityNodeInfo, pkg: String): AccessibilityNodeInfo? {
        val byId = root.findAccessibilityNodeInfosByViewId("$pkg:id/send")
            ?.firstOrNull { it.isVisibleToUser && it.isEnabled }
        if (byId != null) return byId

        return findFirstNode(root) { node ->
            if (!node.isVisibleToUser || !node.isEnabled) return@findFirstNode false
            val desc = node.contentDescription?.toString()?.trim()?.lowercase().orEmpty()
            desc in SEND_LABELS && !desc.contains("voice") && !desc.contains("audio")
        }
    }

    private fun findSearchTrigger(root: AccessibilityNodeInfo, pkg: String): AccessibilityNodeInfo? {
        val ids = listOf("$pkg:id/menuitem_search", "$pkg:id/my_search_bar", "$pkg:id/search_bar")
        for (id in ids) {
            val node = root.findAccessibilityNodeInfosByViewId(id)?.firstOrNull { it.isVisibleToUser }
            if (node != null) return node
        }
        return findFirstNode(root) { node ->
            if (!node.isVisibleToUser) return@findFirstNode false
            val desc = node.contentDescription?.toString()?.trim()?.lowercase().orEmpty()
            val txt = node.text?.toString()?.trim()?.lowercase().orEmpty()
            desc in SEARCH_LABELS || txt.contains("ask meta ai or search") || txt == "search"
        }
    }

    private fun findSearchInputNode(root: AccessibilityNodeInfo, pkg: String): AccessibilityNodeInfo? {
        val ids = listOf("$pkg:id/search_src_text", "$pkg:id/search_input")
        for (id in ids) {
            val node = root.findAccessibilityNodeInfosByViewId(id)?.firstOrNull { it.isVisibleToUser }
            if (node != null) return node
        }
        return findFirstNode(root) { node ->
            node.isVisibleToUser &&
                node.isEditable &&
                node.className?.toString()?.contains("EditText", ignoreCase = true) == true
        }
    }

    private fun findMatchingSearchResultRow(
        root: AccessibilityNodeInfo,
        pkg: String,
        displayName: String
    ): AccessibilityNodeInfo? {
        val targetLower = displayName.trim().lowercase()
        val rowNameNodes = root.findAccessibilityNodeInfosByViewId("$pkg:id/conversations_row_contact_name")
        if (!rowNameNodes.isNullOrEmpty()) {
            val exact = rowNameNodes.firstOrNull {
                it.isVisibleToUser && it.text?.toString()?.trim()?.equals(displayName, ignoreCase = true) == true
            }
            if (exact != null) return exact
            val partial = rowNameNodes.firstOrNull {
                val t = it.text?.toString()?.trim()?.lowercase().orEmpty()
                it.isVisibleToUser && t.isNotBlank() && (t.contains(targetLower) || targetLower.contains(t))
            }
            if (partial != null) return partial
        }

        // Fallback: any visible non-editable text node matching displayName
        return findFirstNode(root) { node ->
            if (!node.isVisibleToUser || node.isEditable) return@findFirstNode false
            val txt = node.text?.toString()?.trim() ?: return@findFirstNode false
            txt.equals(displayName, ignoreCase = true)
        }
    }

    private fun detectWhatsAppErrorDialog(root: AccessibilityNodeInfo, pkg: String): String? {
        val msgNode = root.findAccessibilityNodeInfosByViewId("android:id/message")?.firstOrNull()
            ?: root.findAccessibilityNodeInfosByViewId("$pkg:id/message")?.firstOrNull()
        val msg = msgNode?.text?.toString()?.trim() ?: return null
        val lower = msg.lowercase()
        return if (lower.contains("isn't on whatsapp") || lower.contains("not on whatsapp") || lower.contains("invalid")) {
            msg
        } else {
            null
        }
    }

    private fun clickOkOnDialog(root: AccessibilityNodeInfo) {
        val ok = root.findAccessibilityNodeInfosByViewId("android:id/button1")?.firstOrNull()
        if (ok != null) {
            performClickUpTree(ok)
        }
    }

    private fun performClickUpTree(node: AccessibilityNodeInfo): Boolean {
        var cur: AccessibilityNodeInfo? = node
        repeat(5) {
            if (cur == null) return false
            if (cur!!.isClickable) {
                return cur!!.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            }
            cur = cur!!.parent
        }
        return node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }

    private fun findFirstNode(
        root: AccessibilityNodeInfo,
        predicate: (AccessibilityNodeInfo) -> Boolean
    ): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var visited = 0
        while (queue.isNotEmpty() && visited < 220) {
            val node = queue.removeFirst()
            visited++
            if (predicate(node)) return node
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.add(it) }
            }
        }
        return null
    }
}

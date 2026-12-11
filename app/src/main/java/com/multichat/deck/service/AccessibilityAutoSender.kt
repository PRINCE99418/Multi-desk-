package com.multichat.deck.service

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.multichat.deck.bridge.SendResponse
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

object AccessibilityAutoSender {

    enum class Step {
        LAUNCHED,
        SEARCH_OPENED,
        SEARCH_TYPED,
        CHAT_OPENED,
        TEXT_FILLED,
        SENT
    }

    data class PendingAutoSendJob(
        val pkg: String,
        val chatJid: String,
        val displayName: String,
        val text: String,
        val isGroup: Boolean,
        val phoneDigits: String?,
        val usesDeepLink: Boolean,
        val startedAtMs: Long,
        val result: CompletableDeferred<SendResponse>,
        @Volatile var step: Step = Step.LAUNCHED,
        @Volatile var lastActionAtMs: Long = 0L
    )

    private val sendMutex = Mutex()

    @Volatile
    var activeJob: PendingAutoSendJob? = null
        private set

    fun extractPhoneDigitsForSend(
        chatJid: String,
        displayName: String,
        defaultCountryCode: String = "92"
    ): String? {
        if (chatJid.endsWith("@g.us")) return null
        val cleanedJid = chatJid.replace(Regex(":[0-9]+@"), "@")
        if (cleanedJid.endsWith("@s.whatsapp.net")) {
            val user = cleanedJid.substringBefore("@")
            if (user.isNotBlank() && user.all { it.isDigit() } && user.length in 7..15) {
                return user
            }
        }
        val trimmedName = displayName.trim()
        val digits = trimmedName.filter { it.isDigit() }
        val nonPhoneLetters = trimmedName.count { it.isLetter() }
        if (nonPhoneLetters == 0 && digits.length in 7..15) {
            return when {
                trimmedName.startsWith("+") -> digits
                digits.startsWith("00") && digits.length > 9 -> digits.drop(2)
                digits.startsWith("0") && digits.length in 10..11 -> defaultCountryCode + digits.drop(1)
                else -> digits
            }
        }
        return null
    }

    suspend fun send(
        context: Context,
        pkg: String,
        chatJid: String,
        displayName: String,
        text: String,
        isGroup: Boolean
    ): SendResponse {
        if (!AccessibilityBridgeStatus.connected.value || ChatWatcherService.instance == null) {
            return SendResponse(
                ok = false,
                error = "Enable Accessibility Service (MultiChat Deck Chat Watcher) in Setup Wizard to auto-send messages."
            )
        }

        return sendMutex.withLock {
            val phoneDigits = if (isGroup) null else extractPhoneDigitsForSend(chatJid, displayName)
            val usesDeepLink = !phoneDigits.isNullOrBlank()
            val deferred = CompletableDeferred<SendResponse>()
            val job = PendingAutoSendJob(
                pkg = pkg,
                chatJid = chatJid,
                displayName = displayName.trim(),
                text = text,
                isGroup = isGroup,
                phoneDigits = phoneDigits,
                usesDeepLink = usesDeepLink,
                startedAtMs = System.currentTimeMillis(),
                result = deferred
            )
            activeJob = job
            ChatWatcherService.instance?.hideInWhatsAppAddPill()

            val launchOk = runCatching {
                withContext(Dispatchers.Main) {
                    val intent = if (usesDeepLink) {
                        val uri = Uri.parse(
                            "https://api.whatsapp.com/send?phone=$phoneDigits&text=${Uri.encode(text)}"
                        )
                        Intent(Intent.ACTION_VIEW, uri).apply {
                            setPackage(pkg)
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                        }
                    } else {
                        context.packageManager.getLaunchIntentForPackage(pkg)?.apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                        } ?: throw IllegalStateException("Cannot launch $pkg")
                    }
                    context.startActivity(intent)
                }
                true
            }.getOrElse { err ->
                activeJob = null
                return@withLock SendResponse(
                    ok = false,
                    error = "Could not open WhatsApp for auto-send: ${err.message}"
                )
            }

            if (!launchOk) {
                activeJob = null
                return@withLock SendResponse(ok = false, error = "Could not launch $pkg")
            }

            // Periodic poll in case WhatsApp was already open on the target chat and didn't emit new window events
            val poller = kotlinx.coroutines.CoroutineScope(Dispatchers.Default).launch {
                repeat(28) {
                    delay(350L)
                    if (deferred.isCompleted || activeJob !== job) return@launch
                    ChatWatcherService.instance?.inspectActiveSendJobNow()
                }
            }

            try {
                val res = withTimeoutOrNull(11_000L) { deferred.await() }
                res ?: SendResponse(
                    ok = false,
                    error = "Auto-send timed out waiting for WhatsApp Send button. Make sure WhatsApp is unlocked."
                )
            } finally {
                poller.cancel()
                if (activeJob === job) {
                    activeJob = null
                }
            }
        }
    }
}

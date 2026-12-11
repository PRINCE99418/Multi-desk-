package com.multichat.deck.data.prefs

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.multichat.deck.data.model.SortMode
import com.multichat.deck.data.model.ThemeMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.security.SecureRandom

private val Context.deckSettingsStore: DataStore<Preferences> by preferencesDataStore(name = "deck_settings")

data class DeckSettings(
    val themeMode: ThemeMode = ThemeMode.DARK,
    val dynamicTheme: Boolean = true,
    val fontScale: Float = 1.0f,
    val compactDensity: Boolean = false,
    val hapticsEnabled: Boolean = true,
    val sendDelayMs: Long = 750L,
    val sortMode: SortMode = SortMode.CUSTOM,
    val historyLimitPerChat: Int = 500,
    val appLockEnabled: Boolean = false,
    val hideContentInRecents: Boolean = false,
    val hideNotificationPreview: Boolean = false,
    val jumpToNextNeedsReply: Boolean = false,
    val floatingBubbleEnabled: Boolean = false,
    val inWhatsAppAddButtonEnabled: Boolean = true,
    val whatsappContextMenuHookEnabled: Boolean = true,
    val accessibilityAutoSendFallbackEnabled: Boolean = false,
    val hiddenPickerKeys: Set<String> = emptySet()
)

class SettingsRepository(private val context: Context) {

    private object Keys {
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val DYNAMIC_THEME = booleanPreferencesKey("dynamic_theme")
        val FONT_SCALE = floatPreferencesKey("font_scale")
        val COMPACT_DENSITY = booleanPreferencesKey("compact_density")
        val HAPTICS_ENABLED = booleanPreferencesKey("haptics_enabled")
        val SEND_DELAY_MS = longPreferencesKey("send_delay_ms")
        val SORT_MODE = stringPreferencesKey("sort_mode")
        val HISTORY_LIMIT = intPreferencesKey("history_limit")
        val APP_LOCK = booleanPreferencesKey("app_lock")
        val HIDE_RECENTS = booleanPreferencesKey("hide_recents")
        val HIDE_NOTIF_PREVIEW = booleanPreferencesKey("hide_notif_preview")
        val JUMP_NEXT_NEEDS_REPLY = booleanPreferencesKey("jump_next_needs_reply")
        val FLOATING_BUBBLE = booleanPreferencesKey("floating_bubble")
        val IN_WA_ADD_BUTTON = booleanPreferencesKey("in_wa_add_button")
        val WA_MENU_HOOK = booleanPreferencesKey("wa_menu_hook")
        val ACC_AUTO_SEND_FALLBACK = booleanPreferencesKey("acc_auto_send_fallback")
        val BRIDGE_AUTH_TOKEN = stringPreferencesKey("bridge_auth_token")
        val HIDDEN_PICKER_KEYS = stringSetPreferencesKey("hidden_picker_keys")
    }

    val settingsFlow: Flow<DeckSettings> = context.deckSettingsStore.data.map { prefs ->
        DeckSettings(
            themeMode = prefs[Keys.THEME_MODE]?.let {
                runCatching { ThemeMode.valueOf(it) }.getOrNull()
            } ?: ThemeMode.DARK,
            dynamicTheme = prefs[Keys.DYNAMIC_THEME] ?: true,
            fontScale = (prefs[Keys.FONT_SCALE] ?: 1.0f).coerceIn(0.85f, 1.35f),
            compactDensity = prefs[Keys.COMPACT_DENSITY] ?: false,
            hapticsEnabled = prefs[Keys.HAPTICS_ENABLED] ?: true,
            sendDelayMs = (prefs[Keys.SEND_DELAY_MS] ?: 750L).coerceIn(600L, 1500L),
            sortMode = prefs[Keys.SORT_MODE]?.let {
                runCatching { SortMode.valueOf(it) }.getOrNull()
            } ?: SortMode.CUSTOM,
            historyLimitPerChat = (prefs[Keys.HISTORY_LIMIT] ?: 500).coerceIn(50, 2000),
            appLockEnabled = prefs[Keys.APP_LOCK] ?: false,
            hideContentInRecents = prefs[Keys.HIDE_RECENTS] ?: false,
            hideNotificationPreview = prefs[Keys.HIDE_NOTIF_PREVIEW] ?: false,
            jumpToNextNeedsReply = prefs[Keys.JUMP_NEXT_NEEDS_REPLY] ?: false,
            floatingBubbleEnabled = prefs[Keys.FLOATING_BUBBLE] ?: false,
            inWhatsAppAddButtonEnabled = prefs[Keys.IN_WA_ADD_BUTTON] ?: true,
            whatsappContextMenuHookEnabled = prefs[Keys.WA_MENU_HOOK] ?: true,
            accessibilityAutoSendFallbackEnabled = prefs[Keys.ACC_AUTO_SEND_FALLBACK] ?: false,
            hiddenPickerKeys = prefs[Keys.HIDDEN_PICKER_KEYS] ?: emptySet()
        )
    }

    suspend fun getOrCreateBridgeToken(): String {
        val existing = context.deckSettingsStore.data.first()[Keys.BRIDGE_AUTH_TOKEN]
        if (!existing.isNullOrBlank()) return existing
        val bytes = ByteArray(32)
        SecureRandom().nextBytes(bytes)
        val token = bytes.joinToString("") { "%02x".format(it) }
        context.deckSettingsStore.edit { it[Keys.BRIDGE_AUTH_TOKEN] = token }
        return token
    }

    suspend fun setThemeMode(mode: ThemeMode) {
        context.deckSettingsStore.edit { it[Keys.THEME_MODE] = mode.name }
    }

    suspend fun setDynamicTheme(enabled: Boolean) {
        context.deckSettingsStore.edit { it[Keys.DYNAMIC_THEME] = enabled }
    }

    suspend fun setFontScale(scale: Float) {
        context.deckSettingsStore.edit { it[Keys.FONT_SCALE] = scale.coerceIn(0.85f, 1.35f) }
    }

    suspend fun setCompactDensity(enabled: Boolean) {
        context.deckSettingsStore.edit { it[Keys.COMPACT_DENSITY] = enabled }
    }

    suspend fun setHapticsEnabled(enabled: Boolean) {
        context.deckSettingsStore.edit { it[Keys.HAPTICS_ENABLED] = enabled }
    }

    suspend fun setSendDelayMs(delayMs: Long) {
        context.deckSettingsStore.edit { it[Keys.SEND_DELAY_MS] = delayMs.coerceIn(600L, 1500L) }
    }

    suspend fun setSortMode(mode: SortMode) {
        context.deckSettingsStore.edit { it[Keys.SORT_MODE] = mode.name }
    }

    suspend fun setHistoryLimit(limit: Int) {
        context.deckSettingsStore.edit { it[Keys.HISTORY_LIMIT] = limit.coerceIn(50, 2000) }
    }

    suspend fun setAppLockEnabled(enabled: Boolean) {
        context.deckSettingsStore.edit { it[Keys.APP_LOCK] = enabled }
    }

    suspend fun setHideContentInRecents(enabled: Boolean) {
        context.deckSettingsStore.edit { it[Keys.HIDE_RECENTS] = enabled }
    }

    suspend fun setHideNotificationPreview(enabled: Boolean) {
        context.deckSettingsStore.edit { it[Keys.HIDE_NOTIF_PREVIEW] = enabled }
    }

    suspend fun setJumpToNextNeedsReply(enabled: Boolean) {
        context.deckSettingsStore.edit { it[Keys.JUMP_NEXT_NEEDS_REPLY] = enabled }
    }

    suspend fun setFloatingBubbleEnabled(enabled: Boolean) {
        context.deckSettingsStore.edit { it[Keys.FLOATING_BUBBLE] = enabled }
    }

    suspend fun setInWhatsAppAddButtonEnabled(enabled: Boolean) {
        context.deckSettingsStore.edit { it[Keys.IN_WA_ADD_BUTTON] = enabled }
    }

    suspend fun setWhatsappContextMenuHookEnabled(enabled: Boolean) {
        context.deckSettingsStore.edit { it[Keys.WA_MENU_HOOK] = enabled }
    }

    suspend fun setAccessibilityAutoSendFallbackEnabled(enabled: Boolean) {
        context.deckSettingsStore.edit { it[Keys.ACC_AUTO_SEND_FALLBACK] = enabled }
    }

    suspend fun hidePickerChatKey(chatKey: String) {
        context.deckSettingsStore.edit { prefs ->
            val current = prefs[Keys.HIDDEN_PICKER_KEYS] ?: emptySet()
            prefs[Keys.HIDDEN_PICKER_KEYS] = current + chatKey
        }
    }

    suspend fun unhidePickerChatKey(chatKey: String) {
        context.deckSettingsStore.edit { prefs ->
            val current = prefs[Keys.HIDDEN_PICKER_KEYS]
            if (current != null && chatKey in current) {
                prefs[Keys.HIDDEN_PICKER_KEYS] = current - chatKey
            }
        }
    }
}

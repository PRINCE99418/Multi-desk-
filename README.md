# MultiChat Deck

MultiChat Deck (`com.multichat.deck`) is a single APK combining a Jetpack Compose multi-chat reply deck and an LSPosed/Xposed bridge module for **WhatsApp** (`com.whatsapp`) and **WhatsApp Business** (`com.whatsapp.w4b`) on rooted Android devices (tested target: Redmi Note 10S, MIUI 14, Android 12/13, Magisk + LSPosed).

## Highlights

- **Empty-first & durable Room persistence**: Starts completely empty (`Your deck is empty`). Added chats, sort order, pins, mutes, snoozes, color labels, drafts, swipe-quote tags, and message history persist across reboots and restarts.
- **One-screen multi-chat deck**: Expandable/collapsible cards with always-visible 1-line reply inputs, compact density mode (6–8 cards visible), filters (`All`, `Needs reply`, `WhatsApp`, `Business`, `Unread`, `Pinned`), quick replies, and JSON export/import.
- **Bidirectional Swipe-to-Quote**: Swipe any bubble (incoming or outgoing) left or right past ~48dp to tag up to 4 messages per chat. Each tagged message has its own quote strip, draft box, send button, and validated `"Send all (n)"` sequential queue (600–1200ms spaced).
- **Real-time LSPosed + DexKit Bridge**: Dynamically locates obfuscated WhatsApp methods at runtime using DexKit (cached per `versionCode`). Streams events to `content://com.multichat.deck.bridge` (`BridgeContentProvider`) and dispatches quoted sends over an authenticated local Unix domain socket (`LocalServerSocket`).
- **Strictly Read-Only & Offline**: Copies `msgstore.db` / `wa.db` snapshots via `libsu` into private cache for read-only schema-adaptive queries. `INTERNET` permission is explicitly stripped; zero data leaves the device.
- **Fallback Layer**: Includes `MultiChatNotificationListener` (`RemoteInput` replies marked `sent without quote`) and `ChatWatcherService` (`AccessibilityService`) when Xposed hooks are unavailable.

## Install & Setup Steps (Redmi Note 10S / MIUI 14 + Magisk + LSPosed)

1. **Build & Install APK**:
   - Build debug APK: `gradle assembleDebug` (or `./gradlew assembleDebug`).
   - Install `app/build/outputs/apk/debug/app-debug.apk` on your phone.
2. **Enable Module in LSPosed**:
   - Open **LSPosed Manager** -> **Modules** -> enable **MultiChat Deck**.
   - In the module's **Scope**, ensure both **WhatsApp** (`com.whatsapp`) and **WhatsApp Business** (`com.whatsapp.w4b`) are checked.
3. **Force Stop & Reopen Target Apps**:
   - Force stop **WhatsApp** and **WhatsApp Business**, then reopen them so LSPosed loads the module and runs DexKit discovery for your installed version.
4. **Complete the In-App Setup Wizard**:
   - Open **MultiChat Deck** -> tap the **Setup** (wrench) icon in the top bar.
   - Grant **Root** in Magisk when prompted.
   - Tap **Fix** on **Allow restricted settings** (runs `appops set com.multichat.deck ACCESS_RESTRICTED_SETTINGS allow`), **Battery optimization off**, and **MIUI Autostart**.
   - Optionally enable **Notification access**, **Accessibility service** (fallback), **Overlay**, and **Contacts**.
   - Lock **MultiChat Deck** in MIUI Recents (swipe down or long-press the app card in Recents -> tap the Lock icon).
   - Tap **Refresh** and verify the green **LSPosed module active** tick.
5. **Verify in Diagnostics**:
   - Open **Diagnostics** to inspect per-hook status (`found` vs `missing:*`), WhatsApp/Business versions, DexKit cache version, live bridge logs, and run a test send to your own number.

## Architecture Notes & Safe Fallbacks

- **Compile-time Xposed Stub (`:xposed-stub`)**: A `compileOnly` Gradle subproject provides `de.robv.android.xposed.*` APIs when `api.xposed.info` is offline; at runtime LSPosed injects the real framework classes.
- **Missing Quote Hook Fallback**: Because WhatsApp obfuscates internal `FMessage` / `SendMessage` signatures across builds, if `send_quoted_text` cannot be resolved for a specific WhatsApp version, the module logs `hook_missing:send_quoted_text`, falls back to plain-text send or Notification `RemoteInput`, and labels those bubbles `"sent without quote"`.
- **MIUI Freeform Windows**: Multi-window floating chat slots depend on MIUI 14's freeform policy (`enable_freeform_support`); use **Diagnostics -> Test MIUI freeform** to verify how many simultaneous floating windows your ROM permits.

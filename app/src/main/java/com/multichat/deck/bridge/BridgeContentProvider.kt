package com.multichat.deck.bridge

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import com.multichat.deck.data.db.AppDatabase
import com.multichat.deck.data.prefs.SettingsRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking

class BridgeContentProvider : ContentProvider() {

    companion object {
        const val AUTHORITY = "com.multichat.deck.bridge"
        val CONTENT_URI: Uri = Uri.parse("content://$AUTHORITY")
        const val METHOD_EVENT = "event"
        const val METHOD_PING = "ping"
        const val METHOD_HOOK_STATUS = "hookStatus"
    }

    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val ctx = context ?: return Bundle().apply { putBoolean("ok", false) }
        val db = AppDatabase.getInstance(ctx)
        val settingsRepo = SettingsRepository(ctx)
        val ingestor = DeckEventIngestor(db, settingsRepo)

        return when (method) {
            METHOD_PING -> {
                runBlocking(Dispatchers.IO) {
                    val token = settingsRepo.getOrCreateBridgeToken()
                    val settings = settingsRepo.settingsFlow.first()
                    Bundle().apply {
                        putBoolean("ok", true)
                        putBoolean("pong", true)
                        putString("token", token)
                        putBoolean("waMenuHook", settings.whatsappContextMenuHookEnabled)
                    }
                }
            }

            BridgeBinderProtocol.METHOD_REGISTER_BINDER -> {
                val pkg = arg?.takeIf { it.isNotBlank() }
                    ?: extras?.getString(BridgeBinderProtocol.EXTRA_PKG)
                val binder = extras?.getBinder(BridgeBinderProtocol.EXTRA_BINDER)
                val statusJson = extras?.getString(BridgeBinderProtocol.EXTRA_STATUS_JSON)

                if (!pkg.isNullOrBlank() && binder != null) {
                    BridgeBinderRegistry.register(pkg, binder)
                }
                if (!statusJson.isNullOrBlank()) {
                    val parsedStatus = BridgeEvent.fromJson(statusJson)
                    if (parsedStatus != null) {
                        runBlocking(Dispatchers.IO) {
                            ingestor.ingest(parsedStatus, source = "XPOSED")
                        }
                    }
                } else if (!pkg.isNullOrBlank() && binder != null) {
                    BridgeStatusStore.markHeartbeat(pkg)
                }

                runBlocking(Dispatchers.IO) {
                    val token = settingsRepo.getOrCreateBridgeToken()
                    val settings = settingsRepo.settingsFlow.first()
                    Bundle().apply {
                        putBoolean("ok", binder != null)
                        putBoolean("pong", true)
                        putString("token", token)
                        putBoolean("waMenuHook", settings.whatsappContextMenuHookEnabled)
                    }
                }
            }

            METHOD_EVENT, METHOD_HOOK_STATUS -> {
                val payload = arg ?: extras?.getString("payload")
                if (payload.isNullOrBlank()) {
                    return Bundle().apply {
                        putBoolean("ok", false)
                        putString("error", "Empty payload")
                    }
                }
                val parsed = BridgeEvent.fromJson(payload)
                if (parsed == null) {
                    return Bundle().apply {
                        putBoolean("ok", false)
                        putString("error", "Invalid event JSON")
                    }
                }
                extras?.getBinder(BridgeBinderProtocol.EXTRA_BINDER)?.let { binder ->
                    if (parsed.pkg.isNotBlank()) {
                        BridgeBinderRegistry.register(parsed.pkg, binder)
                    }
                }
                runBlocking(Dispatchers.IO) {
                    ingestor.ingest(parsed, source = "XPOSED")
                }
                Bundle().apply { putBoolean("ok", true) }
            }

            else -> Bundle().apply {
                putBoolean("ok", false)
                putString("error", "Unknown method: $method")
            }
        }
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?
    ): Int = 0
}

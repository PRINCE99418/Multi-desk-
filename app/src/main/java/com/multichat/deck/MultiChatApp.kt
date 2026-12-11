package com.multichat.deck

import android.app.Application
import com.multichat.deck.bridge.SocketBridgeClient
import com.multichat.deck.data.db.AppDatabase
import com.multichat.deck.data.model.WhatsAppPackages
import com.multichat.deck.data.prefs.SettingsRepository
import com.multichat.deck.data.repo.DeckRepository
import com.multichat.deck.domain.DeckBackupManager
import com.multichat.deck.domain.DefaultSendTransport
import com.multichat.deck.domain.SendQueueManager
import com.multichat.deck.root.WhatsAppDbReader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class MultiChatApp : Application() {

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    lateinit var database: AppDatabase
        private set
    lateinit var settingsRepository: SettingsRepository
        private set
    lateinit var repository: DeckRepository
        private set

    override fun onCreate() {
        super.onCreate()
        database = AppDatabase.getInstance(this)
        settingsRepository = SettingsRepository(this)
        val socketClient = SocketBridgeClient(settingsRepository)
        val dbReader = WhatsAppDbReader(this)
        val sendTransport = DefaultSendTransport(this, socketClient)
        val sendQueueManager = SendQueueManager(database, settingsRepository, sendTransport)
        val backupManager = DeckBackupManager(database)

        repository = DeckRepository(
            context = this,
            db = database,
            settingsRepository = settingsRepository,
            socketBridgeClient = socketClient,
            dbReader = dbReader,
            sendQueueManager = sendQueueManager,
            backupManager = backupManager
        )

        appScope.launch {
            listOf(WhatsAppPackages.WHATSAPP, WhatsAppPackages.WHATSAPP_BUSINESS).forEach { pkg ->
                val installed = runCatching {
                    packageManager.getPackageInfo(pkg, 0)
                    true
                }.getOrDefault(false)
                if (installed) {
                    socketClient.pingAndSyncStatus(pkg)
                }
            }
        }
    }
}

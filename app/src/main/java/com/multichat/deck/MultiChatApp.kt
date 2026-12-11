package com.multichat.deck

import android.app.Application
import com.multichat.deck.bridge.BridgeEvent
import com.multichat.deck.bridge.BridgeStatusStore
import com.multichat.deck.bridge.SocketBridgeClient
import com.multichat.deck.data.db.AppDatabase
import com.multichat.deck.data.model.WhatsAppPackages
import com.multichat.deck.data.prefs.SettingsRepository
import com.multichat.deck.data.repo.DeckRepository
import com.multichat.deck.domain.DeckBackupManager
import com.multichat.deck.domain.DefaultSendTransport
import com.multichat.deck.domain.SendQueueManager
import com.multichat.deck.root.RootShellHelper
import com.multichat.deck.root.WhatsAppDbReader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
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
        runCatching {
            com.topjohnwu.superuser.Shell.setDefaultBuilder(
                com.topjohnwu.superuser.Shell.Builder.create()
                    .setFlags(com.topjohnwu.superuser.Shell.FLAG_MOUNT_MASTER)
            )
        }
        database = AppDatabase.getInstance(this)
        settingsRepository = SettingsRepository(this)
        val socketClient = SocketBridgeClient(this, settingsRepository)
        val dbReader = WhatsAppDbReader(this)
        val sendTransport = DefaultSendTransport(this, socketClient, settingsRepository)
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
            // Hydrate last known hook/scope status from bridge_logs so state survives cold restarts
            runCatching {
                database.bridgeLogDao().getRecentLogs(60)
                    .filter { it.eventType == BridgeEvent.TYPE_HOOK_STATUS }
                    .forEach { log ->
                        val report = BridgeEvent.fromJson(log.payloadJson) as? BridgeEvent.HookStatusReport
                        if (report != null && report.moduleActive) {
                            BridgeStatusStore.hydrateHistoricalReport(report)
                        }
                    }
            }

            val rootGranted = RootShellHelper.isRootGranted()
            listOf(WhatsAppPackages.WHATSAPP, WhatsAppPackages.WHATSAPP_BUSINESS).forEach { pkg ->
                val installed = runCatching {
                    packageManager.getPackageInfo(pkg, 0)
                    true
                }.getOrDefault(false)
                if (!installed) return@forEach

                val firstPing = socketClient.pingAndSyncStatus(pkg)
                if (!firstPing.ok && rootGranted) {
                    val pid = RootShellHelper.getProcessPid(pkg)
                    if (pid == null && RootShellHelper.wakeWhatsAppBackground(pkg)) {
                        repeat(6) {
                            delay(250L)
                            if (socketClient.pingAndSyncStatus(pkg).ok) return@forEach
                        }
                    }
                }
            }
        }
    }
}

package com.multichat.deck

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.multichat.deck.data.model.WhatsAppPackages
import com.multichat.deck.data.prefs.DeckSettings
import com.multichat.deck.ui.screens.AddChatScreen
import com.multichat.deck.ui.screens.DeckScreen
import com.multichat.deck.ui.screens.DiagnosticsScreen
import com.multichat.deck.ui.screens.SettingsScreen
import com.multichat.deck.ui.screens.SetupWizardScreen
import com.multichat.deck.ui.theme.MultiChatDeckTheme
import com.multichat.deck.ui.viewmodel.AddChatViewModel
import com.multichat.deck.ui.viewmodel.DeckViewModel
import com.multichat.deck.ui.viewmodel.SetupDiagnosticsViewModel
import com.multichat.deck.util.SharedContactParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

object DeckRoutes {
    const val DECK = "deck"
    const val ADD_CHAT = "add_chat"
    const val SETUP = "setup"
    const val DIAGNOSTICS = "diagnostics"
    const val SETTINGS = "settings"
}

class MainActivity : FragmentActivity() {

    private var unlocked by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val app = application as MultiChatApp
        handleIncomingShareIntent(intent)

        setContent {
            val settings by app.settingsRepository.settingsFlow
                .collectAsStateWithLifecycle(initialValue = DeckSettings())

            LaunchedEffect(settings.hideContentInRecents) {
                if (settings.hideContentInRecents) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                }
            }

            LaunchedEffect(settings.appLockEnabled) {
                if (!settings.appLockEnabled) {
                    unlocked = true
                } else if (!unlocked) {
                    promptBiometricUnlock()
                }
            }

            MultiChatDeckTheme(
                themeMode = settings.themeMode,
                dynamicColor = settings.dynamicTheme,
                fontScale = settings.fontScale
            ) {
                Surface(
                    color = MaterialTheme.colorScheme.background,
                    modifier = Modifier.fillMaxSize()
                ) {
                    if (settings.appLockEnabled && !unlocked) {
                        AppLockGateScreen(onUnlock = { promptBiometricUnlock() })
                    } else {
                        MultiChatNavHost()
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingShareIntent(intent)
    }

    private fun handleIncomingShareIntent(intent: Intent?) {
        if (intent?.action != Intent.ACTION_SEND) return
        val app = application as? MultiChatApp ?: return
        val targetPkg = if (referrer?.host == WhatsAppPackages.WHATSAPP_BUSINESS) {
            WhatsAppPackages.WHATSAPP_BUSINESS
        } else {
            WhatsAppPackages.WHATSAPP
        }
        val extraText = intent.getStringExtra(Intent.EXTRA_TEXT)
        val extraSubject = intent.getStringExtra(Intent.EXTRA_SUBJECT)
        val streamUri: Uri? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(Intent.EXTRA_STREAM)
        }

        lifecycleScope.launch(Dispatchers.IO) {
            val streamContent = streamUri?.let { uri ->
                runCatching {
                    contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                }.getOrNull()
            }
            val parsed = streamContent?.let { SharedContactParser.parseVCard(it) }
                ?: extraText?.let { SharedContactParser.parseSharedText(it, extraSubject) }
            if (parsed == null) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(
                        this@MainActivity,
                        "No phone number found in shared contact",
                        Toast.LENGTH_SHORT
                    ).show()
                }
                return@launch
            }
            val (addedNew, name) = app.repository.addSharedContact(targetPkg, parsed)
            withContext(Dispatchers.Main) {
                val msg = if (addedNew) {
                    "Added \"$name\" to MultiChat Deck"
                } else {
                    "\"$name\" is already in MultiChat Deck"
                }
                Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun promptBiometricUnlock() {
        val manager = BiometricManager.from(this)
        val authenticators = BiometricManager.Authenticators.BIOMETRIC_STRONG or
            BiometricManager.Authenticators.BIOMETRIC_WEAK or
            BiometricManager.Authenticators.DEVICE_CREDENTIAL
        if (manager.canAuthenticate(authenticators) != BiometricManager.BIOMETRIC_SUCCESS) {
            unlocked = true
            return
        }
        val executor = ContextCompat.getMainExecutor(this)
        val prompt = BiometricPrompt(
            this,
            executor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    unlocked = true
                }
            }
        )
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle("Unlock MultiChat Deck")
            .setSubtitle("Verify your identity to access your chats")
            .setAllowedAuthenticators(authenticators)
            .build()
        prompt.authenticate(info)
    }
}

@Composable
private fun AppLockGateScreen(onUnlock: () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(
                imageVector = Icons.Default.Lock,
                contentDescription = "Locked",
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(56.dp)
            )
            Text(
                text = "MultiChat Deck Locked",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold
            )
            Button(onClick = onUnlock) {
                Text("Unlock")
            }
        }
    }
}

@Composable
private fun MultiChatNavHost() {
    val navController = rememberNavController()
    val deckViewModel: DeckViewModel = viewModel()
    val setupDiagViewModel: SetupDiagnosticsViewModel = viewModel()

    NavHost(
        navController = navController,
        startDestination = DeckRoutes.DECK
    ) {
        composable(DeckRoutes.DECK) {
            DeckScreen(
                viewModel = deckViewModel,
                onOpenAddChat = { navController.navigate(DeckRoutes.ADD_CHAT) },
                onOpenSetup = { navController.navigate(DeckRoutes.SETUP) },
                onOpenDiagnostics = { navController.navigate(DeckRoutes.DIAGNOSTICS) },
                onOpenSettings = { navController.navigate(DeckRoutes.SETTINGS) }
            )
        }
        composable(DeckRoutes.ADD_CHAT) {
            val addChatViewModel: AddChatViewModel = viewModel()
            AddChatScreen(
                viewModel = addChatViewModel,
                onBack = { navController.popBackStack() }
            )
        }
        composable(DeckRoutes.SETUP) {
            SetupWizardScreen(
                viewModel = setupDiagViewModel,
                onBack = { navController.popBackStack() }
            )
        }
        composable(DeckRoutes.DIAGNOSTICS) {
            DiagnosticsScreen(
                viewModel = setupDiagViewModel,
                onBack = { navController.popBackStack() }
            )
        }
        composable(DeckRoutes.SETTINGS) {
            SettingsScreen(
                onBack = { navController.popBackStack() }
            )
        }
    }
}

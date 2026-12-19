package com.fsaint.androidagent

import android.Manifest
import android.app.role.RoleManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.collectAsState
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.fsaint.androidagent.policy.Principal
import com.fsaint.androidagent.ui.*
import com.fsaint.androidagent.data.McpConfigurationEntity
import com.fsaint.androidagent.runtime.CredentialOutcome
import com.fsaint.androidagent.chat.ChatsScreen

class MainActivity : ComponentActivity() {
    private var entryVersion by mutableIntStateOf(0)
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        entryVersion++
    }
    private val requestAssistantRole = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { }

    private val requestCapabilityPermissions = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { results ->
        // After two refusals Android stops asking and answers "no" instantly; only its settings page can change that.
        if (results.values.any { !it } && SystemClock.elapsedRealtime() - permissionsAskedAt < 500) {
            tell("Allow it under Permissions.")
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        }
        startBackgroundRuntimeWhenPermitted()
    }

    private val requestRuntimeNotificationPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        runtimeNotificationPermissionRequestInFlight = false
        if (granted) {
            (application as DarkLordApplication).startBackgroundRuntime()
        }
    }

    private var runtimeNotificationPermissionRequestInFlight = false
    private var runtimeNotificationPermissionRequested = false

    private val requestSmsRole = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { }

    private val requestScreenCapture = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        (application as DarkLordApplication).acceptScreenCaptureGrant(result.resultCode, result.data)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        // Normal launch opens Chats. Samsung's Photo chat shortcut keeps its explicit capture target.
        AgentRuntimeNotificationFactory(this).ensureChannel()
        setContent {
            key(entryVersion) {
            val app = application as DarkLordApplication
            var settingsOpen by rememberSaveable { mutableStateOf(intent.getBooleanExtra("settings", false)) }
            var page by rememberSaveable { mutableStateOf<SettingsPage?>(null) }
            val chatScreenState = rememberSaveableStateHolder()
            if (!settingsOpen) {
                chatScreenState.SaveableStateProvider("chats") {
                    ChatsScreen(app, intent.getStringExtra("chat_id"), intent.getBooleanExtra("outside_chat", false)) { settingsOpen = true }
                }
            } else {
                SettingsRoute(app, page, open = { page = it }, close = { if (page != null) page = null else settingsOpen = false })
            }
            }
        }
    }

    @Composable
    private fun SettingsRoute(app: DarkLordApplication, page: SettingsPage?, open: (SettingsPage) -> Unit, close: () -> Unit) {
        var refresh by remember { mutableIntStateOf(0) }
        var setup by remember { mutableStateOf<SetupState?>(null) }
        // Most of this changes outside the app (permission dialogs, Android settings, Telegram), so keep re-reading it.
        LaunchedEffect(refresh) { repeatOnLifecycle(Lifecycle.State.RESUMED) { while (true) { setup = app.setupState(); delay(2_000) } } }
        // Saves, tells the owner how it went, and shows the result at once.
        fun change(action: suspend () -> String?) { lifecycleScope.launch { action()?.let(::tell); refresh++ } }
        val state = setup ?: return
        when (page) {
            null -> SettingsScreen(state, open, close)
            SettingsPage.PEOPLE -> PeopleRoute(app, close)
            SettingsPage.MODEL -> ModelSettingsPage(
                state.model,
                onChoose = { provider -> change { if (app.chooseModelProvider(provider)) null else OWNER_FIRST } },
                onSaveKey = { provider, value -> change { when (app.saveModelApiKey(provider, value)) {
                    CredentialOutcome.SAVED -> "${provider.label} key saved."
                    CredentialOutcome.DENIED -> if (state.ownerSet) "That isn't a ${provider.label} key. It should look like ${provider.keyHint}." else OWNER_FIRST
                    CredentialOutcome.FAILED -> "Could not save the key."
                } } },
                onSaveModel = { provider, value -> change { if (app.saveModel(provider, value)) "Model saved." else if (state.ownerSet) "That isn't a ${provider.label} model ID." else OWNER_FIRST } },
                onBack = close,
            )
            SettingsPage.TEXTS -> TextsSettingsPage(state, { requestPermissions(SMS_PERMISSIONS) }, ::requestSmsRole, { open(SettingsPage.PEOPLE) }, close)
            SettingsPage.TELEGRAM -> TelegramSettingsPage(
                state,
                onSaveToken = { value -> change { when (app.saveTelegramBotToken(value)) {
                    CredentialOutcome.SAVED -> "Bot token saved."
                    CredentialOutcome.DENIED -> if (state.ownerSet) "That isn't a bot token. Copy all of it from @BotFather." else OWNER_FIRST
                    CredentialOutcome.FAILED -> "Could not save the token."
                } } },
                onSaveOwnerId = { value -> change { if (app.saveTelegramOwnerChatId(value)) "Telegram ID saved." else "The ID is a number, like 123456789." } },
                onBack = close,
            )
            SettingsPage.VOICE -> VoiceSettingsPage(state, ::requestAssistantRole, { requestPermissions(it.permissions) }, close)
            SettingsPage.SERVICES -> McpSettingsRoute(app, close)
            SettingsPage.ACCESS -> AccessSettingsPage(state, { features -> requestPermissions(features.flatMap { it.permissions }) }, ::openNotificationListenerSettings, { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }, close)
            SettingsPage.BACKGROUND -> BackgroundSettingsPage(state, { app.startBackgroundRuntime(); refresh++ }, ::openBackgroundRuntimeSettings, ::openRuntimeNotificationSettings, close)
            SettingsPage.ADVANCED -> {
                var apiEnabled by remember { mutableStateOf(app.isLocalChatApiEnabled) }
                DebugScreen(app.diagnostics, close, ::requestScreenCapture, app.isDebugBuild, apiEnabled) { app.setLocalChatApiEnabled(it); apiEnabled = it }
            }
        }
    }

    private fun tell(message: String) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()

    override fun onStart() {
        super.onStart()
        startBackgroundRuntimeWhenPermitted()
    }

    private fun requestAssistantRole() {
        val roles = getSystemService(RoleManager::class.java)
        if (roles.isRoleAvailable(RoleManager.ROLE_ASSISTANT) && !roles.isRoleHeld(RoleManager.ROLE_ASSISTANT)) {
            requestAssistantRole.launch(roles.createRequestRoleIntent(RoleManager.ROLE_ASSISTANT))
        }
    }

    private var permissionsAskedAt = 0L

    private fun requestPermissions(permissions: List<String>) {
        permissionsAskedAt = SystemClock.elapsedRealtime()
        requestCapabilityPermissions.launch(permissions.toTypedArray())
    }

    private fun requestScreenCapture() {
        requestScreenCapture.launch((application as DarkLordApplication).createScreenCaptureConsentIntent())
    }

    private fun startBackgroundRuntimeWhenPermitted() {
        val notificationPermissionGranted = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        if (notificationPermissionGranted && BackgroundRuntimeNotificationGate(this).canShowRuntimeNotification()) {
            (application as DarkLordApplication).startBackgroundRuntime()
        } else if (!runtimeNotificationPermissionRequestInFlight && !runtimeNotificationPermissionRequested) {
            runtimeNotificationPermissionRequestInFlight = true
            runtimeNotificationPermissionRequested = true
            requestRuntimeNotificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private fun requestSmsRole() {
        val roles = getSystemService(RoleManager::class.java)
        if (roles.isRoleAvailable(RoleManager.ROLE_SMS) && !roles.isRoleHeld(RoleManager.ROLE_SMS)) {
            requestSmsRole.launch(roles.createRequestRoleIntent(RoleManager.ROLE_SMS))
        }
    }

    fun openNotificationListenerSettings() {
        startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
    }

    fun openBackgroundRuntimeSettings() {
        startActivity(BackgroundRuntimeSettings.intent(packageManager, packageName))
    }

    fun openRuntimeNotificationSettings() {
        startActivity(BackgroundRuntimeSettings.notificationIntent(packageName))
    }

    private companion object { const val OWNER_FIRST = "Add your phone number first, under You and others." }
}

@Composable
private fun PeopleRoute(app: DarkLordApplication, onBack: () -> Unit) {
    var owner by remember { mutableStateOf<Principal?>(null) }
    var loaded by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { owner = app.principals.owner(); loaded = true }
    if (loaded) PrincipalSettingsScreen(app.principals, owner, app.ownerProvisioning::provision, onBack)
}

@Composable
private fun McpSettingsRoute(application: DarkLordApplication, onBack: () -> Unit) {
    val connectionStates by application.mcpConnections.states.collectAsState()
    var configurations by remember { mutableStateOf<List<McpConfigurationEntity>>(emptyList()) }
    LaunchedEffect(Unit) { configurations = application.mcpConfigurations() }
    McpSettingsScreen(
        connectionStates = connectionStates,
        onRefresh = application::refreshMcpServer,
        configurations = configurations,
        onAdd = { draft -> application.addMcpServer(draft).also { if (it.isSuccess) configurations = application.mcpConfigurations() } },
        onDelete = { id -> application.removeMcpServer(id); configurations = application.mcpConfigurations() },
        onBack = onBack,
    )
}

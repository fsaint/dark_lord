package com.fsaint.androidagent

import android.app.Application
import android.app.role.RoleManager
import android.content.ComponentName
import android.content.Intent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.UserManager
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.fsaint.androidagent.capabilities.accessibility.AccessibilityCapability
import com.fsaint.androidagent.capabilities.accessibility.AndroidAccessibilityAdapter
import com.fsaint.androidagent.capabilities.apps.AppsCapability
import com.fsaint.androidagent.capabilities.apps.PackageManagerAppsAdapter
import com.fsaint.androidagent.capabilities.audio.AndroidAudioAdapter
import com.fsaint.androidagent.capabilities.audio.AndroidAudioFileRecorder
import com.fsaint.androidagent.capabilities.audio.AndroidMicrophoneAdapter
import com.fsaint.androidagent.capabilities.audio.AudioCapability
import com.fsaint.androidagent.capabilities.audio.MicrophoneCapability
import com.fsaint.androidagent.capabilities.audio.MicrophoneClip
import com.fsaint.androidagent.capabilities.audio.MicrophoneRecordRequest
import com.fsaint.androidagent.capabilities.camera.AndroidCameraAdapter
import com.fsaint.androidagent.capabilities.camera.CameraCapability
import com.fsaint.androidagent.capabilities.screen.AndroidScreenCaptureAdapter
import com.fsaint.androidagent.capabilities.screen.ScreenCapability
import com.fsaint.androidagent.capabilities.notifications.AgentNotificationListenerServiceDependencies
import com.fsaint.androidagent.capabilities.notifications.NotificationEventSink
import com.fsaint.androidagent.capabilities.radios.AndroidRadioAdapter
import com.fsaint.androidagent.capabilities.radios.RadioCapability
import com.fsaint.androidagent.capabilities.environment.AndroidEnvironmentAdapter
import com.fsaint.androidagent.capabilities.environment.EnvironmentCapability
import com.fsaint.androidagent.capabilities.sms.SmsCapability
import com.fsaint.androidagent.capabilities.sms.SmsBroadcastReceiverDependencies
import com.fsaint.androidagent.capabilities.sms.SmsEventSink
import com.fsaint.androidagent.capabilities.telephony.AgentInCallServiceDependencies
import com.fsaint.androidagent.capabilities.telephony.CallEventSink
import com.fsaint.androidagent.capabilities.telephony.CallUiLauncher
import com.fsaint.androidagent.communications.CommunicationsDispatcher
import com.fsaint.androidagent.communications.ChannelReplyRouter
import com.fsaint.androidagent.communications.EventRoute
import com.fsaint.androidagent.communications.routeEvent
import com.fsaint.androidagent.communications.AndroidPhoneNumberNormalizer
import com.fsaint.androidagent.communications.OwnerSmsCommandHandler
import com.fsaint.androidagent.communications.OwnerSmsCommandProcessor
import com.fsaint.androidagent.communications.OwnerProvisioningService
import com.fsaint.androidagent.diagnostics.DiagnosticsRepository
import com.fsaint.androidagent.diagnostics.DiagnosticCapability
import com.fsaint.androidagent.data.AuditRepository
import com.fsaint.androidagent.data.EncryptedAgentDatabaseFactory
import com.fsaint.androidagent.data.EscalationRepository
import com.fsaint.androidagent.data.EventRepository
import com.fsaint.androidagent.data.PrincipalRepository
import com.fsaint.androidagent.data.DurableStateRepository
import com.fsaint.androidagent.data.RoomConversationCheckpointStore
import com.fsaint.androidagent.data.McpConfigurationEntity
import com.fsaint.androidagent.model.AgentEvent
import com.fsaint.androidagent.model.ToolCall
import com.fsaint.androidagent.model.ToolResult
import com.fsaint.androidagent.model.ToolError
import com.fsaint.androidagent.model.AuditRecord
import com.fsaint.androidagent.model.AuthorizationDecision
import com.fsaint.androidagent.model.PrincipalRole
import com.fsaint.androidagent.model.VerificationState
import com.fsaint.androidagent.policy.Principal
import com.fsaint.androidagent.policy.PrincipalDirectory
import com.fsaint.androidagent.policy.ScopeRegistry
import com.fsaint.androidagent.policy.ScopedContextBuilder
import com.fsaint.androidagent.policy.ScopedToolRouter
import com.fsaint.androidagent.runtime.AgentRuntime
import com.fsaint.androidagent.runtime.Escalation
import com.fsaint.androidagent.runtime.EscalationService
import com.fsaint.androidagent.runtime.ConversationResult
import com.fsaint.androidagent.runtime.ConversationHarness
import com.fsaint.androidagent.runtime.ConversationImage
import com.fsaint.androidagent.runtime.ConversationRequest
import com.fsaint.androidagent.runtime.CLAUDE_KEY_PREFIX
import com.fsaint.androidagent.runtime.ClaudeHttpClient
import com.fsaint.androidagent.runtime.FallbackConversationModel
import com.fsaint.androidagent.runtime.OpenAiHttpClient
import com.fsaint.androidagent.runtime.OwnerOnlyOpenAiCredentialStore
import com.fsaint.androidagent.runtime.OwnerOnlyTelegramBotCredentialStore
import com.fsaint.androidagent.runtime.CredentialOutcome
import com.fsaint.androidagent.runtime.TelegramBotClient
import com.fsaint.androidagent.runtime.TelegramReplySender
import com.fsaint.androidagent.telegram.TelegramUpdateService
import com.fsaint.androidagent.telegram.SharedPreferencesTelegramUpdateCheckpointStore
import com.fsaint.androidagent.telegram.IdempotentTelegramInboundEventSink
import com.fsaint.androidagent.telegram.TelegramInboundEventSink
import com.fsaint.androidagent.capabilities.sms.boundedSmsBody
import com.fsaint.androidagent.communications.DurableInbox
import com.fsaint.androidagent.communications.InboxStore
import com.fsaint.androidagent.communications.WakeLockKeepAwake
import java.util.concurrent.ConcurrentHashMap
import com.fsaint.androidagent.oem.samsungflip3.AgentSurfaceRegistry
import com.fsaint.androidagent.oem.samsungflip3.AndroidDisplayProvider
import com.fsaint.androidagent.oem.samsungflip3.DisplayBackedPostureProvider
import com.fsaint.androidagent.oem.samsungflip3.Flip3FormFactorCapability
import com.fsaint.androidagent.ui.CoverAssistantScreen
import com.fsaint.androidagent.ui.CallScreenActivity
import com.fsaint.androidagent.ui.CommunicationsAccessStatus
import com.fsaint.androidagent.ui.OpenAssistantSurface
import com.fsaint.androidagent.voice.AndroidSpeechRecognizerPort
import com.fsaint.androidagent.voice.AndroidTtsSpeaker
import com.fsaint.androidagent.voice.PushToTalkController
import com.fsaint.androidagent.voice.TurnDispatcher
import com.fsaint.androidagent.voice.VoiceResponder
import com.fsaint.androidagent.artifacts.ArtifactStore
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.fsaint.androidagent.capabilities.camera.CameraCaptureRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.CancellationException
import com.fsaint.androidagent.data.ChatRepository
import com.fsaint.androidagent.runtime.ChatTurnCoordinator
import com.fsaint.androidagent.voice.InteractionGate
import com.fsaint.androidagent.voice.Speaker
import com.fsaint.androidagent.voice.VoiceTurnError

/** Application lifecycle adapter that preserves Telegram's durable shutdown boundary. */
internal class TelegramUpdatesLifecycle(
    private val updates: TelegramUpdateService,
) : TelegramUpdatesLifecyclePort {
    override fun start(): Job = updates.start()
    override suspend fun stop() = updates.stop()
}

/** Coordinates Android application teardown with Telegram's joined polling shutdown. */
internal class ApplicationShutdownLifecycle(
    private val telegram: TelegramUpdatesLifecycle,
    private val supervisor: Job,
) {
    suspend fun shutdown() {
        telegram.stop()
        supervisor.cancelAndJoin()
    }
}

class DarkLordApplication : Application() {
    private val unlockedInitialization = UnlockedInitialization()
    private var unlockReceiver: BroadcastReceiver? = null
    val photoConversations by lazy { PhotoConversationStore(this) }
    val chats by lazy { ChatRepository(database) }
    val textChats by lazy { com.fsaint.androidagent.chat.ChatTasks(CoroutineScope(applicationSupervisor + Dispatchers.Main.immediate)) { chatId, text, selected ->
        runChatMessage(chatId, text, selectedArtifactId = selected)
    } }
    private val retention by lazy { com.fsaint.androidagent.data.RetentionPolicy(database) }
    private val chatRecovery by lazy { applicationScope.async {
        chats.recover()
        runCatching { retention.prune() }.onFailure { android.util.Log.w("DarkLordRetention", "prune failed: ${it::class.simpleName}") }
        artifactStore.reconcileChatReferences(chats.attachmentReferences(retainArchivedSince = retention.cutoff()))
    } }
    private val chatTurns by lazy {
        ChatTurnCoordinator(chats,
            readImage = { id -> artifactStore.read(id)?.takeIf { it.first.mimeType.startsWith("image/") }?.let {
                val (mime, bytes) = PhotoDownscaler.toModelJpeg(it.second, it.first.mimeType)
                ConversationImage(mime, bytes)
            } },
            retain = { (id, ref) -> artifactStore.retain(id, "chat:$ref") },
            release = { (id, ref) -> artifactStore.release(id, "chat:$ref") },
            runModel = { request -> conversationHarness.run(request.copy(onToolResult = { index, call, result ->
                android.util.Log.i("DarkLordTools", "channel=${request.session.channel} request=${request.event.id} turn=$index tool=${call.name} success=${result.success} error=${result.error} verification=${result.verification}")
                request.onToolResult?.invoke(index, call, result)
            })) })
    }
    private val applicationSupervisor = SupervisorJob()
    private val applicationScope = CoroutineScope(applicationSupervisor + Dispatchers.IO)
    private val localChatPreferences by lazy { getSharedPreferences("local_chat_api", MODE_PRIVATE) }
    private val localChatApi by lazy { LocalChatApi(applicationScope) { processLocalChat(it) } }
    private val database by lazy { EncryptedAgentDatabaseFactory.open(this) }
    val principals: PrincipalDirectory by lazy { PrincipalRepository(database.durableStateDao()) }
    private val smsCapability by lazy { SmsCapability(this) }
    private val deviceCapability by lazy { BatteryTool(this) }
    private val accessibilityCapability by lazy { AccessibilityCapability(AndroidAccessibilityAdapter(this)) }
    private val appsCapability by lazy { AppsCapability(PackageManagerAppsAdapter(this)) }
    private val cameraCapability by lazy { CameraCapability(AndroidCameraAdapter(this)) }
    private val microphoneCapability by lazy { MicrophoneCapability(AndroidMicrophoneAdapter(this)) }
    private val mediaLease by lazy { MediaResourceCoordinator() }
    private val mediaForeground by lazy { AndroidMediaJobForeground(this) }
    private val audioCapability by lazy { AudioCapability(AndroidAudioAdapter(this)) }
    private val radioCapability by lazy { RadioCapability(AndroidRadioAdapter(this)) }
    private val environmentCapability by lazy { EnvironmentCapability(AndroidEnvironmentAdapter(this)) }
    private val flip3Capability by lazy {
        val displays = AndroidDisplayProvider(this)
        Flip3FormFactorCapability(displays, DisplayBackedPostureProvider(displays))
    }
    val diagnostics: DiagnosticsRepository by lazy {
        DiagnosticsRepository(
            capabilities = listOf(
                DiagnosticCapability(deviceCapability.id, true),
                DiagnosticCapability(appsCapability.id, true),
                DiagnosticCapability(environmentCapability.id, environmentCapability.status().available),
                DiagnosticCapability("${flip3Capability.id}.posture", flip3Capability.refresh().available, flip3Capability.status().details),
            ),
            permissions = mapOf("notifications" to (checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)),
        )
    }
    private val screenCaptureAdapter by lazy { AndroidScreenCaptureAdapter(this) }
    private val screenCapability by lazy { ScreenCapability(screenCaptureAdapter) }
    private val scopes = ScopeRegistry()
    private val mcpCatalog = ConcurrentHashMap.newKeySet<String>()
    val mcpConnections by lazy {
        com.fsaint.androidagent.mcp.McpConnectionManager(
            configurations = { durableState.mcpConfigurations().map { com.fsaint.androidagent.mcp.decodeMcpConfiguration(it.id, it.name, it.configuration) } },
            scopes = scopes,
            client = com.fsaint.androidagent.mcp.LiveMcpClient(com.fsaint.androidagent.mcp.UrlConnectionMcpTransport()),
        )
    }
    private val telegramOwnerChat by lazy { TelegramOwnerChatStore(this) }
    private val browserTools by lazy { BrowserTools() }
    private val artifactStore by lazy { ArtifactStore(this) }
    private val pythonRuntime: PythonRuntime by lazy { PythonRuntime(this, artifactStore) { session, call -> agentTools.execute(session, call) } }
    private val backgroundJobs: BackgroundJobManager by lazy {
        BackgroundJobManager(
            artifacts = artifactStore,
            audio = AndroidAudioFileRecorder(this),
            scope = applicationScope,
            startVideo = cameraCapability::startVideo,
            stopVideo = cameraCapability::stopVideo,
            stateStore = SharedPreferencesBackgroundJobStateStore(this),
            mediaForeground = mediaForeground,
            mediaLease = mediaLease,
            delivery = telegramFileSender,
            keepAwake = WakeLockKeepAwake(this),
        ) { arguments -> pythonRuntime.handlers().getValue("python.exec")(ToolCall("python.exec", arguments)) }
    }
    private val telegramFileSender by lazy { TelegramFileSender(telegramBotCredentials, artifactStore, sendText = { chat, text -> telegramReplies.send("TELEGRAM", chat, text) }) { telegramOwnerChat.read() } }
    private val durableState by lazy { DurableStateRepository(database.durableStateDao()) }
    private val agentTools: ScopedToolRouter by lazy {
        ScopedToolRouter(
            deviceCapability.handlers() +
                smsCapability.toolHandlers() +
                appsCapability.toolHandlers() +
                accessibilityCapability.toolHandlers() +
                screenCapability.toolHandlers() +
                cameraCapability.toolHandlers() +
                mapOf("camera.capture" to captureArtifactHandler()) +
                microphoneCapability.toolHandlers() +
                mapOf("microphone.record" to recordAudioArtifactHandler()) +
                mediaControlHandlers() +
                audioCapability.toolHandlers() +
                radioCapability.toolHandlers() +
                environmentCapability.toolHandlers() +
                browserTools.handlers() +
                artifactStore.handlers() +
                pythonRuntime.handlers() +
                backgroundJobs.handlers() +
                telegramFileSender.handlers(),
            scopes,
        )
    }
    private val modelCredentials by lazy {
        mapOf(
            ModelProvider.OPENAI to OwnerOnlyOpenAiCredentialStore(AndroidOpenAiSecretStore.openAi(this)),
            ModelProvider.CLAUDE to OwnerOnlyOpenAiCredentialStore(AndroidOpenAiSecretStore.claude(this)) { it.startsWith(CLAUDE_KEY_PREFIX) },
        )
    }
    val telegramBotCredentials by lazy { OwnerOnlyTelegramBotCredentialStore(AndroidTelegramBotSecretStore(this)) }
    private val telegramClient by lazy { TelegramBotClient(UrlConnectionTelegramTransport(), telegramBotCredentials) }
    private val telegramReplies by lazy { TelegramReplySender(telegramClient) }
    private val serviceOwnedRuntimeWork by lazy { ServiceOwnedRuntimeWorkScope(applicationScope) }
    private val telegramUpdates by lazy {
        TelegramUpdateService(
            client = telegramClient,
            scope = applicationScope,
            eventSink = IdempotentTelegramInboundEventSink(
                eventState = eventStore::deliveryState,
                delegate = TelegramInboundEventSink { event, _ -> acceptMessage(event) },
            ),
            checkpointStore = SharedPreferencesTelegramUpdateCheckpointStore(this),
        )
    }
    private val telegramUpdatesLifecycle by lazy { TelegramUpdatesLifecycle(telegramUpdates) }
    private val runtimeCoordinator: AgentRuntimeCoordinator by lazy {
        AgentRuntimeCoordinator(telegramUpdatesLifecycle, serviceOwnedRuntimeWork, whileRunning = {
            // Answers whatever was left over from before this start, then retries failed replies.
            while (true) {
                DurableInbox.channels.forEach(::answerStoredMessages)
                delay(INBOX_SWEEP_MS)
            }
        })
    }
    private val inboxPreferences by lazy { getSharedPreferences("inbox", MODE_PRIVATE) }
    private val inbox by lazy {
        DurableInbox(
            store = object : InboxStore {
                override suspend fun enqueue(event: AgentEvent) = eventStore.enqueue(event)
                override suspend fun pending(type: String) = eventStore.pending(type)
                override suspend fun complete(eventId: String) = eventStore.markCompleted(eventId)
            },
            keepAwake = WakeLockKeepAwake(this),
            dispatch = ::dispatchNow,
            prepare = {
                // Builds before the inbox abandoned messages without closing them. Never answer those now.
                if (!inboxPreferences.getBoolean("started", false)) {
                    eventStore.completeAll()
                    check(inboxPreferences.edit().putBoolean("started", true).commit()) { "Could not prepare the inbox" }
                }
            },
        )
    }
    val modelSettings by lazy { ModelSettings(this) }
    private val conversationModel by lazy {
        val transport = UrlConnectionOpenAiTransport()
        val clients = mapOf(
            ModelProvider.OPENAI to OpenAiHttpClient(transport, modelCredentials.getValue(ModelProvider.OPENAI), model = { modelSettings.model(ModelProvider.OPENAI) }),
            ModelProvider.CLAUDE to ClaudeHttpClient(transport, modelCredentials.getValue(ModelProvider.CLAUDE), model = { modelSettings.model(ModelProvider.CLAUDE) }),
        )
        FallbackConversationModel(
            onFallback = { android.util.Log.w("DarkLordOpenAI", "${it.provider} could not answer (${it.error}); trying the other provider") },
        ) {
            // The owner's choice, then the other provider if it has a key.
            val chosen = modelSettings.provider()
            (listOf(chosen) + ModelProvider.entries.filter { it != chosen && modelCredentials.getValue(it).hasKey() }).map(clients::getValue)
        }
    }
    private val conversationHarness by lazy {
        ConversationHarness(
            conversationModel,
            agentTools,
            RoomConversationCheckpointStore(DurableStateRepository(database.durableStateDao())),
            toolEffects = eventStore,
            extension = com.fsaint.androidagent.runtime.McpConversationExtension(mcpConnections),
        )
    }
    private val eventStore by lazy { EventRepository(database.eventDao()) }
    private val auditStore by lazy { AuditRepository(database.auditRecordDao()) }
    val ownerProvisioning by lazy { OwnerProvisioningService(principals, auditStore) }
    private val phoneNumbers by lazy { AndroidPhoneNumberNormalizer(this) }
    private val speaker by lazy { AndroidTtsSpeaker(this) }
    val interactions by lazy {
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        InteractionGate(speaker) { callback -> main.post { callback() }; Unit }
    }
    var voiceGeneration: Long = 0L
        private set
    private var outsideChatId: String? = null
    private val voiceSpeaker = object : Speaker {
        override fun speak(text: String, onDone: () -> Unit) = interactions.speaker(voiceGeneration).speak(text, onDone)
        override fun stop() = interactions.speaker(voiceGeneration).stop()
        override fun shutdown() = stop()
    }
    fun beginLocalInteraction(): Long {
        val token = interactions.begin()
        outsideChatId?.let { textChats.stop(it) }
        voiceTurn.cancel()
        photoConversations.state.value?.takeIf { !it.terminal }?.let {
            photoConversations.publish(it.copy(phase = PhotoPhase.ERROR, text = "Photo conversation interrupted."))
        }
        return token
    }
    fun beginVoiceInteraction(): Long = beginLocalInteraction().also { voiceGeneration = it }
    /** One push-to-talk turn at a time; the assistant session and the capture service drive it. */
    val voiceTurn: PushToTalkController by lazy {
        PushToTalkController(
            recognizer = AndroidSpeechRecognizerPort(this) { voiceTurn.eventsForCurrentTurn() },
            turns = TurnDispatcher { transcript -> dispatchVoiceTranscript(transcript) },
            speaker = voiceSpeaker,
            scope = CoroutineScope(applicationSupervisor + Dispatchers.Main.immediate),
            diagnostic = { android.util.Log.i("DarkLordVoice", it) },
        )
    }
    private val replies: com.fsaint.androidagent.runtime.ReplySender by lazy {
        val noFallback = object : com.fsaint.androidagent.runtime.ReplySender {
            override suspend fun send(channel: String, recipient: String, text: String) = Unit
        }
        ChannelReplyRouter(
            voice = VoiceResponder(voiceTurn, fallback = noFallback),
            telegram = telegramReplies,
            sms = object : com.fsaint.androidagent.runtime.ReplySender {
                override suspend fun send(channel: String, recipient: String, text: String) {
                    check(smsCapability.replySender.sendConfirmed(recipient, boundedSmsBody(text))) { "SMS reply was not sent" }
                }
            },
        )
    }
    private val escalationService by lazy {
        EscalationService(EscalationRepository(database.durableStateDao()), replies) {
            principals.owner()?.e164
        }
    }
    private val runtime by lazy {
        AgentRuntime(events = eventStore, audit = auditStore, replies = replies) { session, event ->
            val owner = principals.owner() ?: error("No owner is configured")
            val chat = chats.channelChat(owner.id, session.channel)
            runChatTurn(chat.id, event.payload["body"] ?: event.payload["text"].orEmpty(), source = session.channel, requestId = event.id).response.orEmpty()
        }
    }
    private val dispatcher by lazy {
        CommunicationsDispatcher(principals, scopes, runtime, telegramOwnerChatId = { telegramOwnerChat.read() }, phoneNumbers = phoneNumbers)
    }
    private val ownerCommands by lazy { OwnerSmsCommandHandler(principals, ::ownerStatus, escalationService::resolve) }
    private val ownerCommandProcessor by lazy { OwnerSmsCommandProcessor(ownerCommands, eventStore, auditStore, replies) }

    override fun onCreate() {
        super.onCreate()
        if (!getSystemService(UserManager::class.java).isUserUnlocked) {
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    if (intent.action == Intent.ACTION_USER_UNLOCKED) initializeAfterUnlock()
                }
            }
            unlockReceiver = receiver
            ContextCompat.registerReceiver(this, receiver, IntentFilter(Intent.ACTION_USER_UNLOCKED), ContextCompat.RECEIVER_NOT_EXPORTED)
        }
        // Also recheck after registering: unlock may race application creation.
        initializeAfterUnlock()
    }

    internal fun initializeAfterUnlock() {
        unlockedInitialization.initialize(getSystemService(UserManager::class.java).isUserUnlocked) {
            initializeCredentialRuntime()
        }
        if (getSystemService(UserManager::class.java).isUserUnlocked) {
            unlockReceiver?.let { unregisterReceiver(it) }
            unlockReceiver = null
        }
    }

    private fun initializeCredentialRuntime() {
        chatRecovery
        if (isDebugBuild && localChatPreferences.getBoolean("enabled", false)) localChatApi.start()
        if (!Python.isStarted()) Python.start(AndroidPlatform(this))
        applicationScope.launch {
            mcpCatalog += durableState.mcpConfigurations().map { it.id }
        }
        BootRecoveryDependencies.coordinator = runtimeCoordinator
        SmsBroadcastReceiverDependencies.configure(object : SmsEventSink {
            // Called off the main thread; returning means the text is stored.
            override fun publish(event: AgentEvent) = runBlocking { acceptMessage(event) }
        })
        applicationScope.launch {
            smsCapability.events().collect { event -> dispatch(event, "SMS") }
        }
        // Construct the speech recognizer and text-to-speech engine on the main thread.
        voiceTurn
        AgentNotificationListenerServiceDependencies.configure(NotificationEventSink { event -> dispatch(event, "NOTIFICATION") })
        AgentInCallServiceDependencies.configure(
            eventSink = CallEventSink { event -> dispatch(event, "CALL") },
            uiLauncher = CallUiLauncher { call ->
                startActivity(
                    Intent(this, CallScreenActivity::class.java)
                        .putExtra(CallScreenActivity.EXTRA_CALL_ID, call.id)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            },
        )
        AgentSurfaceRegistry.openContent = {
            val state by voiceTurn.state.collectAsState()
            OpenAssistantSurface(state, onTap = voiceTurn::tapToSend)
        }
        AgentSurfaceRegistry.coverContent = {
            val state by voiceTurn.state.collectAsState()
            CoverAssistantScreen(state, onTap = voiceTurn::tapToSend)
        }
    }

    val isLocalChatApiEnabled: Boolean get() = localChatApi.isRunning

    /** The unauthenticated local API exists only in debuggable builds. */
    val isDebugBuild: Boolean get() = (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0

    fun setLocalChatApiEnabled(enabled: Boolean) {
        if (!isDebugBuild) return
        localChatPreferences.edit().putBoolean("enabled", enabled).apply()
        if (enabled) localChatApi.start() else localChatApi.stop()
    }

    private suspend fun processLocalChat(text: String): LocalChatReply {
        require(text.isNotBlank()) { "Message is required" }
        require(text.length <= 16_384) { "Message is too long" }
        val owner = principals.owner() ?: error("No owner is configured")
        val isolated = IsolatedChatTurns(
            create = { chats.create(owner.id, "Local API").id },
            run = { chatId, message -> runChatTurn(chatId, message, "LOCAL_API") },
            archive = { chatId -> chats.archive(owner.id, chatId) },
        )
        return LocalChatReply.from(isolated.run(text))
    }

    /** Captures one owner-authorized foreground photo and asks the multimodal agent for next steps. */
    internal suspend fun capturePhotoForConversation(): ConversationImage {
        principals.owner() ?: throw PhotoConversationFailure("Set up an owner in Dark Lord first.")
        val capture = cameraCapability.capture(
            CameraCaptureRequest(maxWidth = 1280, maxHeight = 1280, maxBytes = 4_000_000),
        )
        val image = capture.payload ?: throw PhotoConversationFailure(when (capture.error) {
            ToolError.PERMISSION_REQUIRED -> "Camera permission is required before I can take a picture."
            ToolError.DEVICE_BUSY -> "The camera is busy right now. Try again in a moment."
            ToolError.OS_RESTRICTED -> "Android is restricting camera access right now."
            ToolError.UNSUPPORTED -> "This phone does not support still image capture."
            ToolError.NOT_FOUND -> "I could not find a usable camera."
            ToolError.TIMEOUT -> "The camera took too long to respond."
            else -> "I couldn't take the picture."
        })
        return ConversationImage(image.mimeType, image.bytes)
    }

    /** Runs a spoken request through the same runtime, tools, MCP servers, and skills as the owner's chat. */
    private suspend fun dispatchVoiceTranscript(transcript: String): Boolean {
        principals.owner() ?: return false
        val token = voiceGeneration
        currentCoroutineContext()[Job]?.let { interactions.attach(token, it) }
        try {
            val chat = outsideChat()
            val answer = runChatMessage(chat.id, transcript, "VOICE", expectedGeneration = token)
            withContext(Dispatchers.Main.immediate) { if (interactions.isCurrent(token)) voiceTurn.replyReady(answer) }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) {
            withContext(Dispatchers.Main.immediate) { if (interactions.isCurrent(token)) voiceTurn.fail(VoiceTurnError.MODEL_UNAVAILABLE) }
        }
        return true
    }

    suspend fun outsideChat(): com.fsaint.androidagent.runtime.Chat {
        chatRecovery.await()
        val owner = principals.owner() ?: throw PhotoConversationFailure("Set up an owner in Dark Lord first.")
        return chats.outside(owner.id).also { outsideChatId = it.id }
    }

    suspend fun newOutsideChat(): com.fsaint.androidagent.runtime.Chat {
        val old = outsideChat()
        return chats.newOutside(old.ownerId).also { outsideChatId = it.id }
    }

    suspend fun runChatMessage(chatId: String, text: String, source: String = "LOCAL_API",
        requestId: String = java.util.UUID.randomUUID().toString(), artifactId: String? = null,
        selectedArtifactId: String? = null, expectedGeneration: Long? = null, preparedPhoto: Boolean = false): String =
        runChatTurn(chatId, text, source, requestId, artifactId, selectedArtifactId, expectedGeneration, preparedPhoto).response.orEmpty()

    /** Every owner conversation (app chats, voice, photo, Telegram, SMS, local API) runs through here. */
    private suspend fun runChatTurn(chatId: String, text: String, source: String = "LOCAL_API",
        requestId: String = java.util.UUID.randomUUID().toString(), artifactId: String? = null,
        selectedArtifactId: String? = null, expectedGeneration: Long? = null, preparedPhoto: Boolean = false): ConversationResult = withContext(Dispatchers.IO) {
        chatRecovery.await()
        val owner = principals.owner() ?: throw PhotoConversationFailure("Set up an owner in Dark Lord first.")
        val session = scopes.sessionFor(owner, source)
        val request = ConversationRequest(session,
            AgentEvent(requestId, "chat.message", source, System.currentTimeMillis(), mapOf("body" to text)),
            ScopedContextBuilder(scopes, emptyMap(), agentTools.availableToolIds, mcpCatalog).build(session), text)
        chatTurns.run(request, chatId, artifactId, selectedArtifactId, preparedPhoto) { expectedGeneration == null || interactions.isCurrent(expectedGeneration) }
    }

    suspend fun preparePhotoRequest(chatId: String, requestId: String, text: String, token: Long) {
        val owner = requireNotNull(principals.owner())
        check(chats.begin(owner.id, chatId, requestId, text, "CAPTURE", supersede = true) { interactions.isCurrent(token) })
    }

    suspend fun attachPhotoRequest(requestId: String, artifactId: String, token: Long) = withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) {
        if (!interactions.isCurrent(token)) throw CancellationException("Capture superseded")
        val owner = requireNotNull(principals.owner())
        artifactStore.retain(artifactId, "chat:$requestId")
        try {
            if (!interactions.isCurrent(token)) throw CancellationException("Capture superseded")
            chats.attachPhoto(owner.id, requestId, artifactId) { interactions.isCurrent(token) }
        } catch (error: Exception) { artifactStore.release(artifactId, "chat:$requestId"); throw error }
    }

    suspend fun finishUnansweredPhoto(requestId: String, interrupted: Boolean) = withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) {
        val owner = principals.owner() ?: return@withContext
        val request = chats.request(owner.id, requestId) ?: return@withContext
        if (request.state != "RUNNING") return@withContext
        val saved = chats.messages(owner.id, request.chatId).any { it.requestId == requestId && it.artifactId != null }
        chats.finish(owner.id, requestId, if (saved) "Photo saved, but analysis was interrupted. You can ask about it." else "No new photo was saved. Any earlier images are from previous captures.", if (interrupted) "INTERRUPTED" else "FAILED")
    }

    suspend fun storeChatPhoto(image: ConversationImage): String = withContext(Dispatchers.IO) { artifactStore.store(image.bytes, image.mimeType).id }

    suspend fun readChatPhoto(chatId: String, id: String): ByteArray? = withContext(Dispatchers.IO) {
        val owner = principals.owner() ?: return@withContext null
        require(chats.messages(owner.id, chatId).any { it.artifactId == id }) { "Photo unavailable" }
        artifactStore.read(id)?.second
    }

    private fun captureArtifactHandler(): suspend (com.fsaint.androidagent.model.ToolCall) -> com.fsaint.androidagent.model.ToolResult<Any> = { call ->
        val result = cameraCapability.capture(
            CameraCaptureRequest(
                cameraId = call.arguments["cameraId"],
                maxWidth = call.arguments["maxWidth"]?.toIntOrNull() ?: 1920,
                maxHeight = call.arguments["maxHeight"]?.toIntOrNull() ?: 1080,
                maxBytes = call.arguments["maxBytes"]?.toIntOrNull() ?: 4_000_000,
            ),
        )
        val image = result.payload
        if (result.success && image != null) {
            val artifact = artifactStore.store(image.bytes, image.mimeType)
            com.fsaint.androidagent.model.ToolResult(true, artifact, verification = VerificationState.VERIFIED)
        } else {
            com.fsaint.androidagent.model.ToolResult(false, error = result.error, recoverable = result.recoverable)
        }
    }

    /** Keep binary PCM out of the model transcript. Return the same opaque artifact shape as camera.capture. */
    private fun recordAudioArtifactHandler(): suspend (ToolCall) -> com.fsaint.androidagent.model.ToolResult<Any> = { call ->
        val result = microphoneCapability.record(
            MicrophoneRecordRequest(
                durationMs = call.arguments["durationMs"]?.toLongOrNull()?.coerceIn(1, 60_000) ?: 3_000,
                sampleRateHz = call.arguments["sampleRateHz"]?.toIntOrNull() ?: 16_000,
                maxBytes = call.arguments["maxBytes"]?.toIntOrNull()?.coerceIn(8_000, 2_000_000) ?: 320_000,
            ),
        )
        val clip = result.payload
        if (result.success && clip is MicrophoneClip) {
            val artifact = artifactStore.store(wavArtifact(clip), "audio/wav")
            com.fsaint.androidagent.model.ToolResult(true, artifact, verification = VerificationState.VERIFIED)
        } else {
            com.fsaint.androidagent.model.ToolResult(false, error = result.error, recoverable = result.recoverable)
        }
    }

    /** Overrides direct recording tools so they hold the same lease as background media jobs. */
    private fun mediaControlHandlers(): Map<String, suspend (ToolCall) -> ToolResult<Any>> =
        DirectMediaControlHandlers(
            lease = mediaLease,
            onStartVideo = cameraCapability::startVideo,
            onStopVideo = cameraCapability::stopVideo,
            onStartMicrophone = microphoneCapability::start,
            onStopMicrophone = microphoneCapability::stop,
            onRecordMicrophone = recordAudioArtifactHandler(),
            storeVideo = { clip ->
                require(clip.mimeType == "video/mp4") { "Unexpected video MIME type" }
                artifactStore.storeFile(clip.file, clip.mimeType)
            },
        ).handlers()

    private fun wavArtifact(clip: MicrophoneClip): ByteArray {
        val header = java.nio.ByteBuffer.allocate(44).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        header.put("RIFF".toByteArray()); header.putInt(36 + clip.bytes.size); header.put("WAVEfmt ".toByteArray()); header.putInt(16)
        header.putShort(1); header.putShort(clip.channelCount.toShort()); header.putInt(clip.sampleRateHz)
        header.putInt(clip.sampleRateHz * clip.channelCount * 2); header.putShort((clip.channelCount * 2).toShort()); header.putShort(16)
        header.put("data".toByteArray()); header.putInt(clip.bytes.size)
        return header.array() + clip.bytes
    }

    /** Explicitly stops Telegram polling and waits for its durable boundary to close. */
    suspend fun stopTelegramUpdates() = runtimeCoordinator.stop()

    fun startBackgroundRuntime() {
        if (!BackgroundRuntimeNotificationGate(this).canShowRuntimeNotification()) return
        if (BootRecoveryDependencies.coordinator.isRunning) return
        ContextCompat.startForegroundService(this, AgentRuntimeService.startIntent(this))
    }

    fun stopBackgroundRuntime() {
        startService(AgentRuntimeService.stopIntent(this))
    }

    suspend fun stopBackgroundMediaJob(jobId: String) { backgroundJobs.stop(jobId, null) }

    /** Called by the service only after its camera|microphone foreground type is active. */
    fun acknowledgeBackgroundMediaForeground(jobId: String) { mediaForeground.acknowledge(jobId) }
    fun refuseBackgroundMediaForeground(jobId: String, reason: String) { mediaForeground.refuse(jobId, reason) }

    /** Cancels and joins all application work after Telegram's polling boundary is closed. */
    suspend fun shutdown() {
        runtimeCoordinator.stop()
        speaker.shutdown()
        applicationSupervisor.cancelAndJoin()
    }

    override fun onTerminate() {
        runBlocking { shutdown() }
        super.onTerminate()
    }

    fun communicationsAccessStatus(): CommunicationsAccessStatus {
        val roleManager = getSystemService(RoleManager::class.java)
        return CommunicationsAccessStatus(
            smsRoleHeld = roleManager.isRoleHeld(RoleManager.ROLE_SMS),
            dialerRoleHeld = roleManager.isRoleHeld(RoleManager.ROLE_DIALER),
            notificationListenerEnabled = isNotificationListenerEnabled(
                packageName,
                Settings.Secure.getString(contentResolver, "enabled_notification_listeners"),
            ),
            postNotificationsPermissionGranted = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED,
            capabilityPermissionsGranted = COMMUNICATIONS_PERMISSIONS.all {
                checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED
            },
        )
    }

    fun createScreenCaptureConsentIntent(): Intent = screenCaptureAdapter.createConsentIntent()

    /** A snapshot of what is set up, read from the phone each time. */
    suspend fun setupState(): com.fsaint.androidagent.ui.SetupState {
        val owner = principals.owner()
        val roles = getSystemService(RoleManager::class.java)
        val configurations = mcpConfigurations()
        val access = communicationsAccessStatus()
        val states = mcpConnections.states.value
        return com.fsaint.androidagent.ui.SetupState(
            ownerNumber = owner?.e164,
            ownerSet = owner != null,
            model = modelConnection(),
            telegramTokenSaved = runCatching { telegramBotCredentials.apiToken() }.isSuccess,
            telegramOwnerId = telegramOwnerChat.read(),
            telegramLink = telegramUpdates.link.value,
            granted = (com.fsaint.androidagent.ui.PhoneFeature.entries.flatMap { it.permissions } + com.fsaint.androidagent.ui.SMS_PERMISSIONS)
                .filterTo(mutableSetOf()) { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED },
            defaultSmsApp = access.smsRoleHeld,
            defaultAssistant = roles.isRoleHeld(RoleManager.ROLE_ASSISTANT),
            readsNotifications = access.notificationListenerEnabled,
            controlsApps = isNotificationListenerEnabled(packageName, Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)),
            notificationsAllowed = BackgroundRuntimeNotificationGate(this).canShowRuntimeNotification(),
            batteryUnrestricted = getSystemService(android.os.PowerManager::class.java).isIgnoringBatteryOptimizations(packageName),
            running = BootRecoveryDependencies.coordinator.isRunning,
            services = configurations.size,
            servicesWorking = configurations.count { states[it.id]?.status == "READY" },
        )
    }

    suspend fun modelConnection() = ModelConnection(
        modelSettings.provider(),
        ModelProvider.entries.associateWith(modelSettings::model),
        ModelProvider.entries.filterTo(mutableSetOf()) { modelCredentials.getValue(it).hasKey() },
    )

    suspend fun saveModelApiKey(provider: ModelProvider, value: String): CredentialOutcome {
        val owner = principals.owner() ?: return CredentialOutcome.DENIED
        return modelCredentials.getValue(provider).set(owner, value)
    }

    suspend fun chooseModelProvider(provider: ModelProvider): Boolean {
        val owner = principals.owner() ?: return false
        return modelSettings.setProvider(owner, provider)
    }

    suspend fun saveModel(provider: ModelProvider, value: String): Boolean {
        val owner = principals.owner() ?: return false
        return modelSettings.setModel(owner, provider, value)
    }

    suspend fun saveTelegramBotToken(value: String): CredentialOutcome {
        val owner = principals.owner() ?: return CredentialOutcome.DENIED
        return telegramBotCredentials.set(owner, value)
    }

    fun saveTelegramOwnerChatId(value: String): Boolean = telegramOwnerChat.write(value)

    suspend fun mcpConfigurations(): List<McpConfigurationEntity> = durableState.mcpConfigurations()
    suspend fun addMcpServer(draft: com.fsaint.androidagent.ui.McpServerDraft): Result<Unit> = runCatching {
        requireNotNull(principals.owner()) { "Set up an owner before adding an MCP server." }
        require(draft.name.isNotBlank()) { "Enter a display name." }
        com.fsaint.androidagent.mcp.validateMcpEndpoint(draft.endpoint)
        require(draft.endpoint.length <= 512) { "Endpoint is too long." }
        val id = java.util.UUID.randomUUID().toString()
        durableState.save(McpConfigurationEntity(id, draft.name.take(80), com.fsaint.androidagent.ui.encodeMcpDraft(draft)))
        mcpCatalog += id
        applicationScope.launch { runCatching { refreshMcpServer(id) } }
    }
    suspend fun removeMcpServer(id: String) {
        requireNotNull(principals.owner())
        durableState.deleteMcpConfiguration(id); mcpCatalog.remove(id); mcpConnections.invalidate(id)
    }
    suspend fun refreshMcpServer(id: String) = withContext(Dispatchers.IO) {
        val owner = requireNotNull(principals.owner())
        mcpConnections.refresh(scopes.sessionFor(owner, "LOCAL_API"), id)
    }

    fun acceptScreenCaptureGrant(resultCode: Int, data: Intent?) {
        screenCaptureAdapter.acceptGrant(resultCode, data)
    }

    private suspend fun acceptMessage(event: AgentEvent) {
        inbox.accept(event)
        val channel = checkNotNull(DurableInbox.channelOf(event))
        if (answerStoredMessages(channel) != null || runtimeStoppedByOwner) return
        // The runtime is down (process restart, app update). Bring it back, and answer either way.
        runCatching { startBackgroundRuntime() }
            .onFailure { android.util.Log.w("DarkLordInbox", "runtime start refused: ${it::class.simpleName}") }
        applicationScope.launch { inbox.drain(channel) }
    }

    /** Null when the runtime is not running; the messages stay stored. */
    private fun answerStoredMessages(channel: String): Job? = runtimeCoordinator.launch { inbox.drain(channel) }

    /** Stop means stop: messages are stored but not answered until the owner starts the runtime again. */
    var runtimeStoppedByOwner: Boolean
        get() = inboxPreferences.getBoolean("stopped_by_owner", false)
        set(value) { inboxPreferences.edit().putBoolean("stopped_by_owner", value).apply() }

    private fun dispatch(event: AgentEvent, channel: String) {
        if (DurableInbox.channelOf(event) != null) applicationScope.launch { acceptMessage(event) }
        else if (channel == "NOTIFICATION") runtimeCoordinator.launch { dispatchNow(event, channel) }
        else applicationScope.launch { dispatchNow(event, channel) }
    }

    private suspend fun dispatchNow(event: AgentEvent, channel: String) {
        when (routeEvent(channel, event)) {
            EventRoute.OWNER_COMMAND -> {
                val normalizedSource = phoneNumbers.normalize(event.source)
                val sender = principals.lookup(normalizedSource)
                    ?: Principal("unknown:$normalizedSource", normalizedSource, PrincipalRole.UNKNOWN)
                ownerCommandProcessor.process(sender, event)
            }
            EventRoute.SMS_TRANSPORT -> recordSmsTransportEvidence(event)
            EventRoute.RECORD_ONLY -> recordWithoutConversation(event, channel)
            EventRoute.CONVERSATION -> dispatcher.dispatch(event, channel)
        }
    }

    /** Notifications and call state are evidence only: they never run the model or send a reply. */
    private suspend fun recordWithoutConversation(event: AgentEvent, channel: String) {
        eventStore.enqueue(event)
        auditStore.append(
            AuditRecord(
                id = "${event.id}:recorded",
                occurredAtEpochMs = event.occurredAtEpochMs,
                eventId = event.id,
                principalId = "${channel.lowercase()}:${event.source}",
                scopeId = "unknown",
                sessionId = "${channel.lowercase()}:${event.source}:$channel",
                tool = event.type,
                authorization = AuthorizationDecision.ALLOW,
                verification = VerificationState.UNVERIFIED,
                result = "recorded",
            ),
        )
        eventStore.markCompleted(event.id)
    }

    private fun ownerStatus(): String {
        val access = communicationsAccessStatus()
        return "SMS role: ${access.smsRoleHeld}; dialer role: ${access.dialerRoleHeld}; notification access: ${access.notificationListenerEnabled}; notification permission: ${access.postNotificationsPermissionGranted}."
    }

    private suspend fun recordSmsTransportEvidence(event: AgentEvent) {
        val normalizedSource = phoneNumbers.normalize(event.source)
        val principal = principals.lookup(normalizedSource)
            ?: Principal("unknown:$normalizedSource", normalizedSource, PrincipalRole.UNKNOWN)
        val verification = event.payload["verification"]?.let { name ->
            runCatching { VerificationState.valueOf(name) }.getOrDefault(VerificationState.UNVERIFIED)
        } ?: VerificationState.UNVERIFIED
        eventStore.enqueue(event)
        auditStore.append(
            AuditRecord(
                id = "${event.id}:transport",
                occurredAtEpochMs = event.occurredAtEpochMs,
                eventId = event.id,
                principalId = principal.id,
                scopeId = principal.role.name.lowercase(),
                sessionId = "${principal.id}:SMS",
                tool = event.type,
                authorization = AuthorizationDecision.ALLOW,
                verification = verification,
                result = "SMS transport ${event.payload["resultCode"].orEmpty()}",
            ),
        )
        eventStore.markCompleted(event.id)
    }

    private companion object {
        val COMMUNICATIONS_PERMISSIONS = listOf(
            android.Manifest.permission.READ_SMS,
            android.Manifest.permission.RECEIVE_SMS,
            android.Manifest.permission.SEND_SMS,
            android.Manifest.permission.READ_PHONE_STATE,
            android.Manifest.permission.READ_CALL_LOG,
            android.Manifest.permission.CALL_PHONE,
        )
        const val INBOX_SWEEP_MS = 60_000L
    }
}


internal fun isNotificationListenerEnabled(packageName: String, enabledListeners: String?): Boolean =
    enabledListeners
        ?.split(':')
        ?.mapNotNull(ComponentName::unflattenFromString)
        ?.any { it.packageName == packageName }
        ?: false

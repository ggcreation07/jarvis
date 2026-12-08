package com.jarvis.app.platform

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.jarvis.app.data.ai.ByoAiClient
import com.jarvis.app.data.ai.FetchModelsResult
import com.jarvis.app.data.ai.FirebaseAiService
import com.jarvis.app.data.ai.KeyCheckStatus
import com.jarvis.app.data.ai.ModelListSource
import com.jarvis.app.data.ai.ProviderModelsUiState
import com.jarvis.app.data.ai.QuotaUsageSnapshot
import com.jarvis.app.data.local.ConfigStore
import com.jarvis.app.data.local.JarvisDatabase
import com.jarvis.app.data.local.JarvisRepository
import com.jarvis.app.data.network.JarvisHttpTools
import com.jarvis.app.data.security.DeviceIdentityManager
import com.jarvis.app.data.security.SecureSecretStore
import com.jarvis.app.domain.brain.JarvisOrchestrator
import com.jarvis.app.domain.brain.ToolExecutor
import com.jarvis.app.domain.brain.TurnProgressEvent
import com.jarvis.app.domain.model.ActionLogItem
import com.jarvis.app.domain.model.AgendaItem
import com.jarvis.app.domain.model.ArchivedThreadSummary
import com.jarvis.app.domain.model.BYO_LLM_PROVIDER_IDS
import com.jarvis.app.domain.model.BrainConfig
import com.jarvis.app.domain.model.ChatMessageItem
import com.jarvis.app.domain.model.CustomLookPreset
import com.jarvis.app.domain.model.FIREBASE_AI_MODELS
import com.jarvis.app.domain.model.FactItem
import com.jarvis.app.domain.model.HandPose
import com.jarvis.app.domain.model.HandsFreeActivity
import com.jarvis.app.domain.model.HudStatus
import com.jarvis.app.domain.model.OverlayType
import com.jarvis.app.domain.model.PlaybookItem
import com.jarvis.app.domain.model.RoutineItem
import com.jarvis.app.domain.model.ScreenConfig
import com.jarvis.app.domain.model.TaskRecordItem
import com.jarvis.app.domain.model.TelemetrySnapshot
import com.jarvis.app.domain.model.ToolActivityItem
import com.jarvis.app.domain.model.WeatherSnapshot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class JarvisAssistantRuntime private constructor(appContext: Context) {

    val context: Context = appContext.applicationContext
    private val runtimeScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val db = JarvisDatabase.getInstance(context)
    private val repository = JarvisRepository(db.jarvisDao())
    private val configStore = ConfigStore(context)
    val secretStore = SecureSecretStore(context)
    private val httpTools = JarvisHttpTools()
    val telemetry = DeviceTelemetry(context)
    val deviceController = DeviceController(context)
    val voiceController = VoiceController(context)
    val capabilityRegistry = DeviceCapabilityRegistry(
        context = context,
        ttsReadyProvider = { voiceController.isTtsReady() },
        speechAvailableProvider = { voiceController.isSpeechRecognitionAvailable() },
        offlineSpeechConfirmedProvider = { voiceController.isOfflineSpeechRecognitionConfirmed() }
    )
    val capabilitiesSnapshot: StateFlow<DeviceCapabilitiesSnapshot>
        get() = capabilityRegistry.capabilities
    private val firebaseAiService = FirebaseAiService()
    private val byoAiClient = ByoAiClient()
    val remotePcClient = RemotePcClient(context)
    private val tvControlClient = TvControlClient()
    private val toolExecutor = ToolExecutor(
        repository = repository,
        configStore = configStore,
        httpTools = httpTools,
        telemetry = telemetry,
        deviceController = deviceController,
        firebaseAiService = firebaseAiService,
        remotePcClient = remotePcClient,
        tvControlClient = tvControlClient,
        appContext = context,
        capabilityRegistry = capabilityRegistry
    )
    private val orchestrator = JarvisOrchestrator(
        repository = repository,
        configStore = configStore,
        secretStore = secretStore,
        firebaseAiService = firebaseAiService,
        byoAiClient = byoAiClient,
        toolExecutor = toolExecutor,
        capabilityRegistry = capabilityRegistry
    )

    val screenConfig: StateFlow<ScreenConfig> = configStore.screenConfig
        .stateIn(runtimeScope, SharingStarted.Eagerly, ScreenConfig())

    val brainConfig: StateFlow<BrainConfig> = configStore.brainConfig
        .stateIn(runtimeScope, SharingStarted.Eagerly, BrainConfig())

    val turns: StateFlow<List<ChatMessageItem>> = repository.currentTurns
        .stateIn(runtimeScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val archivedThreads: StateFlow<List<ArchivedThreadSummary>> = repository.archivedThreads
        .stateIn(runtimeScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val facts: StateFlow<List<FactItem>> = repository.facts
        .stateIn(runtimeScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val routines: StateFlow<List<RoutineItem>> = repository.routines
        .stateIn(runtimeScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val playbooks: StateFlow<List<PlaybookItem>> = repository.playbooks
        .stateIn(runtimeScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val todayKey = RoutineAlarms.isoDate(System.currentTimeMillis())
    private val localAgenda = repository.observeAgendaForDay(todayKey)
    private val calendarAgenda = MutableStateFlow<List<AgendaItem>>(emptyList())

    val todayAgenda: StateFlow<List<AgendaItem>> = combine(localAgenda, calendarAgenda) { local, cal ->
        (local + cal).sortedBy { it.timeLabel }
    }.stateIn(runtimeScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val actionLogs: StateFlow<List<ActionLogItem>> = repository.actionLogs
        .stateIn(runtimeScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val taskRecords: StateFlow<List<TaskRecordItem>> = repository.taskRecords
        .stateIn(runtimeScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _activeOverlay = MutableStateFlow(OverlayType.NONE)
    val activeOverlay: StateFlow<OverlayType> = _activeOverlay.asStateFlow()

    private val _streamingMessage = MutableStateFlow<ChatMessageItem?>(null)
    val streamingMessage: StateFlow<ChatMessageItem?> = _streamingMessage.asStateFlow()

    private val _isBusy = MutableStateFlow(false)
    val isBusy: StateFlow<Boolean> = _isBusy.asStateFlow()

    val hudStatus: StateFlow<HudStatus> = combine(
        voiceController.voiceState,
        _isBusy,
        _streamingMessage
    ) { voiceState, busy, streaming ->
        when {
            voiceState == VoiceControllerState.LISTENING -> HudStatus.LISTENING
            voiceState == VoiceControllerState.SPEAKING -> HudStatus.SPEAKING
            busy && streaming?.toolActivities?.any { it.status == "running" } == true -> HudStatus.WORKING
            busy || voiceState == VoiceControllerState.PROCESSING -> HudStatus.THINKING
            else -> HudStatus.IDLE
        }
    }.stateIn(runtimeScope, SharingStarted.Eagerly, HudStatus.IDLE)

    private val _telemetryState = MutableStateFlow(telemetry.snapshot())
    val telemetryState: StateFlow<TelemetrySnapshot> = _telemetryState.asStateFlow()

    private val _weatherState = MutableStateFlow(WeatherSnapshot())
    val weatherState: StateFlow<WeatherSnapshot> = _weatherState.asStateFlow()

    private val _generatedBitmaps = MutableStateFlow<Map<String, Bitmap>>(emptyMap())
    val generatedBitmaps: StateFlow<Map<String, Bitmap>> = _generatedBitmaps.asStateFlow()

    private val _attachedImage = MutableStateFlow<Pair<String, Bitmap>?>(null)
    val attachedImage: StateFlow<Pair<String, Bitmap>?> = _attachedImage.asStateFlow()

    private val _prefillInput = MutableStateFlow("")
    val prefillInput: StateFlow<String> = _prefillInput.asStateFlow()

    private val _bannerMessage = MutableStateFlow<String?>(null)
    val bannerMessage: StateFlow<String?> = _bannerMessage.asStateFlow()

    private val _assistantLaunchEvent = MutableStateFlow<AssistantLaunchEvent?>(null)
    val assistantLaunchEvent: StateFlow<AssistantLaunchEvent?> = _assistantLaunchEvent.asStateFlow()

    private val _isVoiceSessionActive = MutableStateFlow(false)
    val isVoiceSessionActive: StateFlow<Boolean> = _isVoiceSessionActive.asStateFlow()

    private val _isVoiceOnlyUiActive = MutableStateFlow(false)
    val isVoiceOnlyUiActive: StateFlow<Boolean> = _isVoiceOnlyUiActive.asStateFlow()

    private var assistantLaunchCounter = 0L
    private var lastAssistantActivationMs = 0L

    private val _handsFreeActivity = MutableStateFlow(HandsFreeActivity.READING)
    val handsFreeActivity: StateFlow<HandsFreeActivity> = _handsFreeActivity.asStateFlow()

    private val _readingText = MutableStateFlow(
        "Welcome to J.A.R.V.I.S. Hands-Free Reader.\n\nPaste an article, notes, or recipe steps here to read page by page or follow step by step."
    )
    val readingText: StateFlow<String> = _readingText.asStateFlow()

    private val _readingPage = MutableStateFlow(0)
    val readingPage: StateFlow<Int> = _readingPage.asStateFlow()

    private val _currentStepIndex = MutableStateFlow(0)
    val currentStepIndex: StateFlow<Int> = _currentStepIndex.asStateFlow()

    private val _cameraGestureActive = MutableStateFlow(false)
    val cameraGestureActive: StateFlow<Boolean> = _cameraGestureActive.asStateFlow()

    private val _gesturePracticeMode = MutableStateFlow(false)
    val gesturePracticeMode: StateFlow<Boolean> = _gesturePracticeMode.asStateFlow()

    private val _lastDetectedPose = MutableStateFlow(HandPose.UNKNOWN)
    val lastDetectedPose: StateFlow<HandPose> = _lastDetectedPose.asStateFlow()

    private val _keyStatuses = MutableStateFlow<Map<String, KeyCheckStatus>>(emptyMap())
    val keyStatuses: StateFlow<Map<String, KeyCheckStatus>> = _keyStatuses.asStateFlow()

    private val _providerModels = MutableStateFlow<Map<String, ProviderModelsUiState>>(emptyMap())
    val providerModels: StateFlow<Map<String, ProviderModelsUiState>> = _providerModels.asStateFlow()

    private val _quotaSnapshots = MutableStateFlow<List<QuotaUsageSnapshot>>(emptyList())
    val quotaSnapshots: StateFlow<List<QuotaUsageSnapshot>> = _quotaSnapshots.asStateFlow()

    private val _accessibilityEnabled = MutableStateFlow(false)
    val accessibilityEnabled: StateFlow<Boolean> = _accessibilityEnabled.asStateFlow()

    private val _accessibilityConnected = MutableStateFlow(JarvisAccessibilityService.isConnectedNow())
    val accessibilityConnected: StateFlow<Boolean> = _accessibilityConnected.asStateFlow()

    private val _accessibilityLastError = MutableStateFlow<String?>(null)
    val accessibilityLastError: StateFlow<String?> = _accessibilityLastError.asStateFlow()

    private val _notificationAccessEnabled = MutableStateFlow(false)
    val notificationAccessEnabled: StateFlow<Boolean> = _notificationAccessEnabled.asStateFlow()

    private val _notificationListenerConnected = MutableStateFlow(JarvisNotificationListener.isConnectedNow())
    val notificationListenerConnected: StateFlow<Boolean> = _notificationListenerConnected.asStateFlow()

    private val _notificationLastError = MutableStateFlow<String?>(null)
    val notificationLastError: StateFlow<String?> = _notificationLastError.asStateFlow()

    private val _qrResultBitmap = MutableStateFlow<Bitmap?>(null)
    val qrResultBitmap: StateFlow<Bitmap?> = _qrResultBitmap.asStateFlow()

    private val _clipboardPreview = MutableStateFlow("")
    val clipboardPreview: StateFlow<String> = _clipboardPreview.asStateFlow()

    private val _remoteConnectionStatus = MutableStateFlow("Not connected")
    val remoteConnectionStatus: StateFlow<String> = _remoteConnectionStatus.asStateFlow()

    private val _firstLaunchPermissionSetupNeeded = MutableStateFlow<Boolean?>(null)
    val firstLaunchPermissionSetupNeeded: StateFlow<Boolean?> = _firstLaunchPermissionSetupNeeded.asStateFlow()

    private val _permissionRefreshTick = MutableStateFlow(0)
    val permissionRefreshTick: StateFlow<Int> = _permissionRefreshTick.asStateFlow()

    @Volatile
    var hasAutoPromptedRuntimePermissions: Boolean = false

    private var activeTurnJob: Job? = null
    private var followUpListenJob: Job? = null
    @Volatile
    private var activeTurnToken: Long = 0L

    @Volatile
    private var expectedTtsTurnToken: Long = 0L

    @Volatile
    private var expectedTtsUtteranceId: String? = null

    @Volatile
    private var lastTurnInitiatedByVoice: Boolean = false

    @Volatile
    private var allowAutoFollowUpForCurrentTurn: Boolean = true

    private var consecutiveVoiceErrors: Int = 0
    private var consecutiveRapidTempFailures: Int = 0
    private var consecutiveSilenceFailures: Int = 0
    private var consecutiveTempFailureRetries: Int = 0
    internal var lastListenRetryDelayMsForTest: Long? = null

    internal var byoAiClientOverride: ByoAiClient? = null

    internal var turnExecutorOverride: (
        (
            rawUserInput: String,
            attachedBitmap: Bitmap?,
            history: List<ChatMessageItem>,
            brainConfig: BrainConfig,
            isVoiceTurn: Boolean
        ) -> Flow<TurnProgressEvent>
    )? = null

    init {
        voiceController.elevenLabsTtsCallback = { text, voiceId ->
            val key = secretStore.getSecret(SecureSecretStore.KEY_ELEVENLABS).trim()
            val status = secretStore.getKeyStatus(SecureSecretStore.KEY_ELEVENLABS)
            if (key.isBlank() ||
                status == KeyCheckStatus.INVALID_KEY ||
                status == KeyCheckStatus.QUOTA_EXCEEDED
            ) {
                null
            } else {
                val activeClient = byoAiClientOverride ?: byoAiClient
                activeClient.synthesizeElevenLabsSpeech(
                    apiKey = key,
                    voiceId = voiceId.ifBlank { "JBFqnCBsd6RMkjVDRZzb" },
                    text = text
                )
            }
        }
        runtimeScope.launch {
            val initialScreen = configStore.getScreenConfigOnce()
            _firstLaunchPermissionSetupNeeded.value = !initialScreen.permissionOnboardingCompleted
            val (savedText, savedPage) = configStore.loadReadingSession()
            if (savedText.isNotBlank()) {
                _readingText.value = savedText
                _readingPage.value = savedPage
            }
            refreshServiceStatus()
            refreshTelemetryAndWeather()
            refreshKeyStatuses()
            loadCachedProviderModels()
            refreshCalendarIfEnabled()
        }
        runtimeScope.launch {
            routines.collect { list ->
                RoutineAlarms.syncRoutines(context, list)
            }
        }
        JarvisAccessibilityService.onLiveSnapshotUpdated = { snapshot ->
            toolExecutor.conversationContextManager.recordScreenSnapshot(snapshot)
        }
        runtimeScope.launch {
            JarvisAccessibilityService.isConnectedState.collect { connected ->
                val activeConn = connected && JarvisAccessibilityService.instance != null
                _accessibilityConnected.value = activeConn
                if (!activeConn) {
                    toolExecutor.conversationContextManager.onAccessibilityDisconnected()
                }
                val diag = JarvisAccessibilityService.diagnoseState(context)
                _accessibilityEnabled.value = diag.permissionEnabled
                _accessibilityConnected.value = diag.serviceConnected
                _accessibilityLastError.value = diag.lastConnectionError
                capabilityRegistry.refresh(voiceController.isTtsReady())
            }
        }
        runtimeScope.launch {
            JarvisNotificationListener.isConnectedState.collect { _ ->
                val diag = JarvisNotificationListener.diagnoseState(context)
                _notificationListenerConnected.value = diag.serviceConnected
                _notificationAccessEnabled.value = diag.permissionEnabled
                _notificationLastError.value = diag.lastConnectionError
                capabilityRegistry.refresh(voiceController.isTtsReady())
            }
        }
        runtimeScope.launch {
            while (true) {
                delay(15_000L)
                refreshTelemetryOnly()
                refreshServiceStatus()
            }
        }
        // Only re-arm listening when TTS completes the active response naturally (onDone), never when
        // interrupted by user stop/mute or stale/unrelated from another utterance.
        runtimeScope.launch {
            voiceController.ttsNaturalCompletions.collect { completedUtteranceId ->
                val expectedUttId = expectedTtsUtteranceId
                val matchesUtterance = expectedUttId != null && expectedUttId == completedUtteranceId
                val turnToken = expectedTtsTurnToken
                val state = voiceController.voiceState.value
                if (matchesUtterance &&
                    activeTurnToken == turnToken &&
                    _isVoiceSessionActive.value &&
                    !brainConfig.value.muted &&
                    allowAutoFollowUpForCurrentTurn &&
                    !_isBusy.value &&
                    state != VoiceControllerState.STOPPED &&
                    state != VoiceControllerState.PROCESSING &&
                    state != VoiceControllerState.SPEAKING
                ) {
                    expectedTtsUtteranceId = null
                    scheduleFollowUpListening(
                        delayMs = FOLLOW_UP_LISTEN_DELAY_MS,
                        token = turnToken,
                        reason = "tts_natural_completion"
                    )
                }
            }
        }
        runtimeScope.launch {
            voiceController.ttsSpeechFailures.collect { failedUtteranceId ->
                val expectedUttId = expectedTtsUtteranceId
                val matchesUtterance = expectedUttId != null && expectedUttId == failedUtteranceId
                val turnToken = expectedTtsTurnToken
                if (!matchesUtterance || activeTurnToken != turnToken) {
                    return@collect
                }
                expectedTtsUtteranceId = null
                if (_isVoiceSessionActive.value || lastTurnInitiatedByVoice) {
                    _bannerMessage.value = voiceController.voiceError.value ?: "Voice playback interrupted."
                }
                val state = voiceController.voiceState.value
                if (_isVoiceSessionActive.value &&
                    !brainConfig.value.muted &&
                    allowAutoFollowUpForCurrentTurn &&
                    !_isBusy.value &&
                    state != VoiceControllerState.STOPPED &&
                    state != VoiceControllerState.PROCESSING &&
                    state != VoiceControllerState.SPEAKING
                ) {
                    scheduleFollowUpListening(
                        delayMs = FOLLOW_UP_LISTEN_DELAY_MS,
                        token = turnToken,
                        reason = "tts_speech_failure"
                    )
                }
            }
        }
        runtimeScope.launch {
            voiceController.isSpeaking.collect { speaking ->
                if (speaking) {
                    followUpListenJob?.cancel()
                }
            }
        }
    }

    private fun scheduleFollowUpListening(
        delayMs: Long = FOLLOW_UP_LISTEN_DELAY_MS,
        token: Long = activeTurnToken,
        reason: String = "follow_up"
    ) {
        followUpListenJob?.cancel()
        val voiceState = voiceController.voiceState.value
        if (!_isVoiceSessionActive.value ||
            brainConfig.value.muted ||
            activeTurnToken != token ||
            voiceState == VoiceControllerState.STOPPED
        ) {
            return
        }
        android.util.Log.d("JarvisVoice", "SCHEDULE_FOLLOW_UP delayMs=$delayMs reason=$reason token=$token")
        followUpListenJob = runtimeScope.launch {
            delay(delayMs)
            followUpListenJob = null
            val curState = voiceController.voiceState.value
            if (activeTurnToken == token &&
                _isVoiceSessionActive.value &&
                !brainConfig.value.muted &&
                !_isBusy.value &&
                curState == VoiceControllerState.IDLE &&
                !voiceController.isListeningOrPending() &&
                !voiceController.isSpeaking.value &&
                hasRecordAudioPermission()
            ) {
                startAssistantListeningIfIdle(startForegroundServiceIfPermitted = false, isAutoRetry = true)
            }
        }
    }

    internal fun isLastTurnInitiatedByVoiceForTest(): Boolean = lastTurnInitiatedByVoice
    internal fun isAutoFollowUpAllowedForTest(): Boolean = allowAutoFollowUpForCurrentTurn
    internal fun isTurnActiveForTest(): Boolean = activeTurnJob?.isActive == true
    internal fun isFollowUpScheduledForTest(): Boolean = followUpListenJob?.isActive == true
    internal fun getRapidTempFailureCountForTest(): Int = consecutiveRapidTempFailures
    internal fun getSilenceFailureCountForTest(): Int = consecutiveSilenceFailures
    internal fun getTempFailureRetryCountForTest(): Int = consecutiveTempFailureRetries
    internal fun getConversationContextManagerForTest() = toolExecutor.conversationContextManager
    internal fun getTaskContextStoreForTest() = toolExecutor.taskContextStore

    fun hasRecordAudioPermission(): Boolean =
        ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

    fun deviceIdentity(): DeviceIdentityManager.Info = remotePcClient.deviceInfo()

    fun openOverlay(type: OverlayType) {
        if (type == OverlayType.CHAT) {
            _activeOverlay.value = OverlayType.NONE
            return
        }
        _activeOverlay.value = type
        if (type == OverlayType.SKILLS) {
            _clipboardPreview.value = deviceController.readClipboard()
        } else if (type == OverlayType.SETTINGS || type == OverlayType.PERMISSION_ONBOARDING) {
            refreshServiceStatus()
            if (type == OverlayType.SETTINGS) {
                _quotaSnapshots.value = byoAiClient.allQuotaSnapshots()
            }
        }
    }

    fun closeOverlay() {
        _activeOverlay.value = OverlayType.NONE
    }

    fun completePermissionOnboarding() {
        _firstLaunchPermissionSetupNeeded.value = false
        updateScreen { it.copy(permissionOnboardingCompleted = true) }
        if (_activeOverlay.value == OverlayType.PERMISSION_ONBOARDING) {
            _activeOverlay.value = OverlayType.NONE
        }
    }

    fun markPermissionsUpdated() {
        _permissionRefreshTick.value = _permissionRefreshTick.value + 1
        refreshServiceStatus(attemptSafeReconnect = true)
        refreshCalendarIfEnabled()
    }

    fun consumeBanner() {
        _bannerMessage.value = null
    }

    fun showBanner(msg: String) {
        _bannerMessage.value = msg
    }

    fun refreshServiceStatus(attemptSafeReconnect: Boolean = true) {
        if (attemptSafeReconnect && !JarvisNotificationListener.isConnectedNow()) {
            val notifEnabled = runCatching { JarvisNotificationListener.isEnabled(context) }.getOrDefault(false)
            if (notifEnabled) {
                JarvisNotificationListener.requestRebindIfEnabledAndDisconnected(context, force = false)
            }
        }
        val a11yDiag = JarvisAccessibilityService.diagnoseState(context)
        _accessibilityEnabled.value = a11yDiag.permissionEnabled
        _accessibilityConnected.value = a11yDiag.serviceConnected
        _accessibilityLastError.value = a11yDiag.lastConnectionError

        val notifDiag = JarvisNotificationListener.diagnoseState(context)
        _notificationAccessEnabled.value = notifDiag.permissionEnabled
        _notificationListenerConnected.value = notifDiag.serviceConnected
        _notificationLastError.value = notifDiag.lastConnectionError

        capabilityRegistry.refresh(voiceController.isTtsReady())
        _permissionRefreshTick.value = _permissionRefreshTick.value + 1
    }

    fun reconnectServices() {
        val notifRebindRequested = JarvisNotificationListener.requestRebindIfEnabledAndDisconnected(
            context = context,
            force = true
        )
        refreshServiceStatus(attemptSafeReconnect = false)

        val a11yOk = _accessibilityConnected.value
        val a11yEnabled = _accessibilityEnabled.value
        val notifOk = _notificationListenerConnected.value
        val notifEnabled = _notificationAccessEnabled.value

        _bannerMessage.value = when {
            a11yOk && notifOk ->
                "Accessibility Phone Control and Notification Reader are both connected."
            notifRebindRequested && !notifOk ->
                "Requested Android Notification Reader rebind. If it remains disconnected on MIUI or Android 9, enable Autostart and set Battery saver to No restrictions."
            a11yEnabled && !a11yOk ->
                "Accessibility permission is enabled, but Android has not bound the service. Disable Battery optimization/enable Autostart (MIUI/Android 9) and toggle JARVIS Phone Control off and back on."
            !a11yEnabled && !notifEnabled ->
                "Enable JARVIS in Accessibility Settings and Notification Access Settings to connect."
            else ->
                "Service statuses refreshed."
        }
    }

    fun refreshDeviceCapabilities(): DeviceCapabilitiesSnapshot =
        capabilityRegistry.refresh(voiceController.isTtsReady())

    private fun refreshTelemetryOnly() {
        val currentNet = _telemetryState.value.network
        val updated = telemetry.snapshot()
        _telemetryState.value = updated.copy(
            network = updated.network.copy(
                publicIp = currentNet.publicIp,
                cityRegion = currentNet.cityRegion
            )
        )
    }

    fun refreshTelemetryAndWeather() {
        runtimeScope.launch {
            refreshTelemetryOnly()
            val cfg = brainConfig.value
            val ip = httpTools.ipGeoLookup()
            if (ip != null) {
                _telemetryState.value = _telemetryState.value.copy(
                    network = telemetry.readNetworkSnapshot(ip.ip, ip.place.ifBlank { "—" })
                )
            }
            val coords: Triple<Double, Double, String>? = when {
                cfg.pinnedLocation.isNotBlank() -> {
                    httpTools.geocode(cfg.pinnedLocation)?.let { Triple(it.lat, it.lon, cfg.pinnedLocation) }
                }
                else -> {
                    val gps = telemetry.lastKnownDeviceLocation()
                    if (gps != null) {
                        Triple(gps.first, gps.second, ip?.place?.ifBlank { "Current location" } ?: "Current location")
                    } else {
                        ip?.let { Triple(it.lat, it.lon, it.place) }
                    }
                }
            }
            if (coords != null) {
                _weatherState.value = httpTools.fetchWeather(coords.first, coords.second, coords.third)
            } else {
                _weatherState.value = WeatherSnapshot(error = "Location unavailable")
            }
        }
    }

    fun refreshCalendarIfEnabled() {
        runtimeScope.launch(Dispatchers.IO) {
            if (brainConfig.value.calendarSyncEnabled && deviceController.hasCalendarPermission()) {
                calendarAgenda.value = deviceController.readTodaysCalendarEvents()
            } else {
                calendarAgenda.value = emptyList()
            }
        }
    }

    fun sendUserMessage(
        text: String,
        openChatIfHome: Boolean = false,
        initiatedByVoice: Boolean = false
    ) {
        val trimmed = text.trim()
        val attached = _attachedImage.value
        if (trimmed.isEmpty() && attached == null) return

        val finalPrompt = if (trimmed.isEmpty()) "Analyze this image." else trimmed
        _prefillInput.value = ""
        if (openChatIfHome) {
            _activeOverlay.value = OverlayType.NONE
        }

        lastTurnInitiatedByVoice = initiatedByVoice
        followUpListenJob?.cancel()
        activeTurnJob?.cancel()
        val token = ++activeTurnToken
        _isBusy.value = true
        activeTurnJob = runtimeScope.launch {
            var nextPrompt: String? = finalPrompt
            var nextAttached: Pair<String, Bitmap>? = attached
            var depth = 0
            while (nextPrompt != null && activeTurnToken == token) {
                val queuedRoutine = executeSingleTurn(
                    prompt = nextPrompt,
                    attached = nextAttached,
                    initiatedByVoice = initiatedByVoice,
                    canChainRoutine = depth < MAX_ROUTINE_CHAIN_DEPTH,
                    token = token
                )
                if (activeTurnToken != token) break
                nextPrompt = queuedRoutine?.takeIf { it.isNotBlank() }
                nextAttached = null
                depth += 1
            }
        }
    }

    private suspend fun executeSingleTurn(
        prompt: String,
        attached: Pair<String, Bitmap>?,
        initiatedByVoice: Boolean,
        canChainRoutine: Boolean,
        token: Long
    ): String? {
        if (activeTurnToken != token) return null
        _isBusy.value = true
        val cfg = brainConfig.value
        voiceController.languageDetectionManager.detect(
            rawInput = prompt,
            preferredLanguage = cfg.preferredLanguage,
            autoDetect = cfg.autoLanguageDetectionEnabled
        )
        val userMsg = ChatMessageItem(
            role = "user",
            content = prompt,
            agentId = cfg.selectedAgentId,
            attachmentLabel = attached?.first.orEmpty()
        )
        repository.addTurn(userMsg)
        if (attached != null && activeTurnToken == token) {
            _attachedImage.value = null
        }

        val history = repository.getCurrentTurnsOnce().dropLast(1)
        var latestActivities: List<ToolActivityItem> = emptyList()
        var activeAgent = cfg.selectedAgentId
        var generatedImgKey = ""
        var generatedQrText = ""
        var pendingRoutinePrompt: String? = null
        var turnFinished = false

        if (activeTurnToken == token) {
            _streamingMessage.value = ChatMessageItem(
                role = "assistant",
                content = "",
                agentId = activeAgent,
                isStreaming = true
            )
        }

        val acousticSnapshot = if (initiatedByVoice) voiceController.lastAcousticMetrics.value else null
        val turnFlow = turnExecutorOverride?.invoke(
            prompt,
            attached?.second,
            history,
            cfg,
            initiatedByVoice
        ) ?: orchestrator.executeTurn(
            rawUserInput = prompt,
            attachedBitmap = attached?.second,
            history = history,
            brainConfig = cfg,
            isVoiceTurn = initiatedByVoice,
            acousticMetrics = acousticSnapshot
        )

        try {
            turnFlow.collect { event ->
                if (activeTurnToken != token) return@collect
                when (event) {
                    is TurnProgressEvent.AgentSelected -> {
                        activeAgent = event.agentId
                        if (activeTurnToken == token) {
                            _streamingMessage.value = _streamingMessage.value?.copy(agentId = activeAgent)
                        }
                    }
                    is TurnProgressEvent.ToolActivitiesUpdated -> {
                        latestActivities = event.activities
                        if (activeTurnToken == token) {
                            _streamingMessage.value = _streamingMessage.value?.copy(toolActivities = latestActivities)
                        }
                    }
                    is TurnProgressEvent.StreamingText -> {
                        if (activeTurnToken == token) {
                            _streamingMessage.value = _streamingMessage.value?.copy(content = event.text)
                        }
                    }
                    is TurnProgressEvent.SideEffect -> {
                        if (activeTurnToken == token) {
                            val eff = event.effect
                            eff.openOverlay?.let { _activeOverlay.value = it }
                            if (eff.clearChat) repository.clearCurrentChatWithoutArchiving()
                            eff.generatedBitmap?.let { bmp ->
                                val key = "img_${System.currentTimeMillis()}"
                                generatedImgKey = key
                                _generatedBitmaps.value = _generatedBitmaps.value + (key to bmp)
                            }
                            eff.qrBitmap?.let { bmp ->
                                val key = "qr_${System.currentTimeMillis()}"
                                generatedImgKey = key
                                generatedQrText = eff.qrText
                                _generatedBitmaps.value = _generatedBitmaps.value + (key to bmp)
                            }
                            eff.runRoutinePrompt?.let { rPrompt ->
                                if (canChainRoutine && rPrompt.isNotBlank() && pendingRoutinePrompt == null) {
                                    pendingRoutinePrompt = rPrompt.trim()
                                }
                            }
                        }
                    }
                    is TurnProgressEvent.Finished -> {
                        if (turnFinished || activeTurnToken != token) return@collect
                        turnFinished = true
                        if (activeTurnToken == token) {
                            _streamingMessage.value = null
                        }
                        val willChainRoutine = !event.isError && !pendingRoutinePrompt.isNullOrBlank()
                        val finalMsg = ChatMessageItem(
                            role = "assistant",
                            content = event.replyText,
                            agentId = event.agentId,
                            toolActivities = event.activities,
                            generatedImageKey = generatedImgKey,
                            qrText = generatedQrText,
                            isError = event.isError
                        )
                        repository.addTurn(finalMsg)
                        _quotaSnapshots.value = byoAiClient.allQuotaSnapshots()

                        if (!willChainRoutine) {
                            if (activeTurnToken == token) {
                                _isBusy.value = false
                                handleTurnCompletedOutput(
                                    replyText = event.replyText,
                                    isError = event.isError,
                                    initiatedByVoice = initiatedByVoice,
                                    cfg = cfg,
                                    token = token
                                )
                            }
                        } else {
                            if (activeTurnToken == token) {
                                _isBusy.value = true
                            }
                        }
                    }
                }
            }

            if (!turnFinished) {
                if (activeTurnToken == token) {
                    _streamingMessage.value = null
                    _isBusy.value = false
                    handleTurnCompletedOutput(
                        replyText = "Sorry, I couldn't complete that request. Please try again.",
                        isError = true,
                        initiatedByVoice = initiatedByVoice,
                        cfg = cfg,
                        token = token
                    )
                }
                return null
            }
            return pendingRoutinePrompt
        } catch (e: CancellationException) {
            if (activeTurnToken == token) {
                _streamingMessage.value = null
                _isBusy.value = false
                voiceController.markProcessingFinished("turn_cancelled")
            }
            throw e
        } catch (e: Exception) {
            if (activeTurnToken == token) {
                _streamingMessage.value = null
                val errMsg = e.localizedMessage?.takeIf { it.isNotBlank() }
                    ?: "Sorry, something went wrong while processing that request."
                runCatching {
                    repository.addTurn(
                        ChatMessageItem(
                            role = "assistant",
                            content = errMsg,
                            agentId = activeAgent,
                            toolActivities = latestActivities,
                            isError = true
                        )
                    )
                }
                _isBusy.value = false
                handleTurnCompletedOutput(
                    replyText = errMsg,
                    isError = true,
                    initiatedByVoice = initiatedByVoice,
                    cfg = cfg,
                    token = token
                )
            }
            return null
        }
    }

    private fun handleTurnCompletedOutput(
        replyText: String,
        isError: Boolean,
        initiatedByVoice: Boolean,
        cfg: BrainConfig,
        token: Long
    ) {
        if (activeTurnToken != token) return
        val isVoiceContext = _isVoiceSessionActive.value || initiatedByVoice
        if (!isError) {
            consecutiveVoiceErrors = 0
            consecutiveRapidTempFailures = 0
            consecutiveSilenceFailures = 0
            consecutiveTempFailureRetries = 0
            allowAutoFollowUpForCurrentTurn = _isVoiceSessionActive.value && !cfg.muted
            if (cfg.voiceTtsEnabled && !cfg.muted) {
                // Concurrent AudioRecord barge-in is disabled by default for Android 9 stability
                // and to avoid cutting off TTS responses prematurely.
                val allowBargeIn = isVoiceContext && cfg.voiceBargeInEnabled && hasRecordAudioPermission()
                expectedTtsTurnToken = token
                val spoke = voiceController.speak(
                    text = replyText,
                    enableBargeIn = allowBargeIn,
                    brainConfig = cfg,
                    onBargeInDetected = { handleVoiceBargeIn() }
                )
                if (spoke) {
                    expectedTtsUtteranceId = voiceController.lastStartedUtteranceId()
                } else {
                    expectedTtsUtteranceId = null
                    voiceController.markProcessingFinished("turn_tts_not_started")
                    if (isVoiceContext && (!voiceController.isTtsReady() || voiceController.voiceError.value != null)) {
                        _bannerMessage.value = voiceController.voiceError.value ?: "Voice playback unavailable."
                    }
                    if (_isVoiceSessionActive.value && !cfg.muted && activeTurnToken == token) {
                        scheduleFollowUpListening(delayMs = FOLLOW_UP_LISTEN_DELAY_MS, token = token, reason = "tts_unavailable_fallback")
                    }
                }
            } else {
                expectedTtsUtteranceId = null
                voiceController.markProcessingFinished("turn_tts_muted_or_disabled")
                if (_isVoiceSessionActive.value && !cfg.muted && activeTurnToken == token) {
                    scheduleFollowUpListening(delayMs = FOLLOW_UP_LISTEN_DELAY_MS, token = token, reason = "tts_disabled_follow_up")
                }
            }
            return
        }

        if (!isVoiceContext) {
            allowAutoFollowUpForCurrentTurn = false
            expectedTtsUtteranceId = null
            voiceController.markProcessingFinished("non_voice_turn_error")
            return
        }

        consecutiveVoiceErrors += 1
        val canAutoRearm = _isVoiceSessionActive.value &&
            !cfg.muted &&
            consecutiveVoiceErrors < MAX_CONSECUTIVE_VOICE_ERRORS
        allowAutoFollowUpForCurrentTurn = canAutoRearm

        val spokenNotice = buildSpokenErrorNotice(replyText)
        _bannerMessage.value = spokenNotice

        if (cfg.voiceTtsEnabled && !cfg.muted) {
            expectedTtsTurnToken = token
            val spoke = voiceController.speak(
                text = spokenNotice,
                enableBargeIn = canAutoRearm && cfg.voiceBargeInEnabled && hasRecordAudioPermission(),
                brainConfig = cfg,
                onBargeInDetected = { handleVoiceBargeIn() }
            )
            if (spoke) {
                expectedTtsUtteranceId = voiceController.lastStartedUtteranceId()
            } else {
                expectedTtsUtteranceId = null
                voiceController.markProcessingFinished("error_tts_not_started")
                if (canAutoRearm && activeTurnToken == token) {
                    scheduleFollowUpListening(delayMs = FOLLOW_UP_LISTEN_DELAY_MS, token = token, reason = "error_tts_unavailable")
                }
            }
        } else {
            expectedTtsUtteranceId = null
            voiceController.markProcessingFinished("error_tts_disabled")
            if (canAutoRearm && activeTurnToken == token) {
                scheduleFollowUpListening(delayMs = FOLLOW_UP_LISTEN_DELAY_MS, token = token, reason = "error_tts_disabled")
            }
        }
    }

    private fun buildSpokenErrorNotice(rawError: String): String {
        val cleaned = voiceController.sanitizeTextForSpeech(rawError)
        val looksTechnical = cleaned.contains("Exception", ignoreCase = true) ||
            cleaned.contains("stacktrace", ignoreCase = true) ||
            cleaned.length > 220
        return if (cleaned.isBlank() || looksTechnical) {
            "Sorry, I ran into an issue completing that request. Please try again."
        } else {
            cleaned
        }
    }

    internal fun handleVoiceBargeIn() {
        followUpListenJob?.cancel()
        if (brainConfig.value.muted ||
            !hasRecordAudioPermission() ||
            _isBusy.value ||
            voiceController.isListeningOrPending()
        ) {
            return
        }
        if (_isVoiceSessionActive.value) {
            startAssistantListeningIfIdle(startForegroundServiceIfPermitted = false)
        } else if (lastTurnInitiatedByVoice) {
            voiceController.startListening(
                onFinalResult = { spoken ->
                    sendUserMessage(spoken, openChatIfHome = false, initiatedByVoice = true)
                },
                onFailure = { msg ->
                    _bannerMessage.value = msg
                }
            )
        }
    }

    fun stopCurrentWork() {
        followUpListenJob?.cancel()
        activeTurnToken++
        expectedTtsTurnToken = activeTurnToken
        expectedTtsUtteranceId = null
        toolExecutor.cancelActiveUiTask()
        activeTurnJob?.cancel()
        allowAutoFollowUpForCurrentTurn = false
        consecutiveVoiceErrors = 0
        consecutiveRapidTempFailures = 0
        consecutiveSilenceFailures = 0
        consecutiveTempFailureRetries = 0
        _streamingMessage.value = null
        _isBusy.value = false
        voiceController.cancelListening(reason = "stop_current_work")
        voiceController.stopSpeaking()
    }

    fun toggleVoiceInput() {
        followUpListenJob?.cancel()
        consecutiveVoiceErrors = 0
        if (voiceController.isSpeaking.value) {
            voiceController.stopSpeaking()
            return
        }
        if (voiceController.isListeningOrPending()) {
            voiceController.stopListening(reason = "toggle_voice_input")
            return
        }
        voiceController.resumeFromStopped("toggle_voice_input")
        voiceController.startListening(
            onFinalResult = { spoken ->
                sendUserMessage(spoken, openChatIfHome = false, initiatedByVoice = true)
            },
            onFailure = { msg ->
                _bannerMessage.value = msg
            },
            isAutoRestart = false
        )
    }

    fun startInAppVoiceMode(): Boolean {
        if (!hasRecordAudioPermission()) {
            _bannerMessage.value = "Microphone permission is needed for Voice Mode."
            return false
        }
        followUpListenJob?.cancel()
        consecutiveVoiceErrors = 0
        consecutiveRapidTempFailures = 0
        consecutiveSilenceFailures = 0
        consecutiveTempFailureRetries = 0
        lastListenRetryDelayMsForTest = null
        allowAutoFollowUpForCurrentTurn = true
        voiceController.resumeFromStopped("start_in_app_voice_mode")
        _activeOverlay.value = OverlayType.NONE
        _isVoiceOnlyUiActive.value = true
        return startAssistantListeningIfIdle(startForegroundServiceIfPermitted = true, isAutoRetry = false)
    }

    fun interruptSpeechAndListen(): Boolean {
        if (!_isVoiceSessionActive.value || !voiceController.isSpeaking.value || _isBusy.value) {
            return false
        }
        followUpListenJob?.cancel()
        expectedTtsUtteranceId = null
        allowAutoFollowUpForCurrentTurn = true
        voiceController.stopSpeaking(interruptedByBargeIn = true)
        return startAssistantListeningIfIdle(startForegroundServiceIfPermitted = false, isAutoRetry = false)
    }

    fun activateVoiceOnlyUi(
        action: String,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        val accepted = onAssistantActivated(action = action, nowMs = nowMs)
        if (accepted) {
            consecutiveVoiceErrors = 0
            consecutiveRapidTempFailures = 0
            consecutiveSilenceFailures = 0
            consecutiveTempFailureRetries = 0
            lastListenRetryDelayMsForTest = null
            allowAutoFollowUpForCurrentTurn = true
            voiceController.resumeFromStopped("activate_voice_only_ui")
            _isVoiceOnlyUiActive.value = true
            _isVoiceSessionActive.value = true
        }
        return accepted
    }

    fun onAssistantActivated(
        action: String,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        if (!AssistantLaunchIntentHelper.isAssistantAction(action)) return false
        val elapsed = nowMs - lastAssistantActivationMs
        if (lastAssistantActivationMs != 0L &&
            elapsed in 0L until AssistantLaunchIntentHelper.DUPLICATE_LAUNCH_DEBOUNCE_MS
        ) {
            return false
        }
        lastAssistantActivationMs = nowMs
        _activeOverlay.value = OverlayType.NONE
        _isVoiceOnlyUiActive.value = true
        assistantLaunchCounter += 1L
        _assistantLaunchEvent.value = AssistantLaunchEvent(
            launchId = assistantLaunchCounter,
            action = action,
            timestampMs = nowMs
        )
        return true
    }

    fun markAssistantVoiceTriggered(launchId: Long) {
        val current = _assistantLaunchEvent.value ?: return
        if (current.launchId == launchId && !current.voiceTriggered) {
            _assistantLaunchEvent.value = current.copy(voiceTriggered = true)
        }
    }

    fun markAssistantEntranceCompleted(launchId: Long) {
        val current = _assistantLaunchEvent.value ?: return
        if (current.launchId == launchId && !current.entranceCompleted) {
            _assistantLaunchEvent.value = current.copy(entranceCompleted = true)
        }
    }

    fun startAssistantListeningIfIdle(
        startForegroundServiceIfPermitted: Boolean = true,
        isAutoRetry: Boolean = false
    ): Boolean {
        followUpListenJob?.cancel()
        if (!hasRecordAudioPermission()) {
            _bannerMessage.value = "Microphone permission is needed to listen in background."
            return false
        }
        if (!isAutoRetry) {
            consecutiveSilenceFailures = 0
            consecutiveTempFailureRetries = 0
            consecutiveRapidTempFailures = 0
            voiceController.resumeFromStopped("start_assistant_listening")
        } else if (voiceController.voiceState.value == VoiceControllerState.STOPPED) {
            return false
        }
        _isVoiceSessionActive.value = true
        allowAutoFollowUpForCurrentTurn = !brainConfig.value.muted
        if (startForegroundServiceIfPermitted) {
            VoiceAssistantForegroundService.start(context)
        }
        val state = voiceController.voiceState.value
        if (_isBusy.value ||
            state == VoiceControllerState.PROCESSING ||
            state == VoiceControllerState.SPEAKING ||
            voiceController.isListeningOrPending()
        ) {
            return false
        }
        val listenTurnToken = activeTurnToken
        voiceController.startListening(
            onFinalResult = { spoken ->
                consecutiveRapidTempFailures = 0
                consecutiveSilenceFailures = 0
                consecutiveTempFailureRetries = 0
                sendUserMessage(spoken, openChatIfHome = false, initiatedByVoice = true)
            },
            onFailure = { /* Handled contextually in onRecognitionFailure for continuous mode */ },
            onRecognitionFailure = { failure ->
                handleContinuousRecognitionFailure(failure, listenTurnToken)
            },
            isAutoRestart = isAutoRetry
        )
        return true
    }

    private fun handleContinuousRecognitionFailure(
        failure: RecognitionFailure,
        listenTurnToken: Long
    ) {
        if (!_isVoiceSessionActive.value ||
            activeTurnToken != listenTurnToken ||
            voiceController.voiceState.value == VoiceControllerState.STOPPED
        ) {
            return
        }
        if (_isBusy.value || voiceController.isSpeaking.value || voiceController.isListeningOrPending()) return

        when (failure.kind) {
            RecognitionFailureKind.PERMISSION_DENIED,
            RecognitionFailureKind.UNAVAILABLE -> {
                lastListenRetryDelayMsForTest = null
                _bannerMessage.value = failure.message
            }
            RecognitionFailureKind.SILENCE_OR_EMPTY -> {
                consecutiveRapidTempFailures = 0
                consecutiveTempFailureRetries = 0
                consecutiveSilenceFailures += 1
                if (consecutiveSilenceFailures > MAX_CONSECUTIVE_SILENCE_RETRIES) {
                    lastListenRetryDelayMsForTest = null
                    followUpListenJob?.cancel()
                    _bannerMessage.value = "Listening paused after extended silence. Tap the orb to speak."
                    return
                }
                val delayMs = when (consecutiveSilenceFailures) {
                    1, 2, 3 -> RETRY_SILENCE_DELAY_MS
                    4 -> 1500L
                    5 -> 3000L
                    else -> 5000L
                }
                lastListenRetryDelayMsForTest = delayMs
                scheduleFollowUpListening(
                    delayMs = delayMs,
                    token = listenTurnToken,
                    reason = "silence_retry_$consecutiveSilenceFailures"
                )
            }
            RecognitionFailureKind.RECOGNIZER_BUSY,
            RecognitionFailureKind.TEMPORARY -> {
                consecutiveSilenceFailures = 0
                consecutiveTempFailureRetries += 1
                if (consecutiveTempFailureRetries > MAX_CONSECUTIVE_TEMP_RETRIES) {
                    lastListenRetryDelayMsForTest = null
                    followUpListenJob?.cancel()
                    _bannerMessage.value = failure.message
                    return
                }
                val delayMs = computeTemporaryRecognitionRetryDelayMs(failure)
                lastListenRetryDelayMsForTest = delayMs
                scheduleFollowUpListening(
                    delayMs = delayMs,
                    token = listenTurnToken,
                    reason = "temp_retry_$consecutiveTempFailureRetries"
                )
            }
        }
    }

    private fun computeTemporaryRecognitionRetryDelayMs(failure: RecognitionFailure): Long {
        if (failure.sessionDurationMs >= RAPID_FAILURE_THRESHOLD_MS) {
            consecutiveRapidTempFailures = 0
            return if (failure.kind == RecognitionFailureKind.RECOGNIZER_BUSY) {
                RETRY_BUSY_DELAY_MS
            } else {
                RETRY_TEMP_ERROR_DELAY_MS
            }
        }
        consecutiveRapidTempFailures += 1
        return when (consecutiveRapidTempFailures) {
            1 -> RETRY_TEMP_ERROR_DELAY_MS
            2 -> RETRY_BUSY_DELAY_MS
            3 -> RETRY_MAX_FAST_DELAY_MS
            else -> {
                if (consecutiveRapidTempFailures == 4) {
                    _bannerMessage.value = failure.message
                }
                val shift = (consecutiveRapidTempFailures - 4).coerceAtMost(2)
                (1200L shl shift).coerceAtMost(MAX_RAPID_ERROR_BACKOFF_MS)
            }
        }
    }

    fun hideVoiceOnlyUiKeepSession() {
        _isVoiceOnlyUiActive.value = false
    }

    fun exitVoiceOnlyUiForNormalHome() {
        _isVoiceOnlyUiActive.value = false
    }

    fun stopAssistant() {
        lastAssistantActivationMs = 0L
        lastListenRetryDelayMsForTest = null
        _isVoiceSessionActive.value = false
        _isVoiceOnlyUiActive.value = false
        toolExecutor.clearPendingConfirmation()
        stopCurrentWork()
        voiceController.stopSession("stop_assistant")
        VoiceAssistantForegroundService.stop(context)
    }

    fun onActivityStopped() {
        // Keep active Siri-style voice session running in background when UI is hidden.
        if (_isVoiceSessionActive.value) return
        if (voiceController.isListening.value) {
            voiceController.stopListening(reason = "activity_stopped_non_session")
        }
    }

    fun attachImageUri(uri: Uri) {
        runtimeScope.launch(Dispatchers.IO) {
            try {
                val bmp = context.contentResolver.openInputStream(uri)?.use { stream ->
                    BitmapFactory.decodeStream(stream)
                }
                if (bmp != null) {
                    val maxDim = 1280
                    val scaled = if (bmp.width > maxDim || bmp.height > maxDim) {
                        val ratio = minOf(maxDim.toFloat() / bmp.width, maxDim.toFloat() / bmp.height)
                        Bitmap.createScaledBitmap(bmp, (bmp.width * ratio).toInt(), (bmp.height * ratio).toInt(), true)
                    } else bmp
                    _attachedImage.value = "Attached photo" to scaled
                }
            } catch (e: Exception) {
                _bannerMessage.value = "Couldn't load photo: ${e.localizedMessage}"
            }
        }
    }

    fun clearAttachedImage() {
        _attachedImage.value = null
    }

    fun prefillChatPrompt(prompt: String) {
        _prefillInput.value = prompt
        _activeOverlay.value = OverlayType.NONE
    }

    fun clearPrefillPrompt() {
        _prefillInput.value = ""
    }

    fun handleIncomingSharedText(text: String) {
        if (text.isBlank()) return
        _prefillInput.value = text
        _activeOverlay.value = OverlayType.NONE
    }

    fun handleRoutineTap(routineName: String) {
        toolExecutor.clearPendingConfirmation()
        runtimeScope.launch {
            val match = repository.getRoutinesOnce().firstOrNull { it.name.equals(routineName, true) }
            if (match != null) {
                repository.upsertRoutine(match.copy(lastRunDate = RoutineAlarms.isoDate(System.currentTimeMillis())))
                sendUserMessage(match.prompt, openChatIfHome = true)
            }
        }
    }

    fun startNewChat() {
        toolExecutor.clearPendingConfirmation()
        runtimeScope.launch { repository.archiveAndClearCurrentChat() }
    }

    fun restoreThread(threadId: String) {
        runtimeScope.launch { repository.restoreArchivedThread(threadId) }
    }

    fun deleteArchivedThread(threadId: String) {
        runtimeScope.launch { repository.deleteArchivedThread(threadId) }
    }

    fun addFact(text: String, category: String = "personal") {
        runtimeScope.launch { repository.addFact(text, category) }
    }

    fun forgetFact(id: Long) {
        runtimeScope.launch { repository.forgetFactById(id) }
    }

    fun addPlaybook(name: String, steps: String, triggers: String = "") {
        runtimeScope.launch { repository.addPlaybook(name, steps, triggers) }
    }

    fun updatePlaybookStatus(item: PlaybookItem, newStatus: String) {
        runtimeScope.launch { repository.updatePlaybookStatus(item, newStatus) }
    }

    fun deletePlaybook(id: Long) {
        runtimeScope.launch { repository.deletePlaybook(id) }
    }

    fun saveRoutine(item: RoutineItem) {
        runtimeScope.launch { repository.upsertRoutine(item) }
    }

    fun deleteRoutine(id: Long) {
        runtimeScope.launch { repository.deleteRoutine(id) }
    }

    fun runRoutine(item: RoutineItem) {
        toolExecutor.clearPendingConfirmation()
        runtimeScope.launch {
            repository.upsertRoutine(item.copy(lastRunDate = RoutineAlarms.isoDate(System.currentTimeMillis())))
            sendUserMessage(item.prompt, openChatIfHome = true)
        }
    }

    fun addAgendaItem(timeLabel: String, task: String) {
        runtimeScope.launch { repository.addAgendaItem(todayKey, timeLabel, task) }
    }

    fun toggleAgendaItem(item: AgendaItem) {
        if (item.source == "calendar") return
        runtimeScope.launch { repository.updateAgendaItem(item.copy(completed = !item.completed)) }
    }

    fun deleteAgendaItem(id: Long) {
        runtimeScope.launch { repository.deleteAgendaItem(id) }
    }

    fun updateScreen(transform: (ScreenConfig) -> ScreenConfig) {
        runtimeScope.launch { configStore.updateScreenConfig(transform) }
    }

    fun applyBuiltInLook(look: String) {
        updateScreen { cur ->
            if (look == "ironman") {
                cur.copy(
                    look = "ironman",
                    accentKey = "iron",
                    mainHex = "#00E5FF",
                    secondHex = "#FFAA00",
                    fontStyle = "hud",
                    cardStyle = "hud",
                    centerpiece = "reactor",
                    gaugeStyle = "rings",
                    backgroundStyle = "grid"
                )
            } else {
                cur.copy(
                    look = "modern",
                    accentKey = "cyan",
                    mainHex = "#00E5FF",
                    secondHex = "#3B82F6",
                    fontStyle = "clean",
                    cardStyle = "clean",
                    centerpiece = "orb",
                    gaugeStyle = "bars",
                    backgroundStyle = "grid"
                )
            }
        }
    }

    fun saveCustomLookPreset(name: String) {
        val clean = name.trim()
        if (clean.isEmpty()) return
        updateScreen { cur ->
            val preset = CustomLookPreset(
                name = clean,
                look = cur.look,
                accentKey = cur.accentKey,
                mainHex = cur.mainHex,
                secondHex = cur.secondHex,
                fontStyle = cur.fontStyle,
                cardStyle = cur.cardStyle,
                centerpiece = cur.centerpiece,
                gaugeStyle = cur.gaugeStyle,
                cornerRadiusDp = cur.cornerRadiusDp,
                glowStrength = cur.glowStrength,
                backgroundStyle = cur.backgroundStyle,
                density = cur.density
            )
            cur.copy(customPresets = (cur.customPresets.filterNot { it.name.equals(clean, true) } + preset).takeLast(6))
        }
    }

    fun applyCustomLookPreset(preset: CustomLookPreset) {
        updateScreen { cur ->
            cur.copy(
                look = preset.look,
                accentKey = preset.accentKey,
                mainHex = preset.mainHex,
                secondHex = preset.secondHex,
                fontStyle = preset.fontStyle,
                cardStyle = preset.cardStyle,
                centerpiece = preset.centerpiece,
                gaugeStyle = preset.gaugeStyle,
                cornerRadiusDp = preset.cornerRadiusDp,
                glowStrength = preset.glowStrength,
                backgroundStyle = preset.backgroundStyle,
                density = preset.density
            )
        }
    }

    fun resetScreenDefaults() {
        updateScreen {
            ScreenConfig(
                quickStartCompleted = it.quickStartCompleted,
                permissionOnboardingCompleted = it.permissionOnboardingCompleted
            )
        }
    }

    private val brainUpdateMutex = Mutex()

    fun updateBrain(transform: (BrainConfig) -> BrainConfig) {
        runtimeScope.launch {
            brainUpdateMutex.withLock {
                configStore.updateBrainConfig(transform)
            }
        }
    }

    fun toggleMute() {
        runtimeScope.launch {
            brainUpdateMutex.withLock {
                configStore.updateBrainConfig { cur ->
                    val nextMuted = !cur.muted
                    if (nextMuted) {
                        followUpListenJob?.cancel()
                        allowAutoFollowUpForCurrentTurn = false
                        voiceController.stopSpeaking()
                    }
                    cur.copy(muted = nextMuted)
                }
            }
        }
    }

    private val pendingKeyVerifications = java.util.concurrent.ConcurrentHashMap<String, Job>()
    private val pendingModelFetches = java.util.concurrent.ConcurrentHashMap<String, Job>()

    private fun secretKeyForProvider(providerId: String): String = when (providerId) {
        "groq" -> SecureSecretStore.KEY_GROQ
        "gemini" -> SecureSecretStore.KEY_GEMINI
        "openrouter" -> SecureSecretStore.KEY_OPENROUTER
        "nvidia" -> SecureSecretStore.KEY_NVIDIA
        "mistral" -> SecureSecretStore.KEY_MISTRAL
        "openai" -> SecureSecretStore.KEY_OPENAI
        "anthropic" -> SecureSecretStore.KEY_ANTHROPIC
        "xai" -> SecureSecretStore.KEY_XAI
        "elevenlabs" -> SecureSecretStore.KEY_ELEVENLABS
        else -> ""
    }

    fun loadCachedProviderModels(): Job {
        return runtimeScope.launch {
            val cachedMap = configStore.loadAllProviderModelsCache()
            if (cachedMap.isEmpty()) return@launch
            val toLoad = mutableMapOf<String, ProviderModelsUiState>()
            val toClear = mutableSetOf<String>()
            cachedMap.forEach { (providerId, cached) ->
                val secretKey = secretKeyForProvider(providerId)
                val hasSecret = secretKey.isNotBlank() && secretStore.getSecret(secretKey).isNotBlank()
                if (hasSecret) {
                    toLoad[providerId] = ProviderModelsUiState(
                        providerId = providerId,
                        models = cached.models,
                        source = ModelListSource.CACHED,
                        isLoading = false,
                        error = null,
                        lastFetchedAtMs = cached.fetchedAtMs
                    )
                } else {
                    toClear.add(providerId)
                    configStore.saveProviderModelsCache(providerId, emptyList(), 0L)
                }
            }
            _providerModels.update { latest ->
                val next = latest.toMutableMap()
                toClear.forEach { pid ->
                    val existing = next[pid]
                    if (existing != null && existing.models.isNotEmpty() && !existing.isLoading) {
                        next.remove(pid)
                    }
                }
                toLoad.forEach { (pid, loadedState) ->
                    val existing = next[pid]
                    if (existing == null || (!existing.isLoading && existing.source == ModelListSource.NONE && existing.error == null)) {
                        next[pid] = loadedState
                    }
                }
                next
            }
        }
    }

    fun refreshModelsForProvider(providerId: String): Job {
        if (providerId !in BYO_LLM_PROVIDER_IDS) {
            return runtimeScope.launch {}
        }
        pendingModelFetches[providerId]?.cancel()
        val job = runtimeScope.launch {
            val secretKeyName = secretKeyForProvider(providerId)
            val apiKey = if (secretKeyName.isNotBlank()) secretStore.getSecret(secretKeyName) else ""
            if (apiKey.isBlank()) {
                configStore.saveProviderModelsCache(providerId, emptyList(), 0L)
                _providerModels.update { latest ->
                    latest + (
                        providerId to ProviderModelsUiState(
                            providerId = providerId,
                            models = emptyList(),
                            source = ModelListSource.NONE,
                            isLoading = false,
                            error = "No API key saved for $providerId. Add one below to fetch models."
                        )
                        )
                }
                return@launch
            }

            val cachedFallback = configStore.loadProviderModelsCache(providerId)
            val current = _providerModels.value[providerId]
            val baseline = when {
                current != null && current.models.isNotEmpty() -> current
                cachedFallback != null && cachedFallback.models.isNotEmpty() -> ProviderModelsUiState(
                    providerId = providerId,
                    models = cachedFallback.models,
                    source = ModelListSource.CACHED,
                    lastFetchedAtMs = cachedFallback.fetchedAtMs
                )
                else -> ProviderModelsUiState(providerId = providerId)
            }
            _providerModels.update { latest ->
                latest + (providerId to baseline.copy(isLoading = true, error = null))
            }

            val activeClient = byoAiClientOverride ?: byoAiClient
            when (val res = activeClient.fetchModels(providerId, apiKey)) {
                is FetchModelsResult.Success -> {
                    val now = System.currentTimeMillis()
                    configStore.saveProviderModelsCache(providerId, res.models, now)
                    _providerModels.update { latest ->
                        latest + (
                            providerId to ProviderModelsUiState(
                                providerId = providerId,
                                models = res.models,
                                source = ModelListSource.LIVE,
                                isLoading = false,
                                error = if (res.models.isEmpty()) {
                                    "No compatible text chat models were returned by $providerId."
                                } else {
                                    null
                                },
                                lastFetchedAtMs = now
                            )
                            )
                    }
                }
                is FetchModelsResult.Failure -> {
                    val preservedSource = if (baseline.models.isNotEmpty()) {
                        ModelListSource.CACHED
                    } else {
                        ModelListSource.NONE
                    }
                    _providerModels.update { latest ->
                        latest + (
                            providerId to baseline.copy(
                                source = preservedSource,
                                isLoading = false,
                                error = res.errorMessage
                            )
                            )
                    }
                }
            }
        }
        pendingModelFetches[providerId] = job
        job.invokeOnCompletion {
            pendingModelFetches.remove(providerId, job)
        }
        return job
    }

    fun refreshAllConfiguredProviderModels(): Job {
        return runtimeScope.launch {
            BYO_LLM_PROVIDER_IDS.forEach { pid ->
                val secretName = secretKeyForProvider(pid)
                if (secretName.isNotBlank() && secretStore.getSecret(secretName).isNotBlank()) {
                    refreshModelsForProvider(pid)
                }
            }
        }
    }

    private fun buildMaterializedMultiAiSelection(
        cur: BrainConfig,
        configuredKeys: Map<String, Boolean>
    ): MutableMap<String, List<String>> {
        val map = mutableMapOf<String, List<String>>()
        BYO_LLM_PROVIDER_IDS.forEach { pid ->
            val secretName = secretKeyForProvider(pid)
            val hasSecret = configuredKeys[secretName] == true ||
                (_keyStatuses.value[secretName]?.let { it != KeyCheckStatus.EMPTY } == true)
            if (hasSecret) {
                val loaded = _providerModels.value[pid]?.models?.map { it.id }.orEmpty()
                if (loaded.isNotEmpty()) {
                    map[pid] = loaded
                }
            }
        }
        val defaultFb = cur.activeModel.takeIf { it in FIREBASE_AI_MODELS } ?: "gemini-3.8-flash"
        map["firebase_ai"] = listOf(defaultFb)
        return map
    }

    fun setMultiAiAllModels(enabled: Boolean) {
        updateBrain { cur ->
            cur.copy(
                activeProvider = "auto",
                multiAiAllModelsEnabled = enabled
            )
        }
    }

    fun setMultiAiCombineResponses(enabled: Boolean) {
        updateBrain { cur ->
            cur.copy(multiAiCombineResponsesEnabled = enabled)
        }
    }

    fun toggleMultiAiModel(providerId: String, modelId: String) {
        val clean = modelId.trim()
        if (clean.isEmpty()) return
        runtimeScope.launch {
            val configuredKeys = secretStore.allConfiguredKeys()
            brainUpdateMutex.withLock {
                configStore.updateBrainConfig { cur ->
                    val base = if (cur.multiAiAllModelsEnabled) {
                        buildMaterializedMultiAiSelection(cur, configuredKeys)
                    } else {
                        cur.multiAiSelectedModels.toMutableMap()
                    }
                    val currentList = base[providerId].orEmpty().toMutableList()
                    if (clean in currentList) {
                        currentList.remove(clean)
                    } else {
                        currentList.add(clean)
                    }
                    base[providerId] = currentList.distinct()
                    cur.copy(
                        activeProvider = "auto",
                        multiAiAllModelsEnabled = false,
                        multiAiSelectedModels = base
                    )
                }
            }
        }
    }

    fun selectAllModelsForProvider(providerId: String) {
        runtimeScope.launch {
            val configuredKeys = secretStore.allConfiguredKeys()
            brainUpdateMutex.withLock {
                configStore.updateBrainConfig { cur ->
                    val allForProvider = if (providerId == "firebase_ai") {
                        FIREBASE_AI_MODELS
                    } else {
                        _providerModels.value[providerId]?.models?.map { it.id }.orEmpty()
                    }
                    val base = if (cur.multiAiAllModelsEnabled) {
                        buildMaterializedMultiAiSelection(cur, configuredKeys)
                    } else {
                        cur.multiAiSelectedModels.toMutableMap()
                    }
                    if (allForProvider.isNotEmpty()) {
                        base[providerId] = allForProvider.distinct()
                    }
                    cur.copy(
                        activeProvider = "auto",
                        multiAiAllModelsEnabled = false,
                        multiAiSelectedModels = base
                    )
                }
            }
        }
    }

    fun clearModelsForProvider(providerId: String) {
        runtimeScope.launch {
            val configuredKeys = secretStore.allConfiguredKeys()
            brainUpdateMutex.withLock {
                configStore.updateBrainConfig { cur ->
                    val base = if (cur.multiAiAllModelsEnabled) {
                        buildMaterializedMultiAiSelection(cur, configuredKeys)
                    } else {
                        cur.multiAiSelectedModels.toMutableMap()
                    }
                    base[providerId] = emptyList()
                    cur.copy(
                        activeProvider = "auto",
                        multiAiAllModelsEnabled = false,
                        multiAiSelectedModels = base
                    )
                }
            }
        }
    }

    fun selectProvider(providerId: String) {
        updateBrain { cur ->
            val nextModel = if (providerId in setOf("auto", "firebase_ai")) {
                cur.providerModels[providerId]?.takeIf { it in FIREBASE_AI_MODELS }
                    ?: "gemini-3.8-flash"
            } else {
                cur.providerModels[providerId].orEmpty()
            }
            cur.copy(activeProvider = providerId, activeModel = nextModel)
        }
    }

    fun selectModel(providerId: String, modelId: String) {
        val clean = modelId.trim()
        if (clean.isEmpty()) return
        updateBrain { cur ->
            val updatedMap = cur.providerModels + (providerId to clean)
            if (cur.activeProvider == providerId) {
                cur.copy(activeModel = clean, providerModels = updatedMap)
            } else {
                cur.copy(providerModels = updatedMap)
            }
        }
    }

    fun refreshKeyStatuses(): Job {
        return runtimeScope.launch {
            val configured = secretStore.allConfiguredKeys()
            val currentMap = _keyStatuses.value
            val map = mutableMapOf<String, KeyCheckStatus>()
            configured.forEach { (key, has) ->
                if (!has) {
                    map[key] = KeyCheckStatus.EMPTY
                } else {
                    val inMemory = currentMap[key]
                    val persisted = secretStore.getKeyStatus(key)
                    map[key] = when {
                        inMemory == KeyCheckStatus.CHECKING -> KeyCheckStatus.CHECKING
                        persisted != null && persisted != KeyCheckStatus.EMPTY -> persisted
                        inMemory != null && inMemory != KeyCheckStatus.EMPTY -> inMemory
                        else -> KeyCheckStatus.NOT_VERIFIED
                    }
                }
            }
            _keyStatuses.value = map
            val elStatus = map[SecureSecretStore.KEY_ELEVENLABS]
            voiceController.hasElevenLabsKeyHint = elStatus != null &&
                elStatus != KeyCheckStatus.EMPTY &&
                elStatus != KeyCheckStatus.INVALID_KEY &&
                elStatus != KeyCheckStatus.QUOTA_EXCEEDED
        }
    }

    fun saveAndVerifyApiKey(secretKeyName: String, providerId: String, rawValue: String): Job {
        val trimmed = rawValue.trim()
        pendingKeyVerifications[secretKeyName]?.cancel()
        val job = runtimeScope.launch {
            secretStore.setSecret(secretKeyName, trimmed)
            if (trimmed.isEmpty()) {
                secretStore.setKeyStatus(secretKeyName, KeyCheckStatus.EMPTY)
                _keyStatuses.value = _keyStatuses.value + (secretKeyName to KeyCheckStatus.EMPTY)
                _providerModels.update { latest -> latest - providerId }
                configStore.saveProviderModelsCache(providerId, emptyList(), 0L)
                configStore.updateBrainConfig { cur ->
                    val nextMulti = cur.multiAiSelectedModels.toMutableMap().apply { remove(providerId) }
                    val nextProvModels = cur.providerModels.toMutableMap().apply { remove(providerId) }
                    val wasActiveProvider = cur.activeProvider == providerId
                    cur.copy(
                        activeProvider = if (wasActiveProvider) "auto" else cur.activeProvider,
                        activeModel = if (wasActiveProvider) "gemini-3.8-flash" else cur.activeModel,
                        multiAiSelectedModels = nextMulti,
                        providerModels = nextProvModels
                    )
                }
                if (secretKeyName == SecureSecretStore.KEY_ELEVENLABS) {
                    voiceController.hasElevenLabsKeyHint = false
                }
                _bannerMessage.value = "Removed ${providerDisplayLabel(providerId)} API key."
                return@launch
            }
            if (providerId in BYO_LLM_PROVIDER_IDS && brainConfig.value.activeProvider != "auto") {
                selectProvider(providerId)
            }
            _keyStatuses.value = _keyStatuses.value + (secretKeyName to KeyCheckStatus.CHECKING)
            val activeClient = byoAiClientOverride ?: byoAiClient
            val verdict = activeClient.verifyKey(providerId, trimmed)
            secretStore.setKeyStatus(secretKeyName, verdict)
            _keyStatuses.value = _keyStatuses.value + (secretKeyName to verdict)
            if (secretKeyName == SecureSecretStore.KEY_ELEVENLABS) {
                voiceController.hasElevenLabsKeyHint = verdict != KeyCheckStatus.INVALID_KEY &&
                    verdict != KeyCheckStatus.QUOTA_EXCEEDED
            }
            val label = providerDisplayLabel(providerId)
            _bannerMessage.value = when (verdict) {
                KeyCheckStatus.WORKING -> "Saved & verified $label API key."
                KeyCheckStatus.INVALID_KEY -> "Saved $label key, but provider rejected it (Invalid Key)."
                KeyCheckStatus.QUOTA_EXCEEDED -> "Saved $label key (Quota Exceeded)."
                KeyCheckStatus.RATE_LIMITED -> "Saved $label key (Rate limited right now)."
                KeyCheckStatus.PERMISSION_DENIED -> "Saved $label key, but it lacks required permissions."
                KeyCheckStatus.NETWORK_ERROR -> "Saved $label key (offline — verification pending)."
                else -> "Saved $label API key."
            }
            if (providerId in BYO_LLM_PROVIDER_IDS &&
                (verdict == KeyCheckStatus.WORKING ||
                    verdict == KeyCheckStatus.GENERATION_UNAVAILABLE ||
                    verdict == KeyCheckStatus.RATE_LIMITED)
            ) {
                refreshModelsForProvider(providerId)
            }
        }
        pendingKeyVerifications[secretKeyName] = job
        job.invokeOnCompletion {
            pendingKeyVerifications.remove(secretKeyName, job)
        }
        return job
    }

    private fun providerDisplayLabel(providerId: String): String = when (providerId) {
        "groq" -> "Groq"
        "gemini" -> "Google AI Studio"
        "openrouter" -> "OpenRouter"
        "nvidia" -> "NVIDIA NIM"
        "mistral" -> "Mistral"
        "openai" -> "OpenAI"
        "anthropic" -> "Anthropic Claude"
        "xai" -> "xAI Grok"
        "elevenlabs" -> "ElevenLabs"
        "tavily" -> "Tavily"
        else -> providerId.replaceFirstChar { it.uppercaseChar() }
    }

    fun setGrantedFolder(uri: Uri) {
        val label = uri.lastPathSegment?.substringAfterLast(':') ?: "Granted folder"
        updateBrain { it.copy(grantedFolderUri = uri.toString(), grantedFolderName = label) }
        _bannerMessage.value = "Folder access saved: $label"
    }

    fun selectHandsFreeActivity(activity: HandsFreeActivity) {
        _handsFreeActivity.value = activity
        _currentStepIndex.value = 0
    }

    fun updateReadingText(newText: String) {
        _readingText.value = newText
        _readingPage.value = 0
        runtimeScope.launch { configStore.saveReadingSession(newText, 0) }
    }

    fun setReadingPage(page: Int) {
        _readingPage.value = page.coerceAtLeast(0)
        runtimeScope.launch { configStore.saveReadingSession(_readingText.value, _readingPage.value) }
    }

    fun setCurrentStep(step: Int) {
        _currentStepIndex.value = step.coerceAtLeast(0)
    }

    fun setCameraGestureActive(active: Boolean) {
        _cameraGestureActive.value = active
        if (!active) _lastDetectedPose.value = HandPose.UNKNOWN
    }

    fun setGesturePracticeMode(practice: Boolean) {
        _gesturePracticeMode.value = practice
    }

    fun onGestureDetected(pose: HandPose) {
        _lastDetectedPose.value = pose
        if (_gesturePracticeMode.value || pose == HandPose.UNKNOWN) return
        when (_handsFreeActivity.value) {
            HandsFreeActivity.READING -> when (pose) {
                HandPose.OPEN_PALM, HandPose.PEACE -> setReadingPage(_readingPage.value + 1)
                HandPose.THUMBS_DOWN -> setReadingPage((_readingPage.value - 1).coerceAtLeast(0))
                HandPose.FIST -> setCameraGestureActive(false)
                else -> Unit
            }
            HandsFreeActivity.STEPS -> when (pose) {
                HandPose.OPEN_PALM, HandPose.THUMBS_UP -> setCurrentStep(_currentStepIndex.value + 1)
                HandPose.THUMBS_DOWN -> setCurrentStep((_currentStepIndex.value - 1).coerceAtLeast(0))
                HandPose.FIST -> setCameraGestureActive(false)
                else -> Unit
            }
            HandsFreeActivity.MEDIA -> when (pose) {
                HandPose.OPEN_PALM -> deviceController.sendMediaKey("play_pause")
                HandPose.PEACE -> deviceController.sendMediaKey("next")
                HandPose.THUMBS_DOWN -> deviceController.sendMediaKey("previous")
                HandPose.FIST -> setCameraGestureActive(false)
                else -> Unit
            }
            else -> if (pose == HandPose.FIST) {
                stopCurrentWork()
                setCameraGestureActive(false)
            }
        }
    }

    fun generateQrCode(text: String) {
        _qrResultBitmap.value = httpTools.generateQrBitmap(text)
    }

    fun refreshClipboard() {
        _clipboardPreview.value = deviceController.readClipboard()
    }

    fun testRemotePc(host: String, port: Int) {
        runtimeScope.launch {
            _remoteConnectionStatus.value = "Testing $host:$port…"
            val (ok, msg) = remotePcClient.testConnection(host, port)
            _remoteConnectionStatus.value = msg
            if (ok) {
                updateBrain { it.copy(pcHost = host.trim(), pcPort = port, pcPaired = true, pcName = host.trim()) }
            }
        }
    }

    fun wakeConfiguredPc() {
        runtimeScope.launch {
            val cfg = brainConfig.value
            val (_, msg) = WakeOnLan.send(cfg.pcMacAddress, cfg.pcHost)
            _bannerMessage.value = msg
        }
    }

    fun testAndroidTv(host: String, port: Int) {
        runtimeScope.launch {
            val (ok, msg) = tvControlClient.checkTvReachable(host, port)
            _bannerMessage.value = msg
            if (ok) {
                updateBrain { it.copy(tvHost = host.trim(), tvPort = port, tvPaired = true, tvName = host.trim()) }
            }
        }
    }

    fun sendRemoteDesktopInput(action: String, x: Int? = null, y: Int? = null, text: String? = null) {
        val cfg = brainConfig.value
        runtimeScope.launch {
            remotePcClient.sendRemoteInput(cfg.pcHost, cfg.pcPort, action, x, y, text)
        }
    }

    fun setNotificationReadingEnabled(enabled: Boolean) {
        updateBrain { it.copy(notificationReadingEnabled = enabled) }
    }

    fun addExcludedNotificationApp(appOrPackage: String) {
        val cleaned = appOrPackage.trim()
        if (cleaned.isBlank()) return
        updateBrain { cur ->
            val updated = cur.excludedNotificationPackages
                .filterNot { it.equals(cleaned, ignoreCase = true) }
                .toMutableSet()
            updated.add(cleaned)
            cur.copy(excludedNotificationPackages = updated)
        }
    }

    fun removeExcludedNotificationApp(appOrPackage: String) {
        val cleaned = appOrPackage.trim()
        updateBrain { cur ->
            cur.copy(
                excludedNotificationPackages = cur.excludedNotificationPackages
                    .filterNot { it.equals(cleaned, ignoreCase = true) }
                    .toSet()
            )
        }
    }

    fun openAndroidSettings(action: String) {
        deviceController.openSettingsScreen(action)
    }

    fun openNotificationListenerSettings() {
        deviceController.openSettingsScreen(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
    }

    fun openAccessibilitySettings() {
        deviceController.openSettingsScreen(Settings.ACTION_ACCESSIBILITY_SETTINGS)
    }

    fun openDefaultAssistantSettings(hostContext: Context? = null): ActionOutcome {
        return deviceController.openDefaultAssistantSettings(hostContext)
    }

    fun openManageDefaultAppsSettings(hostContext: Context? = null): ActionOutcome {
        return deviceController.openManageDefaultAppsSettings(hostContext)
    }

    fun openDndPolicySettings() {
        deviceController.openSettingsScreen(
            Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS,
            "Do Not Disturb Access Settings"
        )
    }

    fun openAppDetailsSettings() {
        try {
            val intent = android.content.Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", context.packageName, null)
            ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        } catch (_: Exception) {
            deviceController.openBatterySettings()
        }
    }

    companion object {
        private const val MAX_ROUTINE_CHAIN_DEPTH = 2
        private const val MAX_CONSECUTIVE_VOICE_ERRORS = 2
        internal const val MAX_CONSECUTIVE_SILENCE_RETRIES = 6
        internal const val MAX_CONSECUTIVE_TEMP_RETRIES = 6
        internal const val FOLLOW_UP_LISTEN_DELAY_MS = 350L
        internal const val RETRY_SILENCE_DELAY_MS = 500L
        internal const val RETRY_TEMP_ERROR_DELAY_MS = 550L
        internal const val RETRY_BUSY_DELAY_MS = 650L
        internal const val RETRY_MAX_FAST_DELAY_MS = 700L
        internal const val RAPID_FAILURE_THRESHOLD_MS = 250L
        internal const val MAX_RAPID_ERROR_BACKOFF_MS = 5000L

        @Volatile
        private var INSTANCE: JarvisAssistantRuntime? = null

        fun getInstance(context: Context): JarvisAssistantRuntime {
            val appCtx = context.applicationContext
            val current = INSTANCE
            if (current != null && current.context === appCtx) return current
            return synchronized(this) {
                val synced = INSTANCE
                if (synced != null && synced.context === appCtx) {
                    synced
                } else {
                    synced?.stopAssistant()
                    synced?.voiceController?.release()
                    synced?.runtimeScope?.cancel()
                    JarvisAssistantRuntime(appCtx).also {
                        INSTANCE = it
                    }
                }
            }
        }
    }
}

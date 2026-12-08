package com.jarvis.app

import android.Manifest
import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.test.core.app.ApplicationProvider
import com.jarvis.app.data.ai.ByoAiClient
import com.jarvis.app.data.ai.DynamicModelInfo
import com.jarvis.app.data.ai.FirebaseAiService
import com.jarvis.app.data.ai.KeyCheckStatus
import com.jarvis.app.data.ai.ProviderEndpoints
import com.jarvis.app.data.local.ConfigStore
import com.jarvis.app.data.local.JarvisDatabase
import com.jarvis.app.data.local.JarvisRepository
import com.jarvis.app.data.network.JarvisHttpTools
import com.jarvis.app.data.security.SecureSecretStore
import com.jarvis.app.domain.brain.DirectActionMatch
import com.jarvis.app.domain.brain.DirectCommandMatcher
import com.jarvis.app.domain.brain.EmotionCategory
import com.jarvis.app.domain.brain.JarvisOrchestrator
import com.jarvis.app.domain.brain.ToolExecutor
import com.jarvis.app.domain.brain.TurnProgressEvent
import com.jarvis.app.domain.brain.VoiceAcousticMetrics
import com.jarvis.app.domain.brain.VoiceEmotionAnalyzer
import com.jarvis.app.domain.model.BrainConfig
import com.jarvis.app.domain.model.PROVIDER_CATALOG
import com.jarvis.app.domain.model.ScreenConfig
import com.jarvis.app.platform.DeviceController
import com.jarvis.app.platform.DeviceTelemetry
import com.jarvis.app.platform.JarvisAssistantRuntime
import com.jarvis.app.platform.RemotePcClient
import com.jarvis.app.platform.TvControlClient
import com.jarvis.app.ui.JarvisViewModel
import com.jarvis.app.ui.sheets.PermissionOnboardingSheet
import com.jarvis.app.ui.sheets.SettingsSheet
import com.jarvis.app.ui.theme.JarvisTheme
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AuditVerificationTest {

    private lateinit var server: HttpServer
    private var port: Int = 0
    private val calledModelIds = CopyOnWriteArrayList<String>()
    private val capturedRequestBodies = CopyOnWriteArrayList<String>()
    private var openRouterLimitedShouldFailWith429 = true
    private var synthesisFailAll = false

    @Before
    fun setUp() {
        calledModelIds.clear()
        capturedRequestBodies.clear()
        openRouterLimitedShouldFailWith429 = true
        synthesisFailAll = false

        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            val path = exchange.requestURI.path
            val bodyText = exchange.requestBody.bufferedReader(Charsets.UTF_8).readText()
            capturedRequestBodies.add(bodyText)
            val json = runCatching { JSONObject(bodyText) }.getOrNull()
            val model = json?.optString("model").orEmpty()
            val messagesStr = json?.optJSONArray("messages")?.toString().orEmpty()
            val xiKey = exchange.requestHeaders.getFirst("xi-api-key").orEmpty()

            if (model.isNotBlank() && !messagesStr.contains("Independent model drafts to unify")) {
                calledModelIds.add("$path::$model")
            }

            val (statusCode, contentType, replyBody) = when {
                path == "/elevenlabs/user" -> when (xiKey) {
                    "sk_full_dev_key" -> Triple(200, "application/json", """{"subscription":{"character_count":120,"character_limit":10000}}""")
                    "sk_quota_exhausted" -> Triple(200, "application/json", """{"subscription":{"character_count":10000,"character_limit":10000}}""")
                    "sk_scoped_voices", "sk_scoped_tts_only" -> Triple(
                        401,
                        "application/json",
                        """{"detail":{"status":"missing_permissions","message":"The API key you used is missing the permission user_read to execute this operation."}}"""
                    )
                    else -> Triple(401, "application/json", """{"detail":{"status":"invalid_api_key","message":"Invalid API key"}}""")
                }
                path == "/elevenlabs/voices" -> when (xiKey) {
                    "sk_scoped_voices" -> Triple(200, "application/json", """{"voices":[{"voice_id":"JBFqnCBsd6RMkjVDRZzb","name":"George"}]}""")
                    "sk_scoped_tts_only" -> Triple(
                        401,
                        "application/json",
                        """{"detail":{"status":"missing_permissions","message":"The API key you used is missing the permission voices_read to execute this operation."}}"""
                    )
                    else -> Triple(401, "application/json", """{"detail":{"status":"invalid_api_key","message":"Invalid API key"}}""")
                }
                path.startsWith("/elevenlabs/tts/") -> {
                    if (xiKey.startsWith("sk_") && xiKey != "sk_bad") {
                        Triple(200, "audio/mpeg", "ID3-MOCK-MP3")
                    } else {
                        Triple(401, "application/json", """{"detail":{"status":"invalid_api_key"}}""")
                    }
                }
                messagesStr.contains("Independent model drafts to unify", ignoreCase = true) -> {
                    if (synthesisFailAll) {
                        Triple(500, "application/json", """{"error":{"message":"Synthesizer overloaded"}}""")
                    } else {
                        Triple(
                            200,
                            "application/json",
                            """{"choices":[{"message":{"content":"Combined healthy multi-AI insight from active models."}}]}"""
                        )
                    }
                }
                path == "/openrouter/chat" && model == "openai/gpt-4o-limited" && openRouterLimitedShouldFailWith429 -> {
                    Triple(
                        429,
                        "application/json",
                        """{"error":{"message":"Rate limit exceeded for openai/gpt-4o-limited"}}"""
                    )
                }
                path == "/openrouter/chat" || path == "/xai/v1/chat/completions" ||
                    path == "/openai/v1/chat/completions" || path == "/groq/chat" -> {
                    val replyText = when (model) {
                        "openai/gpt-4o", "gpt-4o" -> "You look sharp and confident in the front camera frame, wearing casual attire with good lighting."
                        "anthropic/claude-3.5-sonnet" -> "Healthy Claude reply from OpenRouter."
                        "grok-3-mini" -> "Healthy Grok reply from xAI."
                        else -> "Healthy reply from $model"
                    }
                    val sse = "data: ${
                        JSONObject().put(
                            "choices",
                            JSONArray().put(
                                JSONObject().put("delta", JSONObject().put("content", replyText))
                            )
                        )
                    }\n\ndata: [DONE]\n"
                    Triple(200, "text/event-stream", sse)
                }
                else -> Triple(404, "application/json", """{"error":{"message":"Unhandled $path"}}""")
            }

            val bytes = replyBody.toByteArray(Charsets.UTF_8)
            exchange.responseHeaders.set("Content-Type", contentType)
            exchange.sendResponseHeaders(statusCode, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        port = server.address.port
    }

    @After
    fun tearDown() {
        server.stop(0)
    }

    private fun testEndpoints(): ProviderEndpoints = object : ProviderEndpoints {
        override fun groqModelsUrl() = "http://127.0.0.1:$port/groq/models"
        override fun groqChatUrl() = "http://127.0.0.1:$port/groq/chat"
        override fun openRouterAuthUrl() = "http://127.0.0.1:$port/openrouter/auth/key"
        override fun openRouterModelsUrl() = "http://127.0.0.1:$port/openrouter/models"
        override fun openRouterChatUrl() = "http://127.0.0.1:$port/openrouter/chat"
        override fun nvidiaModelsUrl() = "http://127.0.0.1:$port/nvidia/models"
        override fun nvidiaChatUrl() = "http://127.0.0.1:$port/nvidia/chat"
        override fun mistralModelsUrl() = "http://127.0.0.1:$port/mistral/models"
        override fun mistralChatUrl() = "http://127.0.0.1:$port/mistral/chat"
        override fun geminiModelsUrl() = "http://127.0.0.1:$port/gemini/models"
        override fun geminiGenerateContentUrl(model: String) = "http://127.0.0.1:$port/gemini/generate/$model"
        override fun openAiModelsUrl() = "http://127.0.0.1:$port/openai/v1/models"
        override fun openAiChatUrl() = "http://127.0.0.1:$port/openai/v1/chat/completions"
        override fun anthropicModelsUrl() = "http://127.0.0.1:$port/anthropic/v1/models"
        override fun anthropicMessagesUrl() = "http://127.0.0.1:$port/anthropic/v1/messages"
        override fun xaiModelsUrl() = "http://127.0.0.1:$port/xai/v1/models"
        override fun xaiChatUrl() = "http://127.0.0.1:$port/xai/v1/chat/completions"
        override fun elevenLabsUserUrl() = "http://127.0.0.1:$port/elevenlabs/user"
        override fun elevenLabsVoicesUrl() = "http://127.0.0.1:$port/elevenlabs/voices"
        override fun elevenLabsTtsUrl(voiceId: String) = "http://127.0.0.1:$port/elevenlabs/tts/$voiceId"
        override fun tavilySearchUrl() = "http://127.0.0.1:$port/tavily/search"
    }

    private data class TestHarness(
        val orchestrator: JarvisOrchestrator,
        val secretStore: SecureSecretStore,
        val configStore: ConfigStore,
        val client: ByoAiClient,
        val toolExecutor: ToolExecutor
    )

    private fun createTestHarness(
        isFirebaseAvailable: () -> Boolean = { false }
    ): TestHarness {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val db = JarvisDatabase.getInstance(app)
        val repository = JarvisRepository(db.jarvisDao())
        val configStore = ConfigStore(app)
        val secretStore = SecureSecretStore(app)
        val client = ByoAiClient(endpoints = testEndpoints())
        val toolExecutor = ToolExecutor(
            repository = repository,
            configStore = configStore,
            httpTools = JarvisHttpTools(),
            telemetry = DeviceTelemetry(app),
            deviceController = DeviceController(app),
            firebaseAiService = FirebaseAiService(),
            remotePcClient = RemotePcClient(app),
            tvControlClient = TvControlClient()
        )
        val orchestrator = JarvisOrchestrator(
            repository = repository,
            configStore = configStore,
            secretStore = secretStore,
            firebaseAiService = FirebaseAiService(),
            byoAiClient = client,
            toolExecutor = toolExecutor,
            isFirebaseAiAvailable = isFirebaseAvailable
        )
        return TestHarness(orchestrator, secretStore, configStore, client, toolExecutor)
    }

    @Test
    fun `rate limited model on 429 is placed in cooldown and automatically skipped on subsequent turns`(): Unit = runBlocking {
        val harness = createTestHarness()
        val orchestrator = harness.orchestrator
        val secretStore = harness.secretStore
        val configStore = harness.configStore
        val client = harness.client
        client.clearCooldownsForTest()

        secretStore.setSecret(SecureSecretStore.KEY_OPENROUTER, "sk-or-cooldown-test")
        secretStore.setSecret(SecureSecretStore.KEY_XAI, "xai-cooldown-test")
        configStore.saveProviderModelsCache(
            "openrouter",
            listOf(
                DynamicModelInfo(id = "openai/gpt-4o-limited", providerId = "openrouter", supportsTools = true),
                DynamicModelInfo(id = "anthropic/claude-3.5-sonnet", providerId = "openrouter", supportsTools = true)
            ),
            System.currentTimeMillis()
        )
        configStore.saveProviderModelsCache(
            "xai",
            listOf(DynamicModelInfo(id = "grok-3-mini", providerId = "xai", supportsTools = true)),
            System.currentTimeMillis()
        )

        orchestrator.ensembleFusionWaitMs = 900L

        val config = BrainConfig(
            activeProvider = "auto",
            multiAiAllModelsEnabled = true,
            multiAiCombineResponsesEnabled = true
        )

        // Turn 1: limited model hits 429, healthy models still succeed and fuse
        val turn1Events = orchestrator.executeTurn(
            rawUserInput = "Explain photosynthesis simply.",
            attachedBitmap = null,
            history = emptyList(),
            brainConfig = config
        ).toList()

        val turn1Finished = turn1Events.filterIsInstance<TurnProgressEvent.Finished>().last()
        assertFalse("Turn 1 should succeed despite one 429 model: ${turn1Finished.replyText}", turn1Finished.isError)
        assertTrue(client.isModelInCooldown("openrouter", "openai/gpt-4o-limited"))
        assertFalse(client.isModelInCooldown("openrouter", "anthropic/claude-3.5-sonnet"))
        assertFalse(client.isProviderInCooldown("openrouter"))
        assertTrue(calledModelIds.any { it.endsWith("::anthropic/claude-3.5-sonnet") })
        assertTrue(calledModelIds.any { it.endsWith("::grok-3-mini") })

        // Turn 2: rate-limited model must be skipped completely without making any HTTP request
        calledModelIds.clear()
        val turn2Events = orchestrator.executeTurn(
            rawUserInput = "Summarize cellular respiration.",
            attachedBitmap = null,
            history = emptyList(),
            brainConfig = config
        ).toList()

        val turn2Finished = turn2Events.filterIsInstance<TurnProgressEvent.Finished>().last()
        assertFalse(turn2Finished.isError)
        assertFalse(
            "Rate-limited model must be skipped on Turn 2: $calledModelIds",
            calledModelIds.any { it.endsWith("::openai/gpt-4o-limited") }
        )
        assertTrue(calledModelIds.any { it.endsWith("::anthropic/claude-3.5-sonnet") })
        assertTrue(calledModelIds.any { it.endsWith("::grok-3-mini") })

        secretStore.setSecret(SecureSecretStore.KEY_OPENROUTER, "")
        secretStore.setSecret(SecureSecretStore.KEY_XAI, "")
        client.clearCooldownsForTest()
    }

    @Test
    fun `tightened direct command matcher avoids false positives and classifies location vs front back vision accurately`() {
        assertNull(DirectCommandMatcher.match("give me some feedback on this"))
        assertNull(DirectCommandMatcher.match("change my wallpaper background"))
        assertNull(DirectCommandMatcher.match("did you check facebook notifications"))
        val openFb = DirectCommandMatcher.match("open facebook") as? DirectActionMatch.ToolCall
        assertNotEquals("capture_vision_photo", openFb?.toolName)

        val navBack = DirectCommandMatcher.match("go back") as? DirectActionMatch.ToolCall
        assertNotNull(navBack)
        assertEquals("accessibility_navigate", navBack?.toolName)
        assertEquals("back", navBack?.args?.get("action"))

        val locationMatch = DirectCommandMatcher.match("meri current location kya hai") as? DirectActionMatch.ToolCall
        assertNotNull(locationMatch)
        assertEquals("get_current_location", locationMatch?.toolName)

        val frontVision = DirectCommandMatcher.match("jarvis main kaisa dikh raha hu") as? DirectActionMatch.ToolCall
        assertNotNull(frontVision)
        assertEquals("capture_vision_photo", frontVision?.toolName)
        assertEquals("front", frontVision?.args?.get("facing"))

        val backVision = DirectCommandMatcher.match("samne kya rakha hai") as? DirectActionMatch.ToolCall
        assertNotNull(backVision)
        assertEquals("capture_vision_photo", backVision?.toolName)
        assertEquals("back", backVision?.args?.get("facing"))
    }

    @Test
    fun `background camera vision query captures bitmap silently and returns multimodal AI description`(): Unit = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.CAMERA)

        val harness = createTestHarness()
        val orchestrator = harness.orchestrator
        val secretStore = harness.secretStore
        val configStore = harness.configStore
        secretStore.setSecret(SecureSecretStore.KEY_OPENAI, "sk-openai-vision-test")
        configStore.saveProviderModelsCache(
            "openai",
            listOf(DynamicModelInfo(id = "gpt-4o", providerId = "openai", supportsTools = true)),
            System.currentTimeMillis()
        )

        var capturedFacingFront: Boolean? = null
        harness.toolExecutor.visionCaptureProvider = { facingFront ->
            capturedFacingFront = facingFront
            Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888).apply {
                eraseColor(Color.CYAN)
            }
        }

        val events = orchestrator.executeTurn(
            rawUserInput = "jarvis main kaisa dikh raha hu",
            attachedBitmap = null,
            history = emptyList(),
            brainConfig = BrainConfig(
                activeProvider = "auto",
                multiAiAllModelsEnabled = true
            )
        ).toList()

        val finished = events.filterIsInstance<TurnProgressEvent.Finished>().last()
        assertEquals(true, capturedFacingFront)
        assertFalse("Expected vision analysis to succeed: ${finished.replyText}", finished.isError)
        assertTrue(
            "Expected multimodal AI description instead of capture acknowledgement, got: ${finished.replyText}",
            finished.replyText.contains("sharp and confident", ignoreCase = true)
        )
        assertTrue(
            "Expected base64 JPEG image payload to be sent to multimodal endpoint",
            capturedRequestBodies.any { it.replace("\\/", "/").contains("data:image/jpeg;base64,") }
        )

        secretStore.setSecret(SecureSecretStore.KEY_OPENAI, "")
    }

    @Test
    fun `emotion analyzer detects voice acoustics and orchestrator injects guidance plus offline empathetic fallback`(): Unit = runBlocking {
        val linguisticSad = VoiceEmotionAnalyzer.analyze("bohot udas hu sab kuch bekar lag raha hai")
        assertEquals(EmotionCategory.SADNESS, linguisticSad.category)

        val acousticSad = VoiceEmotionAnalyzer.analyze(
            text = "bas aise hi",
            acoustic = VoiceAcousticMetrics(
                avgRms = 0.12f,
                peakRms = 0.25f,
                rmsVariance = 0.01f,
                speechDurationMs = 2400L,
                sampleCount = 12
            )
        )
        assertEquals(EmotionCategory.SADNESS, acousticSad.category)
        assertEquals("voice_acoustic", acousticSad.triggerSource)

        val harness = createTestHarness(isFirebaseAvailable = { false })
        val orchestrator = harness.orchestrator
        val secretStore = harness.secretStore
        val configStore = harness.configStore
        listOf(
            SecureSecretStore.KEY_GROQ,
            SecureSecretStore.KEY_GEMINI,
            SecureSecretStore.KEY_OPENROUTER,
            SecureSecretStore.KEY_NVIDIA,
            SecureSecretStore.KEY_MISTRAL,
            SecureSecretStore.KEY_OPENAI,
            SecureSecretStore.KEY_ANTHROPIC,
            SecureSecretStore.KEY_XAI
        ).forEach { secretStore.setSecret(it, "") }

        // Offline empathetic fallback when no AI provider is configured
        val offlineEvents = orchestrator.executeTurn(
            rawUserInput = "bohot udas hu sab kuch bekar lag raha hai",
            attachedBitmap = null,
            history = emptyList(),
            brainConfig = BrainConfig(
                activeProvider = "auto",
                emotionDetectionEnabled = true,
                empatheticCompanionMode = true
            )
        ).toList()
        val offlineFinished = offlineEvents.filterIsInstance<TurnProgressEvent.Finished>().last()
        assertFalse(offlineFinished.isError)
        assertTrue(
            "Expected warm empathetic Hindi/Hinglish reply, got: ${offlineFinished.replyText}",
            offlineFinished.replyText.contains("Kya hua", ignoreCase = true)
        )

        // Online prompt injection when AI model runs
        secretStore.setSecret(SecureSecretStore.KEY_GROQ, "gsk-emotion-prompt")
        configStore.saveProviderModelsCache(
            "groq",
            listOf(DynamicModelInfo(id = "llama-3.3-70b-versatile", providerId = "groq", supportsTools = true)),
            System.currentTimeMillis()
        )
        capturedRequestBodies.clear()
        val onlineEvents = orchestrator.executeTurn(
            rawUserInput = "bohot tension me hu kya karu samajh nahi aa raha",
            attachedBitmap = null,
            history = emptyList(),
            brainConfig = BrainConfig(
                activeProvider = "auto",
                emotionDetectionEnabled = true,
                empatheticCompanionMode = true
            ),
            isVoiceTurn = true,
            acousticMetrics = VoiceAcousticMetrics(
                avgRms = 0.65f,
                peakRms = 0.94f,
                rmsVariance = 0.16f,
                speechDurationMs = 2200L,
                sampleCount = 15
            )
        ).toList()
        val onlineFinished = onlineEvents.filterIsInstance<TurnProgressEvent.Finished>().last()
        assertFalse(onlineFinished.isError)
        assertTrue(
            "Expected Emotional Intelligence guidance in AI system prompt",
            capturedRequestBodies.any { it.contains("Emotional Intelligence & Caring Real-World Friend Guidance") }
        )

        secretStore.setSecret(SecureSecretStore.KEY_GROQ, "")
    }

    @Test
    fun `default assistant settings launch opens phone settings cleanly for AssistantOverlayActivity`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val pm = app.packageManager

        val assistActivities = pm.queryIntentActivities(
            Intent(Intent.ACTION_ASSIST).setPackage(app.packageName),
            PackageManager.MATCH_DEFAULT_ONLY
        )
        assertTrue(
            "AssistantOverlayActivity must handle android.intent.action.ASSIST",
            assistActivities.any { it.activityInfo?.name == AssistantOverlayActivity::class.java.name }
        )

        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        try {
            val viewModel = JarvisViewModel(app)
            val assistantOutcome = viewModel.openDefaultAssistantSettings(activity)
            assertTrue("Expected Default Assistant settings launch to succeed", assistantOutcome.ok)
            val launchedAssistantIntent = Shadows.shadowOf(activity).nextStartedActivity
            assertNotNull("Expected an Activity intent to open Default Assistant settings", launchedAssistantIntent)
            assertEquals(Settings.ACTION_VOICE_INPUT_SETTINGS, launchedAssistantIntent.action)
            assertFalse(
                "Must not start RoleManager request via non-forResult startActivity",
                launchedAssistantIntent.action == "android.app.role.action.REQUEST_ROLE"
            )

            val defaultAppsOutcome = viewModel.openManageDefaultAppsSettings(activity)
            assertTrue("Expected Manage Default Apps settings launch to succeed", defaultAppsOutcome.ok)
            val launchedAppsIntent = Shadows.shadowOf(activity).nextStartedActivity
            assertNotNull("Expected an Activity intent for Manage Default Apps settings", launchedAppsIntent)
            assertEquals(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS, launchedAppsIntent.action)

            activity.setContent {
                JarvisTheme(screenConfig = ScreenConfig()) {
                    SettingsSheet(viewModel = viewModel, onClose = {})
                    PermissionOnboardingSheet(viewModel = viewModel, onClose = {})
                }
            }
            ShadowLooper.runUiThreadTasks()
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun `elevenlabs free developer scoped and full keys verify save persist and preserve active llm provider`(): Unit = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val client = ByoAiClient(endpoints = testEndpoints())

        assertEquals(KeyCheckStatus.WORKING, client.verifyKey("elevenlabs", "sk_full_dev_key"))
        assertEquals(KeyCheckStatus.WORKING, client.verifyKey("elevenlabs", "sk_scoped_voices"))
        assertEquals(KeyCheckStatus.WORKING, client.verifyKey("elevenlabs", "sk_scoped_tts_only"))
        assertEquals(KeyCheckStatus.QUOTA_EXCEEDED, client.verifyKey("elevenlabs", "sk_quota_exhausted"))
        assertEquals(KeyCheckStatus.INVALID_KEY, client.verifyKey("elevenlabs", "sk_bad"))

        val synthBytes = client.synthesizeElevenLabsSpeech("sk_scoped_tts_only", "JBFqnCBsd6RMkjVDRZzb", "Hello Boss")
        assertNotNull("Expected ElevenLabs speech synthesis bytes", synthBytes)
        assertEquals("ID3-MOCK-MP3", synthBytes?.toString(Charsets.UTF_8))

        fun pumpUntil(timeoutMs: Long = 5000L, predicate: () -> Boolean) {
            val deadline = System.currentTimeMillis() + timeoutMs
            while (!predicate() && System.currentTimeMillis() < deadline) {
                ShadowLooper.runUiThreadTasks()
                Thread.sleep(15)
            }
            ShadowLooper.runUiThreadTasks()
            assertTrue("Timed out waiting for runtime state condition", predicate())
        }

        val runtime = JarvisAssistantRuntime.getInstance(app)
        runtime.byoAiClientOverride = client
        runtime.selectProvider("groq")
        pumpUntil { runtime.brainConfig.value.activeProvider == "groq" }

        runtime.saveAndVerifyApiKey(SecureSecretStore.KEY_ELEVENLABS, "elevenlabs", "  sk_scoped_tts_only  ")
        pumpUntil {
            runtime.keyStatuses.value[SecureSecretStore.KEY_ELEVENLABS] == KeyCheckStatus.WORKING &&
                runtime.voiceController.hasElevenLabsKeyHint
        }
        runtime.refreshKeyStatuses()
        pumpUntil {
            runtime.keyStatuses.value[SecureSecretStore.KEY_ELEVENLABS] == KeyCheckStatus.WORKING
        }

        assertEquals("sk_scoped_tts_only", runtime.secretStore.getSecret(SecureSecretStore.KEY_ELEVENLABS))
        assertEquals(true, runtime.secretStore.allConfiguredKeys()[SecureSecretStore.KEY_ELEVENLABS])
        assertEquals(KeyCheckStatus.WORKING, runtime.keyStatuses.value[SecureSecretStore.KEY_ELEVENLABS])
        assertEquals("groq", runtime.brainConfig.value.activeProvider)
        assertTrue(runtime.voiceController.hasElevenLabsKeyHint)

        // Clean up
        runtime.saveAndVerifyApiKey(SecureSecretStore.KEY_ELEVENLABS, "elevenlabs", "")
        runtime.selectProvider("auto")
        pumpUntil {
            runtime.keyStatuses.value[SecureSecretStore.KEY_ELEVENLABS] == KeyCheckStatus.EMPTY &&
                runtime.brainConfig.value.activeProvider == "auto"
        }
    }

    @Test
    fun `multi ai ensemble hides raw per-model streams and unifies all replies even when remote synthesis fails`(): Unit = runBlocking {
        val harness = createTestHarness()
        val orchestrator = harness.orchestrator
        val secretStore = harness.secretStore
        val configStore = harness.configStore

        secretStore.setSecret(SecureSecretStore.KEY_OPENROUTER, "sk-or-unify-test")
        secretStore.setSecret(SecureSecretStore.KEY_XAI, "xai-unify-test")
        configStore.saveProviderModelsCache(
            "openrouter",
            listOf(DynamicModelInfo(id = "anthropic/claude-3.5-sonnet", providerId = "openrouter", supportsTools = true)),
            System.currentTimeMillis()
        )
        configStore.saveProviderModelsCache(
            "xai",
            listOf(DynamicModelInfo(id = "grok-3-mini", providerId = "xai", supportsTools = true)),
            System.currentTimeMillis()
        )

        orchestrator.ensembleFusionWaitMs = 900L
        synthesisFailAll = false

        val cfg = BrainConfig(
            activeProvider = "auto",
            multiAiAllModelsEnabled = true,
            multiAiCombineResponsesEnabled = true
        )

        // 1. Remote synthesis active: intermediate StreamingText must NEVER flash raw individual model drafts
        val events = orchestrator.executeTurn(
            rawUserInput = "Give me key facts about photosynthesis.",
            attachedBitmap = null,
            history = emptyList(),
            brainConfig = cfg
        ).toList()

        val streamingTexts = events.filterIsInstance<TurnProgressEvent.StreamingText>().map { it.text }
        assertFalse(
            "Raw individual Claude draft must not stream separately before unification: $streamingTexts",
            streamingTexts.any { it == "Healthy Claude reply from OpenRouter." }
        )
        assertFalse(
            "Raw individual Grok draft must not stream separately before unification: $streamingTexts",
            streamingTexts.any { it == "Healthy Grok reply from xAI." }
        )
        val finished = events.filterIsInstance<TurnProgressEvent.Finished>().last()
        assertFalse(finished.isError)
        assertEquals("Combined healthy multi-AI insight from active models.", finished.replyText)

        // 2. If all remote synthesizers error, deterministic merge combines all distinct model points into ONE reply
        synthesisFailAll = true
        val fallbackEvents = orchestrator.executeTurn(
            rawUserInput = "Give me two perspectives on renewable power.",
            attachedBitmap = null,
            history = emptyList(),
            brainConfig = cfg
        ).toList()
        val fallbackFinished = fallbackEvents.filterIsInstance<TurnProgressEvent.Finished>().last()
        assertFalse(fallbackFinished.isError)
        assertTrue(
            "Expected merged reply to contain Claude contribution: ${fallbackFinished.replyText}",
            fallbackFinished.replyText.contains("Healthy Claude reply from OpenRouter.")
        )
        assertTrue(
            "Expected merged reply to contain Grok contribution: ${fallbackFinished.replyText}",
            fallbackFinished.replyText.contains("Healthy Grok reply from xAI.")
        )
        assertFalse(
            "Merged reply must never expose internal [Model 1:] headers",
            fallbackFinished.replyText.contains("[Model 1:")
        )

        secretStore.setSecret(SecureSecretStore.KEY_OPENROUTER, "")
        secretStore.setSecret(SecureSecretStore.KEY_XAI, "")
    }

    @Test
    fun `default fast winner mode answers immediately from fastest healthy model and silences 429 models`(): Unit = runBlocking {
        val defaultCfg = BrainConfig(activeProvider = "auto")
        assertFalse("Default BrainConfig must use fastest-wins mode without synthesis delay", defaultCfg.multiAiCombineResponsesEnabled)

        val slowLock = Object()
        val pool = java.util.concurrent.Executors.newCachedThreadPool()
        val fastServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        fastServer.executor = pool
        val fastPort: Int
        fastServer.createContext("/") { exchange ->
            val path = exchange.requestURI.path
            val bodyText = exchange.requestBody.bufferedReader(Charsets.UTF_8).readText()
            val model = runCatching { JSONObject(bodyText).optString("model") }.getOrDefault("")
            val (code, cType, payload) = when {
                path == "/xai/v1/chat/completions" -> Triple(
                    429,
                    "application/json",
                    """{"error":{"message":"Your team has reached its monthly spending limit; rate limit over."}}"""
                )
                path == "/openrouter/chat" -> {
                    synchronized(slowLock) { slowLock.wait(900L) }
                    Triple(
                        200,
                        "text/event-stream",
                        "data: ${JSONObject().put("choices", JSONArray().put(JSONObject().put("delta", JSONObject().put("content", "Slow OpenRouter reply."))))}\n\ndata: [DONE]\n"
                    )
                }
                path == "/groq/chat" -> {
                    synchronized(slowLock) { slowLock.wait(250L) }
                    Triple(
                        200,
                        "text/event-stream",
                        "data: ${JSONObject().put("choices", JSONArray().put(JSONObject().put("delta", JSONObject().put("content", "Instant fast Groq answer."))))}\n\ndata: [DONE]\n"
                    )
                }
                else -> Triple(404, "application/json", """{"error":{"message":"Unhandled $path ($model)"}}""")
            }
            val bytes = payload.toByteArray(Charsets.UTF_8)
            exchange.responseHeaders.set("Content-Type", cType)
            exchange.sendResponseHeaders(code, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        fastServer.start()
        fastPort = fastServer.address.port

        try {
            val app = ApplicationProvider.getApplicationContext<Application>()
            val db = JarvisDatabase.getInstance(app)
            val repository = JarvisRepository(db.jarvisDao())
            val configStore = ConfigStore(app)
            val secretStore = SecureSecretStore(app)
            val endpoints = object : ProviderEndpoints by testEndpoints() {
                override fun xaiChatUrl() = "http://127.0.0.1:$fastPort/xai/v1/chat/completions"
                override fun openRouterChatUrl() = "http://127.0.0.1:$fastPort/openrouter/chat"
                override fun groqChatUrl() = "http://127.0.0.1:$fastPort/groq/chat"
            }
            val client = ByoAiClient(endpoints = endpoints)
            val toolExecutor = ToolExecutor(
                repository = repository,
                configStore = configStore,
                httpTools = JarvisHttpTools(),
                telemetry = DeviceTelemetry(app),
                deviceController = DeviceController(app),
                firebaseAiService = FirebaseAiService(),
                remotePcClient = RemotePcClient(app),
                tvControlClient = TvControlClient()
            )
            val orchestrator = JarvisOrchestrator(
                repository = repository,
                configStore = configStore,
                secretStore = secretStore,
                firebaseAiService = FirebaseAiService(),
                byoAiClient = client,
                toolExecutor = toolExecutor,
                isFirebaseAiAvailable = { false }
            )

            secretStore.setSecret(SecureSecretStore.KEY_XAI, "xai-spent-key")
            secretStore.setSecret(SecureSecretStore.KEY_OPENROUTER, "sk-or-slow-key")
            secretStore.setSecret(SecureSecretStore.KEY_GROQ, "gsk-fast-key")
            configStore.saveProviderModelsCache(
                "xai",
                listOf(DynamicModelInfo(id = "grok-3", providerId = "xai", supportsTools = true)),
                System.currentTimeMillis()
            )
            configStore.saveProviderModelsCache(
                "openrouter",
                listOf(DynamicModelInfo(id = "anthropic/claude-3.5-sonnet", providerId = "openrouter", supportsTools = true)),
                System.currentTimeMillis()
            )
            configStore.saveProviderModelsCache(
                "groq",
                listOf(DynamicModelInfo(id = "llama-3.3-70b-versatile", providerId = "groq", supportsTools = true)),
                System.currentTimeMillis()
            )

            val startMs = System.currentTimeMillis()
            val events = orchestrator.executeTurn(
                rawUserInput = "What is the speed of light?",
                attachedBitmap = null,
                history = emptyList(),
                brainConfig = defaultCfg
            ).toList()
            val elapsedMs = System.currentTimeMillis() - startMs

            val finished = events.filterIsInstance<TurnProgressEvent.Finished>().last()
            val streaming = events.filterIsInstance<TurnProgressEvent.StreamingText>().map { it.text }
            assertFalse("Expected fast winner to succeed: ${finished.replyText}", finished.isError)
            assertEquals("Instant fast Groq answer.", finished.replyText)
            assertFalse(finished.replyText.contains("rate limit", ignoreCase = true))
            assertFalse("Fast mode must not show 'Consulting' delay banner", streaming.any { it.startsWith("Consulting") || it.startsWith("Unifying") })
            assertTrue("Expected fast winner to skip slow synthesis & finish quickly (${elapsedMs}ms)", elapsedMs < 650L)
            assertTrue("Rate-limited/spending-limit xai model must be cooled down", client.isModelInCooldown("xai", "grok-3"))
            assertTrue("Account-wide spending limit should cool down xai provider", client.isProviderInCooldown("xai"))

            secretStore.setSecret(SecureSecretStore.KEY_XAI, "")
            secretStore.setSecret(SecureSecretStore.KEY_OPENROUTER, "")
            secretStore.setSecret(SecureSecretStore.KEY_GROQ, "")
            client.clearCooldownsForTest()
        } finally {
            synchronized(slowLock) { slowLock.notifyAll() }
            fastServer.stop(0)
            pool.shutdownNow()
        }
    }

    @Test
    fun `post tool 429 after executing tool cools down failing model and returns tool summary instead of rate limit error`(): Unit = runBlocking {
        val xaiCalls = CopyOnWriteArrayList<Int>()
        val postToolServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val serverPort: Int
        postToolServer.createContext("/") { exchange ->
            val path = exchange.requestURI.path
            val req = exchange.requestBody.bufferedReader(Charsets.UTF_8).readText()
            val (code, cType, body) = when (path) {
                "/xai/v1/chat/completions" -> {
                    val callNum = xaiCalls.size + 1
                    xaiCalls.add(callNum)
                    if (!req.contains("\"role\":\"tool\"")) {
                        val toolCallDelta = JSONObject()
                            .put("id", "call_1")
                            .put("index", 0)
                            .put(
                                "function",
                                JSONObject()
                                    .put("name", "make_call")
                                    .put("arguments", """{"target":"darling"}""")
                            )
                        val chunk = JSONObject().put(
                            "choices",
                            JSONArray().put(
                                JSONObject().put(
                                    "delta",
                                    JSONObject().put("tool_calls", JSONArray().put(toolCallDelta))
                                )
                            )
                        )
                        Triple(200, "text/event-stream", "data: $chunk\n\ndata: [DONE]\n")
                    } else {
                        Triple(429, "application/json", """{"error":{"message":"Rate limit over on grok-3"}}""")
                    }
                }
                else -> Triple(404, "application/json", """{"error":{"message":"Unexpected $path"}}""")
            }
            val bytes = body.toByteArray(Charsets.UTF_8)
            exchange.responseHeaders.set("Content-Type", cType)
            exchange.sendResponseHeaders(code, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        postToolServer.start()
        serverPort = postToolServer.address.port

        try {
            val app = ApplicationProvider.getApplicationContext<Application>()
            val db = JarvisDatabase.getInstance(app)
            val repository = JarvisRepository(db.jarvisDao())
            val configStore = ConfigStore(app)
            val secretStore = SecureSecretStore(app)
            val endpoints = object : ProviderEndpoints by testEndpoints() {
                override fun xaiChatUrl() = "http://127.0.0.1:$serverPort/xai/v1/chat/completions"
            }
            val client = ByoAiClient(endpoints = endpoints)
            val toolExecutor = ToolExecutor(
                repository = repository,
                configStore = configStore,
                httpTools = JarvisHttpTools(),
                telemetry = DeviceTelemetry(app),
                deviceController = DeviceController(app),
                firebaseAiService = FirebaseAiService(),
                remotePcClient = RemotePcClient(app),
                tvControlClient = TvControlClient()
            )
            val orchestrator = JarvisOrchestrator(
                repository = repository,
                configStore = configStore,
                secretStore = secretStore,
                firebaseAiService = FirebaseAiService(),
                byoAiClient = client,
                toolExecutor = toolExecutor,
                isFirebaseAiAvailable = { false }
            )

            secretStore.setSecret(SecureSecretStore.KEY_XAI, "xai-post-tool-429")
            configStore.saveProviderModelsCache(
                "xai",
                listOf(DynamicModelInfo(id = "grok-3", providerId = "xai", supportsTools = true)),
                System.currentTimeMillis()
            )

            // Ask something that runs the LLM make_call tool round rather than DirectCommandMatcher
            val events = orchestrator.executeTurn(
                rawUserInput = "Could you please initiate a voice call to darling right away because it is urgent",
                attachedBitmap = null,
                history = emptyList(),
                brainConfig = BrainConfig(activeProvider = "auto")
            ).toList()

            val finished = events.filterIsInstance<TurnProgressEvent.Finished>().last()
            assertFalse("Post-tool 429 must never turn completed tool action into error: ${finished.replyText}", finished.isError)
            assertFalse(
                "Must never surface rate-limit text when action executed: ${finished.replyText}",
                finished.replyText.contains("rate limit", ignoreCase = true) || finished.replyText.contains("429")
            )
            assertTrue("Expected make_call activity recorded", finished.activities.any { it.toolName == "make_call" })
            assertTrue("Failing Grok model must still enter cooldown after post-tool 429", client.isModelInCooldown("xai", "grok-3"))

            secretStore.setSecret(SecureSecretStore.KEY_XAI, "")
            client.clearCooldownsForTest()
        } finally {
            postToolServer.stop(0)
        }
    }

    @Test
    fun `direct command matcher handles wake prefixes and hinglish call phrases and configstore migrates to fast mode`(): Unit = runBlocking {
        val phrases = listOf(
            "darling ko call karo",
            "Jarvis darling ko call karo",
            "Jarvis, darling ko call karo",
            "Hey Jarvis darling ko phone lagao",
            "darling ko call kar do",
            "darling ko phone karo"
        )
        for (phrase in phrases) {
            val matched = DirectCommandMatcher.match(phrase) as? DirectActionMatch.ToolCall
            assertNotNull("Expected direct call match for '$phrase'", matched)
            assertEquals("make_call", matched?.toolName)
            assertEquals("darling", matched?.args?.get("target")?.lowercase())
        }

        val app = ApplicationProvider.getApplicationContext<Application>()
        val db = JarvisDatabase.getInstance(app)
        val repo = JarvisRepository(db.jarvisDao())
        val configStore = ConfigStore(app)
        val toolExecutor = ToolExecutor(
            repository = repo,
            configStore = configStore,
            httpTools = JarvisHttpTools(),
            telemetry = DeviceTelemetry(app),
            deviceController = DeviceController(app),
            firebaseAiService = FirebaseAiService(),
            remotePcClient = RemotePcClient(app),
            tvControlClient = TvControlClient()
        )
        val localEngine = com.jarvis.app.domain.brain.LocalDeviceCommandEngine(toolExecutor)
        val localMatch = localEngine.match("Jarvis, darling ko call karo") as? com.jarvis.app.domain.brain.LocalCommandMatch.ToolCommand
        assertNotNull("Expected LocalDeviceCommandEngine to handle wake-prefixed comma call locally", localMatch)
        assertEquals("make_call", localMatch?.toolName)
        assertEquals("darling", localMatch?.args?.get("target")?.lowercase())

        // Verify ConfigStore default & explicit opt-in persistence
        val initialCfg = configStore.getBrainConfigOnce()
        assertFalse("Fresh/migrated BrainConfig must default to fast-winner mode", initialCfg.multiAiCombineResponsesEnabled)
        assertTrue(initialCfg.multiAiFastWinnerDefaultApplied)

        configStore.updateBrainConfig { it.copy(multiAiCombineResponsesEnabled = true) }
        val optedIn = configStore.getBrainConfigOnce()
        assertTrue("Manual user opt-in to unify responses must persist", optedIn.multiAiCombineResponsesEnabled)
        configStore.updateBrainConfig { it.copy(multiAiCombineResponsesEnabled = false) }
    }

    @Test
    fun `offline device controls for bluetooth torch wifi hotspot execute without api key`(): Unit = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val db = JarvisDatabase.getInstance(app)
        val repo = JarvisRepository(db.jarvisDao())
        val configStore = ConfigStore(app)
        val deviceController = DeviceController(app)
        val toolExecutor = ToolExecutor(
            repository = repo,
            configStore = configStore,
            httpTools = JarvisHttpTools(),
            telemetry = DeviceTelemetry(app),
            deviceController = deviceController,
            firebaseAiService = FirebaseAiService(),
            remotePcClient = RemotePcClient(app),
            tvControlClient = TvControlClient()
        )
        val localEngine = com.jarvis.app.domain.brain.LocalDeviceCommandEngine(toolExecutor)

        // Flashlight / Tourch
        listOf(
            "torch on",
            "tourch on",
            "tourch",
            "torch jalao",
            "torch light on",
            "tourch light",
            "फ्लैशलाइट चालू करो"
        ).forEach { phrase ->
            val match = DirectCommandMatcher.match(phrase) as? DirectActionMatch.ToolCall
            assertNotNull("Expected match for '$phrase'", match)
            assertEquals("device_control", match?.toolName)
            assertEquals("flashlight_on", match?.args?.get("action"))
        }
        listOf(
            "torch off",
            "tourch off",
            "torch bujhao",
            "tourch band karo",
            "torch light off",
            "फ्लैशलाइट बंद करो"
        ).forEach { phrase ->
            val match = DirectCommandMatcher.match(phrase) as? DirectActionMatch.ToolCall
            assertNotNull("Expected match for '$phrase'", match)
            assertEquals("device_control", match?.toolName)
            assertEquals("flashlight_off", match?.args?.get("action"))
        }

        // Bluetooth
        listOf("bluetooth on", "bluetooth chalu karo", "turn on bluetooth", "ब्लूटूथ चालू करो").forEach { phrase ->
            val match = DirectCommandMatcher.match(phrase) as? DirectActionMatch.ToolCall
            assertNotNull("Expected match for '$phrase'", match)
            assertEquals("device_control", match?.toolName)
            assertEquals("bluetooth_on", match?.args?.get("action"))
        }
        listOf("bluetooth off", "bluetooth band karo", "turn off bluetooth", "ब्लूटूथ बंद करो").forEach { phrase ->
            val match = DirectCommandMatcher.match(phrase) as? DirectActionMatch.ToolCall
            assertNotNull("Expected match for '$phrase'", match)
            assertEquals("device_control", match?.toolName)
            assertEquals("bluetooth_off", match?.args?.get("action"))
        }
        listOf("open bluetooth", "bluetooth kholo", "bluetooth settings").forEach { phrase ->
            val match = DirectCommandMatcher.match(phrase) as? DirectActionMatch.ToolCall
            assertNotNull("Expected match for '$phrase'", match)
            assertEquals("device_control", match?.toolName)
            assertEquals("bluetooth_settings", match?.args?.get("action"))
        }

        // Wi-Fi
        listOf("wifi on", "wi-fi on", "wifi chalu karo", "turn on wifi", "वाईफाई चालू करो").forEach { phrase ->
            val match = DirectCommandMatcher.match(phrase) as? DirectActionMatch.ToolCall
            assertNotNull("Expected match for '$phrase'", match)
            assertEquals("device_control", match?.toolName)
            assertEquals("wifi_on", match?.args?.get("action"))
        }
        listOf("wifi off", "wi-fi off", "wifi band karo", "turn off wifi", "वाईफाई बंद करो").forEach { phrase ->
            val match = DirectCommandMatcher.match(phrase) as? DirectActionMatch.ToolCall
            assertNotNull("Expected match for '$phrase'", match)
            assertEquals("device_control", match?.toolName)
            assertEquals("wifi_off", match?.args?.get("action"))
        }
        listOf("open wifi", "wifi kholo", "wifi settings").forEach { phrase ->
            val match = DirectCommandMatcher.match(phrase) as? DirectActionMatch.ToolCall
            assertNotNull("Expected match for '$phrase'", match)
            assertEquals("device_control", match?.toolName)
            assertEquals("wifi_settings", match?.args?.get("action"))
        }

        // Hotspot
        listOf("hotspot on", "turn on hotspot", "hotspot chalu karo", "mobile hotspot on", "हॉटस्पॉट चालू करो").forEach { phrase ->
            val match = DirectCommandMatcher.match(phrase) as? DirectActionMatch.ToolCall
            assertNotNull("Expected match for '$phrase'", match)
            assertEquals("device_control", match?.toolName)
            assertEquals("hotspot_on", match?.args?.get("action"))
        }
        listOf("hotspot off", "turn off hotspot", "hotspot band karo", "mobile hotspot off", "हॉटस्पॉट बंद करो").forEach { phrase ->
            val match = DirectCommandMatcher.match(phrase) as? DirectActionMatch.ToolCall
            assertNotNull("Expected match for '$phrase'", match)
            assertEquals("device_control", match?.toolName)
            assertEquals("hotspot_off", match?.args?.get("action"))
        }
        listOf("hotspot settings", "open hotspot", "hotspot kholo", "हॉटस्पॉट सेटिंग्स खोलो").forEach { phrase ->
            val match = DirectCommandMatcher.match(phrase) as? DirectActionMatch.ToolCall
            assertNotNull("Expected match for '$phrase'", match)
            assertEquals("device_control", match?.toolName)
            assertEquals("hotspot_settings", match?.args?.get("action"))
        }

        // DND, Airplane mode, Mobile data settings, Timers/Alarms
        val dndOn = DirectCommandMatcher.match("dnd chalu karo") as? DirectActionMatch.ToolCall
        assertEquals("device_control", dndOn?.toolName)
        assertEquals("dnd_on", dndOn?.args?.get("action"))

        val dndOff = DirectCommandMatcher.match("dnd off") as? DirectActionMatch.ToolCall
        assertEquals("device_control", dndOff?.toolName)
        assertEquals("dnd_off", dndOff?.args?.get("action"))

        val airplane = DirectCommandMatcher.match("airplane mode") as? DirectActionMatch.ToolCall
        assertEquals("device_control", airplane?.toolName)
        assertEquals("airplane_mode_settings", airplane?.args?.get("action"))

        val mobileDataSettings = DirectCommandMatcher.match("mobile data settings") as? DirectActionMatch.ToolCall
        assertEquals("device_control", mobileDataSettings?.toolName)
        assertEquals("mobile_data_settings", mobileDataSettings?.args?.get("action"))

        val timerMatch = DirectCommandMatcher.match("5 min ka timer lagao") as? DirectActionMatch.ToolCall
        assertEquals("set_timer", timerMatch?.toolName)
        assertEquals("300", timerMatch?.args?.get("seconds"))

        val showTimers = DirectCommandMatcher.match("show timers") as? DirectActionMatch.ToolCall
        assertEquals("device_control", showTimers?.toolName)
        assertEquals("show_timers", showTimers?.args?.get("action"))

        val showAlarms = DirectCommandMatcher.match("show alarms") as? DirectActionMatch.ToolCall
        assertEquals("device_control", showAlarms?.toolName)
        assertEquals("show_alarms", showAlarms?.args?.get("action"))

        // Execute local execution without API keys
        val hotspotRes = localEngine.execute("Jarvis, hotspot chalu karo") {}
        assertTrue("Hotspot command should be handled locally without API key", hotspotRes.handled)
        assertTrue("Hotspot should succeed or open settings", hotspotRes.ok)
        assertTrue("Hotspot summary should describe action", hotspotRes.summary.contains("Hotspot", ignoreCase = true))

        val tourchRes = localEngine.execute("Jarvis, tourch light on") {}
        assertTrue("Tourch command should be handled locally without API key", tourchRes.handled)

        val airplaneRes = localEngine.execute("Jarvis, airplane mode") {}
        assertTrue("Airplane mode command should be handled locally without API key", airplaneRes.handled)
    }

    @Test
    fun `byo models are never preset and only fetched from network when api key is added`(): Unit = runBlocking {
        // Catalog must never contain preset models for any BYO provider
        PROVIDER_CATALOG
            .filter { it.requiresKey }
            .forEach { provider ->
                assertTrue(
                    "BYO provider '${provider.id}' must not have preset models: ${provider.models}",
                    provider.models.isEmpty()
                )
                assertEquals(
                    "BYO provider '${provider.id}' must not have preset defaultModel",
                    "",
                    provider.defaultModel
                )
            }

        val app = ApplicationProvider.getApplicationContext<Application>()
        val configStore = ConfigStore(app)
        val secretStore = SecureSecretStore(app)
        val runtime = JarvisAssistantRuntime.getInstance(app)

        fun awaitJob(job: kotlinx.coroutines.Job, label: String) {
            var step = 0
            while (!job.isCompleted && step < 400) {
                ShadowLooper.runUiThreadTasks()
                java.util.concurrent.locks.LockSupport.parkNanos(15_000_000L)
                step++
            }
            ShadowLooper.runUiThreadTasks()
            assertTrue("Timed out waiting for job '$label' (groq=${runtime.providerModels.value["groq"]})", job.isCompleted)
        }

        // Ensure no keys set
        secretStore.setSecret(SecureSecretStore.KEY_GROQ, "")
        configStore.saveProviderModelsCache("groq", emptyList(), 0L)

        // Attempting to refresh without API key should not populate fake models
        val refreshJob = runtime.refreshModelsForProvider("groq")
        awaitJob(refreshJob, "refresh_without_key")
        val groqState = runtime.providerModels.value["groq"]
        assertNotNull(groqState)
        assertTrue("Models list must be empty without an API key", groqState?.models.isNullOrEmpty())
        assertTrue("Must show error prompting for API key", groqState?.error?.contains("No API key saved") == true)

        // When removing a key that was activeProvider, activeProvider resets to auto and models/cache are wiped
        runtime.selectProvider("groq")
        var waitStep = 0
        while (runtime.brainConfig.value.activeProvider != "groq" && waitStep < 200) {
            ShadowLooper.runUiThreadTasks()
            java.util.concurrent.locks.LockSupport.parkNanos(10_000_000L)
            waitStep++
        }
        assertEquals("groq", runtime.brainConfig.value.activeProvider)

        configStore.saveProviderModelsCache(
            "groq",
            listOf(DynamicModelInfo(id = "test-model", providerId = "groq")),
            System.currentTimeMillis()
        )
        val removeJob = runtime.saveAndVerifyApiKey(SecureSecretStore.KEY_GROQ, "groq", "")
        awaitJob(removeJob, "remove_key")
        assertNull("Provider models state must be cleared when key is removed", runtime.providerModels.value["groq"])
        val cachedAfterRemove = configStore.loadProviderModelsCache("groq")
        assertTrue("Cache must be emptied when key is removed", cachedAfterRemove?.models.isNullOrEmpty())
        assertEquals(
            "Removing active BYO provider key must reset activeProvider back to auto",
            "auto",
            configStore.getBrainConfigOnce().activeProvider
        )
    }
}

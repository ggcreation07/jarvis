package com.jarvis.app.data.ai

import android.graphics.Bitmap
import android.util.Base64
import androidx.compose.runtime.Immutable
import com.google.firebase.ai.type.Schema
import com.jarvis.app.domain.model.FIREBASE_AI_MODELS
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.request.get
import io.ktor.client.request.header
import java.io.ByteArrayOutputStream
import java.util.Locale
import io.ktor.client.request.post
import io.ktor.client.request.preparePost
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.statement.bodyAsText
import io.ktor.client.statement.readBytes
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.ktor.utils.io.readUTF8Line
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

enum class KeyCheckStatus {
    EMPTY,
    NOT_VERIFIED,
    CHECKING,
    WORKING,
    INVALID_KEY,
    RATE_LIMITED,
    NETWORK_ERROR,
    PERMISSION_DENIED,
    QUOTA_EXCEEDED,
    GENERATION_UNAVAILABLE,
    SERVER_ERROR,
    @Deprecated("Use INVALID_KEY")
    REJECTED,
    @Deprecated("Use NOT_VERIFIED")
    UNVERIFIED
}

@Immutable
@Serializable
data class DynamicModelInfo(
    val id: String,
    val displayName: String = "",
    val providerId: String,
    val ownedBy: String = "",
    val supportsTools: Boolean? = null
)

enum class ModelListSource {
    NONE,
    LIVE,
    CACHED
}

@Immutable
@Serializable
data class CachedProviderModels(
    val providerId: String,
    val models: List<DynamicModelInfo>,
    val fetchedAtMs: Long
)

@Immutable
data class ProviderModelsUiState(
    val providerId: String,
    val models: List<DynamicModelInfo> = emptyList(),
    val source: ModelListSource = ModelListSource.NONE,
    val isLoading: Boolean = false,
    val error: String? = null,
    val lastFetchedAtMs: Long = 0L
)

sealed interface FetchModelsResult {
    data class Success(
        val providerId: String,
        val models: List<DynamicModelInfo>
    ) : FetchModelsResult

    data class Failure(
        val providerId: String,
        val errorMessage: String,
        val keyStatus: KeyCheckStatus
    ) : FetchModelsResult
}

data class QuotaUsageSnapshot(
    val providerId: String,
    val requestsToday: Int,
    val lastStatus: String,
    val cooldownUntilMs: Long = 0L
)

sealed interface ByoStreamEvent {
    data class PartialText(val accumulated: String) : ByoStreamEvent
    data class Completed(val finalText: String) : ByoStreamEvent
}

data class ByoToolCall(
    val id: String,
    val name: String,
    val argumentsJson: String
)

interface ProviderEndpoints {
    fun groqModelsUrl(): String
    fun groqChatUrl(): String
    fun openRouterAuthUrl(): String
    fun openRouterModelsUrl(): String = "https://openrouter.ai/api/v1/models"
    fun openRouterChatUrl(): String
    fun nvidiaModelsUrl(): String
    fun nvidiaChatUrl(): String
    fun mistralModelsUrl(): String
    fun mistralChatUrl(): String
    fun geminiModelsUrl(): String
    fun geminiGenerateContentUrl(model: String): String
    fun openAiModelsUrl(): String = "https://api.openai.com/v1/models"
    fun openAiChatUrl(): String = "https://api.openai.com/v1/chat/completions"
    fun anthropicModelsUrl(): String = "https://api.anthropic.com/v1/models"
    fun anthropicMessagesUrl(): String = "https://api.anthropic.com/v1/messages"
    fun xaiModelsUrl(): String = "https://api.x.ai/v1/models"
    fun xaiChatUrl(): String = "https://api.x.ai/v1/chat/completions"
    fun elevenLabsUserUrl(): String = "https://api.elevenlabs.io/v1/user"
    fun elevenLabsVoicesUrl(): String = "https://api.elevenlabs.io/v1/voices"
    fun elevenLabsTtsUrl(voiceId: String): String =
        "https://api.elevenlabs.io/v1/text-to-speech/${voiceId.trim()}"
    fun tavilySearchUrl(): String
}

object DefaultProviderEndpoints : ProviderEndpoints {
    override fun groqModelsUrl() = "https://api.groq.com/openai/v1/models"
    override fun groqChatUrl() = "https://api.groq.com/openai/v1/chat/completions"
    override fun openRouterAuthUrl() = "https://openrouter.ai/api/v1/auth/key"
    override fun openRouterModelsUrl() = "https://openrouter.ai/api/v1/models"
    override fun openRouterChatUrl() = "https://openrouter.ai/api/v1/chat/completions"
    override fun nvidiaModelsUrl() = "https://integrate.api.nvidia.com/v1/models"
    override fun nvidiaChatUrl() = "https://integrate.api.nvidia.com/v1/chat/completions"
    override fun mistralModelsUrl() = "https://api.mistral.ai/v1/models"
    override fun mistralChatUrl() = "https://api.mistral.ai/v1/chat/completions"
    override fun geminiModelsUrl() = "https://generativelanguage.googleapis.com/v1beta/models"
    override fun geminiGenerateContentUrl(model: String): String {
        val clean = model.trim().removePrefix("models/")
        return "https://generativelanguage.googleapis.com/v1beta/models/$clean:generateContent"
    }
    override fun openAiModelsUrl() = "https://api.openai.com/v1/models"
    override fun openAiChatUrl() = "https://api.openai.com/v1/chat/completions"
    override fun anthropicModelsUrl() = "https://api.anthropic.com/v1/models"
    override fun anthropicMessagesUrl() = "https://api.anthropic.com/v1/messages"
    override fun xaiModelsUrl() = "https://api.x.ai/v1/models"
    override fun xaiChatUrl() = "https://api.x.ai/v1/chat/completions"
    override fun elevenLabsUserUrl() = "https://api.elevenlabs.io/v1/user"
    override fun elevenLabsVoicesUrl() = "https://api.elevenlabs.io/v1/voices"
    override fun elevenLabsTtsUrl(voiceId: String): String {
        val clean = voiceId.trim().ifBlank { "JBFqnCBsd6RMkjVDRZzb" }
        return "https://api.elevenlabs.io/v1/text-to-speech/$clean"
    }
    override fun tavilySearchUrl() = "https://api.tavily.com/search"
}

class ByoAiClient(
    private val client: HttpClient = createDefaultHttpClient(),
    private val endpoints: ProviderEndpoints = DefaultProviderEndpoints
) {

    companion object {
        const val ANTHROPIC_API_VERSION = "2023-06-01"
        private const val ANTHROPIC_DEFAULT_MAX_TOKENS = 4096

        fun createDefaultHttpClient(): HttpClient = HttpClient(OkHttp) {
            engine {
                config {
                    connectTimeout(12, java.util.concurrent.TimeUnit.SECONDS)
                    readTimeout(45, java.util.concurrent.TimeUnit.SECONDS)
                }
            }
        }

        private val NON_CHAT_ID_MARKERS = listOf(
            "embed",
            "rerank",
            "whisper",
            "-tts",
            "tts-",
            "/tts",
            "playai",
            "orpheus",
            "kokoro",
            "-asr",
            "parakeet",
            "canary-",
            "fastpitch",
            "hifigan",
            "transcribe",
            "native-audio",
            "imagen",
            "veo-",
            "veo/",
            "lyria",
            "dall-e",
            "stable-diffusion",
            "sdxl",
            "/flux",
            "flux-",
            "midjourney",
            "edify",
            "trellis",
            "cosmos-",
            "-ocr",
            "ocr-",
            "paddleocr",
            "nv-ingest",
            "moderation",
            "llama-guard",
            "prompt-guard",
            "nemotron-safety",
            "shieldgemma",
            "alphafold",
            "esmfold",
            "fourcastnet",
            "diffdock",
            "genmol",
            "corrdiff"
        )
    }

    private val quotaUsage = ConcurrentHashMap<String, QuotaUsageSnapshot>()
    private val modelCooldowns = ConcurrentHashMap<String, Long>()
    private val providerCooldowns = ConcurrentHashMap<String, Long>()

    private fun modelCooldownKey(providerId: String, model: String): String =
        "${providerId.trim().lowercase()}:${model.trim().lowercase()}"

    fun isModelInCooldown(
        providerId: String,
        model: String,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        val pid = providerId.trim().lowercase()
        val providerUntil = providerCooldowns[pid] ?: 0L
        if (providerUntil > nowMs) return true
        val modelUntil = modelCooldowns[modelCooldownKey(pid, model)] ?: 0L
        if (modelUntil > nowMs) return true
        return false
    }

    fun isProviderInCooldown(
        providerId: String,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        val pid = providerId.trim().lowercase()
        return (providerCooldowns[pid] ?: 0L) > nowMs
    }

    fun clearCooldownsForTest() {
        modelCooldowns.clear()
        providerCooldowns.clear()
        quotaUsage.clear()
    }

    fun setProviderCooldown(providerId: String, untilMs: Long) {
        val pid = providerId.trim().lowercase(Locale.ROOT)
        if (pid.isNotBlank()) {
            providerCooldowns[pid] = untilMs
        }
    }

    fun recordModelResult(
        providerId: String,
        model: String,
        status: KeyCheckStatus?,
        statusCode: Int = 0,
        rawBody: String = "",
        retryAfterMs: Long = 0L
    ) {
        val pid = providerId.trim().lowercase()
        val mKey = modelCooldownKey(pid, model)
        val now = System.currentTimeMillis()
        val lowerBody = rawBody.lowercase()
        val current = quotaUsage[pid] ?: QuotaUsageSnapshot(pid, 0, "Ready")

        when (status) {
            null -> {
                modelCooldowns.remove(mKey)
                providerCooldowns.remove(pid)
                quotaUsage[pid] = current.copy(
                    requestsToday = current.requestsToday + 1,
                    lastStatus = "OK ($model)",
                    cooldownUntilMs = 0L
                )
            }
            KeyCheckStatus.RATE_LIMITED -> {
                val until = now + maxOf(retryAfterMs, 180_000L)
                modelCooldowns[mKey] = until
                quotaUsage[pid] = current.copy(
                    requestsToday = current.requestsToday + 1,
                    lastStatus = "429 Rate Limit ($model)",
                    cooldownUntilMs = maxOf(current.cooldownUntilMs, providerCooldowns[pid] ?: 0L)
                )
            }
            KeyCheckStatus.QUOTA_EXCEEDED -> {
                val isExplicitSpendingOrCreditExhaustion = lowerBody.contains("spending limit") ||
                    lowerBody.contains("monthly limit") ||
                    lowerBody.contains("credit balance") ||
                    lowerBody.contains("insufficient_quota") ||
                    lowerBody.contains("exceeded your current quota") ||
                    statusCode == 402

                val isModelRateLimit = lowerBody.contains("tpm") ||
                    lowerBody.contains("rpm") ||
                    lowerBody.contains("tokens per minute") ||
                    lowerBody.contains("requests per minute") ||
                    lowerBody.contains("rate limit reached for model")

                val accountExhausted = isExplicitSpendingOrCreditExhaustion || (!isModelRateLimit && (
                    lowerBody.contains("credits") ||
                    lowerBody.contains("exhausted")
                ))
                val until = now + 15 * 60_000L
                modelCooldowns[mKey] = until
                if (accountExhausted) {
                    providerCooldowns[pid] = until
                }
                quotaUsage[pid] = current.copy(
                    requestsToday = current.requestsToday + 1,
                    lastStatus = "Quota Exhausted ($model)",
                    cooldownUntilMs = if (accountExhausted) until else current.cooldownUntilMs
                )
            }
            KeyCheckStatus.INVALID_KEY,
            KeyCheckStatus.PERMISSION_DENIED -> {
                val until = now + 15 * 60_000L
                providerCooldowns[pid] = until
                quotaUsage[pid] = current.copy(
                    requestsToday = current.requestsToday + 1,
                    lastStatus = "${status.name} (HTTP $statusCode)",
                    cooldownUntilMs = until
                )
            }
            KeyCheckStatus.GENERATION_UNAVAILABLE -> {
                val until = now + 5 * 60_000L
                modelCooldowns[mKey] = until
                quotaUsage[pid] = current.copy(
                    requestsToday = current.requestsToday + 1,
                    lastStatus = "Model Unavailable ($model)",
                    cooldownUntilMs = current.cooldownUntilMs
                )
            }
            else -> {
                quotaUsage[pid] = current.copy(
                    requestsToday = current.requestsToday + 1,
                    lastStatus = if (statusCode > 0) "HTTP $statusCode ($model)" else status.name
                )
            }
        }
    }

    private fun parseRetryAfterMs(resp: HttpResponse): Long {
        val raw = resp.headers["Retry-After"]?.trim() ?: return 0L
        val seconds = raw.toLongOrNull() ?: return 0L
        return (seconds * 1000L).coerceIn(5_000L, 15 * 60_000L)
    }

    fun recordUsage(providerId: String, status: String, isRateLimited: Boolean = false) {
        val current = quotaUsage[providerId] ?: QuotaUsageSnapshot(providerId, 0, "Ready")
        quotaUsage[providerId] = current.copy(
            requestsToday = current.requestsToday + 1,
            lastStatus = status,
            cooldownUntilMs = if (isRateLimited) System.currentTimeMillis() + 60_000L else current.cooldownUntilMs
        )
    }

    fun allQuotaSnapshots(): List<QuotaUsageSnapshot> = quotaUsage.values.toList()

    fun isVisionCapableModel(providerId: String, modelId: String): Boolean {
        val pid = providerId.trim().lowercase()
        val lower = modelId.trim().lowercase()
        return when (pid) {
            "firebase_ai" -> true
            "gemini" -> lower.contains("gemini") || lower.contains("gemma-3")
            "anthropic" -> lower.contains("claude")
            "openai" -> lower.contains("gpt-4o") ||
                lower.contains("gpt-4.1") ||
                lower.contains("gpt-4.5") ||
                lower.contains("gpt-5") ||
                lower.startsWith("o1") ||
                lower.startsWith("o3") ||
                lower.startsWith("o4") ||
                lower.contains("vision")
            "xai" -> lower.contains("vision") ||
                lower.contains("grok-2-v") ||
                lower.contains("grok-3") ||
                lower.contains("grok-4")
            "groq" -> lower.contains("vision") ||
                lower.contains("llama-4") ||
                lower.contains("scout") ||
                lower.contains("maverick")
            "mistral" -> lower.contains("pixtral") ||
                lower.contains("mistral-small-25") ||
                lower.contains("mistral-medium") ||
                lower.contains("vision")
            "openrouter" -> lower.contains("vision") ||
                lower.contains("-vl") ||
                lower.contains("vl-") ||
                lower.contains("gemini") ||
                lower.contains("claude") ||
                lower.contains("gpt-4o") ||
                lower.contains("gpt-4.1") ||
                lower.contains("gpt-5") ||
                lower.contains("pixtral") ||
                lower.contains("llama-4") ||
                lower.contains("grok-3") ||
                lower.contains("grok-4") ||
                lower.contains("grok-2-vision")
            "nvidia" -> lower.contains("vision") ||
                lower.contains("-vl") ||
                lower.contains("neva") ||
                lower.contains("vila") ||
                lower.contains("llama-3.2") ||
                lower.contains("llama-4")
            else -> false
        }
    }

    internal fun encodeBitmapToBase64Jpeg(bitmap: Bitmap, maxEdge: Int = 1024, quality: Int = 82): String {
        val w = bitmap.width.coerceAtLeast(1)
        val h = bitmap.height.coerceAtLeast(1)
        val longest = maxOf(w, h)
        val scaled = if (longest > maxEdge) {
            val scale = maxEdge.toFloat() / longest.toFloat()
            val nw = (w * scale).toInt().coerceAtLeast(1)
            val nh = (h * scale).toInt().coerceAtLeast(1)
            Bitmap.createScaledBitmap(bitmap, nw, nh, true)
        } else {
            bitmap
        }
        val out = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, quality, out)
        if (scaled !== bitmap) {
            runCatching { scaled.recycle() }
        }
        return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }

    suspend fun fetchModels(providerId: String, apiKey: String): FetchModelsResult = withContext(Dispatchers.IO) {
        val clean = apiKey.trim()
        if (clean.isEmpty()) {
            return@withContext FetchModelsResult.Failure(
                providerId = providerId,
                errorMessage = "No API key saved for $providerId.",
                keyStatus = KeyCheckStatus.EMPTY
            )
        }

        try {
            val resp = when (providerId) {
                "gemini" -> client.get(endpoints.geminiModelsUrl()) {
                    header("x-goog-api-key", clean)
                }
                "groq" -> client.get(endpoints.groqModelsUrl()) {
                    header("Authorization", "Bearer $clean")
                }
                "openrouter" -> client.get(endpoints.openRouterModelsUrl()) {
                    header("Authorization", "Bearer $clean")
                }
                "nvidia" -> client.get(endpoints.nvidiaModelsUrl()) {
                    header("Authorization", "Bearer $clean")
                }
                "mistral" -> client.get(endpoints.mistralModelsUrl()) {
                    header("Authorization", "Bearer $clean")
                }
                "openai" -> client.get(endpoints.openAiModelsUrl()) {
                    header("Authorization", "Bearer $clean")
                }
                "anthropic" -> client.get(endpoints.anthropicModelsUrl()) {
                    header("x-api-key", clean)
                    header("anthropic-version", ANTHROPIC_API_VERSION)
                }
                "xai" -> client.get(endpoints.xaiModelsUrl()) {
                    header("Authorization", "Bearer $clean")
                }
                else -> return@withContext FetchModelsResult.Failure(
                    providerId = providerId,
                    errorMessage = "Provider '$providerId' does not support dynamic model fetching.",
                    keyStatus = KeyCheckStatus.NOT_VERIFIED
                )
            }

            if (!resp.status.isSuccess()) {
                val status = classifyResponse(resp, isGenerationProbe = false)
                return@withContext FetchModelsResult.Failure(
                    providerId = providerId,
                    errorMessage = formatFetchError(providerId, resp.status.value, status),
                    keyStatus = status
                )
            }

            val body = runCatching { resp.bodyAsText() }.getOrDefault("")
            val parsed = parseAndFilterModels(providerId, body)
                ?: return@withContext FetchModelsResult.Failure(
                    providerId = providerId,
                    errorMessage = "Invalid model list response from $providerId.",
                    keyStatus = KeyCheckStatus.SERVER_ERROR
                )

            FetchModelsResult.Success(providerId = providerId, models = parsed)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            FetchModelsResult.Failure(
                providerId = providerId,
                errorMessage = "Network error while fetching models for $providerId.",
                keyStatus = KeyCheckStatus.NETWORK_ERROR
            )
        }
    }

    internal fun parseAndFilterModels(providerId: String, rawJson: String): List<DynamicModelInfo>? {
        val root = runCatching { JSONObject(rawJson) }.getOrNull() ?: return null
        val results = mutableListOf<DynamicModelInfo>()
        val seenIds = HashSet<String>()

        when (providerId) {
            "gemini" -> {
                val arr = root.optJSONArray("models") ?: return emptyList()
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val rawName = obj.optString("name").trim()
                    if (rawName.isEmpty()) continue

                    val methodsArr = obj.optJSONArray("supportedGenerationMethods") ?: continue
                    var supportsGenerateContent = false
                    for (m in 0 until methodsArr.length()) {
                        if (methodsArr.optString(m) == "generateContent") {
                            supportsGenerateContent = true
                            break
                        }
                    }
                    if (!supportsGenerateContent) continue

                    val exactId = rawName.removePrefix("models/")
                    if (exactId.isEmpty() || !isCompatibleChatModelId(providerId, exactId)) continue
                    if (seenIds.add(exactId)) {
                        val displayName = obj.optString("displayName").trim().ifBlank { exactId }
                        results.add(
                            DynamicModelInfo(
                                id = exactId,
                                displayName = displayName,
                                providerId = providerId,
                                ownedBy = "Google"
                            )
                        )
                    }
                }
            }
            "groq", "openrouter", "nvidia", "mistral", "openai", "anthropic", "xai" -> {
                val arr = root.optJSONArray("data") ?: return emptyList()
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val exactId = obj.optString("id").trim()
                    if (exactId.isEmpty()) continue

                    if (providerId == "groq" && obj.has("active") && !obj.optBoolean("active", true)) {
                        continue
                    }

                    var supportsTools: Boolean? = null
                    if (providerId == "mistral") {
                        val caps = obj.optJSONObject("capabilities")
                        if (caps != null) {
                            if (caps.has("completion_chat") && !caps.optBoolean("completion_chat", true)) {
                                continue
                            }
                            if (caps.has("function_calling")) {
                                supportsTools = caps.optBoolean("function_calling")
                            }
                        }
                        val type = obj.optString("type").lowercase()
                        if (type == "embedding" || type == "ocr" || type == "moderation") continue
                    }

                    if (providerId == "openrouter") {
                        val arch = obj.optJSONObject("architecture")
                        if (arch != null) {
                            val outMods = arch.optJSONArray("output_modalities")
                            if (outMods != null && outMods.length() > 0) {
                                var hasTextOut = false
                                for (k in 0 until outMods.length()) {
                                    if (outMods.optString(k).equals("text", ignoreCase = true)) {
                                        hasTextOut = true
                                        break
                                    }
                                }
                                if (!hasTextOut) continue
                            } else {
                                val modality = arch.optString("modality").lowercase()
                                if (modality.contains("->")) {
                                    val outputSide = modality.substringAfter("->")
                                    if (!outputSide.contains("text")) continue
                                }
                            }
                        }
                        val params = obj.optJSONArray("supported_parameters")
                        if (params != null) {
                            var hasTools = false
                            for (k in 0 until params.length()) {
                                if (params.optString(k) == "tools") {
                                    hasTools = true
                                    break
                                }
                            }
                            supportsTools = hasTools
                        }
                    }

                    if (providerId == "xai" || providerId == "openai") {
                        val outMods = obj.optJSONArray("output_modalities")
                        if (outMods != null && outMods.length() > 0) {
                            var hasTextOut = false
                            for (k in 0 until outMods.length()) {
                                if (outMods.optString(k).equals("text", ignoreCase = true)) {
                                    hasTextOut = true
                                    break
                                }
                            }
                            if (!hasTextOut) continue
                        }
                    }

                    if (providerId == "nvidia") {
                        val modelType = obj.optString("type").lowercase()
                        val mod = obj.optString("model_type").lowercase()
                        if (modelType.contains("embed") || modelType.contains("rerank") ||
                            modelType.contains("audio") || modelType.contains("image") ||
                            mod.contains("embed") || mod.contains("rerank") ||
                            mod.contains("audio") || mod.contains("image")
                        ) {
                            continue
                        }
                    }

                    if (!isCompatibleChatModelId(providerId, exactId)) continue

                    if (seenIds.add(exactId)) {
                        val displayName = obj.optString("name").trim()
                            .ifBlank { obj.optString("display_name").trim() }
                            .ifBlank { exactId }
                        val ownedBy = obj.optString("owned_by").trim()
                            .ifBlank { if (providerId == "anthropic") "Anthropic" else "" }
                        results.add(
                            DynamicModelInfo(
                                id = exactId,
                                displayName = displayName,
                                providerId = providerId,
                                ownedBy = ownedBy,
                                supportsTools = supportsTools
                            )
                        )
                    }
                }
            }
            else -> return emptyList()
        }
        return results
    }

    private fun isCompatibleChatModelId(providerId: String, modelId: String): Boolean {
        val lower = modelId.lowercase()
        if (NON_CHAT_ID_MARKERS.any { lower.contains(it) }) return false
        if (providerId == "groq") {
            if (lower.contains("gpt-oss") ||
                lower.startsWith("whisper-") ||
                lower.startsWith("distil-whisper")
            ) {
                return false
            }
        }
        if (providerId == "gemini") {
            if (lower == "aqa" || lower.endsWith("/aqa")) return false
            if (lower.contains("robotics") || lower.contains("computer-use")) return false
            if (lower.contains("bison") || lower.contains("gecko")) return false
        }
        if (providerId == "nvidia") {
            if (lower.startsWith("baai/bge") || lower.startsWith("intfloat/e5")) return false
        }
        if (providerId == "openai") {
            if (lower.contains("realtime") ||
                lower.contains("-audio") ||
                lower.startsWith("gpt-image") ||
                lower.startsWith("chatgpt-image") ||
                lower.startsWith("sora-") ||
                lower.contains("computer-use") ||
                lower.contains("deep-research") ||
                lower == "o1-pro" ||
                lower.startsWith("o1-pro-") ||
                lower == "o3-pro" ||
                lower.startsWith("o3-pro-") ||
                lower == "gpt-5-pro" ||
                lower.startsWith("gpt-5-pro-") ||
                lower == "codex-mini-latest" ||
                lower.startsWith("codex-") ||
                lower.contains("-codex") ||
                lower.startsWith("babbage-") ||
                lower.startsWith("davinci-") ||
                lower.startsWith("text-davinci") ||
                lower.startsWith("text-curie") ||
                lower.startsWith("text-babbage") ||
                lower.startsWith("text-ada") ||
                lower.startsWith("omni-moderation") ||
                lower.startsWith("ft:babbage") ||
                lower.startsWith("ft:davinci") ||
                lower.startsWith("ft:curie") ||
                lower.startsWith("ft:ada")
            ) {
                return false
            }
        }
        if (providerId == "xai") {
            if (lower.contains("-image") || lower.contains("imagine") || lower.contains("-video")) {
                return false
            }
        }
        return true
    }

    private fun formatFetchError(providerId: String, statusCode: Int, status: KeyCheckStatus): String {
        return when (status) {
            KeyCheckStatus.INVALID_KEY -> "Invalid API key for $providerId (HTTP $statusCode)."
            KeyCheckStatus.PERMISSION_DENIED -> "API key lacks permission to list $providerId models (HTTP $statusCode)."
            KeyCheckStatus.QUOTA_EXCEEDED -> "Quota or billing limit reached on $providerId (HTTP $statusCode)."
            KeyCheckStatus.RATE_LIMITED -> "Rate limited while fetching $providerId models (HTTP 429)."
            KeyCheckStatus.SERVER_ERROR -> "$providerId server error (HTTP $statusCode)."
            else -> "Failed to fetch $providerId models (HTTP $statusCode)."
        }
    }

    suspend fun verifyKey(providerId: String, apiKey: String): KeyCheckStatus = withContext(Dispatchers.IO) {
        val clean = apiKey.trim()
        if (clean.isEmpty()) return@withContext KeyCheckStatus.EMPTY

        try {
            when (providerId) {
                "gemini" -> verifyGemini(clean)
                "groq" -> verifyOpenAiCompatible(
                    providerId = "groq",
                    apiKey = clean,
                    modelsUrl = endpoints.groqModelsUrl(),
                    chatUrl = endpoints.groqChatUrl(),
                    fallbackProbeModel = "llama-3.3-70b-versatile"
                )
                "openrouter" -> verifyOpenRouter(clean)
                "nvidia" -> verifyOpenAiCompatible(
                    providerId = "nvidia",
                    apiKey = clean,
                    modelsUrl = endpoints.nvidiaModelsUrl(),
                    chatUrl = endpoints.nvidiaChatUrl(),
                    fallbackProbeModel = "meta/llama-3.3-70b-instruct"
                )
                "mistral" -> verifyOpenAiCompatible(
                    providerId = "mistral",
                    apiKey = clean,
                    modelsUrl = endpoints.mistralModelsUrl(),
                    chatUrl = endpoints.mistralChatUrl(),
                    fallbackProbeModel = "mistral-small-latest"
                )
                "openai" -> verifyOpenAiCompatible(
                    providerId = "openai",
                    apiKey = clean,
                    modelsUrl = endpoints.openAiModelsUrl(),
                    chatUrl = endpoints.openAiChatUrl(),
                    fallbackProbeModel = "gpt-4o-mini"
                )
                "anthropic" -> verifyAnthropic(clean)
                "xai" -> verifyOpenAiCompatible(
                    providerId = "xai",
                    apiKey = clean,
                    modelsUrl = endpoints.xaiModelsUrl(),
                    chatUrl = endpoints.xaiChatUrl(),
                    fallbackProbeModel = "grok-3-mini"
                )
                "elevenlabs" -> verifyElevenLabs(clean)
                "tavily" -> verifyTavily(clean)
                else -> KeyCheckStatus.NOT_VERIFIED
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            KeyCheckStatus.NETWORK_ERROR
        }
    }

    internal fun isOpenAiReasoningModel(modelId: String): Boolean {
        val lower = modelId.trim().lowercase()
        return lower == "o1" || lower.startsWith("o1-") ||
            lower == "o3" || lower.startsWith("o3-") ||
            lower == "o4" || lower.startsWith("o4-") ||
            lower == "gpt-5" || lower.startsWith("gpt-5-")
    }

    private fun supportsCustomTemperature(providerId: String, modelId: String): Boolean {
        if (providerId != "openai") return true
        val lower = modelId.trim().lowercase()
        return !isOpenAiReasoningModel(lower) && !lower.contains("-search-preview")
    }

    private fun usesMaxCompletionTokens(providerId: String, modelId: String): Boolean {
        return providerId == "openai" && isOpenAiReasoningModel(modelId)
    }

    private fun applyOpenAiTokenParameter(
        payload: JSONObject,
        providerId: String,
        modelId: String,
        maxTokens: Int
    ) {
        if (usesMaxCompletionTokens(providerId, modelId)) {
            payload.put("max_completion_tokens", maxTokens)
        } else {
            payload.put("max_tokens", maxTokens)
        }
    }

    private fun selectVerificationProbeModel(
        providerId: String,
        fetchedModels: List<DynamicModelInfo>,
        fallbackProbeModel: String
    ): String {
        if (fetchedModels.isEmpty()) return fallbackProbeModel
        val candidates = if (providerId == "openai") {
            fetchedModels.filterNot { isOpenAiReasoningModel(it.id) }.ifEmpty { fetchedModels }
        } else {
            fetchedModels
        }
        val preferred = candidates.firstOrNull { m ->
            val id = m.id.lowercase()
            id.contains("flash") || id.contains("mini") || id.contains("nano") ||
                id.contains("small") || id.contains("haiku") ||
                id.contains("8b") || id.contains(":free") || id.contains("instant")
        }
        return (preferred ?: candidates.first()).id
    }

    private suspend fun verifyGemini(apiKey: String): KeyCheckStatus {
        // Step 1: Verify key against official models list using secure header authentication
        val modelsResp = client.get(endpoints.geminiModelsUrl()) {
            header("x-goog-api-key", apiKey)
        }
        val authStatus = classifyResponse(modelsResp, isGenerationProbe = false)
        if (authStatus != KeyCheckStatus.WORKING) {
            return authStatus
        }

        val modelsBody = runCatching { modelsResp.bodyAsText() }.getOrDefault("")
        val parsedModels = parseAndFilterModels("gemini", modelsBody).orEmpty()
        val probeModel = selectVerificationProbeModel("gemini", parsedModels, "gemini-2.5-flash")

        // Step 2: Verify actual generation capability with a minimal probe token
        val probeBody = JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("parts", JSONArray().put(JSONObject().put("text", "ping")))))
            .put("generationConfig", JSONObject().put("maxOutputTokens", 1))
        val probeResp = client.post(endpoints.geminiGenerateContentUrl(probeModel)) {
            header("x-goog-api-key", apiKey)
            contentType(ContentType.Application.Json)
            setBody(probeBody.toString())
        }
        return classifyResponse(probeResp, isGenerationProbe = true)
    }

    private suspend fun verifyAnthropic(apiKey: String): KeyCheckStatus {
        // Step 1: Authenticated models list using x-api-key + anthropic-version headers
        val modelsResp = client.get(endpoints.anthropicModelsUrl()) {
            header("x-api-key", apiKey)
            header("anthropic-version", ANTHROPIC_API_VERSION)
        }
        val authStatus = classifyResponse(modelsResp, isGenerationProbe = false)
        if (authStatus != KeyCheckStatus.WORKING) {
            return authStatus
        }

        val modelsBody = runCatching { modelsResp.bodyAsText() }.getOrDefault("")
        val parsedModels = parseAndFilterModels("anthropic", modelsBody).orEmpty()
        val probeModel = selectVerificationProbeModel("anthropic", parsedModels, "claude-3-5-haiku-latest")

        // Step 2: Minimal native Messages API probe
        val probeBody = JSONObject()
            .put("model", probeModel)
            .put("max_tokens", 1)
            .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", "ping")))
        val probeResp = client.post(endpoints.anthropicMessagesUrl()) {
            header("x-api-key", apiKey)
            header("anthropic-version", ANTHROPIC_API_VERSION)
            contentType(ContentType.Application.Json)
            setBody(probeBody.toString())
        }
        return classifyResponse(probeResp, isGenerationProbe = true)
    }

    private suspend fun verifyOpenRouter(apiKey: String): KeyCheckStatus {
        // Step 1: OpenRouter requires GET /api/v1/auth/key. The public /models endpoint
        // returns 200 without authentication and must NEVER be used to verify API keys.
        val authResp = client.get(endpoints.openRouterAuthUrl()) {
            header("Authorization", "Bearer $apiKey")
        }
        val authStatus = classifyResponse(authResp, isGenerationProbe = false)
        if (authStatus != KeyCheckStatus.WORKING) {
            return authStatus
        }

        // Check OpenRouter credit / limit constraints in auth payload if present
        val authBodyText = runCatching { authResp.bodyAsText() }.getOrDefault("")
        val dataObj = runCatching { JSONObject(authBodyText).optJSONObject("data") }.getOrNull()
        if (dataObj != null) {
            val limit = dataObj.optDouble("limit", -1.0)
            val usage = dataObj.optDouble("usage", 0.0)
            if (limit in 0.0..usage && limit > 0.0) {
                return KeyCheckStatus.QUOTA_EXCEEDED
            }
        }

        val fetchedResult = runCatching {
            val modelsResp = client.get(endpoints.openRouterModelsUrl()) {
                header("Authorization", "Bearer $apiKey")
            }
            if (modelsResp.status.isSuccess()) {
                parseAndFilterModels("openrouter", modelsResp.bodyAsText()).orEmpty()
            } else {
                emptyList()
            }
        }.getOrDefault(emptyList())

        val probeModel = selectVerificationProbeModel("openrouter", fetchedResult, "google/gemini-2.5-flash")

        // Step 2: Minimal generation probe
        val probeBody = JSONObject()
            .put("model", probeModel)
            .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", "ping")))
            .put("max_tokens", 1)
        val probeResp = client.post(endpoints.openRouterChatUrl()) {
            header("Authorization", "Bearer $apiKey")
            contentType(ContentType.Application.Json)
            setBody(probeBody.toString())
        }
        return classifyResponse(probeResp, isGenerationProbe = true)
    }

    private suspend fun verifyOpenAiCompatible(
        providerId: String,
        apiKey: String,
        modelsUrl: String,
        chatUrl: String,
        fallbackProbeModel: String
    ): KeyCheckStatus {
        // Step 1: Authenticated models list
        val modelsResp = client.get(modelsUrl) {
            header("Authorization", "Bearer $apiKey")
        }
        val authStatus = classifyResponse(modelsResp, isGenerationProbe = false)
        if (authStatus != KeyCheckStatus.WORKING) {
            return authStatus
        }

        val modelsBody = runCatching { modelsResp.bodyAsText() }.getOrDefault("")
        val parsedModels = parseAndFilterModels(providerId, modelsBody).orEmpty()
        val probeModel = selectVerificationProbeModel(providerId, parsedModels, fallbackProbeModel)

        // Step 2: Generation probe
        val probeBody = JSONObject()
            .put("model", probeModel)
            .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", "ping")))
        applyOpenAiTokenParameter(probeBody, providerId, probeModel, 1)
        val probeResp = client.post(chatUrl) {
            header("Authorization", "Bearer $apiKey")
            contentType(ContentType.Application.Json)
            setBody(probeBody.toString())
        }
        return classifyResponse(probeResp, isGenerationProbe = true)
    }

    private suspend fun verifyTavily(apiKey: String): KeyCheckStatus {
        // Tavily is a search utility, not an LLM provider. Validate search ping separately.
        val resp = client.post(endpoints.tavilySearchUrl()) {
            contentType(ContentType.Application.Json)
            setBody(JSONObject().put("api_key", apiKey).put("query", "ping").put("max_results", 1).toString())
        }
        return classifyResponse(resp, isGenerationProbe = false)
    }

    private suspend fun verifyElevenLabs(apiKey: String): KeyCheckStatus {
        // ElevenLabs supports both full account keys and scoped free/developer API keys (sk_...).
        val userResp = client.get(endpoints.elevenLabsUserUrl()) {
            header("xi-api-key", apiKey)
        }
        if (userResp.status.isSuccess()) {
            val body = runCatching { userResp.bodyAsText() }.getOrDefault("")
            val sub = runCatching { JSONObject(body).optJSONObject("subscription") }.getOrNull()
            if (sub != null) {
                val limit = sub.optLong("character_limit", -1L)
                val used = sub.optLong("character_count", 0L)
                if (limit > 0L && used >= limit) {
                    return KeyCheckStatus.QUOTA_EXCEEDED
                }
            }
            return KeyCheckStatus.WORKING
        }

        val userCode = userResp.status.value
        val userBody = runCatching { userResp.bodyAsText() }.getOrDefault("")
        val userLower = userBody.lowercase()

        if (userCode == 429) return KeyCheckStatus.RATE_LIMITED
        if (userCode == 402 || userLower.contains("quota_exceeded") || userLower.contains("character_limit")) {
            return KeyCheckStatus.QUOTA_EXCEEDED
        }

        // Scoped developer keys without user_read return 401/403 with "missing_permissions" — still valid!
        val userMissingPerms = userCode in setOf(401, 403) &&
            (userLower.contains("missing_permissions") || userLower.contains("missing the permission"))
        if (!userMissingPerms) {
            return classifyStatusCodeAndBody(userCode, userBody, isGenerationProbe = false)
        }

        val voicesResp = client.get(endpoints.elevenLabsVoicesUrl()) {
            header("xi-api-key", apiKey)
        }
        if (voicesResp.status.isSuccess()) {
            return KeyCheckStatus.WORKING
        }
        val voicesCode = voicesResp.status.value
        val voicesBody = runCatching { voicesResp.bodyAsText() }.getOrDefault("")
        val voicesLower = voicesBody.lowercase()
        if (voicesCode == 429) return KeyCheckStatus.RATE_LIMITED
        if (voicesCode == 402 || voicesLower.contains("quota_exceeded") || voicesLower.contains("character_limit")) {
            return KeyCheckStatus.QUOTA_EXCEEDED
        }
        if (voicesCode in setOf(401, 403) &&
            (voicesLower.contains("missing_permissions") || voicesLower.contains("missing the permission")) &&
            !voicesLower.contains("invalid_api_key")
        ) {
            // Key was authenticated by ElevenLabs and is scoped strictly (e.g. text_to_speech only)
            return KeyCheckStatus.WORKING
        }
        return classifyStatusCodeAndBody(voicesCode, voicesBody, isGenerationProbe = false)
    }

    suspend fun synthesizeElevenLabsSpeech(
        apiKey: String,
        voiceId: String,
        text: String
    ): ByteArray? = withContext(Dispatchers.IO) {
        val cleanKey = apiKey.trim()
        val cleanText = text.trim().take(2500)
        if (cleanKey.isEmpty() || cleanText.isEmpty()) return@withContext null
        val targetVoice = voiceId.trim().ifBlank { "JBFqnCBsd6RMkjVDRZzb" }
        try {
            val resp = client.post(endpoints.elevenLabsTtsUrl(targetVoice)) {
                header("xi-api-key", cleanKey)
                header("Accept", "audio/mpeg")
                contentType(ContentType.Application.Json)
                setBody(
                    JSONObject()
                        .put("text", cleanText)
                        .put("model_id", "eleven_multilingual_v2")
                        .toString()
                )
            }
            if (resp.status.isSuccess()) {
                val bytes = resp.readBytes()
                if (bytes.isNotEmpty()) bytes else null
            } else {
                null
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun classifyResponse(resp: HttpResponse, isGenerationProbe: Boolean): KeyCheckStatus {
        if (resp.status.isSuccess()) return KeyCheckStatus.WORKING
        val statusCode = resp.status.value
        val bodyText = runCatching { resp.bodyAsText() }.getOrDefault("")
        return classifyStatusCodeAndBody(statusCode, bodyText, isGenerationProbe)
    }

    private fun classifyStatusCodeAndBody(
        statusCode: Int,
        rawBodyText: String,
        isGenerationProbe: Boolean
    ): KeyCheckStatus {
        val bodyText = rawBodyText.lowercase()
        return when {
            statusCode == 401 -> KeyCheckStatus.INVALID_KEY
            statusCode == 402 -> KeyCheckStatus.QUOTA_EXCEEDED
            statusCode == 429 -> {
                val isExplicitSpendingOrCreditExhaustion = bodyText.contains("spending limit") ||
                    bodyText.contains("monthly limit") ||
                    bodyText.contains("credit balance") ||
                    bodyText.contains("insufficient_quota") ||
                    bodyText.contains("exceeded your current quota")

                val isModelRateLimit = bodyText.contains("tpm") ||
                    bodyText.contains("rpm") ||
                    bodyText.contains("tokens per minute") ||
                    bodyText.contains("requests per minute") ||
                    bodyText.contains("rate limit reached for model") ||
                    bodyText.contains("rate_limit_exceeded")

                if (isExplicitSpendingOrCreditExhaustion || (!isModelRateLimit && (
                    bodyText.contains("credits") ||
                    bodyText.contains("exhausted")
                ))) {
                    KeyCheckStatus.QUOTA_EXCEEDED
                } else {
                    KeyCheckStatus.RATE_LIMITED
                }
            }
            statusCode == 403 -> {
                when {
                    bodyText.contains("quota") ||
                        bodyText.contains("credit") ||
                        bodyText.contains("billing") ||
                        bodyText.contains("balance") ||
                        bodyText.contains("exhausted") ||
                        bodyText.contains("insufficient") ||
                        bodyText.contains("payment") -> KeyCheckStatus.QUOTA_EXCEEDED
                    bodyText.contains("invalid") || bodyText.contains("api key") || bodyText.contains("unauthorized") ->
                        KeyCheckStatus.INVALID_KEY
                    else -> KeyCheckStatus.PERMISSION_DENIED
                }
            }
            statusCode == 400 -> {
                when {
                    bodyText.contains("api_key_invalid") ||
                        bodyText.contains("api key not valid") ||
                        bodyText.contains("invalid api key") ||
                        bodyText.contains("invalid x-api-key") ||
                        bodyText.contains("invalid_api_key") -> KeyCheckStatus.INVALID_KEY
                    bodyText.contains("quota") ||
                        bodyText.contains("billing") ||
                        bodyText.contains("credit balance") ||
                        bodyText.contains("too low") -> KeyCheckStatus.QUOTA_EXCEEDED
                    isToolChoiceMismatchError(statusCode, rawBodyText) ||
                        isToolUnsupportedError(statusCode, rawBodyText) ||
                        bodyText.contains("invalid_request_error") ||
                        bodyText.contains("unsupported parameter") -> KeyCheckStatus.GENERATION_UNAVAILABLE
                    isGenerationProbe -> KeyCheckStatus.GENERATION_UNAVAILABLE
                    else -> KeyCheckStatus.INVALID_KEY
                }
            }
            statusCode == 529 || statusCode in 500..599 -> KeyCheckStatus.SERVER_ERROR
            isGenerationProbe -> KeyCheckStatus.GENERATION_UNAVAILABLE
            else -> KeyCheckStatus.INVALID_KEY
        }
    }

    internal fun isToolChoiceMismatchError(statusCode: Int, rawBody: String): Boolean {
        if (statusCode != 400) return false
        val lower = rawBody.lowercase()
        return (lower.contains("tool choice") && lower.contains("none")) ||
            lower.contains("called a tool") ||
            lower.contains("tool_use_failed") ||
            (lower.contains("tool_choice") && lower.contains("none"))
    }

    internal fun isToolUnsupportedError(statusCode: Int, rawBody: String): Boolean {
        if (statusCode != 400) return false
        val lower = rawBody.lowercase()
        return lower.contains("does not support tools") ||
            lower.contains("tools are not supported") ||
            lower.contains("function calling is not") ||
            lower.contains("tool_choice") ||
            lower.contains("tool_use_failed") ||
            lower.contains("unrecognized request argument supplied: tools")
    }

    internal fun sanitizeSecret(text: String, apiKey: String = ""): String {
        var sanitized = text
        val trimmedKey = apiKey.trim()
        if (trimmedKey.length >= 4) {
            sanitized = sanitized.replace(trimmedKey, "[REDACTED]")
        }
        sanitized = sanitized
            .replace(Regex("(Bearer\\s+)[A-Za-z0-9._\\-]{8,}", RegexOption.IGNORE_CASE), "$1[REDACTED]")
            .replace(Regex("(x-api-key[:\\s]+)[A-Za-z0-9._\\-]{8,}", RegexOption.IGNORE_CASE), "$1[REDACTED]")
            .replace(Regex("(x-goog-api-key[:\\s]+)[A-Za-z0-9._\\-]{8,}", RegexOption.IGNORE_CASE), "$1[REDACTED]")
            .replace(Regex("(sk-[A-Za-z0-9._\\-]{8,})"), "[REDACTED]")
            .replace(Regex("(xai-[A-Za-z0-9._\\-]{8,})"), "[REDACTED]")
        return sanitized
    }

    private fun buildChatHttpErrorMessage(
        providerId: String,
        statusCode: Int,
        rawBodyText: String,
        apiKey: String
    ): Pair<KeyCheckStatus, String> {
        val status = classifyStatusCodeAndBody(statusCode, rawBodyText, isGenerationProbe = true)
        val detail = extractProviderErrorDetail(rawBodyText)
        val sanitizedDetail = sanitizeSecret(detail, apiKey).take(160)
        val suffix = if (sanitizedDetail.isNotBlank()) ": $sanitizedDetail" else "."
        val message = when (status) {
            KeyCheckStatus.INVALID_KEY -> "Invalid API key for $providerId (HTTP $statusCode)$suffix"
            KeyCheckStatus.PERMISSION_DENIED -> "Permission denied for $providerId (HTTP $statusCode)$suffix"
            KeyCheckStatus.QUOTA_EXCEEDED -> "Quota or billing limit reached on $providerId (HTTP $statusCode)$suffix"
            KeyCheckStatus.RATE_LIMITED -> "$providerId rate limit reached (HTTP 429)$suffix"
            KeyCheckStatus.SERVER_ERROR -> "$providerId server error (HTTP $statusCode)$suffix"
            else -> "$providerId error HTTP $statusCode$suffix"
        }
        return status to message
    }

    private fun extractProviderErrorDetail(rawBody: String): String {
        val trimmed = rawBody.trim()
        if (trimmed.isEmpty()) return ""
        val parsed = runCatching {
            val json = JSONObject(trimmed)
            json.optJSONObject("error")?.optString("message")?.takeIf { it.isNotBlank() }
                ?: json.optString("message").takeIf { it.isNotBlank() }
                ?: json.optString("detail").takeIf { it.isNotBlank() }
        }.getOrNull()
        return (parsed ?: trimmed).replace('\n', ' ').trim()
    }

    internal fun validateModelForProvider(providerId: String, model: String): String {
        val clean = model.trim()
        if (clean.isEmpty()) {
            throw IllegalArgumentException("No model selected for $providerId. Open Settings and select an available model.")
        }
        val lower = clean.lowercase()
        val firebaseOnly = FIREBASE_AI_MODELS.any { it.equals(clean, ignoreCase = true) }

        if (providerId == "gemini") {
            if (firebaseOnly) {
                throw IllegalArgumentException(
                    "Model '$clean' is a built-in Firebase AI model and cannot be routed to Google AI Studio REST."
                )
            }
            val normalized = clean.removePrefix("models/")
            val normLower = normalized.lowercase()
            if (normalized.contains("/") ||
                !(normLower.startsWith("gemini-") || normLower.startsWith("gemma-") || normLower.startsWith("learnlm-"))
            ) {
                throw IllegalArgumentException(
                    "Model '$clean' is not a valid Google AI Studio Gemini model. Select a Gemini model in Settings."
                )
            }
            return normalized
        }

        if (firebaseOnly) {
            throw IllegalArgumentException(
                "Model '$clean' belongs to Firebase AI Logic and cannot be routed to $providerId."
            )
        }
        if (lower.startsWith("models/") || lower.startsWith("gemini-")) {
            throw IllegalArgumentException(
                "Gemini model '$clean' cannot be routed to $providerId. Select a $providerId model in Settings."
            )
        }
        if (providerId == "openai") {
            if (clean.contains("/") ||
                lower.startsWith("claude-") ||
                lower.startsWith("grok-") ||
                lower.startsWith("mistral-") ||
                lower.startsWith("llama-")
            ) {
                throw IllegalArgumentException("Model '$clean' does not belong to OpenAI.")
            }
        }
        if (providerId == "anthropic") {
            if (clean.contains("/") ||
                lower.startsWith("gpt-") ||
                lower.startsWith("o1-") ||
                lower.startsWith("o3-") ||
                lower.startsWith("o4-") ||
                lower.startsWith("chatgpt-") ||
                lower.startsWith("grok-") ||
                lower.startsWith("mistral-") ||
                lower.startsWith("llama-")
            ) {
                throw IllegalArgumentException("Model '$clean' does not belong to Anthropic Claude.")
            }
        }
        if (providerId == "xai") {
            if (clean.contains("/") ||
                lower.startsWith("claude-") ||
                lower.startsWith("gpt-") ||
                lower.startsWith("o1-") ||
                lower.startsWith("o3-") ||
                lower.startsWith("o4-") ||
                lower.startsWith("chatgpt-") ||
                lower.startsWith("mistral-") ||
                lower.startsWith("llama-")
            ) {
                throw IllegalArgumentException("Model '$clean' does not belong to xAI Grok.")
            }
        }
        if (providerId == "mistral" && (
                lower.startsWith("openai/") ||
                    lower.startsWith("anthropic/") ||
                    lower.startsWith("google/") ||
                    lower.startsWith("meta/") ||
                    lower.startsWith("llama-") ||
                    lower.startsWith("gpt-") ||
                    lower.startsWith("claude-") ||
                    lower.startsWith("grok-")
                )
        ) {
            throw IllegalArgumentException("Model '$clean' does not belong to Mistral.")
        }
        if (providerId == "groq" && (
                lower.startsWith("anthropic/") ||
                    lower.startsWith("mistral-") ||
                    lower.startsWith("claude-") ||
                    lower.startsWith("grok-") ||
                    lower.startsWith("gpt-4") ||
                    lower.startsWith("gpt-3.5") ||
                    lower.startsWith("gpt-5")
                )
        ) {
            throw IllegalArgumentException("Model '$clean' does not belong to Groq.")
        }
        if (providerId == "nvidia" && (
                lower.startsWith("anthropic/") ||
                    lower.startsWith("openai/") ||
                    lower.startsWith("claude-") ||
                    lower.startsWith("grok-") ||
                    lower.startsWith("gpt-4") ||
                    lower.startsWith("gpt-3.5") ||
                    lower.startsWith("gpt-5")
                )
        ) {
            throw IllegalArgumentException("Model '$clean' does not belong to NVIDIA NIM.")
        }
        return clean
    }

    private fun openAiChatEndpointFor(providerId: String): String = when (providerId) {
        "groq" -> endpoints.groqChatUrl()
        "openrouter" -> endpoints.openRouterChatUrl()
        "nvidia" -> endpoints.nvidiaChatUrl()
        "mistral" -> endpoints.mistralChatUrl()
        "openai" -> endpoints.openAiChatUrl()
        "xai" -> endpoints.xaiChatUrl()
        else -> throw IllegalArgumentException("Unsupported provider: $providerId")
    }

    internal fun buildOpenAiMessagesPayload(
        providerId: String,
        model: String,
        systemPrompt: String,
        history: List<Pair<String, String>>,
        userMessage: String,
        stream: Boolean,
        maxTokens: Int? = null,
        tools: JSONArray? = null,
        toolChoice: String? = null,
        extraMessages: List<JSONObject> = emptyList(),
        attachedImage: Bitmap? = null
    ): JSONObject {
        val messagesArr = JSONArray().apply {
            if (systemPrompt.isNotBlank()) {
                put(JSONObject().put("role", "system").put("content", systemPrompt))
            }
            history.takeLast(10).forEach { (role, content) ->
                if (content.isNotBlank()) {
                    put(
                        JSONObject()
                            .put("role", if (role == "assistant") "assistant" else "user")
                            .put("content", content)
                    )
                }
            }
            val userContent: Any = if (attachedImage != null) {
                val base64Jpeg = encodeBitmapToBase64Jpeg(attachedImage)
                JSONArray().apply {
                    put(JSONObject().put("type", "text").put("text", userMessage))
                    put(
                        JSONObject()
                            .put("type", "image_url")
                            .put(
                                "image_url",
                                JSONObject().put("url", "data:image/jpeg;base64,$base64Jpeg")
                            )
                    )
                }
            } else {
                userMessage
            }
            put(JSONObject().put("role", "user").put("content", userContent))
            extraMessages.forEach { put(it) }
        }
        return JSONObject().apply {
            put("model", model)
            put("messages", messagesArr)
            if (supportsCustomTemperature(providerId, model)) {
                put("temperature", 0.5)
            }
            if (maxTokens != null) {
                applyOpenAiTokenParameter(this, providerId, model, maxTokens)
            }
            if (tools != null && tools.length() > 0) {
                put("tools", tools)
                put("tool_choice", toolChoice ?: "auto")
            }
            put("stream", stream)
        }
    }

    internal fun openAiToolsFromSpecs(specs: List<ToolSpec>): JSONArray {
        val arr = JSONArray()
        for (spec in specs) {
            val propsObj = JSONObject()
            val requiredArr = JSONArray()
            val optionalSet = spec.optionalParameters.toSet()
            spec.parameters.forEach { (paramName, schema) ->
                propsObj.put(paramName, schemaToOpenAiJson(schema))
                if (paramName !in optionalSet) {
                    requiredArr.put(paramName)
                }
            }
            val paramsObj = JSONObject()
                .put("type", "object")
                .put("properties", propsObj)
                .put("required", requiredArr)
            val fnObj = JSONObject()
                .put("name", spec.name)
                .put("description", spec.description)
                .put("parameters", paramsObj)
            arr.put(
                JSONObject()
                    .put("type", "function")
                    .put("function", fnObj)
            )
        }
        return arr
    }

    private fun schemaToOpenAiJson(schema: Schema): JSONObject {
        val obj = JSONObject()
        val rawType = schema.type.lowercase()
        val mappedType = when (rawType) {
            "integer", "int", "int32", "int64" -> "integer"
            "number", "float", "double" -> "number"
            "boolean", "bool" -> "boolean"
            "array" -> "array"
            "object" -> "object"
            else -> "string"
        }
        obj.put("type", mappedType)
        schema.description?.takeIf { it.isNotBlank() }?.let { obj.put("description", it) }
        val enumVals = schema.enum
        if (!enumVals.isNullOrEmpty()) {
            obj.put("enum", JSONArray(enumVals))
        }
        schema.items?.let { itemSchema ->
            obj.put("items", schemaToOpenAiJson(itemSchema))
        }
        val nestedProps = schema.properties
        if (!nestedProps.isNullOrEmpty()) {
            val childProps = JSONObject()
            nestedProps.forEach { (k, v) -> childProps.put(k, schemaToOpenAiJson(v)) }
            obj.put("properties", childProps)
        }
        return obj
    }

    internal fun parseJsonArgsObject(argsJson: String): Map<String, JsonElement> {
        val trimmed = argsJson.trim()
        if (trimmed.isEmpty()) return emptyMap()
        val obj = runCatching { JSONObject(trimmed) }.getOrNull() ?: return emptyMap()
        val map = linkedMapOf<String, JsonElement>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            map[k] = orgJsonValueToKotlinJson(obj.opt(k))
        }
        return map
    }

    private fun orgJsonValueToKotlinJson(value: Any?): JsonElement = when (value) {
        null, JSONObject.NULL -> JsonNull
        is Boolean -> JsonPrimitive(value)
        is Number -> JsonPrimitive(value)
        is String -> JsonPrimitive(value)
        is JSONObject -> buildJsonObject {
            val keys = value.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                put(k, orgJsonValueToKotlinJson(value.opt(k)))
            }
        }
        is JSONArray -> buildJsonArray {
            for (i in 0 until value.length()) {
                add(orgJsonValueToKotlinJson(value.opt(i)))
            }
        }
        else -> JsonPrimitive(value.toString())
    }

    private fun buildPlainChatGuardPrompt(systemPrompt: String): String {
        val guard = "IMPORTANT: Tools are unavailable in this turn. Answer directly in plain text only and do NOT emit any tool or function calls."
        return if (systemPrompt.contains(guard)) systemPrompt else "$systemPrompt\n\n$guard".trim()
    }

    suspend fun chatOpenAiCompatible(
        providerId: String,
        apiKey: String,
        model: String,
        systemPrompt: String,
        history: List<Pair<String, String>>,
        userMessage: String,
        maxTokens: Int? = null,
        attachedImage: Bitmap? = null
    ): String = withContext(Dispatchers.IO) {
        val cleanKey = apiKey.trim()
        val validatedModel = validateModelForProvider(providerId, model)
        val endpoint = openAiChatEndpointFor(providerId)

        suspend fun postChat(prompt: String): HttpResponse = try {
            val body = buildOpenAiMessagesPayload(
                providerId = providerId,
                model = validatedModel,
                systemPrompt = prompt,
                history = history,
                userMessage = userMessage,
                stream = false,
                maxTokens = maxTokens,
                attachedImage = attachedImage
            )
            client.post(endpoint) {
                header("Authorization", "Bearer $cleanKey")
                contentType(ContentType.Application.Json)
                setBody(body.toString())
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            recordModelResult(providerId, validatedModel, KeyCheckStatus.NETWORK_ERROR)
            throw IllegalStateException("Network error while contacting $providerId.")
        }

        var resp = postChat(systemPrompt)
        var rawBody = runCatching { resp.bodyAsText() }.getOrDefault("")
        if (!resp.status.isSuccess() && isToolChoiceMismatchError(resp.status.value, rawBody)) {
            resp = postChat(buildPlainChatGuardPrompt(systemPrompt))
            rawBody = runCatching { resp.bodyAsText() }.getOrDefault("")
            if (!resp.status.isSuccess() && isToolChoiceMismatchError(resp.status.value, rawBody)) {
                recordUsage(providerId, "Tool choice fallback")
                return@withContext "I can answer that in chat, or switch to a tool-enabled model to run actions directly on your device."
            }
        }
        if (!resp.status.isSuccess()) {
            val (status, message) = buildChatHttpErrorMessage(providerId, resp.status.value, rawBody, cleanKey)
            recordModelResult(
                providerId = providerId,
                model = validatedModel,
                status = status,
                statusCode = resp.status.value,
                rawBody = rawBody,
                retryAfterMs = parseRetryAfterMs(resp)
            )
            throw IllegalStateException(message)
        }
        val text = extractOpenAiChoiceText(rawBody)
        recordModelResult(providerId, validatedModel, null)
        text.ifBlank { "No text returned." }
    }

    fun streamOpenAiCompatible(
        providerId: String,
        apiKey: String,
        model: String,
        systemPrompt: String,
        history: List<Pair<String, String>>,
        userMessage: String,
        maxTokens: Int? = null,
        attachedImage: Bitmap? = null
    ): Flow<ByoStreamEvent> = flow {
        val cleanKey = apiKey.trim()
        val validatedModel = validateModelForProvider(providerId, model)
        val endpoint = openAiChatEndpointFor(providerId)

        var retriedPlainText = false
        var activePrompt = systemPrompt

        while (true) {
            val body = buildOpenAiMessagesPayload(
                providerId = providerId,
                model = validatedModel,
                systemPrompt = activePrompt,
                history = history,
                userMessage = userMessage,
                stream = true,
                maxTokens = maxTokens,
                attachedImage = attachedImage
            )
            var shouldRetryWithoutTools = false
            try {
                client.preparePost(endpoint) {
                    header("Authorization", "Bearer $cleanKey")
                    contentType(ContentType.Application.Json)
                    setBody(body.toString())
                }.execute { resp ->
                    if (!resp.status.isSuccess()) {
                        val rawErr = runCatching { resp.bodyAsText() }.getOrDefault("")
                        if (isToolChoiceMismatchError(resp.status.value, rawErr)) {
                            if (!retriedPlainText) {
                                retriedPlainText = true
                                shouldRetryWithoutTools = true
                                activePrompt = buildPlainChatGuardPrompt(systemPrompt)
                                return@execute
                            }
                            recordUsage(providerId, "Tool choice fallback")
                            emit(ByoStreamEvent.Completed("Tools are not enabled for this chat-only turn. Please rephrase or enable a tool-supported model."))
                            return@execute
                        }
                        val (status, msg) = buildChatHttpErrorMessage(providerId, resp.status.value, rawErr, cleanKey)
                        recordModelResult(
                            providerId = providerId,
                            model = validatedModel,
                            status = status,
                            statusCode = resp.status.value,
                            rawBody = rawErr,
                            retryAfterMs = parseRetryAfterMs(resp)
                        )
                        throw IllegalStateException(msg)
                    }

                    val parsed = consumeOpenAiStreamOrJson(resp, providerId, cleanKey) { partial ->
                        emit(ByoStreamEvent.PartialText(partial))
                    }
                    recordModelResult(providerId, validatedModel, null)
                    val fallbackText = if (parsed.toolCalls.isNotEmpty() && parsed.text.isBlank()) {
                        "I couldn't run tool actions in plain chat mode. Switch to a tool-supported model or ask a direct question."
                    } else {
                        parsed.text.ifBlank { "No text returned." }
                    }
                    emit(ByoStreamEvent.Completed(fallbackText))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: IllegalStateException) {
                throw e
            } catch (e: IllegalArgumentException) {
                throw e
            } catch (_: Exception) {
                recordModelResult(providerId, validatedModel, KeyCheckStatus.NETWORK_ERROR)
                throw IllegalStateException("Network error while contacting $providerId.")
            }
            if (!shouldRetryWithoutTools) break
        }
    }.flowOn(Dispatchers.IO)

    fun streamOpenAiCompatibleWithTools(
        providerId: String,
        apiKey: String,
        model: String,
        systemPrompt: String,
        history: List<Pair<String, String>>,
        userMessage: String,
        toolSpecs: List<ToolSpec>,
        executeTool: suspend (name: String, args: Map<String, JsonElement>) -> ToolCallExecutionResult,
        toolLabel: (String) -> String = { it },
        maxTokens: Int? = null,
        attachedImage: Bitmap? = null
    ): Flow<AiStreamEvent> = flow {
        val cleanKey = apiKey.trim()
        val validatedModel = validateModelForProvider(providerId, model)
        val endpoint = openAiChatEndpointFor(providerId)
        val openAiTools = openAiToolsFromSpecs(toolSpecs)
        val extraMessages = mutableListOf<JSONObject>()
        val totalText = StringBuilder()
        var toolsExecutedCount = 0
        var lastToolSummary = ""
        val maxRounds = 4

        for (round in 0 until maxRounds) {
            val payload = buildOpenAiMessagesPayload(
                providerId = providerId,
                model = validatedModel,
                systemPrompt = systemPrompt,
                history = history,
                userMessage = userMessage,
                stream = true,
                maxTokens = maxTokens,
                tools = openAiTools.takeIf { it.length() > 0 },
                toolChoice = "auto".takeIf { openAiTools.length() > 0 },
                extraMessages = extraMessages,
                attachedImage = attachedImage
            )

            var fallbackToPlainChat = false
            var postToolFallbackExit = false
            var roundResult: OpenAiRoundParse? = null

            try {
                client.preparePost(endpoint) {
                    header("Authorization", "Bearer $cleanKey")
                    contentType(ContentType.Application.Json)
                    setBody(payload.toString())
                }.execute { resp ->
                    if (!resp.status.isSuccess()) {
                        val rawErr = runCatching { resp.bodyAsText() }.getOrDefault("")
                        if (round == 0 && (isToolUnsupportedError(resp.status.value, rawErr) || isToolChoiceMismatchError(resp.status.value, rawErr))) {
                            fallbackToPlainChat = true
                            return@execute
                        }
                        val (status, msg) = buildChatHttpErrorMessage(providerId, resp.status.value, rawErr, cleanKey)
                        recordModelResult(
                            providerId = providerId,
                            model = validatedModel,
                            status = status,
                            statusCode = resp.status.value,
                            rawBody = rawErr,
                            retryAfterMs = parseRetryAfterMs(resp)
                        )
                        if (toolsExecutedCount > 0 && lastToolSummary.isNotBlank()) {
                            postToolFallbackExit = true
                            return@execute
                        }
                        throw IllegalStateException(msg)
                    }
                    roundResult = consumeOpenAiStreamOrJson(resp, providerId, cleanKey) { partial ->
                        val combined = if (totalText.isEmpty()) partial else "${totalText}\n$partial"
                        emit(AiStreamEvent.PartialText(combined))
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: IllegalStateException) {
                if (toolsExecutedCount > 0 && lastToolSummary.isNotBlank()) {
                    emit(AiStreamEvent.Completed(totalText.toString().trim().ifBlank { lastToolSummary }))
                    return@flow
                }
                throw e
            } catch (e: IllegalArgumentException) {
                throw e
            } catch (_: Exception) {
                recordModelResult(providerId, validatedModel, KeyCheckStatus.NETWORK_ERROR)
                if (toolsExecutedCount > 0 && lastToolSummary.isNotBlank()) {
                    emit(AiStreamEvent.Completed(totalText.toString().trim().ifBlank { lastToolSummary }))
                    return@flow
                }
                throw IllegalStateException("Network error while contacting $providerId.")
            }

            if (postToolFallbackExit) {
                emit(AiStreamEvent.Completed(totalText.toString().trim().ifBlank { lastToolSummary }))
                return@flow
            }

            if (fallbackToPlainChat) {
                var plainCompleted = ""
                streamOpenAiCompatible(
                    providerId = providerId,
                    apiKey = cleanKey,
                    model = validatedModel,
                    systemPrompt = buildPlainChatGuardPrompt(systemPrompt),
                    history = history,
                    userMessage = userMessage,
                    maxTokens = maxTokens,
                    attachedImage = attachedImage
                ).collect { evt ->
                    when (evt) {
                        is ByoStreamEvent.PartialText -> emit(AiStreamEvent.PartialText(evt.accumulated))
                        is ByoStreamEvent.Completed -> plainCompleted = evt.finalText
                    }
                }
                emit(AiStreamEvent.Completed(plainCompleted.ifBlank { "I couldn't generate a response for that right now." }))
                return@flow
            }

            val parsed = roundResult ?: break
            if (parsed.text.isNotBlank()) {
                if (totalText.isNotEmpty()) totalText.append('\n')
                totalText.append(parsed.text)
            }

            if (parsed.toolCalls.isEmpty()) {
                recordModelResult(providerId, validatedModel, null)
                val fallback = if (toolsExecutedCount > 0 && lastToolSummary.isNotBlank()) {
                    lastToolSummary
                } else {
                    "I couldn't generate a complete answer for that right now."
                }
                emit(AiStreamEvent.Completed(totalText.toString().trim().ifBlank { fallback }))
                return@flow
            }

            // Record assistant tool_calls turn cleanly in OpenAI message history
            val toolCallsArr = JSONArray()
            parsed.toolCalls.forEach { tc ->
                toolCallsArr.put(
                    JSONObject()
                        .put("id", tc.id)
                        .put("type", "function")
                        .put(
                            "function",
                            JSONObject()
                                .put("name", tc.name)
                                .put("arguments", tc.argumentsJson.ifBlank { "{}" })
                        )
                )
            }
            extraMessages.add(
                JSONObject()
                    .put("role", "assistant")
                    .put("content", parsed.text.ifBlank { JSONObject.NULL })
                    .put("tool_calls", toolCallsArr)
            )

            for (tc in parsed.toolCalls) {
                emit(AiStreamEvent.ToolStarted(tc.name, toolLabel(tc.name)))
                val argsMap = parseJsonArgsObject(tc.argumentsJson)
                val execResult = executeTool(tc.name, argsMap)
                toolsExecutedCount += 1
                if (execResult.summary.isNotBlank()) {
                    lastToolSummary = execResult.summary
                }
                emit(AiStreamEvent.ToolFinished(tc.name, execResult.ok, execResult.summary))

                val contentJson = JSONObject()
                    .put("ok", execResult.ok)
                    .put("summary", execResult.summary)
                execResult.payload.forEach { (k, v) ->
                    contentJson.put(k, (v as? JsonPrimitive)?.content ?: v.toString())
                }
                extraMessages.add(
                    JSONObject()
                        .put("role", "tool")
                        .put("tool_call_id", tc.id)
                        .put("name", tc.name)
                        .put("content", contentJson.toString())
                )
            }
        }

        // Final summary round with NO tools declared (tools = null) so tool_choice=none cannot misfire.
        extraMessages.add(
            JSONObject()
                .put("role", "user")
                .put("content", "Summarize what you completed and found cleanly in plain text without calling more tools.")
        )
        val summaryPayload = buildOpenAiMessagesPayload(
            providerId = providerId,
            model = validatedModel,
            systemPrompt = buildPlainChatGuardPrompt(systemPrompt),
            history = history,
            userMessage = userMessage,
            stream = true,
            maxTokens = maxTokens,
            tools = null,
            toolChoice = null,
            extraMessages = extraMessages,
            attachedImage = attachedImage
        )
        runCatching {
            client.preparePost(endpoint) {
                header("Authorization", "Bearer $cleanKey")
                contentType(ContentType.Application.Json)
                setBody(summaryPayload.toString())
            }.execute { resp ->
                if (resp.status.isSuccess()) {
                    val summaryParsed = consumeOpenAiStreamOrJson(resp, providerId, cleanKey) { partial ->
                        val combined = if (totalText.isEmpty()) partial else "${totalText}\n$partial"
                        emit(AiStreamEvent.PartialText(combined))
                    }
                    if (summaryParsed.text.isNotBlank()) {
                        if (totalText.isNotEmpty()) totalText.append('\n')
                        totalText.append(summaryParsed.text)
                    }
                }
            }
        }.onFailure { err ->
            if (err is CancellationException) throw err
        }
        recordModelResult(providerId, validatedModel, null)
        val finalFallback = lastToolSummary.ifBlank {
            "I reached the tool step limit before finishing. Please try a shorter request."
        }
        emit(AiStreamEvent.Completed(totalText.toString().trim().ifBlank { finalFallback }))
    }.flowOn(Dispatchers.IO)

    private data class OpenAiRoundParse(
        val text: String,
        val toolCalls: List<ByoToolCall>
    )

    private class PendingToolCallBuilder(
        var id: String = "",
        val name: StringBuilder = StringBuilder(),
        val args: StringBuilder = StringBuilder()
    )

    private suspend fun consumeOpenAiStreamOrJson(
        resp: HttpResponse,
        providerId: String,
        cleanKey: String,
        onPartialText: suspend (String) -> Unit
    ): OpenAiRoundParse {
        val isEventStream = resp.contentType()?.match(ContentType.Text.EventStream) == true
        val channel = resp.bodyAsChannel()
        val rawBuffer = StringBuilder()
        val accumulated = StringBuilder()
        val pendingToolCalls = linkedMapOf<Int, PendingToolCallBuilder>()
        var detectedPlainJson = false

        while (true) {
            val line = channel.readUTF8Line() ?: break
            val trimmed = line.trim()
            if (trimmed.isEmpty()) continue

            if (!isEventStream && !detectedPlainJson && accumulated.isEmpty() && pendingToolCalls.isEmpty() && trimmed.startsWith("{")) {
                detectedPlainJson = true
            }
            if (detectedPlainJson) {
                rawBuffer.append(line).append('\n')
                continue
            }

            val dataPayload = when {
                trimmed.startsWith("data:") -> trimmed.removePrefix("data:").trim()
                trimmed.startsWith("{") -> trimmed
                else -> continue
            }
            if (dataPayload == "[DONE]") break
            if (!dataPayload.startsWith("{")) continue

            val chunkJson = runCatching { JSONObject(dataPayload) }.getOrNull() ?: continue
            val errObj = chunkJson.optJSONObject("error")
            if (errObj != null) {
                val errMsg = sanitizeSecret(errObj.optString("message").ifBlank { "$providerId stream error." }, cleanKey)
                throw IllegalStateException(errMsg)
            }
            val choices = chunkJson.optJSONArray("choices") ?: continue
            val choice0 = choices.optJSONObject(0) ?: continue
            val delta = choice0.optJSONObject("delta")
            val fullMsg = choice0.optJSONObject("message")

            val deltaText = delta?.optString("content")?.takeUnless { it == "null" }.orEmpty()
            val fullMsgText = fullMsg?.optString("content")?.takeUnless { it == "null" }.orEmpty()
            val addition = deltaText.ifEmpty { if (accumulated.isEmpty()) fullMsgText else "" }
            if (addition.isNotEmpty()) {
                accumulated.append(addition)
                onPartialText(accumulated.toString())
            }

            val deltaTools = delta?.optJSONArray("tool_calls")
            if (deltaTools != null) {
                for (i in 0 until deltaTools.length()) {
                    val tcObj = deltaTools.optJSONObject(i) ?: continue
                    val index = tcObj.optInt("index", i)
                    val builder = pendingToolCalls.getOrPut(index) { PendingToolCallBuilder() }
                    val tcId = tcObj.optString("id").takeIf { it.isNotBlank() && it != "null" }
                    if (tcId != null) builder.id = tcId
                    val fn = tcObj.optJSONObject("function")
                    if (fn != null) {
                        val fnName = fn.optString("name").takeIf { it.isNotBlank() && it != "null" }.orEmpty()
                        if (fnName.isNotEmpty()) builder.name.append(fnName)
                        val fnArgs = fn.optString("arguments").takeIf { it != "null" }.orEmpty()
                        if (fnArgs.isNotEmpty()) builder.args.append(fnArgs)
                    }
                }
            }
            val fullMsgTools = fullMsg?.optJSONArray("tool_calls")
            if (fullMsgTools != null && pendingToolCalls.isEmpty()) {
                extractOpenAiToolCallsFromArray(fullMsgTools).forEachIndexed { idx, tc ->
                    pendingToolCalls[idx] = PendingToolCallBuilder(
                        id = tc.id,
                        name = StringBuilder(tc.name),
                        args = StringBuilder(tc.argumentsJson)
                    )
                }
            }
        }

        if (detectedPlainJson) {
            val raw = rawBuffer.toString()
            return OpenAiRoundParse(
                text = extractOpenAiChoiceText(raw),
                toolCalls = extractOpenAiChoiceToolCalls(raw)
            )
        }
        val finalizedCalls = pendingToolCalls.entries
            .sortedBy { it.key }
            .mapNotNull { (idx, b) ->
                val name = b.name.toString().trim()
                if (name.isEmpty()) null
                else ByoToolCall(
                    id = b.id.ifBlank { "call_$idx" },
                    name = name,
                    argumentsJson = b.args.toString().ifBlank { "{}" }
                )
            }
        return OpenAiRoundParse(
            text = accumulated.toString().trim(),
            toolCalls = finalizedCalls
        )
    }

    private fun extractOpenAiChoiceText(rawJson: String): String {
        val json = runCatching { JSONObject(rawJson) }.getOrNull() ?: return ""
        val content = json.optJSONArray("choices")
            ?.optJSONObject(0)
            ?.optJSONObject("message")
            ?.opt("content")
        return if (content == null || content == JSONObject.NULL) "" else content.toString().trim()
    }

    private fun extractOpenAiChoiceToolCalls(rawJson: String): List<ByoToolCall> {
        val json = runCatching { JSONObject(rawJson) }.getOrNull() ?: return emptyList()
        val arr = json.optJSONArray("choices")
            ?.optJSONObject(0)
            ?.optJSONObject("message")
            ?.optJSONArray("tool_calls") ?: return emptyList()
        return extractOpenAiToolCallsFromArray(arr)
    }

    private fun extractOpenAiToolCallsFromArray(arr: JSONArray): List<ByoToolCall> {
        val calls = mutableListOf<ByoToolCall>()
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val fn = item.optJSONObject("function") ?: continue
            val name = fn.optString("name").trim()
            if (name.isEmpty()) continue
            val id = item.optString("id").ifBlank { "call_$i" }
            val args = fn.optString("arguments").ifBlank { "{}" }
            calls.add(ByoToolCall(id = id, name = name, argumentsJson = args))
        }
        return calls
    }

    private fun buildAnthropicMessagesPayload(
        model: String,
        systemPrompt: String,
        history: List<Pair<String, String>>,
        userMessage: String,
        maxTokens: Int = ANTHROPIC_DEFAULT_MAX_TOKENS,
        stream: Boolean = false,
        attachedImage: Bitmap? = null
    ): JSONObject {
        val normalizedTurns = mutableListOf<Pair<String, String>>()
        history.takeLast(10).forEach { (rawRole, content) ->
            val cleanContent = content.trim()
            if (cleanContent.isEmpty()) return@forEach
            val role = if (rawRole == "assistant") "assistant" else "user"
            if (normalizedTurns.isEmpty() && role == "assistant") {
                return@forEach
            }
            val last = normalizedTurns.lastOrNull()
            if (last != null && last.first == role) {
                normalizedTurns[normalizedTurns.lastIndex] = role to "${last.second}\n\n$cleanContent"
            } else {
                normalizedTurns.add(role to cleanContent)
            }
        }
        val cleanUser = userMessage.trim()
        val last = normalizedTurns.lastOrNull()
        if (last != null && last.first == "user") {
            normalizedTurns[normalizedTurns.lastIndex] = "user" to "${last.second}\n\n$cleanUser"
        } else {
            normalizedTurns.add("user" to cleanUser)
        }

        val messagesArr = JSONArray().apply {
            normalizedTurns.forEachIndexed { idx, (role, content) ->
                val isLastUser = idx == normalizedTurns.lastIndex && role == "user" && attachedImage != null
                if (isLastUser && attachedImage != null) {
                    val base64Jpeg = encodeBitmapToBase64Jpeg(attachedImage)
                    val blocks = JSONArray().apply {
                        put(
                            JSONObject()
                                .put("type", "image")
                                .put(
                                    "source",
                                    JSONObject()
                                        .put("type", "base64")
                                        .put("media_type", "image/jpeg")
                                        .put("data", base64Jpeg)
                                )
                        )
                        put(JSONObject().put("type", "text").put("text", content))
                    }
                    put(JSONObject().put("role", role).put("content", blocks))
                } else {
                    put(JSONObject().put("role", role).put("content", content))
                }
            }
        }

        return JSONObject().apply {
            put("model", model)
            put("max_tokens", maxTokens)
            if (systemPrompt.isNotBlank()) {
                put("system", systemPrompt)
            }
            put("messages", messagesArr)
            if (stream) {
                put("stream", true)
            }
        }
    }

    private fun extractAnthropicMessageText(rawJson: String): String {
        val json = runCatching { JSONObject(rawJson) }.getOrNull() ?: return ""
        val contentArr = json.optJSONArray("content") ?: return ""
        val sb = StringBuilder()
        for (i in 0 until contentArr.length()) {
            val block = contentArr.optJSONObject(i) ?: continue
            val blockType = block.optString("type")
            if (blockType == "text" || (blockType.isEmpty() && block.has("text"))) {
                val txt = block.optString("text")
                if (txt.isNotEmpty()) sb.append(txt)
            }
        }
        return sb.toString().trim()
    }

    suspend fun chatAnthropicMessages(
        apiKey: String,
        model: String,
        systemPrompt: String,
        history: List<Pair<String, String>>,
        userMessage: String,
        attachedImage: Bitmap? = null
    ): String = withContext(Dispatchers.IO) {
        val cleanKey = apiKey.trim()
        val validatedModel = validateModelForProvider("anthropic", model)
        val body = buildAnthropicMessagesPayload(
            model = validatedModel,
            systemPrompt = systemPrompt,
            history = history,
            userMessage = userMessage,
            stream = false,
            attachedImage = attachedImage
        )

        val resp = try {
            client.post(endpoints.anthropicMessagesUrl()) {
                header("x-api-key", cleanKey)
                header("anthropic-version", ANTHROPIC_API_VERSION)
                contentType(ContentType.Application.Json)
                setBody(body.toString())
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            recordModelResult("anthropic", validatedModel, KeyCheckStatus.NETWORK_ERROR)
            throw IllegalStateException("Network error while contacting anthropic.")
        }

        val rawBody = runCatching { resp.bodyAsText() }.getOrDefault("")
        if (!resp.status.isSuccess()) {
            val (status, message) = buildChatHttpErrorMessage("anthropic", resp.status.value, rawBody, cleanKey)
            recordModelResult(
                providerId = "anthropic",
                model = validatedModel,
                status = status,
                statusCode = resp.status.value,
                rawBody = rawBody,
                retryAfterMs = parseRetryAfterMs(resp)
            )
            throw IllegalStateException(message)
        }
        val text = extractAnthropicMessageText(rawBody)
        recordModelResult("anthropic", validatedModel, null)
        text.ifBlank { "No text returned." }
    }

    fun streamAnthropicMessages(
        apiKey: String,
        model: String,
        systemPrompt: String,
        history: List<Pair<String, String>>,
        userMessage: String,
        attachedImage: Bitmap? = null
    ): Flow<ByoStreamEvent> = flow {
        val cleanKey = apiKey.trim()
        val validatedModel = validateModelForProvider("anthropic", model)
        val body = buildAnthropicMessagesPayload(
            model = validatedModel,
            systemPrompt = systemPrompt,
            history = history,
            userMessage = userMessage,
            stream = true,
            attachedImage = attachedImage
        )

        try {
            client.preparePost(endpoints.anthropicMessagesUrl()) {
                header("x-api-key", cleanKey)
                header("anthropic-version", ANTHROPIC_API_VERSION)
                contentType(ContentType.Application.Json)
                setBody(body.toString())
            }.execute { resp ->
                if (!resp.status.isSuccess()) {
                    val rawErr = runCatching { resp.bodyAsText() }.getOrDefault("")
                    val (status, msg) = buildChatHttpErrorMessage("anthropic", resp.status.value, rawErr, cleanKey)
                    recordModelResult(
                        providerId = "anthropic",
                        model = validatedModel,
                        status = status,
                        statusCode = resp.status.value,
                        rawBody = rawErr,
                        retryAfterMs = parseRetryAfterMs(resp)
                    )
                    throw IllegalStateException(msg)
                }

                val isEventStream = resp.contentType()?.match(ContentType.Text.EventStream) == true
                val channel = resp.bodyAsChannel()
                val rawBuffer = StringBuilder()
                val accumulated = StringBuilder()
                var detectedPlainJson = false

                while (true) {
                    val line = channel.readUTF8Line() ?: break
                    val trimmed = line.trim()
                    if (trimmed.isEmpty()) continue

                    if (!isEventStream && !detectedPlainJson && accumulated.isEmpty() && trimmed.startsWith("{")) {
                        detectedPlainJson = true
                    }
                    if (detectedPlainJson) {
                        rawBuffer.append(line).append('\n')
                        continue
                    }

                    if (trimmed.startsWith("event:")) continue
                    val dataPayload = if (trimmed.startsWith("data:")) {
                        trimmed.removePrefix("data:").trim()
                    } else {
                        continue
                    }
                    if (dataPayload == "[DONE]") break
                    if (!dataPayload.startsWith("{")) continue

                    val evtJson = runCatching { JSONObject(dataPayload) }.getOrNull() ?: continue
                    when (evtJson.optString("type")) {
                        "content_block_start" -> {
                            val block = evtJson.optJSONObject("content_block")
                            if (block != null && block.optString("type") == "text") {
                                val text = block.optString("text")
                                if (text.isNotEmpty()) {
                                    accumulated.append(text)
                                    emit(ByoStreamEvent.PartialText(accumulated.toString()))
                                }
                            }
                        }
                        "content_block_delta" -> {
                            val delta = evtJson.optJSONObject("delta")
                            if (delta != null && delta.optString("type") == "text_delta") {
                                val text = delta.optString("text")
                                if (text.isNotEmpty()) {
                                    accumulated.append(text)
                                    emit(ByoStreamEvent.PartialText(accumulated.toString()))
                                }
                            }
                        }
                        "error" -> {
                            val errMsg = evtJson.optJSONObject("error")?.optString("message")
                                ?.takeIf { it.isNotBlank() }
                                ?: "Anthropic stream error."
                            throw IllegalStateException(sanitizeSecret(errMsg, cleanKey))
                        }
                        "message_stop" -> break
                    }
                }

                val finalText = if (detectedPlainJson) {
                    extractAnthropicMessageText(rawBuffer.toString())
                } else {
                    accumulated.toString().trim()
                }
                recordModelResult("anthropic", validatedModel, null)
                emit(ByoStreamEvent.Completed(finalText.ifBlank { "No text returned." }))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IllegalStateException) {
            throw e
        } catch (e: IllegalArgumentException) {
            throw e
        } catch (_: Exception) {
            recordModelResult("anthropic", validatedModel, KeyCheckStatus.NETWORK_ERROR)
            throw IllegalStateException("Network error while contacting anthropic.")
        }
    }.flowOn(Dispatchers.IO)

    suspend fun chatDirectGeminiRest(
        apiKey: String,
        model: String,
        systemPrompt: String,
        history: List<Pair<String, String>>,
        userMessage: String,
        attachedImage: Bitmap? = null
    ): String = withContext(Dispatchers.IO) {
        val cleanKey = apiKey.trim()
        val targetModel = validateModelForProvider("gemini", model)
        val url = endpoints.geminiGenerateContentUrl(targetModel)
        val userParts = JSONArray().apply {
            if (attachedImage != null) {
                val base64Jpeg = encodeBitmapToBase64Jpeg(attachedImage)
                put(
                    JSONObject().put(
                        "inline_data",
                        JSONObject()
                            .put("mime_type", "image/jpeg")
                            .put("data", base64Jpeg)
                    )
                )
            }
            put(JSONObject().put("text", userMessage))
        }
        val contentsArr = JSONArray().apply {
            history.takeLast(10).forEach { (role, text) ->
                put(
                    JSONObject()
                        .put("role", if (role == "assistant") "model" else "user")
                        .put("parts", JSONArray().put(JSONObject().put("text", text)))
                )
            }
            put(
                JSONObject()
                    .put("role", "user")
                    .put("parts", userParts)
            )
        }
        val body = JSONObject()
            .put("system_instruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemPrompt))))
            .put("contents", contentsArr)

        val resp = try {
            client.post(url) {
                header("x-goog-api-key", cleanKey)
                contentType(ContentType.Application.Json)
                setBody(body.toString())
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            recordModelResult("gemini", targetModel, KeyCheckStatus.NETWORK_ERROR)
            throw IllegalStateException("Network error while contacting gemini.")
        }

        val rawBody = runCatching { resp.bodyAsText() }.getOrDefault("")
        if (!resp.status.isSuccess()) {
            val (status, message) = buildChatHttpErrorMessage("gemini", resp.status.value, rawBody, cleanKey)
            recordModelResult(
                providerId = "gemini",
                model = targetModel,
                status = status,
                statusCode = resp.status.value,
                rawBody = rawBody,
                retryAfterMs = parseRetryAfterMs(resp)
            )
            throw IllegalStateException(message)
        }
        val json = JSONObject(rawBody)
        val text = json.optJSONArray("candidates")
            ?.optJSONObject(0)
            ?.optJSONObject("content")
            ?.optJSONArray("parts")
            ?.optJSONObject(0)
            ?.optString("text")
            ?.trim()
            .orEmpty()
        recordModelResult("gemini", targetModel, null)
        text.ifBlank { "No text returned." }
    }
}

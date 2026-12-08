package com.livetrans.social.translation

import com.livetrans.social.model.AiProvider
import com.livetrans.social.model.AppConfig
import com.livetrans.social.model.TranslationStyle
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

sealed interface AiTranslationOutcome {
    data class Success(val translatedText: String, val slangNote: String?) : AiTranslationOutcome
    data class Error(val userMessageVi: String) : AiTranslationOutcome
}

interface AiTranslator {
    suspend fun translateSingle(
        text: String,
        config: AppConfig,
        apiKey: String?
    ): AiTranslationOutcome

    suspend fun testConnection(
        config: AppConfig,
        apiKey: String?
    ): AiTranslationOutcome
}

/**
 * Manual-only AI API client supporting Google Gemini `generateContent` and OpenAI-compatible
 * `/v1/chat/completions` endpoints with defensive JSON parsing and Vietnamese error messages.
 */
class AiTranslationClient(
    httpClient: OkHttpClient = defaultHttpClient()
) : AiTranslator {

    private val client: OkHttpClient = if (httpClient.callTimeoutMillis == 0) {
        httpClient.newBuilder()
            .connectTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .readTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .writeTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .callTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .build()
    } else {
        httpClient
    }

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    override suspend fun translateSingle(
        text: String,
        config: AppConfig,
        apiKey: String?
    ): AiTranslationOutcome {
        val systemPrompt = buildTranslationSystemPrompt(config)
        val targetLangLabel = formatTargetLanguage(config.targetLang)
        val userPrompt = "Dịch đoạn bài đăng mạng xã hội sau sang $targetLangLabel và chỉ trả về JSON:\n$text"
        return executeAiRequest(config, apiKey, systemPrompt, userPrompt)
    }

    override suspend fun testConnection(
        config: AppConfig,
        apiKey: String?
    ): AiTranslationOutcome {
        val systemPrompt = "Bạn là trợ lý dịch thuật. Chỉ trả về một JSON object duy nhất, không kèm markdown."
        val userPrompt = "Chỉ trả về đúng JSON sau để kiểm tra kết nối: {\"translation\":\"OK\",\"slang_note\":null}"
        return executeAiRequest(config, apiKey, systemPrompt, userPrompt)
    }

    private suspend fun executeAiRequest(
        config: AppConfig,
        apiKey: String?,
        systemPrompt: String,
        userPrompt: String
    ): AiTranslationOutcome {
        val trimmedKey = apiKey?.trim().orEmpty()
        if (trimmedKey.isEmpty()) {
            return AiTranslationOutcome.Error(
                "Chưa có API key. Vui lòng nhập API key trong Cài đặt để dùng dịch AI."
            )
        }

        val model = config.aiModel.trim()
        if (model.isEmpty()) {
            return AiTranslationOutcome.Error("Chưa cấu hình tên model AI.")
        }

        val endpointUrl = buildEndpointUrl(config, model)
            ?: return AiTranslationOutcome.Error("URL máy chủ AI không hợp lệ. Vui lòng kiểm tra lại cấu hình.")

        val payload = buildRequestPayload(config.aiProvider, model, systemPrompt, userPrompt)
        val request = buildHttpRequest(config.aiProvider, endpointUrl, trimmedKey, payload)

        return try {
            when (val callResult = executeCall(request)) {
                is CallResult.Success -> parseProviderResponse(config.aiProvider, callResult.body)
                is CallResult.Failure -> callResult.error
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: SocketTimeoutException) {
            AiTranslationOutcome.Error(
                "Kết nối AI quá thời gian chờ (${TIMEOUT_SECONDS} giây). Vui lòng kiểm tra mạng và thử lại."
            )
        } catch (_: InterruptedIOException) {
            AiTranslationOutcome.Error(
                "Kết nối AI quá thời gian chờ (${TIMEOUT_SECONDS} giây). Vui lòng thử lại."
            )
        } catch (_: IOException) {
            AiTranslationOutcome.Error(
                "Không thể kết nối tới dịch vụ AI. Vui lòng kiểm tra kết nối mạng."
            )
        }
    }

    private fun buildEndpointUrl(config: AppConfig, model: String): HttpUrl? {
        val rawBase = config.aiBaseUrl.trim().trimEnd('/')
        if (rawBase.isEmpty()) return null

        val fullUrl = when (config.aiProvider) {
            AiProvider.GEMINI -> {
                val cleanModel = model.removePrefix("models/")
                if (rawBase.endsWith("/v1beta")) {
                    "$rawBase/models/$cleanModel:generateContent"
                } else {
                    "$rawBase/v1beta/models/$cleanModel:generateContent"
                }
            }
            AiProvider.OPENAI_COMPATIBLE -> {
                when {
                    rawBase.endsWith("/chat/completions") -> rawBase
                    rawBase.endsWith("/v1") || rawBase.endsWith("/openai") -> "$rawBase/chat/completions"
                    else -> "$rawBase/v1/chat/completions"
                }
            }
        }
        return fullUrl.toHttpUrlOrNull()
    }

    private fun buildRequestPayload(
        provider: AiProvider,
        model: String,
        systemPrompt: String,
        userPrompt: String
    ): String {
        val obj = when (provider) {
            AiProvider.GEMINI -> buildJsonObject {
                put("systemInstruction", buildJsonObject {
                    put("parts", buildJsonArray {
                        add(buildJsonObject { put("text", systemPrompt) })
                    })
                })
                put("contents", buildJsonArray {
                    add(buildJsonObject {
                        put("role", "user")
                        put("parts", buildJsonArray {
                            add(buildJsonObject { put("text", userPrompt) })
                        })
                    })
                })
                put("generationConfig", buildJsonObject {
                    put("temperature", 0.2)
                    put("responseMimeType", "application/json")
                    val cleanModel = model.removePrefix("models/").lowercase(Locale.ROOT)
                    if (cleanModel.startsWith("gemini-2.5-flash")) {
                        put("thinkingConfig", buildJsonObject {
                            put("thinkingBudget", 0)
                        })
                    }
                })
            }

            AiProvider.OPENAI_COMPATIBLE -> buildJsonObject {
                put("model", model)
                put("temperature", 0.2)
                put("messages", buildJsonArray {
                    add(buildJsonObject {
                        put("role", "system")
                        put("content", systemPrompt)
                    })
                    add(buildJsonObject {
                        put("role", "user")
                        put("content", userPrompt)
                    })
                })
            }
        }
        return obj.toString()
    }

    private fun buildHttpRequest(
        provider: AiProvider,
        url: HttpUrl,
        apiKey: String,
        payload: String
    ): Request {
        val builder = Request.Builder()
            .url(url)
            .post(payload.toRequestBody(JSON_MEDIA_TYPE))
            .header("Accept", "application/json")

        return when (provider) {
            AiProvider.GEMINI -> builder.header("x-goog-api-key", apiKey).build()
            AiProvider.OPENAI_COMPATIBLE -> builder.header("Authorization", "Bearer $apiKey").build()
        }
    }

    private suspend fun executeCall(request: Request): CallResult {
        val call = client.newCall(request)
        return suspendCancellableCoroutine { cont ->
            cont.invokeOnCancellation {
                call.cancel()
            }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) {
                        cont.resumeWithException(e)
                    }
                }

                override fun onResponse(call: Call, response: Response) {
                    response.use { res ->
                        if (!cont.isActive) return
                        if (!res.isSuccessful) {
                            cont.resume(CallResult.Failure(mapHttpError(res.code)))
                            return
                        }
                        try {
                            val body = res.body?.string().orEmpty()
                            if (cont.isActive) {
                                cont.resume(CallResult.Success(body))
                            }
                        } catch (e: IOException) {
                            if (cont.isActive) {
                                cont.resumeWithException(e)
                            }
                        }
                    }
                }
            })
        }
    }

    private fun mapHttpError(code: Int): AiTranslationOutcome.Error {
        val message = when (code) {
            401, 403 -> "API key không hợp lệ hoặc bị từ chối ($code). Vui lòng kiểm tra lại API key."
            429 -> "Đã vượt giới hạn gọi AI (429). Vui lòng thử lại sau ít phút."
            404 -> "Không tìm thấy endpoint hoặc model AI (404). Vui lòng kiểm tra Base URL và model."
            else -> "Lỗi máy chủ AI ($code). Vui lòng thử lại sau."
        }
        return AiTranslationOutcome.Error(message)
    }

    private fun parseProviderResponse(
        provider: AiProvider,
        rawBody: String
    ): AiTranslationOutcome {
        if (rawBody.isBlank()) {
            return malformedJsonError()
        }

        val root = try {
            json.parseToJsonElement(rawBody).jsonObject
        } catch (_: Exception) {
            return malformedJsonError()
        }

        val modelText = when (provider) {
            AiProvider.GEMINI -> extractGeminiText(root)
            AiProvider.OPENAI_COMPATIBLE -> extractOpenAiText(root)
        } ?: return malformedJsonError()

        return parseTranslationPayload(modelText)
    }

    private fun extractGeminiText(root: JsonObject): String? {
        val candidates = root["candidates"] as? JsonArray ?: return null
        val firstCandidate = candidates.firstOrNull() as? JsonObject ?: return null
        val content = firstCandidate["content"] as? JsonObject ?: return null
        val parts = content["parts"] as? JsonArray ?: return null
        val nonThoughtTexts = parts.mapNotNull { part ->
            val partObj = part as? JsonObject ?: return@mapNotNull null
            val isThought = partObj["thought"]?.jsonPrimitiveOrNull()?.booleanOrNull == true
            if (isThought) return@mapNotNull null
            (partObj["text"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        }
        val combined = nonThoughtTexts.joinToString("\n").trim()
        return combined.takeIf { it.isNotEmpty() }
    }

    private fun extractOpenAiText(root: JsonObject): String? {
        val choices = root["choices"] as? JsonArray ?: return null
        val firstChoice = choices.firstOrNull() as? JsonObject ?: return null
        val message = firstChoice["message"] as? JsonObject ?: return null
        val content = (message["content"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        return content?.trim()?.takeIf { it.isNotEmpty() }
    }

    private fun parseTranslationPayload(modelText: String): AiTranslationOutcome {
        val jsonText = extractJsonObjectText(modelText) ?: return malformedJsonError()

        val obj = try {
            json.parseToJsonElement(jsonText) as? JsonObject ?: return malformedJsonError()
        } catch (_: SerializationException) {
            return malformedJsonError()
        } catch (_: IllegalArgumentException) {
            return malformedJsonError()
        }

        val translationPrimitive = obj["translation"]?.jsonPrimitiveOrNull()
        val translatedText = translationPrimitive
            ?.takeIf { it.isString }
            ?.content
            ?.trim()
            .orEmpty()

        if (translatedText.isEmpty()) {
            return malformedJsonError()
        }

        val slangElement = obj["slang_note"]
        val slangNote = if (slangElement == null || slangElement is JsonNull) {
            null
        } else {
            val rawNote = slangElement.jsonPrimitiveOrNull()
                ?.takeIf { it.isString }
                ?.content
                ?.trim()
            if (rawNote.isNullOrEmpty() || rawNote.equals("null", ignoreCase = true)) {
                null
            } else {
                rawNote
            }
        }

        return AiTranslationOutcome.Success(
            translatedText = translatedText,
            slangNote = slangNote
        )
    }

    private fun extractJsonObjectText(raw: String): String? {
        val stripped = stripMarkdownCodeFences(raw.trim())
        if (stripped.startsWith("{") && stripped.endsWith("}")) {
            return stripped
        }
        return findFirstBalancedJsonObject(stripped)
    }

    private fun stripMarkdownCodeFences(text: String): String {
        if (!text.startsWith("```")) return text
        val firstNewline = text.indexOf('\n')
        val withoutOpening = if (firstNewline >= 0) {
            text.substring(firstNewline + 1)
        } else {
            text.removePrefix("```")
        }
        val closingIndex = withoutOpening.lastIndexOf("```")
        val withoutClosing = if (closingIndex >= 0) {
            withoutOpening.substring(0, closingIndex)
        } else {
            withoutOpening
        }
        return withoutClosing.trim()
    }

    private fun findFirstBalancedJsonObject(text: String): String? {
        var start = -1
        var depth = 0
        var inString = false
        var escaped = false

        for (i in text.indices) {
            val ch = text[i]
            if (inString) {
                if (escaped) {
                    escaped = false
                } else if (ch == '\\') {
                    escaped = true
                } else if (ch == '"') {
                    inString = false
                }
                continue
            }

            when (ch) {
                '"' -> inString = true
                '{' -> {
                    if (depth == 0) start = i
                    depth++
                }
                '}' -> {
                    if (depth > 0) {
                        depth--
                        if (depth == 0 && start >= 0) {
                            return text.substring(start, i + 1)
                        }
                    }
                }
            }
        }
        return null
    }

    private fun kotlinx.serialization.json.JsonElement.jsonPrimitiveOrNull(): JsonPrimitive? {
        return try {
            this.jsonPrimitive
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private fun buildTranslationSystemPrompt(config: AppConfig): String {
        val targetLang = formatTargetLanguage(config.targetLang)
        val styleGuide = when (config.translationStyle) {
            TranslationStyle.LITERAL ->
                "Dịch sát nghĩa, trung thành với câu gốc nhưng vẫn đúng ngữ pháp $targetLang."
            TranslationStyle.SOCIAL_NATURAL ->
                "Dịch tự nhiên, mượt mà theo văn phong mạng xã hội $targetLang, giải mã tốt tiếng lóng, từ viết tắt và sắc thái hài hước/cảm xúc."
        }
        return buildString {
            append("Bạn là chuyên gia dịch bài đăng mạng xã hội sang $targetLang. ")
            append(styleGuide)
            append(" Chỉ trả về một JSON object duy nhất đúng định dạng ")
            append("""{"translation":"...","slang_note":"..."}""")
            append(". Không thêm markdown hoặc giải thích ngoài JSON. ")
            append("Đặt slang_note là null nếu bài không có tiếng lóng, từ lóng mạng, viết tắt hoặc ẩn ý văn hóa đáng chú ý.")
        }
    }

    private fun formatTargetLanguage(langCode: String): String {
        return if (langCode.equals("vi", ignoreCase = true)) "tiếng Việt" else langCode
    }

    private fun malformedJsonError(): AiTranslationOutcome.Error {
        return AiTranslationOutcome.Error(
            "Phản hồi AI không đúng định dạng JSON mong muốn. Vui lòng thử lại hoặc kiểm tra model."
        )
    }

    private sealed interface CallResult {
        data class Success(val body: String) : CallResult
        data class Failure(val error: AiTranslationOutcome.Error) : CallResult
    }

    companion object {
        private const val TIMEOUT_SECONDS = 15L
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .readTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .writeTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .callTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .build()
    }
}

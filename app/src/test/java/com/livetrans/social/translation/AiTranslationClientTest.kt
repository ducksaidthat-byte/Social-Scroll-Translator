package com.livetrans.social.translation

import com.livetrans.social.model.AiProvider
import com.livetrans.social.model.AppConfig
import com.livetrans.social.model.TranslationStyle
import java.io.IOException
import java.net.SocketTimeoutException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.Source
import okio.Timeout
import okio.buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AiTranslationClientTest {

    @Test
    fun `parses valid Gemini JSON response and sends x-goog-api-key header`() = runTest {
        var capturedRequest: Request? = null
        val client = clientWithInterceptor { chain ->
            capturedRequest = chain.request()
            jsonResponse(
                capturedRequest!!,
                200,
                """
                {
                  "candidates": [
                    {
                      "content": {
                        "parts": [
                          { "text": "{\"translation\":\"Đỉnh nóc kịch trần\",\"slang_note\":\"绝绝子: tiếng lóng khen xuất sắc\"}" }
                        ]
                      }
                    }
                  ]
                }
                """.trimIndent()
            )
        }

        val outcome = client.translateSingle(
            text = "绝绝子",
            config = AppConfig(
                aiProvider = AiProvider.GEMINI,
                aiBaseUrl = "https://generativelanguage.googleapis.com",
                aiModel = "gemini-2.5-flash"
            ),
            apiKey = "gm-test-key"
        )

        assertTrue(outcome is AiTranslationOutcome.Success)
        val success = outcome as AiTranslationOutcome.Success
        assertEquals("Đỉnh nóc kịch trần", success.translatedText)
        assertEquals("绝绝子: tiếng lóng khen xuất sắc", success.slangNote)
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent",
            capturedRequest?.url.toString()
        )
        assertEquals("gm-test-key", capturedRequest?.header("x-goog-api-key"))
    }

    @Test
    fun `parses Gemini JSON wrapped in markdown code fences`() = runTest {
        val fencedPayload = "```json\n{\"translation\":\"Quá đỉnh\",\"slang_note\":\"\"}\n```"
        val escapedPayload = fencedPayload
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("\n", "\\n")
        val client = clientWithInterceptor { chain ->
            jsonResponse(
                chain.request(),
                200,
                """
                {
                  "candidates": [
                    {
                      "content": {
                        "parts": [
                          { "text": "$escapedPayload" }
                        ]
                      }
                    }
                  ]
                }
                """.trimIndent()
            )
        }

        val outcome = client.translateSingle("绝绝子", AppConfig(), apiKey = "gm-test-key")
        assertTrue(outcome is AiTranslationOutcome.Success)
        val success = outcome as AiTranslationOutcome.Success
        assertEquals("Quá đỉnh", success.translatedText)
        assertNull(success.slangNote)
    }

    @Test
    fun `parses valid OpenAI-compatible JSON response and sends Bearer token`() = runTest {
        var capturedRequest: Request? = null
        val client = clientWithInterceptor { chain ->
            capturedRequest = chain.request()
            jsonResponse(
                capturedRequest!!,
                200,
                """
                {
                  "choices": [
                    {
                      "message": {
                        "content": "{\"translation\":\"Hôm nay Bắc Kinh mưa rồi\",\"slang_note\":null}"
                      }
                    }
                  ]
                }
                """.trimIndent()
            )
        }

        val config = AppConfig(
            aiProvider = AiProvider.OPENAI_COMPATIBLE,
            aiBaseUrl = "https://api.example.com",
            aiModel = "gpt-4o-mini",
            translationStyle = TranslationStyle.LITERAL
        )
        val outcome = client.translateSingle("今天北京下雨了", config, apiKey = "sk-openai-123")

        assertTrue(outcome is AiTranslationOutcome.Success)
        val success = outcome as AiTranslationOutcome.Success
        assertEquals("Hôm nay Bắc Kinh mưa rồi", success.translatedText)
        assertNull(success.slangNote)
        assertEquals("https://api.example.com/v1/chat/completions", capturedRequest?.url.toString())
        assertEquals("Bearer sk-openai-123", capturedRequest?.header("Authorization"))
    }

    @Test
    fun `maps HTTP 401 and 403 to Vietnamese API key error`() = runTest {
        for (code in listOf(401, 403)) {
            val client = clientWithInterceptor { chain ->
                jsonResponse(chain.request(), code, """{"error":{"message":"Unauthorized"}}""")
            }
            val outcome = client.translateSingle("你好", AppConfig(), apiKey = "bad-key")
            assertTrue(outcome is AiTranslationOutcome.Error)
            val msg = (outcome as AiTranslationOutcome.Error).userMessageVi
            assertTrue("Expected code $code in '$msg'", msg.contains(code.toString()))
            assertTrue("Expected API key hint in '$msg'", msg.contains("API key"))
        }
    }

    @Test
    fun `maps HTTP 429 to Vietnamese rate-limit error`() = runTest {
        val client = clientWithInterceptor { chain ->
            jsonResponse(chain.request(), 429, """{"error":{"message":"Rate limit exceeded"}}""")
        }

        val outcome = client.translateSingle("你好", AppConfig(), apiKey = "valid-key")
        assertTrue(outcome is AiTranslationOutcome.Error)
        val msg = (outcome as AiTranslationOutcome.Error).userMessageVi
        assertTrue(msg.contains("429"))
    }

    @Test
    fun `maps SocketTimeoutException and IOException to Vietnamese network error`() = runTest {
        val timeoutClient = clientWithInterceptor { _ ->
            throw SocketTimeoutException("Read timed out")
        }
        val timeoutOutcome = timeoutClient.translateSingle("你好", AppConfig(), apiKey = "valid-key")
        assertTrue(timeoutOutcome is AiTranslationOutcome.Error)
        assertTrue((timeoutOutcome as AiTranslationOutcome.Error).userMessageVi.contains("thời gian"))

        val ioClient = clientWithInterceptor { _ ->
            throw IOException("Network unreachable")
        }
        val ioOutcome = ioClient.translateSingle("你好", AppConfig(), apiKey = "valid-key")
        assertTrue(ioOutcome is AiTranslationOutcome.Error)
        assertTrue((ioOutcome as AiTranslationOutcome.Error).userMessageVi.contains("kết nối"))
    }

    @Test
    fun `maps malformed model JSON to Vietnamese format error`() = runTest {
        val client = clientWithInterceptor { chain ->
            jsonResponse(
                chain.request(),
                200,
                """{"choices":[{"message":{"content":"not json at all"}}]}"""
            )
        }
        val config = AppConfig(
            aiProvider = AiProvider.OPENAI_COMPATIBLE,
            aiBaseUrl = "https://api.example.com/v1",
            aiModel = "gpt-4o-mini"
        )

        val outcome = client.translateSingle("你好", config, apiKey = "valid-key")
        assertTrue(outcome is AiTranslationOutcome.Error)
        assertTrue((outcome as AiTranslationOutcome.Error).userMessageVi.contains("JSON"))
    }

    @Test
    fun `testConnection returns Error on blank key without hitting network`() = runTest {
        var called = false
        val client = clientWithInterceptor { chain ->
            called = true
            jsonResponse(chain.request(), 200, "{}")
        }

        val outcome = client.testConnection(AppConfig(), apiKey = "   ")
        assertTrue(outcome is AiTranslationOutcome.Error)
        assertTrue((outcome as AiTranslationOutcome.Error).userMessageVi.contains("API key"))
        assertEquals(false, called)
    }

    @Test
    fun `extracts JSON embedded in prose and sets 15s timeout on default client`() = runTest {
        val defaultClient = AiTranslationClient.defaultHttpClient()
        assertEquals(15_000, defaultClient.callTimeoutMillis)
        assertEquals(15_000, defaultClient.readTimeoutMillis)

        val proseWrapped = "Dưới đây là bản dịch:\\n{\\\"translation\\\":\\\"Tuyệt đối điện ảnh\\\",\\\"slang_note\\\":\\\"Absolute cinema\\\"}\\nChúc vui!"
        val client = clientWithInterceptor { chain ->
            jsonResponse(
                chain.request(),
                200,
                """{"choices":[{"message":{"content":"$proseWrapped"}}]}"""
            )
        }
        val config = AppConfig(
            aiProvider = AiProvider.OPENAI_COMPATIBLE,
            aiBaseUrl = "https://api.example.com/v1/chat/completions",
            aiModel = "gpt-4o-mini"
        )

        val outcome = client.translateSingle("Absolute cinema", config, apiKey = "sk-key")
        assertTrue(outcome is AiTranslationOutcome.Success)
        val success = outcome as AiTranslationOutcome.Success
        assertEquals("Tuyệt đối điện ảnh", success.translatedText)
        assertEquals("Absolute cinema", success.slangNote)
    }

    @Test
    fun `maps mid-body SocketTimeoutException and IOException to Vietnamese error without hanging`() = runTest {
        var closedTimeoutBody = false
        val timeoutClient = clientWithInterceptor { chain ->
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(throwingBody(SocketTimeoutException("Mid-body read timeout")) { closedTimeoutBody = true })
                .build()
        }
        val timeoutOutcome = timeoutClient.translateSingle("你好", AppConfig(), apiKey = "valid-key")
        assertTrue(timeoutOutcome is AiTranslationOutcome.Error)
        assertTrue((timeoutOutcome as AiTranslationOutcome.Error).userMessageVi.contains("thời gian"))
        assertTrue(closedTimeoutBody)

        var closedIoBody = false
        val ioClient = clientWithInterceptor { chain ->
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(throwingBody(IOException("Mid-body stream reset")) { closedIoBody = true })
                .build()
        }
        val ioOutcome = ioClient.translateSingle("你好", AppConfig(), apiKey = "valid-key")
        assertTrue(ioOutcome is AiTranslationOutcome.Error)
        assertTrue((ioOutcome as AiTranslationOutcome.Error).userMessageVi.contains("kết nối"))
        assertTrue(closedIoBody)
    }

    @Test
    fun `filters out Gemini thought parts with decoy JSON and disables thinkingBudget on gemini-2_5`() = runTest {
        var capturedBodyText: String? = null
        val client = clientWithInterceptor { chain ->
            val buffer = Buffer()
            chain.request().body?.writeTo(buffer)
            capturedBodyText = buffer.readUtf8()
            jsonResponse(
                chain.request(),
                200,
                """
                {
                  "candidates": [
                    {
                      "content": {
                        "parts": [
                          {
                            "thought": true,
                            "text": "Reasoning draft: maybe {\"translation\":\"SAI RỒI\",\"slang_note\":\"decoy\"}"
                          },
                          {
                            "text": "{\"translation\":\"Đỉnh nóc kịch trần\",\"slang_note\":\"Tiếng lóng khen cực đỉnh\"}"
                          }
                        ]
                      }
                    }
                  ]
                }
                """.trimIndent()
            )
        }

        val outcome = client.translateSingle(
            text = "绝绝子",
            config = AppConfig(aiProvider = AiProvider.GEMINI, aiModel = "gemini-2.5-flash"),
            apiKey = "gm-key"
        )

        assertTrue(outcome is AiTranslationOutcome.Success)
        val success = outcome as AiTranslationOutcome.Success
        assertEquals("Đỉnh nóc kịch trần", success.translatedText)
        assertEquals("Tiếng lóng khen cực đỉnh", success.slangNote)

        val requestJson = Json.parseToJsonElement(capturedBodyText!!).jsonObject
        val thinkingBudget = requestJson["generationConfig"]!!
            .jsonObject["thinkingConfig"]!!
            .jsonObject["thinkingBudget"]!!
            .jsonPrimitive.int
        assertEquals(0, thinkingBudget)
    }

    @Test
    fun `omits thinkingBudget 0 on gemini-2_5-pro while preserving response format`() = runTest {
        var capturedBodyText: String? = null
        val client = clientWithInterceptor { chain ->
            val buffer = Buffer()
            chain.request().body?.writeTo(buffer)
            capturedBodyText = buffer.readUtf8()
            jsonResponse(
                chain.request(),
                200,
                """
                {
                  "candidates": [
                    {
                      "content": {
                        "parts": [
                          { "text": "{\"translation\":\"Bản dịch Pro\",\"slang_note\":null}" }
                        ]
                      }
                    }
                  ]
                }
                """.trimIndent()
            )
        }

        val outcome = client.translateSingle(
            text = "绝绝子",
            config = AppConfig(aiProvider = AiProvider.GEMINI, aiModel = "models/gemini-2.5-pro"),
            apiKey = "gm-key"
        )

        assertTrue(outcome is AiTranslationOutcome.Success)
        assertEquals("Bản dịch Pro", (outcome as AiTranslationOutcome.Success).translatedText)

        val requestJson = Json.parseToJsonElement(capturedBodyText!!).jsonObject
        val generationConfig = requestJson["generationConfig"]!!.jsonObject
        assertNull(generationConfig["thinkingConfig"])
    }

    private fun throwingBody(error: IOException, onClose: () -> Unit): ResponseBody {
        return object : ResponseBody() {
            override fun contentType() = "application/json".toMediaType()
            override fun contentLength() = -1L
            override fun source(): BufferedSource {
                val failingSource = object : Source {
                    override fun read(sink: Buffer, byteCount: Long): Long {
                        throw error
                    }

                    override fun timeout(): Timeout = Timeout.NONE
                    override fun close() {
                        onClose()
                    }
                }
                return failingSource.buffer()
            }
        }
    }

    private fun clientWithInterceptor(handler: (Interceptor.Chain) -> Response): AiTranslationClient {
        val okHttp = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain -> handler(chain) })
            .build()
        return AiTranslationClient(okHttp)
    }

    private fun jsonResponse(request: Request, code: Int, body: String): Response {
        return Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message(if (code == 200) "OK" else "Error")
            .body(body.toResponseBody("application/json".toMediaType()))
            .build()
    }
}

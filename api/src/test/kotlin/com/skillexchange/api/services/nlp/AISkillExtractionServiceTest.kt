package com.skillexchange.api.services.nlp

import io.ktor.client.plugins.HttpTimeout
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.request.header
import io.ktor.server.request.receiveText
import io.ktor.server.response.respondText
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AISkillExtractionServiceTest {

    private fun geminiSuccessBody(skillsJson: String = """[{"name":"Kotlin","category":"Lập trình","type":"HAVE","proficiency_level":4,"confidence":0.95,"evidence":"3 năm Android"}]"""): String {
        val innerJson = """{"profile_summary":"Lập trình viên Android","skills":$skillsJson}"""
        val escapedInner = Json.encodeToString(kotlinx.serialization.serializer<String>(), innerJson)
        return """{"candidates":[{"content":{"parts":[{"text":$escapedInner}]}}]}"""
    }

    private fun fakeBatchResolver(items: List<Pair<String, String>>): Map<String, ResolvedSkillInfo> {
        val map = LinkedHashMap<String, ResolvedSkillInfo>()
        items.forEachIndexed { idx, (name, cat) ->
            val key = name.trim().lowercase()
            if (!map.containsKey(key)) {
                map[key] = ResolvedSkillInfo(
                    id = idx + 1,
                    name = name.trim(),
                    categoryId = 1,
                    categoryName = cat
                )
            }
        }
        return map
    }

    @Test
    fun `gemini-4-hydrogen sends thinkingLevel low and systemInstruction`() = testApplication {
        var capturedBody: String? = null
        var capturedKey: String? = null

        application {
            routing {
                post("/v1beta/models/{model}:generateContent") {
                    capturedKey = call.request.header("x-goog-api-key")
                    capturedBody = call.receiveText()
                    call.respondText(geminiSuccessBody(), ContentType.Application.Json, HttpStatusCode.OK)
                }
            }
        }

        val client = createClient { install(HttpTimeout) }
        val service = AISkillExtractionService(
            httpClient = client,
            apiKeysProvider = { listOf("key-primary") },
            primaryModelProvider = { "gemini-4-hydrogen" },
            fallbackModelsProvider = { listOf("gemini-3.8-flash", "gemini-3.1-flash-lite") },
            thinkingLevelProvider = { "low" },
            batchSkillResolver = ::fakeBatchResolver,
            geminiBaseUrl = ""
        )

        val result = service.extractSkillsFromText("Mình có 3 năm kinh nghiệm Kotlin Android")

        assertEquals("key-primary", capturedKey)
        assertEquals(1, result.skills.size)
        assertEquals("Kotlin", result.skills.first().skillName)
        assertEquals(4, result.skills.first().suggestedLevel)

        val root = Json.parseToJsonElement(capturedBody!!).jsonObject
        assertNotNull(root["systemInstruction"], "Phải tách prompt vào systemInstruction")
        val genConfig = root["generationConfig"]!!.jsonObject
        assertEquals("application/json", genConfig["responseMimeType"]!!.jsonPrimitive.content)
        val thinkingConfig = genConfig["thinkingConfig"]!!.jsonObject
        assertEquals("low", thinkingConfig["thinkingLevel"]!!.jsonPrimitive.content)
    }

    @Test
    fun `sticky key and 429 cooldown reduces subsequent requests from 3 calls to 1 call`() = testApplication {
        val receivedCalls = mutableListOf<Pair<String, String>>()

        application {
            routing {
                post("/v1beta/models/{model}:generateContent") {
                    val model = call.parameters["model"] ?: ""
                    val key = call.request.header("x-goog-api-key") ?: ""
                    receivedCalls.add(model to key)
                    if (key == "key-3") {
                        call.respondText(geminiSuccessBody(), ContentType.Application.Json, HttpStatusCode.OK)
                    } else {
                        call.respondText(
                            """{"error":{"code":429,"status":"RESOURCE_EXHAUSTED","message":"Quota exceeded"}}""",
                            ContentType.Application.Json,
                            HttpStatusCode.TooManyRequests
                        )
                    }
                }
            }
        }

        val fakeNow = AtomicLong(1_000_000L)
        val client = createClient { install(HttpTimeout) }
        val service = AISkillExtractionService(
            httpClient = client,
            apiKeysProvider = { listOf("key-1", "key-2", "key-3") },
            primaryModelProvider = { "gemini-4-hydrogen" },
            fallbackModelsProvider = { listOf("gemini-3.8-flash", "gemini-3.1-flash-lite") },
            clock = { fakeNow.get() },
            batchSkillResolver = ::fakeBatchResolver,
            geminiBaseUrl = ""
        )

        // Lượt 1: lỗi 429 thuộc API key -> thử key-1 -> key-2 -> key-3 trên cùng gemini-4-hydrogen (3 lần)
        service.extractSkillsFromText("Kotlin developer")
        assertEquals(
            listOf("gemini-4-hydrogen" to "key-1", "gemini-4-hydrogen" to "key-2", "gemini-4-hydrogen" to "key-3"),
            receivedCalls
        )

        // Lượt 2 (trong thời gian cooldown): gọi thẳng key-3 trên gemini-4-hydrogen = ĐÚNG 1 lần gọi!
        receivedCalls.clear()
        fakeNow.addAndGet(5_000L)
        service.extractSkillsFromText("Python developer")
        assertEquals(listOf("gemini-4-hydrogen" to "key-3"), receivedCalls)
    }

    @Test
    fun `HTTP 503 switches straight to fallback model without retrying other keys on overloaded model`() = testApplication {
        val receivedCalls = mutableListOf<Pair<String, String>>()

        application {
            routing {
                post("/v1beta/models/{model}:generateContent") {
                    val model = call.parameters["model"] ?: ""
                    val key = call.request.header("x-goog-api-key") ?: ""
                    receivedCalls.add(model to key)
                    if (model == "gemini-4-hydrogen") {
                        call.respondText(
                            """{"error":{"code":503,"status":"UNAVAILABLE","message":"High demand"}}""",
                            ContentType.Application.Json,
                            HttpStatusCode.ServiceUnavailable
                        )
                    } else {
                        call.respondText(geminiSuccessBody(), ContentType.Application.Json, HttpStatusCode.OK)
                    }
                }
            }
        }

        val fakeNow = AtomicLong(1_500_000L)
        val client = createClient { install(HttpTimeout) }
        val service = AISkillExtractionService(
            httpClient = client,
            apiKeysProvider = { listOf("key-1", "key-2", "key-3") },
            primaryModelProvider = { "gemini-4-hydrogen" },
            fallbackModelsProvider = { listOf("gemini-3.8-flash", "gemini-3.1-flash-lite") },
            clock = { fakeNow.get() },
            batchSkillResolver = ::fakeBatchResolver,
            geminiBaseUrl = ""
        )

        // Lượt 1: gemini-4-hydrogen 503 ở key-1 -> nhảy thẳng sang gemini-3.8-flash ở key-1 (CHỈ 2 call, KHÔNG thử key-2/key-3)
        service.extractSkillsFromText("Kotlin developer")
        assertEquals(
            listOf("gemini-4-hydrogen" to "key-1", "gemini-3.8-flash" to "key-1"),
            receivedCalls
        )

        // Lượt 2 (sau 10s, trong 45s cooldown của 4-hydrogen): gọi thẳng gemini-3.8-flash (CHỈ 1 call)
        receivedCalls.clear()
        fakeNow.addAndGet(10_000L)
        service.extractSkillsFromText("Python developer")
        assertEquals(listOf("gemini-3.8-flash" to "key-1"), receivedCalls)
    }

    @Test
    fun `HTTP 400 fails fast with a single call without retrying other keys or models`() = testApplication {
        var callCount = 0

        application {
            routing {
                post("/v1beta/models/{model}:generateContent") {
                    callCount++
                    call.respondText(
                        """{"error":{"code":400,"status":"INVALID_ARGUMENT","message":"Unsupported file"}}""",
                        ContentType.Application.Json,
                        HttpStatusCode.BadRequest
                    )
                }
            }
        }

        val client = createClient { install(HttpTimeout) }
        val service = AISkillExtractionService(
            httpClient = client,
            apiKeysProvider = { listOf("key-1", "key-2", "key-3") },
            primaryModelProvider = { "gemini-4-hydrogen" },
            fallbackModelsProvider = { listOf("gemini-3.8-flash", "gemini-3.1-flash-lite") },
            batchSkillResolver = ::fakeBatchResolver,
            geminiBaseUrl = ""
        )

        assertFailsWith<RuntimeException> {
            service.extractSkillsFromText("Invalid payload test")
        }
        assertEquals(1, callCount, "HTTP 400 phải fail-fast sau đúng 1 lần gọi")
    }

    @Test
    fun `HTTP 503 plus 404 falls back to third model gemini-3_1-flash-lite and cools down broken models`() = testApplication {
        val calledModels = mutableListOf<String>()

        application {
            routing {
                post("/v1beta/models/{model}:generateContent") {
                    val model = call.parameters["model"] ?: ""
                    calledModels.add(model)
                    when (model) {
                        "gemini-4-hydrogen" -> call.respondText(
                            """{"error":{"code":503,"status":"UNAVAILABLE","message":"Overloaded"}}""",
                            ContentType.Application.Json,
                            HttpStatusCode.ServiceUnavailable
                        )
                        "gemini-3.8-flash" -> call.respondText(
                            """{"error":{"code":404,"status":"NOT_FOUND","message":"Model not found"}}""",
                            ContentType.Application.Json,
                            HttpStatusCode.NotFound
                        )
                        else -> call.respondText(geminiSuccessBody(), ContentType.Application.Json, HttpStatusCode.OK)
                    }
                }
            }
        }

        val fakeNow = AtomicLong(2_000_000L)
        val client = createClient { install(HttpTimeout) }
        val service = AISkillExtractionService(
            httpClient = client,
            apiKeysProvider = { listOf("key-1", "key-2", "key-3") },
            primaryModelProvider = { "gemini-4-hydrogen" },
            fallbackModelsProvider = { listOf("gemini-3.8-flash", "gemini-3.1-flash-lite") },
            clock = { fakeNow.get() },
            batchSkillResolver = ::fakeBatchResolver,
            geminiBaseUrl = ""
        )

        service.extractSkillsFromText("Test 1")
        assertEquals(listOf("gemini-4-hydrogen", "gemini-3.8-flash", "gemini-3.1-flash-lite"), calledModels)

        calledModels.clear()
        fakeNow.addAndGet(10_000L)
        service.extractSkillsFromText("Test 2")
        assertEquals(listOf("gemini-3.1-flash-lite"), calledModels)
    }

    @Test
    fun `all models returning 503 calls each model once across keys and throws friendly Vietnamese error`() = testApplication {
        val receivedCalls = mutableListOf<Pair<String, String>>()

        application {
            routing {
                post("/v1beta/models/{model}:generateContent") {
                    val model = call.parameters["model"] ?: ""
                    val key = call.request.header("x-goog-api-key") ?: ""
                    receivedCalls.add(model to key)
                    call.respondText(
                        """{"error":{"code":503,"status":"UNAVAILABLE","message":"High demand"}}""",
                        ContentType.Application.Json,
                        HttpStatusCode.ServiceUnavailable
                    )
                }
            }
        }

        val fakeNow = AtomicLong(3_000_000L)
        val client = createClient { install(HttpTimeout) }
        val service = AISkillExtractionService(
            httpClient = client,
            apiKeysProvider = { listOf("key-1", "key-2", "key-3") },
            primaryModelProvider = { "gemini-4-hydrogen" },
            fallbackModelsProvider = { listOf("gemini-3.8-flash", "gemini-3.1-flash-lite") },
            clock = { fakeNow.get() },
            batchSkillResolver = ::fakeBatchResolver,
            geminiBaseUrl = ""
        )

        val ex = assertFailsWith<AISkillExtractionService.AIServiceTemporaryException> {
            service.extractSkillsFromText("CV content")
        }
        assertTrue(ex.message!!.contains("quá tải"))
        assertFalse(ex.message!!.contains("generativelanguage.googleapis.com"))
        // Mỗi model chỉ gọi 1 lần trên key-1 (3 lần thay vì 9 lần!)
        assertEquals(
            listOf(
                "gemini-4-hydrogen" to "key-1",
                "gemini-3.8-flash" to "key-1",
                "gemini-3.1-flash-lite" to "key-1"
            ),
            receivedCalls
        )
    }

    @Test
    fun `txt file is sent as plain text without base64 inlineData and deduplicates skills`() = testApplication {
        var capturedBody: String? = null
        val dupSkillsJson = """
            [
                {"name":"Kotlin","category":"Lập trình","type":"HAVE","proficiency_level":3,"confidence":0.8,"evidence":"CV"},
                {"name":"kotlin","category":"Lập trình","type":"HAVE","proficiency_level":4,"confidence":0.95,"evidence":"3 năm Kotlin"}
            ]
        """.trimIndent()

        application {
            routing {
                post("/v1beta/models/{model}:generateContent") {
                    capturedBody = call.receiveText()
                    call.respondText(geminiSuccessBody(dupSkillsJson), ContentType.Application.Json, HttpStatusCode.OK)
                }
            }
        }

        val client = createClient { install(HttpTimeout) }
        val service = AISkillExtractionService(
            httpClient = client,
            apiKeysProvider = { listOf("key-1") },
            primaryModelProvider = { "gemini-4-hydrogen" },
            batchSkillResolver = ::fakeBatchResolver,
            geminiBaseUrl = ""
        )

        val result = service.extractSkillsFromMultimodal(
            fileBytes = "Kinh nghiệm 3 năm lập trình Kotlin".toByteArray(Charsets.UTF_8),
            mimeType = "text/plain",
            fileName = "cv.txt"
        )

        val root = Json.parseToJsonElement(capturedBody!!).jsonObject
        val parts = root["contents"]!!.jsonArray[0].jsonObject["parts"]!!.jsonArray
        assertNull(parts[0].jsonObject["inlineData"], "File .txt phải gửi dạng plain text thay vì inlineData Base64")
        assertTrue(parts[0].jsonObject["text"]!!.jsonPrimitive.content.contains("Kinh nghiệm 3 năm lập trình Kotlin"))

        // Khử trùng kỹ năng trùng skillId và giữ confidence cao nhất (0.95)
        assertEquals(1, result.skills.size)
        assertEquals(0.95, result.skills.first().confidence)
        assertEquals(4, result.skills.first().suggestedLevel)
    }
}

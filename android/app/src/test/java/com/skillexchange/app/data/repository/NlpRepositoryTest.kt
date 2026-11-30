package com.skillexchange.app.data.repository

import com.skillexchange.app.core.security.TokenManager
import com.skillexchange.app.data.remote.nlp.NlpRemoteDataSource
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class NlpRepositoryTest {

    private fun createMockClient(statusCode: HttpStatusCode, responseJson: String): HttpClient {
        return HttpClient(MockEngine) {
            expectSuccess = true
            install(ContentNegotiation) {
                json(Json { ignoreUnknownKeys = true })
            }
            engine {
                addHandler {
                    respond(
                        content = responseJson,
                        status = statusCode,
                        headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
                    )
                }
            }
        }
    }

    private val sampleSkillsResponseJson = """
    {
        "success": true,
        "data": [
            {
                "skillId": 1,
                "skillName": "Kotlin",
                "categoryId": 1,
                "categoryName": "Lập trình & Công nghệ",
                "confidence": 1.0,
                "matchType": "EXACT",
                "matchedTerm": "Kotlin"
            },
            {
                "skillId": 2,
                "skillName": "Figma",
                "categoryId": 2,
                "categoryName": "Thiết kế & Đồ họa",
                "confidence": 0.9,
                "matchType": "ALIAS",
                "matchedTerm": "UI UX"
            }
        ]
    }
    """.trimIndent()

    @Test
    fun extractSkills_Success_ReturnsSkillList() = runTest {
        val client = createMockClient(HttpStatusCode.OK, sampleSkillsResponseJson)
        val tokenManager = TokenManager(null).apply { saveAccessToken("test_token") }
        val repo = NlpRepositoryImpl(NlpRemoteDataSource(client), tokenManager)

        val result = repo.extractSkills("Tôi biết lập trình Kotlin và thiết kế UI UX")

        assertTrue(result.isSuccess)
        val skills = result.getOrNull()
        assertNotNull(skills)
        assertEquals(2, skills?.size)
        assertEquals("Kotlin", skills?.first()?.skillName)
        assertEquals(1.0, skills?.first()?.confidence ?: 0.0, 0.01)
        assertEquals("Figma", skills?.last()?.skillName)
    }

    @Test
    fun extractSkills_NotLoggedIn_ReturnsFailure() = runTest {
        val client = createMockClient(HttpStatusCode.OK, sampleSkillsResponseJson)
        val tokenManager = TokenManager(null) // no token
        val repo = NlpRepositoryImpl(NlpRemoteDataSource(client), tokenManager)

        val result = repo.extractSkills("Bio text")

        assertTrue(result.isFailure)
    }

    @Test
    fun extractSkillsFromDocument_Success_ReturnsSkillList() = runTest {
        val client = createMockClient(HttpStatusCode.OK, sampleSkillsResponseJson)
        val tokenManager = TokenManager(null).apply { saveAccessToken("test_token") }
        val repo = NlpRepositoryImpl(NlpRemoteDataSource(client), tokenManager)

        val fileBytes = "CV: Kinh nghiệm làm việc với Kotlin".toByteArray(Charsets.UTF_8)
        val result = repo.extractSkillsFromDocument(fileBytes, "cv.txt")

        assertTrue(result.isSuccess)
        assertEquals(2, result.getOrNull()?.size)
    }

    @Test
    fun extractSkillsFromDocument_ErrorResponse_ParsesErrorMessage() = runTest {
        val errorJson = """{"success":false,"status":422,"code":"TEXT_TOO_LONG","message":"Văn bản trong tài liệu vượt quá 10.000 ký tự"}"""
        val client = createMockClient(HttpStatusCode.UnprocessableEntity, errorJson)
        val tokenManager = TokenManager(null).apply { saveAccessToken("test_token") }
        val repo = NlpRepositoryImpl(NlpRemoteDataSource(client), tokenManager)

        val fileBytes = ByteArray(100)
        val result = repo.extractSkillsFromDocument(fileBytes, "cv.txt")

        assertTrue(result.isFailure)
        assertEquals("Văn bản trong tài liệu vượt quá 10.000 ký tự", result.exceptionOrNull()?.message)
    }

    @Test
    fun extractSkillsFromDocumentWithWarning_PreservesWarningAndInfersPdfMimeType() = runTest {
        val responseWithWarningJson = """
        {
            "success": true,
            "data": [
                {
                    "skillId": 1,
                    "skillName": "Kotlin",
                    "categoryId": 1,
                    "categoryName": "Lập trình & Công nghệ",
                    "confidence": 1.0,
                    "matchType": "EXACT",
                    "matchedTerm": "Kotlin"
                }
            ],
            "warning": "Tài liệu dài hơn 10.000 ký tự",
            "profileSummary": "Lập trình viên đam mê công nghệ"
        }
        """.trimIndent()
        val client = createMockClient(HttpStatusCode.OK, responseWithWarningJson)
        val tokenManager = TokenManager(null).apply { saveAccessToken("test_token") }
        val repo = NlpRepositoryImpl(NlpRemoteDataSource(client), tokenManager)

        assertEquals("application/pdf", NlpRemoteDataSource.inferMimeType("cv_2026.PDF"))
        assertEquals("text/markdown", NlpRemoteDataSource.inferMimeType("notes.md"))
        assertEquals("text/plain", NlpRemoteDataSource.inferMimeType("bio.txt"))
        assertEquals("image/png", NlpRemoteDataSource.inferMimeType("cert.png"))
        assertEquals("image/jpeg", NlpRemoteDataSource.inferMimeType("photo.jpg"))

        val result = repo.extractSkillsFromDocumentWithWarning("%PDF-1.4".toByteArray(), "cv_2026.pdf")
        assertTrue(result.isSuccess)
        assertEquals(1, result.getOrNull()?.skills?.size)
        assertEquals("Tài liệu dài hơn 10.000 ký tự", result.getOrNull()?.warning)
        assertEquals("Lập trình viên đam mê công nghệ", result.getOrNull()?.profileSummary)
    }

    @Test
    fun extractSkillsWithResult_PreservesWarningAndDoesNotDuplicateAuthHeader() = runTest {
        val capturedAuthHeaders = mutableListOf<List<String>>()
        val responseJson = """
        {
            "success": true,
            "data": [
                {
                    "skillId": 1,
                    "skillName": "Kotlin",
                    "categoryId": 1,
                    "categoryName": "Lập trình",
                    "confidence": 0.9,
                    "matchType": "AI_EXTRACTION",
                    "matchedTerm": "Kotlin",
                    "suggestedLevel": 4
                }
            ],
            "warning": "Đang xử lý ở chế độ ngoại tuyến.",
            "profileSummary": "Kỹ sư di động"
        }
        """.trimIndent()

        val client = HttpClient(MockEngine) {
            install(ContentNegotiation) {
                json(Json { ignoreUnknownKeys = true })
            }
            engine {
                addHandler { request ->
                    capturedAuthHeaders.add(request.headers.getAll(HttpHeaders.Authorization).orEmpty())
                    respond(
                        content = responseJson,
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
                    )
                }
            }
        }

        val tokenManager = TokenManager(null).apply { saveAccessToken("test_token") }
        val repo = NlpRepositoryImpl(NlpRemoteDataSource(client), tokenManager)

        val result = repo.extractSkillsWithResult("Mình làm Android Kotlin 3 năm")
        assertTrue(result.isSuccess)
        val doc = result.getOrNull()!!
        assertEquals(1, doc.skills.size)
        assertEquals(4, doc.skills.first().suggestedLevel)
        assertEquals("Đang xử lý ở chế độ ngoại tuyến.", doc.warning)
        assertEquals("Kỹ sư di động", doc.profileSummary)
        // Không gắn thủ công Authorization ở NlpRepositoryImpl (để Ktor Auth plugin xử lý)
        assertEquals(listOf(emptyList<String>()), capturedAuthHeaders)
    }
}

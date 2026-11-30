package com.skillexchange.api.services.nlp

import com.skillexchange.api.config.EnvLoader
import com.skillexchange.api.models.db.SkillCategoriesTable
import com.skillexchange.api.models.db.SkillsTable
import com.skillexchange.api.models.nlp.ExtractedSkillDto
import io.ktor.client.HttpClient
import io.ktor.client.plugins.timeout
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.jetbrains.exposed.sql.insert
import org.jetbrains.exposed.sql.lowerCase
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.transactions.transaction
import org.slf4j.LoggerFactory
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

@Serializable
data class AISkillRawItem(
    val name: String,
    val category: String? = "Khác",
    val type: String? = "HAVE",
    val proficiency_level: Int? = 2,
    val confidence: Double? = 1.0,
    val evidence: String? = null
)

@Serializable
data class AISkillRawResponse(
    val profile_summary: String? = null,
    val skills: List<AISkillRawItem> = emptyList()
)

data class AIExtractionResult(
    val profileSummary: String?,
    val skills: List<ExtractedSkillDto>,
    val warning: String? = null
)

// Giữ lại typealias để đảm bảo tương thích ngược nếu có module cũ gọi
typealias GeminiSkillRawItem = AISkillRawItem
typealias GeminiSkillRawResponse = AISkillRawResponse
typealias GeminiExtractionResult = AIExtractionResult

data class ResolvedSkillInfo(
    val id: Int,
    val name: String,
    val categoryId: Int,
    val categoryName: String
)

class AISkillExtractionService(
    private val httpClient: HttpClient,
    private val apiKeysProvider: () -> List<String> = {
        listOf(
            EnvLoader.get("GEMINI_API_KEY", ""),
            EnvLoader.get("GEMINI_API_KEY_1", ""),
            EnvLoader.get("GEMINI_API_KEY_2", "")
        ).map { it.trim() }.filter { it.isNotBlank() }
    },
    private val primaryModelProvider: () -> String = {
        EnvLoader.get("GEMINI_MODEL", "gemini-4-hydrogen").ifBlank { "gemini-4-hydrogen" }
    },
    private val fallbackModelsProvider: () -> List<String> = {
        val multi = EnvLoader.get("GEMINI_FALLBACK_MODELS", "")
            .split(',')
            .map { it.trim() }
            .filter { it.isNotBlank() }
        if (multi.isNotEmpty()) {
            multi
        } else {
            val single = EnvLoader.get("GEMINI_FALLBACK_MODEL", "").trim()
            buildList {
                if (single.isNotBlank()) add(single)
                add("gemini-3.8-flash")
                add("gemini-3.1-flash-lite")
            }.distinct()
        }
    },
    private val thinkingLevelProvider: () -> String = {
        EnvLoader.get("GEMINI_THINKING_LEVEL", "low").trim().lowercase().ifBlank { "low" }
    },
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val batchSkillResolver: ((List<Pair<String, String>>) -> Map<String, ResolvedSkillInfo>)? = null,
    private val geminiBaseUrl: String = "https://generativelanguage.googleapis.com"
) {
    private val logger = LoggerFactory.getLogger(AISkillExtractionService::class.java)

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        prettyPrint = false
    }

    private val primaryModel: String
        get() = primaryModelProvider()

    private val fallbackModels: List<String>
        get() = fallbackModelsProvider()

    private val thinkingLevel: String
        get() = thinkingLevelProvider().takeIf { it in VALID_THINKING_LEVELS } ?: "low"

    // Hỗ trợ tối đa 3 API key (1 chính + 2 dự phòng) đọc từ biến môi trường / .env
    private val apiKeys: List<String>
        get() = apiKeysProvider()

    // ─── SMART KEY & MODEL HEALTH TRACKING ────────────────────────────────────
    // Ghi nhớ key đang hoạt động tốt để tránh lặp lại các key đang hết quota ở mọi request
    private val preferredKeyIndex = AtomicInteger(0)
    private val keyCooldownUntil = ConcurrentHashMap<Int, Long>()
    private val modelCooldownUntil = ConcurrentHashMap<String, Long>()

    private class GeminiHttpException(
        val statusCode: Int,
        val model: String,
        val responseBody: String
    ) : RuntimeException("AI Model [$model] trả về HTTP $statusCode: $responseBody")

    class AIServiceTemporaryException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

    // ─── IN-MEMORY TAXONOMY CACHE ─────────────────────────────────────────────
    // Lưu trữ nhóm kỹ năng -> danh sách tên kỹ năng, cùng bộ nhớ ánh xạ ResolvedSkillInfo để tra cứu O(1)
    private val taxonomyCache = ConcurrentHashMap<String, MutableSet<String>>()
    private val categoryIdCache = ConcurrentHashMap<String, Int>()
    private val skillIdCache = ConcurrentHashMap<String, Int>()
    private val skillInfoCache = ConcurrentHashMap<String, ResolvedSkillInfo>()

    @Volatile
    private var isTaxonomyInitialized = false

    companion object {
        private val VALID_THINKING_LEVELS = setOf("low", "medium", "high", "xhigh")
        private const val TEXT_REQUEST_TIMEOUT_MS = 20_000L
        private const val MULTIMODAL_REQUEST_TIMEOUT_MS = 45_000L
        private const val CONNECT_TIMEOUT_MS = 10_000L
        private const val QUOTA_COOLDOWN_MS = 120_000L          // 2 phút khi key bị 429 / hết quota
        private const val AUTH_ERROR_COOLDOWN_MS = 600_000L     // 10 phút khi key sai / bị từ chối (401/403)
        private const val MODEL_NOT_FOUND_COOLDOWN_MS = 600_000L // 10 phút khi model trả 404
        private const val MODEL_OVERLOAD_COOLDOWN_MS = 45_000L  // 45 giây khi model 503 quá tải hoặc timeout
    }

    private fun ensureTaxonomyLoaded() {
        if (isTaxonomyInitialized) return
        synchronized(this) {
            if (isTaxonomyInitialized) return
            try {
                transaction {
                    val categories = SkillCategoriesTable.selectAll().toList()
                    for (cat in categories) {
                        val catId = cat[SkillCategoriesTable.id]
                        val catName = cat[SkillCategoriesTable.name]
                        categoryIdCache[catName.lowercase()] = catId
                        taxonomyCache.computeIfAbsent(catName) { ConcurrentHashMap.newKeySet() }
                    }

                    val skills = (SkillsTable innerJoin SkillCategoriesTable).selectAll().toList()
                    for (row in skills) {
                        val skillId = row[SkillsTable.id]
                        val skillName = row[SkillsTable.name]
                        val catId = row[SkillsTable.categoryId]
                        val catName = row[SkillCategoriesTable.name]
                        val key = skillName.lowercase()
                        skillIdCache[key] = skillId
                        skillInfoCache[key] = ResolvedSkillInfo(
                            id = skillId,
                            name = skillName,
                            categoryId = catId,
                            categoryName = catName
                        )
                        taxonomyCache.computeIfAbsent(catName) { ConcurrentHashMap.newKeySet() }.add(skillName)
                    }
                }
                isTaxonomyInitialized = true
            } catch (_: Exception) {
                // Nếu DB tạm thời chưa sẵn sàng, sẽ thử lại ở lượt sau
            }
        }
    }

    private fun formatTaxonomyForPrompt(): String {
        ensureTaxonomyLoaded()
        if (taxonomyCache.isEmpty()) return ""
        val sb = StringBuilder("Danh mục nhóm kỹ năng và kỹ năng hiện có trong cơ sở dữ liệu hệ thống:\n")
        for ((catName, skills) in taxonomyCache) {
            sb.append("- Nhóm \"").append(catName).append("\": ")
            if (skills.isEmpty()) {
                sb.append("(chưa có kỹ năng cụ thể)")
            } else {
                sb.append(skills.joinToString(", "))
            }
            sb.append("\n")
        }
        return sb.toString()
    }

    private fun buildSystemPrompt(): String {
        val taxonomy = formatTaxonomyForPrompt()
        return """
            Bạn là chuyên gia phân tích kỹ năng và đánh giá hồ sơ năng lực của nền tảng SkillExchange.
            Nhiệm vụ của bạn là đọc kỹ tài liệu, hình ảnh chứng chỉ/bằng cấp/CV hoặc nội dung bio được cung cấp.

            $taxonomy

            Quy tắc trích xuất và phân loại bắt buộc:
            1. ƯU TIÊN CHUẨN HÓA VỚI DATABASE:
               - Nếu kỹ năng trong tài liệu/ảnh tương đương hoặc là biến thể của kỹ năng đã có trong danh mục trên (ví dụ: 'ReactJS', 'React Native' -> 'React'; 'Python 3', 'Python Programming' -> 'Python'), hãy CHUẨN HÓA về đúng tên kỹ năng và nhóm có sẵn trong danh mục.
            2. PHÁT HIỆN KỸ NĂNG MỚI:
               - Nếu người dùng có kỹ năng chưa xuất hiện trong danh mục trên:
                 + Đặt tên kỹ năng rõ ràng, chuẩn hóa (Title Case, ngắn gọn, ví dụ: 'Thiết kế vi mạch', 'Sơ cứu', 'Dịch vụ khách hàng').
                 + Xem xét kỹ năng đó có thuộc về nhóm kỹ năng nào đã có sẵn ở trên không. Nếu có, hãy dùng đúng tên nhóm đó.
                 + Nếu không thuộc bất kỳ nhóm nào đã có, hãy đề xuất một tên nhóm kỹ năng mới ngắn gọn, phù hợp (ví dụ: 'Cơ khí & Chế tạo', 'Hàng không & Vận tải', 'Y tế & Cấp cứu').
            3. Xác định rõ loại kỹ năng: 'HAVE' (kỹ năng ứng viên đã có, đã làm, có chứng chỉ) hoặc 'WANT' (kỹ năng ứng viên ghi rõ muốn học, tìm kiếm, trao đổi).
            4. Đánh giá mức độ thành thạo từ 1 đến 5 (1: Mới bắt đầu, 2: Cơ bản, 3: Khá, 4: Thành thạo, 5: Chuyên gia).
            5. Tóm tắt ngắn gọn hồ sơ năng lực (profile_summary) không quá 3 câu bằng tiếng Việt.

            Trả về kết quả dưới dạng JSON tuân thủ đúng responseSchema.
        """.trimIndent()
    }

    private fun supportsThinkingLevel(model: String): Boolean {
        val lower = model.trim().lowercase()
        return lower.startsWith("gemini-4") || lower.startsWith("gemini-3")
    }

    internal fun buildGenerationConfig(model: String = primaryModel): JsonObject {
        return buildJsonObject {
            put("temperature", 0.1)
            put("maxOutputTokens", 4096)
            if (supportsThinkingLevel(model)) {
                put("thinkingConfig", buildJsonObject {
                    put("thinkingLevel", thinkingLevel)
                })
            }
            put("responseMimeType", "application/json")
            put("responseSchema", buildJsonObject {
                put("type", "OBJECT")
                put("properties", buildJsonObject {
                    put("profile_summary", buildJsonObject {
                        put("type", "STRING")
                        put(
                            "description",
                            "Tóm tắt ngắn gọn năng lực chuyên môn hoặc giới thiệu bản thân từ nội dung cung cấp (tối đa 3 câu)."
                        )
                    })
                    put("skills", buildJsonObject {
                        put("type", "ARRAY")
                        put(
                            "description",
                            "Danh sách các kỹ năng được trích xuất từ tài liệu, ảnh chứng chỉ/CV hoặc bio."
                        )
                        put("items", buildJsonObject {
                            put("type", "OBJECT")
                            put("properties", buildJsonObject {
                                put("name", buildJsonObject {
                                    put("type", "STRING")
                                    put(
                                        "description",
                                        "Tên kỹ năng chuẩn hóa (ví dụ: Kotlin, Python, Thiết kế UI/UX, Tiếng Nhật, Sơ cứu & cấp cứu, v.v.)"
                                    )
                                })
                                put("category", buildJsonObject {
                                    put("type", "STRING")
                                    put(
                                        "description",
                                        "Nhóm kỹ năng tương ứng (ưu tiên nhóm có sẵn hoặc nhóm mới đề xuất)"
                                    )
                                })
                                put("type", buildJsonObject {
                                    put("type", "STRING")
                                    put("enum", buildJsonArray {
                                        add("HAVE")
                                        add("WANT")
                                    })
                                    put(
                                        "description",
                                        "HAVE nếu là kỹ năng người dùng đã có; WANT nếu là kỹ năng muốn học"
                                    )
                                })
                                put("proficiency_level", buildJsonObject {
                                    put("type", "INTEGER")
                                    put("description", "Mức độ thành thạo từ 1 đến 5")
                                })
                                put("confidence", buildJsonObject {
                                    put("type", "NUMBER")
                                    put("description", "Độ tin cậy trích xuất từ 0.0 đến 1.0")
                                })
                                put("evidence", buildJsonObject {
                                    put("type", "STRING")
                                    put("description", "Bằng chứng hoặc từ khóa trong tài liệu cho kỹ năng này")
                                })
                            })
                            put("required", buildJsonArray {
                                add("name")
                                add("category")
                                add("type")
                                add("proficiency_level")
                                add("confidence")
                            })
                        })
                    })
                })
                put("required", buildJsonArray {
                    add("skills")
                })
            })
        }
    }

    private fun detectMimeType(fileBytes: ByteArray, mimeType: String, fileName: String): String {
        // Kiểm tra magic bytes nhận diện loại file thực tế
        if (fileBytes.size >= 3 && fileBytes[0] == 0xFF.toByte() && fileBytes[1] == 0xD8.toByte() && fileBytes[2] == 0xFF.toByte()) {
            return "image/jpeg"
        }
        if (fileBytes.size >= 8 && fileBytes[0] == 0x89.toByte() && fileBytes[1] == 0x50.toByte() && fileBytes[2] == 0x4E.toByte() && fileBytes[3] == 0x47.toByte()) {
            return "image/png"
        }
        if (fileBytes.size >= 4 && fileBytes[0] == 0x25.toByte() && fileBytes[1] == 0x50.toByte() && fileBytes[2] == 0x44.toByte() && fileBytes[3] == 0x46.toByte()) {
            return "application/pdf"
        }
        if (fileBytes.size >= 12 && fileBytes[0] == 0x52.toByte() && fileBytes[1] == 0x49.toByte() && fileBytes[2] == 0x46.toByte() && fileBytes[3] == 0x46.toByte() &&
            fileBytes[8] == 0x57.toByte() && fileBytes[9] == 0x45.toByte() && fileBytes[10] == 0x42.toByte() && fileBytes[11] == 0x50.toByte()
        ) {
            return "image/webp"
        }

        if (mimeType.startsWith("image/") || mimeType == "application/pdf" || mimeType == "text/plain") {
            return mimeType
        }

        val lower = fileName.lowercase()
        return when {
            lower.endsWith(".png") -> "image/png"
            lower.endsWith(".jpg") || lower.endsWith(".jpeg") -> "image/jpeg"
            lower.endsWith(".webp") -> "image/webp"
            lower.endsWith(".pdf") -> "application/pdf"
            lower.endsWith(".txt") || lower.endsWith(".md") -> "text/plain"
            else -> "image/jpeg"
        }
    }

    private fun buildTextRequestBody(
        text: String,
        model: String,
        systemPrompt: String,
        fileName: String? = null
    ): JsonObject {
        val userContent = if (fileName != null) {
            "[TÊN TỆP TẢI LÊN]: $fileName\n[NỘI DUNG TÀI LIỆU]:\n$text\n\nHãy phân tích kỹ lưỡng nội dung trên để trích xuất hồ sơ năng lực và danh sách kỹ năng."
        } else {
            "[NỘI DUNG BIO / GIỚI THIỆU BẢN THÂN CỦA ỨNG VIÊN]:\n$text"
        }
        return buildJsonObject {
            put("systemInstruction", buildJsonObject {
                put("parts", buildJsonArray {
                    add(buildJsonObject {
                        put("text", systemPrompt)
                    })
                })
            })
            put("contents", buildJsonArray {
                add(buildJsonObject {
                    put("parts", buildJsonArray {
                        add(buildJsonObject {
                            put("text", userContent)
                        })
                    })
                })
            })
            put("generationConfig", buildGenerationConfig(model))
        }
    }

    private fun buildMultimodalRequestBody(
        base64Data: String,
        normalizedMime: String,
        fileName: String,
        model: String,
        systemPrompt: String
    ): JsonObject {
        return buildJsonObject {
            put("systemInstruction", buildJsonObject {
                put("parts", buildJsonArray {
                    add(buildJsonObject {
                        put("text", systemPrompt)
                    })
                })
            })
            put("contents", buildJsonArray {
                add(buildJsonObject {
                    put("parts", buildJsonArray {
                        add(buildJsonObject {
                            put("inlineData", buildJsonObject {
                                put("mimeType", normalizedMime)
                                put("data", base64Data)
                            })
                        })
                        add(buildJsonObject {
                            put(
                                "text",
                                "[TÊN TỆP TẢI LÊN]: $fileName\nHãy phân tích kỹ lưỡng nội dung tệp trên để trích xuất hồ sơ năng lực và danh sách kỹ năng."
                            )
                        })
                    })
                })
            })
            put("generationConfig", buildGenerationConfig(model))
        }
    }

    private suspend fun callGeminiEndpoint(
        model: String,
        apiKey: String,
        serializedBody: String,
        requestTimeoutMs: Long
    ): Result<String> = runCatching {
        val url = "$geminiBaseUrl/v1beta/models/$model:generateContent"
        val response = httpClient.post(url) {
            contentType(ContentType.Application.Json)
            header("Accept", "application/json")
            header("x-goog-api-key", apiKey)
            timeout {
                requestTimeoutMillis = requestTimeoutMs
                connectTimeoutMillis = CONNECT_TIMEOUT_MS
                socketTimeoutMillis = requestTimeoutMs
            }
            setBody(serializedBody)
        }

        val responseText = response.bodyAsText()
        if (!response.status.isSuccess()) {
            throw GeminiHttpException(
                statusCode = response.status.value,
                model = model,
                responseBody = responseText
            )
        }
        responseText
    }

    private suspend fun callGeminiApiWithFallback(
        requestBodyBuilder: (model: String) -> String,
        requestTimeoutMs: Long
    ): String {
        val keys = apiKeys
        if (keys.isEmpty()) {
            throw IllegalStateException("Chưa cấu hình GEMINI_API_KEY trong file .env hoặc biến môi trường.")
        }

        val allModels = (listOf(primaryModel) + fallbackModels)
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinct()
        val now = clock()

        val activeModels = allModels.filter { m -> (modelCooldownUntil[m] ?: 0L) <= now }
        val modelsToTry = activeModels.ifEmpty {
            // Nếu mọi model đều đang tạm cooldown (vd do 503/timeout), chỉ thử lại duy nhất 1 model sắp hết cooldown nhất
            listOf(allModels.minBy { m -> modelCooldownUntil[m] ?: 0L })
        }

        val serializedByModel = HashMap<String, String>(allModels.size)
        var lastException: Throwable? = null
        var sawOverloadOrTimeout = false
        var sawQuotaError = false

        // Model làm vòng ngoài, Key làm vòng trong:
        // - Lỗi 503 / 404 / timeout là lỗi phía Model -> cooldown model và chuyển thẳng sang model dự phòng (KHÔNG đập tiếp sang key 1, 2).
        // - Lỗi 429 / 401 / 403 là lỗi phía API Key -> cooldown key và chuyển sang key tiếp theo trên cùng model.
        for (model in modelsToTry) {
            val startIdx = Math.floorMod(preferredKeyIndex.get(), keys.size)
            val orderedKeyIndices = (0 until keys.size).map { (startIdx + it) % keys.size }
            val activeKeyIndices = orderedKeyIndices.filter { idx ->
                (keyCooldownUntil[idx] ?: 0L) <= clock()
            }.ifEmpty {
                listOf(orderedKeyIndices.minBy { idx -> keyCooldownUntil[idx] ?: 0L })
            }

            val serializedBody = serializedByModel.getOrPut(model) { requestBodyBuilder(model) }

            for (keyIndex in activeKeyIndices) {
                val key = keys[keyIndex]
                val keyLabel = if (keyIndex == 0) "chính (GEMINI_API_KEY)" else "dự phòng $keyIndex (GEMINI_API_KEY_$keyIndex)"
                logger.info("Gọi AI model [$model] (thinking=$thinkingLevel) qua key $keyLabel...")

                val res = callGeminiEndpoint(model, key, serializedBody, requestTimeoutMs)
                if (res.isSuccess) {
                    preferredKeyIndex.set(keyIndex)
                    keyCooldownUntil.remove(keyIndex)
                    modelCooldownUntil.remove(model)
                    return res.getOrThrow()
                }

                val error = res.exceptionOrNull()
                lastException = error
                val httpStatus = (error as? GeminiHttpException)?.statusCode
                val errMsg = error?.message ?: "Lỗi không xác định"
                logger.warn("AI model [$model] với key $keyLabel thất bại (HTTP=${httpStatus ?: "N/A"}): $errMsg")

                when {
                    // 400 Bad Request: lỗi payload/file, thử sang key hay model khác đều vô ích -> dừng ngay
                    httpStatus == 400 -> {
                        throw error ?: RuntimeException("Dữ liệu gửi lên AI không hợp lệ.")
                    }
                    // 401/403: key không hợp lệ hoặc bị khóa -> cooldown key này và thử key kế tiếp trên cùng model
                    httpStatus == 401 || httpStatus == 403 -> {
                        keyCooldownUntil[keyIndex] = clock() + AUTH_ERROR_COOLDOWN_MS
                        continue
                    }
                    // 429 / Quota: key cạn hạn mức -> cooldown key này và thử key kế tiếp trên cùng model
                    httpStatus == 429 ||
                        errMsg.contains("quota", ignoreCase = true) ||
                        errMsg.contains("RESOURCE_EXHAUSTED", ignoreCase = true) -> {
                        sawQuotaError = true
                        keyCooldownUntil[keyIndex] = clock() + QUOTA_COOLDOWN_MS
                        logger.warn("Key $keyLabel bị giới hạn hạn mức (429). Đặt cooldown ${QUOTA_COOLDOWN_MS / 1000}s và chuyển key dự phòng.")
                        continue
                    }
                    // 404: model không tồn tại hoặc không hỗ trợ -> cooldown model 10 phút và nhảy ngay sang model dự phòng
                    httpStatus == 404 -> {
                        modelCooldownUntil[model] = clock() + MODEL_NOT_FOUND_COOLDOWN_MS
                        break
                    }
                    // 503 Overloaded: lỗi quá tải phía Google -> cooldown model 45s và nhảy ngay sang model dự phòng
                    httpStatus == 503 -> {
                        sawOverloadOrTimeout = true
                        modelCooldownUntil[model] = clock() + MODEL_OVERLOAD_COOLDOWN_MS
                        break
                    }
                    // Timeout (hoặc lỗi kết nối): model phản hồi quá lâu -> cooldown model 45s và nhảy ngay sang model dự phòng
                    errMsg.contains("timeout", ignoreCase = true) -> {
                        sawOverloadOrTimeout = true
                        modelCooldownUntil[model] = clock() + MODEL_OVERLOAD_COOLDOWN_MS
                        break
                    }
                    // Lỗi mạng/ngoại lệ không xác định khác: không lặp lại vô ích qua các key khác
                    else -> {
                        sawOverloadOrTimeout = true
                        break
                    }
                }
            }
        }

        val friendlyMessage = when {
            sawOverloadOrTimeout -> "Dịch vụ AI đang quá tải tạm thời. Vui lòng thử lại sau vài giây."
            sawQuotaError -> "Dịch vụ AI tạm thời hết hạn mức xử lý. Vui lòng thử lại sau ít phút."
            else -> lastException?.message ?: "Không thể kết nối dịch vụ AI. Vui lòng thử lại sau."
        }
        throw AIServiceTemporaryException(friendlyMessage, lastException)
    }

    private fun cleanJsonText(raw: String): String {
        var trimmed = raw.trim()
        if (trimmed.startsWith("```")) {
            val lines = trimmed.lines()
            if (lines.size >= 2) {
                val startIdx = if (lines.first().startsWith("```")) 1 else 0
                val endIdx = if (lines.last().trim() == "```") lines.size - 1 else lines.size
                trimmed = lines.subList(startIdx, endIdx).joinToString("\n").trim()
            }
        }
        return trimmed
    }

    private fun parseAIResponse(rawResponseJson: String): AISkillRawResponse {
        val root = json.parseToJsonElement(rawResponseJson).jsonObject
        val candidates = root["candidates"]?.jsonArray
            ?: throw IllegalStateException("AI không trả về kết quả (candidates rỗng)")
        if (candidates.isEmpty()) {
            throw IllegalStateException("AI không có ứng cử viên phản hồi")
        }
        val content = candidates[0].jsonObject["content"]?.jsonObject
            ?: throw IllegalStateException("Không tìm thấy content trong candidate")
        val parts = content["parts"]?.jsonArray
            ?: throw IllegalStateException("Không tìm thấy parts trong content")
        val textPart = parts.firstOrNull()?.jsonObject?.get("text")?.jsonPrimitive?.content
            ?: throw IllegalStateException("Không tìm thấy text trong parts")

        val cleaned = cleanJsonText(textPart)
        return json.decodeFromString<AISkillRawResponse>(cleaned)
    }

    private fun resolveSkillsBatch(items: List<Pair<String, String>>): Map<String, ResolvedSkillInfo> {
        if (items.isEmpty()) return emptyMap()
        if (batchSkillResolver != null) {
            return batchSkillResolver.invoke(items)
        }

        ensureTaxonomyLoaded()

        val resolvedMap = LinkedHashMap<String, ResolvedSkillInfo>()
        val missingItems = LinkedHashMap<String, Pair<String, String>>()

        // 1. Tra cứu trực tiếp từ RAM cache trước (0 DB query)
        for ((rawSkill, rawCat) in items) {
            val skillName = rawSkill.trim()
            if (skillName.isBlank()) continue
            val key = skillName.lowercase()
            val cached = skillInfoCache[key]
            if (cached != null) {
                resolvedMap[key] = cached
            } else if (!missingItems.containsKey(key)) {
                val categoryName = rawCat.trim().ifBlank { "Khác" }
                missingItems[key] = skillName to categoryName
            }
        }

        if (missingItems.isEmpty()) {
            return resolvedMap
        }

        // 2. Gom toàn bộ kỹ năng chưa có trong cache vào 1 transaction duy nhất
        try {
            transaction {
                for ((key, pair) in missingItems) {
                    val (skillName, categoryName) = pair

                    val existing = (SkillsTable innerJoin SkillCategoriesTable)
                        .selectAll()
                        .where { SkillsTable.name.lowerCase() eq key }
                        .firstOrNull()

                    if (existing != null) {
                        val sId = existing[SkillsTable.id]
                        val sName = existing[SkillsTable.name]
                        val cId = existing[SkillsTable.categoryId]
                        val cName = existing[SkillCategoriesTable.name]
                        val info = ResolvedSkillInfo(id = sId, name = sName, categoryId = cId, categoryName = cName)

                        skillIdCache[sName.lowercase()] = sId
                        categoryIdCache[cName.lowercase()] = cId
                        skillInfoCache[sName.lowercase()] = info
                        taxonomyCache.computeIfAbsent(cName) { ConcurrentHashMap.newKeySet() }.add(sName)
                        resolvedMap[key] = info
                        continue
                    }

                    val catKey = categoryName.lowercase()
                    val cachedCatId = categoryIdCache[catKey]
                    val (catId, finalCatName) = if (cachedCatId != null) {
                        val canonicalCatName = taxonomyCache.keys.firstOrNull { it.equals(categoryName, ignoreCase = true) }
                            ?: categoryName
                        cachedCatId to canonicalCatName
                    } else {
                        val existingCat = SkillCategoriesTable.selectAll()
                            .where { SkillCategoriesTable.name.lowerCase() eq catKey }
                            .firstOrNull()

                        if (existingCat != null) {
                            val existingCatId = existingCat[SkillCategoriesTable.id]
                            val existingCatName = existingCat[SkillCategoriesTable.name]
                            categoryIdCache[existingCatName.lowercase()] = existingCatId
                            taxonomyCache.computeIfAbsent(existingCatName) { ConcurrentHashMap.newKeySet() }
                            existingCatId to existingCatName
                        } else {
                            val newCatId = SkillCategoriesTable.insert {
                                it[name] = categoryName
                                it[icon] = ""
                                it[description] = "Tạo tự động từ trích xuất kỹ năng AI"
                            } get SkillCategoriesTable.id
                            categoryIdCache[catKey] = newCatId
                            taxonomyCache.computeIfAbsent(categoryName) { ConcurrentHashMap.newKeySet() }
                            newCatId to categoryName
                        }
                    }

                    val newSkillId = SkillsTable.insert {
                        it[name] = skillName
                        it[categoryId] = catId
                        it[description] = "Tạo tự động từ trích xuất AI"
                    } get SkillsTable.id

                    val info = ResolvedSkillInfo(
                        id = newSkillId,
                        name = skillName,
                        categoryId = catId,
                        categoryName = finalCatName
                    )
                    skillIdCache[key] = newSkillId
                    categoryIdCache[finalCatName.lowercase()] = catId
                    skillInfoCache[key] = info
                    taxonomyCache.computeIfAbsent(finalCatName) { ConcurrentHashMap.newKeySet() }.add(skillName)
                    resolvedMap[key] = info
                }
            }
        } catch (_: Exception) {
            for ((key, pair) in missingItems) {
                if (!resolvedMap.containsKey(key)) {
                    resolvedMap[key] = ResolvedSkillInfo(
                        id = abs(pair.first.hashCode()).coerceAtLeast(1),
                        name = pair.first,
                        categoryId = 1,
                        categoryName = pair.second
                    )
                }
            }
        }

        return resolvedMap
    }

    private fun mapToExtractedSkills(raw: AISkillRawResponse): AIExtractionResult {
        val normalizedItems = raw.skills.filter { it.name.isNotBlank() }
        val resolvedByKey = resolveSkillsBatch(
            normalizedItems.map { it.name.trim() to (it.category ?: "Khác") }
        )

        // Khử trùng theo skillId (giữ confidence cao nhất) để tránh crash key trùng trên LazyColumn
        val dedupedById = LinkedHashMap<Int, ExtractedSkillDto>()
        for (item in normalizedItems) {
            val trimmedName = item.name.trim()
            val resolved = resolvedByKey[trimmedName.lowercase()] ?: ResolvedSkillInfo(
                id = abs(trimmedName.hashCode()).coerceAtLeast(1),
                name = trimmedName,
                categoryId = 1,
                categoryName = item.category?.trim().orEmpty().ifBlank { "Khác" }
            )
            val confidence = (item.confidence ?: 1.0).coerceIn(0.1, 1.0)
            val candidate = ExtractedSkillDto(
                skillId = resolved.id,
                skillName = resolved.name,
                categoryId = resolved.categoryId,
                categoryName = resolved.categoryName,
                confidence = confidence,
                matchType = "AI_EXTRACTION",
                matchedTerm = item.name,
                frequency = 1,
                score = confidence,
                reason = item.evidence ?: "Phát hiện bởi AI",
                suggestedLevel = (item.proficiency_level ?: 2).coerceIn(1, 5),
                skillType = item.type ?: "HAVE",
                experienceYears = 0.0,
                evidence = item.evidence
            )
            val existing = dedupedById[resolved.id]
            if (existing == null || candidate.confidence > existing.confidence) {
                dedupedById[resolved.id] = candidate
            }
        }

        return AIExtractionResult(
            profileSummary = raw.profile_summary,
            skills = dedupedById.values.toList()
        )
    }

    suspend fun extractSkillsFromText(text: String): AIExtractionResult = withContext(Dispatchers.IO) {
        val systemPrompt = buildSystemPrompt()
        val rawResponseJson = callGeminiApiWithFallback(
            requestBodyBuilder = { model -> buildTextRequestBody(text, model, systemPrompt).toString() },
            requestTimeoutMs = TEXT_REQUEST_TIMEOUT_MS
        )
        val rawData = parseAIResponse(rawResponseJson)
        mapToExtractedSkills(rawData)
    }

    suspend fun extractSkillsFromMultimodal(
        fileBytes: ByteArray,
        mimeType: String,
        fileName: String
    ): AIExtractionResult = withContext(Dispatchers.IO) {
        val normalizedMime = detectMimeType(fileBytes, mimeType, fileName)
        val systemPrompt = buildSystemPrompt()

        // Đối với tệp văn bản thuần (.txt / .md), gửi trực tiếp dạng text thay vì Base64 inlineData
        val rawResponseJson = if (normalizedMime == "text/plain" || normalizedMime == "text/markdown") {
            val plainText = fileBytes.toString(Charsets.UTF_8)
            callGeminiApiWithFallback(
                requestBodyBuilder = { model ->
                    buildTextRequestBody(plainText, model, systemPrompt, fileName = fileName).toString()
                },
                requestTimeoutMs = TEXT_REQUEST_TIMEOUT_MS
            )
        } else {
            // Mã hóa Base64 đúng 1 lần bên ngoài vòng lặp fallback
            val base64Data = Base64.getEncoder().encodeToString(fileBytes)
            callGeminiApiWithFallback(
                requestBodyBuilder = { model ->
                    buildMultimodalRequestBody(base64Data, normalizedMime, fileName, model, systemPrompt).toString()
                },
                requestTimeoutMs = MULTIMODAL_REQUEST_TIMEOUT_MS
            )
        }

        val rawData = parseAIResponse(rawResponseJson)
        mapToExtractedSkills(rawData)
    }
}

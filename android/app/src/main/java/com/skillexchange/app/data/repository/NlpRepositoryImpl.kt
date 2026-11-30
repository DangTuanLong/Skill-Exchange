package com.skillexchange.app.data.repository

import com.skillexchange.app.core.security.TokenManager
import com.skillexchange.app.data.remote.nlp.ExtractedSkillDto
import com.skillexchange.app.data.remote.nlp.NlpRemoteDataSource
import com.skillexchange.app.domain.repository.DocumentExtractionResult
import com.skillexchange.app.domain.repository.INlpRepository
import io.ktor.client.call.body
import io.ktor.client.plugins.ResponseException

class NlpRepositoryImpl(
    private val remoteDataSource: NlpRemoteDataSource,
    private val tokenManager: TokenManager
) : INlpRepository {

    override suspend fun extractSkills(text: String): Result<List<ExtractedSkillDto>> =
        extractSkillsWithResult(text).map { it.skills }

    override suspend fun extractSkillsWithResult(text: String): Result<DocumentExtractionResult> = runCatching {
        if (tokenManager.getAccessToken().isNullOrBlank()) {
            throw IllegalStateException("Chưa đăng nhập")
        }
        try {
            // Không gắn Authorization thủ công để Ktor Auth Bearer plugin tự gắn & tự refresh khi 401
            val response = remoteDataSource.extractSkills(accessToken = null, text = text)
            if (!response.success) {
                throw RuntimeException("Gợi ý kỹ năng thất bại")
            }
            DocumentExtractionResult(
                skills = response.data,
                warning = response.warning,
                profileSummary = response.profileSummary
            )
        } catch (e: ResponseException) {
            throw RuntimeException(parseErrorMessage(e, "Lỗi phân tích kỹ năng"))
        }
    }

    override suspend fun extractSkillsFromDocument(
        fileBytes: ByteArray,
        fileName: String
    ): Result<List<ExtractedSkillDto>> =
        extractSkillsFromDocumentWithWarning(fileBytes, fileName).map { it.skills }

    override suspend fun extractSkillsFromDocumentWithWarning(
        fileBytes: ByteArray,
        fileName: String
    ): Result<DocumentExtractionResult> = runCatching {
        if (tokenManager.getAccessToken().isNullOrBlank()) {
            throw IllegalStateException("Chưa đăng nhập")
        }
        try {
            val response = remoteDataSource.extractSkillsFromDocument(
                accessToken = null,
                fileBytes = fileBytes,
                fileName = fileName
            )
            if (!response.success) {
                throw RuntimeException("Gợi ý kỹ năng từ tài liệu thất bại")
            }
            DocumentExtractionResult(
                skills = response.data,
                warning = response.warning,
                profileSummary = response.profileSummary
            )
        } catch (e: ResponseException) {
            throw RuntimeException(parseErrorMessage(e, "Lỗi tải tài liệu"))
        }
    }

    private suspend fun parseErrorMessage(e: ResponseException, prefix: String): String {
        val errorBody = try {
            e.response.body<String>()
        } catch (_: Exception) {
            ""
        }
        return NlpRemoteDataSource.parseErrorMessage(errorBody, "$prefix: ${e.response.status.value}")
    }
}

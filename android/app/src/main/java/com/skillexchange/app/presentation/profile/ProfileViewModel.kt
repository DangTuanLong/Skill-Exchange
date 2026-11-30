package com.skillexchange.app.presentation.profile

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.skillexchange.app.domain.model.Profile
import com.skillexchange.app.domain.model.SkillCategory
import com.skillexchange.app.domain.model.SkillType
import com.skillexchange.app.domain.model.UserSkill
import com.skillexchange.app.domain.repository.IProfileRepository
import com.skillexchange.app.domain.repository.ISkillRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

// ─── State ────────────────────────────────────────────────────────────
data class ProfileUiState(
    val isLoading: Boolean = false,
    val isSaving: Boolean = false,
    val isUploadingAvatar: Boolean = false,
    // Profile fields
    val fullName: String = "",
    val bio: String = "",
    val city: String = "",
    val avatarUrl: String = "",
    val savedProfile: Profile? = null,
    val availability: List<com.skillexchange.app.domain.model.AvailabilityWindow> = emptyList(),
    // Skills
    val categories: List<SkillCategory> = emptyList(),
    val mySkills: List<UserSkill> = emptyList(),
    val selectedTab: Int = 0,         // 0 = HAVE, 1 = WANT
    val selectedCategoryId: Int? = null,
    val proficiencyLevel: Int = 3,
    val selectedSkillIdForEdit: String? = null,
    // UI
    val error: String? = null,
    val successMessage: String? = null,
    val step: ProfileStep = ProfileStep.PROFILE_INFO,
    // NLP Skill Extraction (TASK-040 & TASK-043)
    val isExtractingSkills: Boolean = false,
    val showSkillExtractionSheet: Boolean = false,
    val extractedSkills: List<ExtractedSkillItem> = emptyList(),
    val extractionWarning: String? = null,
    val showDocumentPrivacyDialog: Boolean = false,
    val isExtractingDocument: Boolean = false,
    val activeExtractionSource: ExtractionSource? = null
)

enum class ExtractionSource { BIO_AI, IMAGE_OCR, DOCUMENT }

data class ExtractedSkillItem(
    val skill: com.skillexchange.app.data.remote.nlp.ExtractedSkillDto,
    val isSelected: Boolean = true,
    val level: Int = 2,
    val isAlreadyAdded: Boolean = false
)

enum class ProfileStep { PROFILE_INFO, SKILL_SELECTION, DONE }

// ─── Intent ───────────────────────────────────────────────────────────
sealed class ProfileIntent {
    data class FullNameChanged(val value: String) : ProfileIntent()
    data class BioChanged(val value: String) : ProfileIntent()
    data class CityChanged(val value: String) : ProfileIntent()
    data class AvatarUrlChanged(val value: String) : ProfileIntent()
    data class UploadAvatar(val fileBytes: ByteArray, val fileName: String, val mimeType: String) : ProfileIntent()
    data class UploadAvatarUri(val contentResolver: ContentResolver, val uri: Uri) : ProfileIntent()
    data class AddAvailabilityWindow(val window: com.skillexchange.app.domain.model.AvailabilityWindow) : ProfileIntent()
    data class RemoveAvailabilityWindow(val window: com.skillexchange.app.domain.model.AvailabilityWindow) : ProfileIntent()
    object SaveProfile : ProfileIntent()
    object LoadData : ProfileIntent()
    data class SelectCategory(val id: Int?) : ProfileIntent()
    data class SelectTab(val tab: Int) : ProfileIntent()
    data class AddSkill(val skillId: Int) : ProfileIntent()
    data class RemoveSkill(val userSkillId: String) : ProfileIntent()
    data class PreviewProficiency(val level: Int) : ProfileIntent()
    data class SetProficiency(val level: Int) : ProfileIntent()
    data class SelectSkillForEdit(val userSkillId: String?) : ProfileIntent()
    object GoToSkillStep : ProfileIntent()
    object GoToDone : ProfileIntent()
    // NLP Extraction Intents
    object RequestSkillExtraction : ProfileIntent()
    object DismissSkillExtractionSheet : ProfileIntent()
    data class ToggleExtractedSkillSelection(val skillId: Int) : ProfileIntent()
    data class SetExtractedSkillLevel(val skillId: Int, val level: Int) : ProfileIntent()
    object ConfirmAddExtractedSkills : ProfileIntent()
    // Document Upload Extraction Intents (TASK-043)
    object RequestDocumentUpload : ProfileIntent()
    object DismissDocumentPrivacyDialog : ProfileIntent()
    object ConfirmDocumentPrivacyDialog : ProfileIntent()
    data class UploadDocument(val fileBytes: ByteArray, val fileName: String) : ProfileIntent()
    data class UploadDocumentUri(
        val contentResolver: ContentResolver,
        val uri: Uri,
        val isImageSource: Boolean = false
    ) : ProfileIntent()
    // Image Extraction Intent
    object RequestOcrScan : ProfileIntent()
}


// ─── Effect ───────────────────────────────────────────────────────────
sealed class ProfileEffect {
    object NavigateToHome : ProfileEffect()
    object NavigateToSkillSelection : ProfileEffect()
    object OpenDocumentPicker : ProfileEffect()
    object OpenImagePicker : ProfileEffect()
    data class ShowSnackbar(val message: String) : ProfileEffect()
}

class ProfileViewModel(
    private val profileRepo: IProfileRepository,
    private val skillRepo: ISkillRepository,
    private val tokenManager: com.skillexchange.app.core.security.TokenManager? = null,
    private val nlpRepo: com.skillexchange.app.domain.repository.INlpRepository? = null
) : ViewModel() {

    private val _state = MutableStateFlow(ProfileUiState())
    val state = _state.asStateFlow()

    private val _effect = Channel<ProfileEffect>()
    val effect = _effect.receiveAsFlow()

    init { onIntent(ProfileIntent.LoadData) }

    fun onIntent(intent: ProfileIntent) {
        when (intent) {
            is ProfileIntent.LoadData         -> loadData()
            is ProfileIntent.FullNameChanged  -> _state.update { it.copy(fullName = intent.value, error = null) }
            is ProfileIntent.BioChanged       -> _state.update { it.copy(bio = intent.value) }
            is ProfileIntent.CityChanged      -> _state.update { it.copy(city = intent.value) }
            is ProfileIntent.AvatarUrlChanged -> _state.update { it.copy(avatarUrl = intent.value) }
            is ProfileIntent.UploadAvatar     -> uploadAvatar(intent.fileBytes, intent.fileName, intent.mimeType)
            is ProfileIntent.UploadAvatarUri  -> uploadAvatarFromUri(intent.contentResolver, intent.uri)
            is ProfileIntent.AddAvailabilityWindow -> addAvailabilityWindow(intent.window)
            is ProfileIntent.RemoveAvailabilityWindow -> removeAvailabilityWindow(intent.window)
            is ProfileIntent.SaveProfile      -> saveProfile()
            is ProfileIntent.SelectCategory   -> _state.update { it.copy(selectedCategoryId = intent.id) }
            is ProfileIntent.SelectTab        -> _state.update { it.copy(selectedTab = intent.tab, selectedSkillIdForEdit = null) }
            is ProfileIntent.AddSkill         -> addSkill(intent.skillId)
            is ProfileIntent.RemoveSkill      -> removeSkill(intent.userSkillId)
            is ProfileIntent.PreviewProficiency -> _state.update { it.copy(proficiencyLevel = intent.level.coerceIn(1, 5)) }
            is ProfileIntent.SetProficiency   -> updateProficiency(intent.level)
            is ProfileIntent.SelectSkillForEdit -> selectSkillForEdit(intent.userSkillId)
            is ProfileIntent.GoToSkillStep    -> _state.update { it.copy(step = ProfileStep.SKILL_SELECTION) }
            is ProfileIntent.GoToDone         -> _state.update { it.copy(step = ProfileStep.DONE) }
            is ProfileIntent.RequestSkillExtraction -> requestSkillExtraction()
            is ProfileIntent.DismissSkillExtractionSheet -> _state.update { it.copy(showSkillExtractionSheet = false, extractionWarning = null) }
            is ProfileIntent.ToggleExtractedSkillSelection -> toggleExtractedSkillSelection(intent.skillId)
            is ProfileIntent.SetExtractedSkillLevel -> setExtractedSkillLevel(intent.skillId, intent.level)
            is ProfileIntent.ConfirmAddExtractedSkills -> confirmAddExtractedSkills()
            is ProfileIntent.RequestDocumentUpload -> {
                if (!_state.value.isExtractingDocument && !_state.value.isExtractingSkills) {
                    viewModelScope.launch { _effect.send(ProfileEffect.OpenDocumentPicker) }
                }
            }
            is ProfileIntent.DismissDocumentPrivacyDialog -> _state.update { it.copy(showDocumentPrivacyDialog = false) }
            is ProfileIntent.ConfirmDocumentPrivacyDialog -> {
                _state.update { it.copy(showDocumentPrivacyDialog = false) }
                viewModelScope.launch { _effect.send(ProfileEffect.OpenDocumentPicker) }
            }
            is ProfileIntent.UploadDocument -> uploadDocument(intent.fileBytes, intent.fileName)
            is ProfileIntent.UploadDocumentUri -> uploadDocumentFromUri(intent.contentResolver, intent.uri, intent.isImageSource)
            is ProfileIntent.RequestOcrScan -> {
                if (!_state.value.isExtractingDocument && !_state.value.isExtractingSkills) {
                    viewModelScope.launch { _effect.send(ProfileEffect.OpenImagePicker) }
                }
            }
        }
    }


    private fun readBytesBounded(stream: java.io.InputStream, maxBytes: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        var total = 0
        while (true) {
            val read = stream.read(buffer)
            if (read == -1) break
            total += read
            out.write(buffer, 0, read)
            if (total > maxBytes) {
                break
            }
        }
        return out.toByteArray()
    }

    private fun uploadAvatarFromUri(contentResolver: ContentResolver, uri: Uri) {
        viewModelScope.launch {
            val maxBytes = 2 * 1024 * 1024
            var declaredSize: Long? = null
            withContext(Dispatchers.IO) {
                try {
                    contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                        val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                        if (sizeIdx != -1 && cursor.moveToFirst() && !cursor.isNull(sizeIdx)) {
                            declaredSize = cursor.getLong(sizeIdx)
                        }
                    }
                } catch (_: Exception) {}
            }
            if (declaredSize != null && declaredSize!! > maxBytes) {
                _effect.send(ProfileEffect.ShowSnackbar("Kích thước ảnh vượt quá giới hạn 2MB"))
                return@launch
            }

            val payload = withContext(Dispatchers.IO) {
                try {
                    val bytes = contentResolver.openInputStream(uri)?.use { readBytesBounded(it, maxBytes) }
                        ?: return@withContext null
                    val mimeType = contentResolver.getType(uri) ?: "image/jpeg"
                    val ext = when {
                        mimeType.contains("png") -> "png"
                        mimeType.contains("webp") -> "webp"
                        else -> "jpg"
                    }
                    Triple(bytes, "avatar.$ext", mimeType)
                } catch (_: Exception) {
                    null
                }
            }
            if (payload != null) {
                uploadAvatar(payload.first, payload.second, payload.third)
            } else {
                _effect.send(ProfileEffect.ShowSnackbar("Không thể đọc ảnh từ thiết bị"))
            }
        }
    }

    private fun calculateInSampleSize(options: BitmapFactory.Options, maxDimension: Int): Int {
        val height = options.outHeight
        val width = options.outWidth
        var inSampleSize = 1
        if (height > maxDimension || width > maxDimension) {
            val halfHeight = height / 2
            val halfWidth = width / 2
            while ((halfHeight / inSampleSize) >= maxDimension || (halfWidth / inSampleSize) >= maxDimension) {
                inSampleSize *= 2
            }
        }
        return inSampleSize
    }

    /**
     * Nén và thu nhỏ ảnh CV/chứng chỉ (tối đa 1600px, JPEG 82%) trên Dispatchers.IO trước khi upload
     * giúp giảm dung lượng từ 4-10MB xuống ~200-400KB, tăng tốc độ tải lên và xử lý Gemini Vision.
     */
    private fun compressImageFromUri(
        contentResolver: ContentResolver,
        uri: Uri,
        originalFileName: String,
        maxDimension: Int = 1600,
        jpegQuality: Int = 82
    ): Pair<ByteArray, String>? {
        return try {
            val boundsOptions = BitmapFactory.Options().apply {
                inJustDecodeBounds = true
            }
            contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, boundsOptions)
            } ?: return null

            if (boundsOptions.outWidth <= 0 || boundsOptions.outHeight <= 0) {
                return null
            }

            val decodeOptions = BitmapFactory.Options().apply {
                inSampleSize = calculateInSampleSize(boundsOptions, maxDimension)
            }
            val bitmap = contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, decodeOptions)
            } ?: return null

            val compressedBytes = try {
                val out = ByteArrayOutputStream()
                bitmap.compress(Bitmap.CompressFormat.JPEG, jpegQuality, out)
                out.toByteArray()
            } finally {
                bitmap.recycle()
            }

            if (compressedBytes.isEmpty()) return null
            val baseName = originalFileName.substringBeforeLast('.', originalFileName).ifBlank { "cv_image" }
            Pair(compressedBytes, "$baseName.jpg")
        } catch (_: Exception) {
            null
        }
    }

    private fun uploadDocumentFromUri(
        contentResolver: ContentResolver,
        uri: Uri,
        isImageSource: Boolean = false
    ) {
        if (_state.value.isExtractingDocument || _state.value.isExtractingSkills) return

        val source = if (isImageSource) ExtractionSource.IMAGE_OCR else ExtractionSource.DOCUMENT
        _state.update { it.copy(isExtractingDocument = true, activeExtractionSource = source) }

        viewModelScope.launch {
            var fileName = "document.txt"
            var declaredSize: Long? = null
            var mimeTypeFromResolver: String? = null
            withContext(Dispatchers.IO) {
                try {
                    mimeTypeFromResolver = contentResolver.getType(uri)
                    contentResolver.query(
                        uri,
                        arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                        null,
                        null,
                        null
                    )?.use { cursor ->
                        if (cursor.moveToFirst()) {
                            val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                            if (nameIndex != -1 && !cursor.isNull(nameIndex)) {
                                fileName = cursor.getString(nameIndex) ?: fileName
                            }
                            val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                            if (sizeIndex != -1 && !cursor.isNull(sizeIndex)) {
                                declaredSize = cursor.getLong(sizeIndex)
                            }
                        }
                    }
                } catch (_: Exception) {}
            }

            // Nếu file picker trả về tên không có đuôi mở rộng, bổ sung dựa trên MIME type
            if (!fileName.contains(".") && mimeTypeFromResolver != null) {
                when {
                    mimeTypeFromResolver!!.contains("jpeg") || mimeTypeFromResolver!!.contains("jpg") -> fileName = "$fileName.jpg"
                    mimeTypeFromResolver!!.contains("png") -> fileName = "$fileName.png"
                    mimeTypeFromResolver!!.contains("webp") -> fileName = "$fileName.webp"
                    mimeTypeFromResolver!!.contains("pdf") -> fileName = "$fileName.pdf"
                }
            }

            val lowerName = fileName.lowercase()
            val isImage = isImageSource || mimeTypeFromResolver?.startsWith("image/") == true ||
                    lowerName.endsWith(".png") || lowerName.endsWith(".jpg") || lowerName.endsWith(".jpeg") || lowerName.endsWith(".webp")
            val isSupported = isImage || lowerName.endsWith(".txt") || lowerName.endsWith(".md") || lowerName.endsWith(".pdf")

            if (lowerName.endsWith(".zip")) {
                _state.update { it.copy(isExtractingDocument = false, activeExtractionSource = null) }
                _effect.send(ProfileEffect.ShowSnackbar("Định dạng tệp không được hỗ trợ. Ứng dụng không hỗ trợ tệp nén ZIP."))
                return@launch
            }
            if (!isSupported) {
                _state.update { it.copy(isExtractingDocument = false, activeExtractionSource = null) }
                _effect.send(ProfileEffect.ShowSnackbar("Định dạng tệp không được hỗ trợ. Chỉ hỗ trợ tài liệu (.pdf, .txt, .md) hoặc hình ảnh (.jpg, .png)."))
                return@launch
            }

            val maxAllowedBytes = if (isImage) 10 * 1024 * 1024 else 2 * 1024 * 1024
            if (!isImage && declaredSize != null && declaredSize!! > maxAllowedBytes) {
                _state.update { it.copy(isExtractingDocument = false, activeExtractionSource = null) }
                _effect.send(ProfileEffect.ShowSnackbar("Dung lượng tệp vượt quá giới hạn 2MB."))
                return@launch
            }

            val prepared = withContext(Dispatchers.IO) {
                if (isImage) {
                    // Ưu tiên nén ảnh giảm kích thước trước khi gửi; fallback đọc thô có giới hạn nếu giải mã thất bại
                    val compressed = compressImageFromUri(contentResolver, uri, fileName)
                    if (compressed != null) {
                        compressed
                    } else {
                        val rawBytes = try {
                            contentResolver.openInputStream(uri)?.use { readBytesBounded(it, maxAllowedBytes) }
                        } catch (_: Exception) {
                            null
                        }
                        rawBytes?.let { Pair(it, fileName) }
                    }
                } else {
                    val rawBytes = try {
                        contentResolver.openInputStream(uri)?.use { readBytesBounded(it, maxAllowedBytes) }
                    } catch (_: Exception) {
                        null
                    }
                    rawBytes?.let { Pair(it, fileName) }
                }
            }
            if (prepared != null) {
                uploadDocumentInternal(prepared.first, prepared.second, source = source, alreadyLocked = true)
            } else {
                _state.update { it.copy(isExtractingDocument = false, activeExtractionSource = null) }
                _effect.send(ProfileEffect.ShowSnackbar("Không thể đọc tài liệu đã chọn"))
            }
        }
    }

    private fun uploadAvatar(fileBytes: ByteArray, fileName: String, mimeType: String) {
        if (fileBytes.size > 2 * 1024 * 1024) {
            viewModelScope.launch {
                _effect.send(ProfileEffect.ShowSnackbar("Kích thước ảnh vượt quá giới hạn 2MB"))
            }
            return
        }
        viewModelScope.launch {
            _state.update { it.copy(isUploadingAvatar = true) }
            profileRepo.uploadAvatar(fileBytes, fileName, mimeType)
                .onSuccess { newUrl ->
                    _state.update { it.copy(avatarUrl = newUrl, isUploadingAvatar = false) }
                    _effect.send(ProfileEffect.ShowSnackbar("Cập nhật ảnh đại diện thành công!"))
                }
                .onFailure { e ->
                    _state.update { it.copy(isUploadingAvatar = false) }
                    val raw = e.message ?: ""
                    val msg = when {
                        raw.contains("413") || raw.contains("2MB") ->
                            "Kích thước ảnh vượt quá giới hạn 2MB"
                        raw.contains("415") || raw.contains("hỗ trợ") ->
                            "Định dạng ảnh không được hỗ trợ (chỉ chấp nhận JPEG, PNG, WebP)"
                        raw.contains("429") || raw.contains("quá nhiều") ->
                            "Bạn đã tải lên quá nhiều lần. Vui lòng thử lại sau 1 phút."
                        else -> raw.ifBlank { "Tải ảnh đại diện thất bại" }
                    }
                    _effect.send(ProfileEffect.ShowSnackbar(msg))
                }
        }
    }

    private fun addAvailabilityWindow(window: com.skillexchange.app.domain.model.AvailabilityWindow) {
        val timeRegex = Regex("^([01]\\d|2[0-3]):[0-5]\\d$")
        if (!timeRegex.matches(window.from) || !timeRegex.matches(window.to)) {
            viewModelScope.launch { _effect.send(ProfileEffect.ShowSnackbar("Định dạng giờ không hợp lệ (HH:mm)")) }
            return
        }
        if (window.from >= window.to) {
            viewModelScope.launch { _effect.send(ProfileEffect.ShowSnackbar("Giờ bắt đầu phải trước giờ kết thúc")) }
            return
        }
        val overlaps = _state.value.availability.any {
            it.day.equals(window.day, ignoreCase = true) &&
                maxOf(it.from, window.from) < minOf(it.to, window.to)
        }
        if (overlaps) {
            viewModelScope.launch { _effect.send(ProfileEffect.ShowSnackbar("Khung giờ bị trùng với lịch đã có trong ngày")) }
            return
        }
        _state.update { it.copy(availability = it.availability + window) }
    }

    private fun removeAvailabilityWindow(window: com.skillexchange.app.domain.model.AvailabilityWindow) {
        _state.update { it.copy(availability = it.availability - window) }
    }

    private fun loadData() {
        viewModelScope.launch {
            _state.update { it.copy(isLoading = true) }
            // Load profile + categories + skills concurrently và chỉ tắt loading khi tất cả hoàn tất
            coroutineScope {
                launch {
                    profileRepo.getMyProfile()
                        .onSuccess { p ->
                            _state.update { it.copy(
                                savedProfile = p, fullName = p.fullName,
                                bio = p.bio ?: "", city = p.city ?: "",
                                avatarUrl = p.avatarUrl ?: "",
                                availability = p.availability
                            )}
                            checkAndUpdateProfileCompletion()
                        }
                }
                launch {
                    skillRepo.getCategories().onSuccess { cats ->
                        _state.update { it.copy(categories = cats) }
                    }
                }
                launch {
                    skillRepo.getUserSkills("me").onSuccess { skills ->
                        _state.update { it.copy(mySkills = skills) }
                        checkAndUpdateProfileCompletion()
                    }
                }
            }
            _state.update { it.copy(isLoading = false) }
        }
    }

    private fun saveProfile() {
        val s = _state.value
        if (s.fullName.isBlank()) {
            _state.update { it.copy(error = "Tên không được để trống") }
            return
        }
        viewModelScope.launch {
            _state.update { it.copy(isSaving = true, error = null) }
            profileRepo.updateProfile(
                fullName = s.fullName,
                bio = s.bio.ifBlank { null },
                city = s.city.ifBlank { null },
                avatarUrl = s.avatarUrl.ifBlank { null },
                availability = s.availability
            )
                .onSuccess { profile ->
                    _state.update { it.copy(isSaving = false, savedProfile = profile, availability = profile.availability) }
                    checkAndUpdateProfileCompletion()
                    _effect.send(ProfileEffect.ShowSnackbar("Lưu hồ sơ thành công!"))
                    _effect.send(ProfileEffect.NavigateToHome)
                }
                .onFailure { e ->
                    _state.update { it.copy(isSaving = false, error = e.message) }
                }
        }
    }


    private fun addSkill(skillId: Int) {
        val s = _state.value
        val type = if (s.selectedTab == 0) "HAVE" else "WANT"
        viewModelScope.launch {
            skillRepo.addUserSkill(skillId, type, s.proficiencyLevel, null)
                .onSuccess { skill ->
                    // Replace existing skill with same skillId and type to avoid duplicates
                    val updatedSkills = _state.value.mySkills
                        .filterNot { it.skillId == skill.skillId && it.type == skill.type } + skill
                    _state.update { it.copy(mySkills = updatedSkills, selectedSkillIdForEdit = skill.id) }
                    checkAndUpdateProfileCompletion()
                    _effect.send(ProfileEffect.ShowSnackbar("Đã thêm kỹ năng!"))
                }
                .onFailure { e ->
                    _effect.send(ProfileEffect.ShowSnackbar(e.message ?: "Lỗi thêm kỹ năng"))
                }
        }
    }

    private fun removeSkill(userSkillId: String) {
        viewModelScope.launch {
            if (userSkillId.isBlank()) {
                // Fallback for legacy state with missing userSkillId: remove unpersisted entry locally
                val updatedSkills = _state.value.mySkills.filterNot { it.id.isBlank() }
                _state.update { it.copy(mySkills = updatedSkills) }
                checkAndUpdateProfileCompletion()
                return@launch
            }
            skillRepo.removeUserSkill(userSkillId)
                .onSuccess {
                    val updatedSkills = _state.value.mySkills.filter { sk -> sk.id != userSkillId }
                    val currentEditId = _state.value.selectedSkillIdForEdit
                    val nextEditId = if (currentEditId == userSkillId) null else currentEditId
                    _state.update { it.copy(mySkills = updatedSkills, selectedSkillIdForEdit = nextEditId) }
                    checkAndUpdateProfileCompletion()
                }
                .onFailure { error ->
                    _effect.send(ProfileEffect.ShowSnackbar(error.message ?: "Không thể xóa kỹ năng"))
                }
        }
    }

    private fun selectSkillForEdit(userSkillId: String?) {
        val skill = _state.value.mySkills.find { it.id == userSkillId }
        _state.update {
            it.copy(
                selectedSkillIdForEdit = userSkillId,
                proficiencyLevel = skill?.proficiencyLevel ?: it.proficiencyLevel
            )
        }
    }

    private fun updateProficiency(level: Int) {
        _state.update { it.copy(proficiencyLevel = level) }
        val editId = _state.value.selectedSkillIdForEdit ?: return
        val targetSkill = _state.value.mySkills.find { it.id == editId } ?: return

        viewModelScope.launch {
            skillRepo.addUserSkill(
                skillId = targetSkill.skillId,
                type = targetSkill.type.name,
                proficiencyLevel = level,
                note = targetSkill.note
            ).onSuccess { updated ->
                val updatedSkills = _state.value.mySkills
                    .filterNot { it.id == targetSkill.id } + updated
                _state.update { it.copy(mySkills = updatedSkills, selectedSkillIdForEdit = updated.id) }
            }
        }
    }

    private fun checkAndUpdateProfileCompletion() {
        val s = _state.value
        val isCompleted = s.fullName.isNotBlank() && s.mySkills.isNotEmpty()
        tokenManager?.saveProfileCompleted(isCompleted)
    }

    private fun requestSkillExtraction() {
        if (_state.value.isExtractingSkills || _state.value.isExtractingDocument) return

        val bio = _state.value.bio.trim()
        if (bio.isBlank()) {
            viewModelScope.launch {
                _effect.send(ProfileEffect.ShowSnackbar("Vui lòng nhập phần giới thiệu bản thân (bio) trước khi phân tích."))
            }
            return
        }
        val nlp = nlpRepo
        if (nlp == null) {
            viewModelScope.launch {
                _effect.send(ProfileEffect.ShowSnackbar("Dịch vụ gợi ý kỹ năng chưa sẵn sàng"))
            }
            return
        }

        _state.update { it.copy(isExtractingSkills = true, activeExtractionSource = ExtractionSource.BIO_AI) }
        viewModelScope.launch {
            nlp.extractSkillsWithResult(bio)
                .onSuccess { docResult ->
                    val extracted = docResult.skills
                    _state.update { it.copy(isExtractingSkills = false, activeExtractionSource = null) }
                    if (extracted.isEmpty()) {
                        val message = docResult.warning ?: "Không phát hiện kỹ năng nào trong bio."
                        _effect.send(ProfileEffect.ShowSnackbar(message))
                    } else {
                        val currentHaveSkillIds = _state.value.mySkills
                            .filter { it.type.name == "HAVE" }
                            .map { it.skillId }
                            .toSet()

                        val items = extracted.map { dto ->
                            val alreadyHas = currentHaveSkillIds.contains(dto.skillId)
                            ExtractedSkillItem(
                                skill = dto,
                                isSelected = !alreadyHas,
                                level = dto.suggestedLevel.coerceIn(1, 5),
                                isAlreadyAdded = alreadyHas
                            )
                        }
                        _state.update {
                            it.copy(
                                extractedSkills = items,
                                extractionWarning = docResult.warning,
                                showSkillExtractionSheet = true
                            )
                        }
                    }
                }
                .onFailure { e ->
                    _state.update { it.copy(isExtractingSkills = false, activeExtractionSource = null) }
                    _effect.send(ProfileEffect.ShowSnackbar(e.message ?: "Lỗi phân tích kỹ năng từ bio"))
                }
        }
    }

    private fun toggleExtractedSkillSelection(skillId: Int) {
        _state.update { s ->
            val updated = s.extractedSkills.map { item ->
                if (item.skill.skillId == skillId && !item.isAlreadyAdded) {
                    item.copy(isSelected = !item.isSelected)
                } else item
            }
            s.copy(extractedSkills = updated)
        }
    }

    private fun setExtractedSkillLevel(skillId: Int, level: Int) {
        _state.update { s ->
            val updated = s.extractedSkills.map { item ->
                if (item.skill.skillId == skillId) {
                    item.copy(level = level.coerceIn(1, 5))
                } else item
            }
            s.copy(extractedSkills = updated)
        }
    }

    private fun confirmAddExtractedSkills() {
        val toAdd = _state.value.extractedSkills.filter { it.isSelected && !it.isAlreadyAdded }
        if (toAdd.isEmpty()) {
            _state.update { it.copy(showSkillExtractionSheet = false, extractionWarning = null) }
            viewModelScope.launch {
                _effect.send(ProfileEffect.ShowSnackbar("Không có kỹ năng mới nào được chọn để thêm."))
            }
            return
        }

        viewModelScope.launch {
            _state.update { it.copy(showSkillExtractionSheet = false, extractionWarning = null, isLoading = true) }
            // Gửi song song các yêu cầu thêm kỹ năng thay vì tuần tự từng cái một
            val addedSkills = coroutineScope {
                toAdd.map { item ->
                    async {
                        skillRepo.addUserSkill(item.skill.skillId, "HAVE", item.level, null).getOrNull()
                    }
                }.awaitAll().filterNotNull()
            }
            if (addedSkills.isNotEmpty()) {
                val addedKeys = addedSkills.map { it.skillId to it.type }.toSet()
                _state.update { current ->
                    val merged = current.mySkills.filterNot { (it.skillId to it.type) in addedKeys } + addedSkills
                    current.copy(mySkills = merged, isLoading = false)
                }
            } else {
                _state.update { it.copy(isLoading = false) }
            }
            checkAndUpdateProfileCompletion()
            _effect.send(ProfileEffect.ShowSnackbar("Đã thêm ${addedSkills.size} kỹ năng vào danh sách Kỹ năng có sẵn (HAVE)!"))
        }
    }

    private fun uploadDocument(fileBytes: ByteArray, fileName: String) {
        uploadDocumentInternal(fileBytes, fileName, source = ExtractionSource.DOCUMENT, alreadyLocked = false)
    }

    private fun uploadDocumentInternal(
        fileBytes: ByteArray,
        fileName: String,
        source: ExtractionSource,
        alreadyLocked: Boolean
    ) {
        if (!alreadyLocked && (_state.value.isExtractingDocument || _state.value.isExtractingSkills)) return

        fun releaseLock() {
            _state.update { it.copy(isExtractingDocument = false, activeExtractionSource = null) }
        }

        val lowerName = fileName.lowercase()
        if (lowerName.endsWith(".zip")) {
            releaseLock()
            viewModelScope.launch {
                _effect.send(ProfileEffect.ShowSnackbar("Định dạng tệp không được hỗ trợ. Ứng dụng không hỗ trợ tệp nén ZIP."))
            }
            return
        }
        val isSupported = lowerName.endsWith(".txt") || lowerName.endsWith(".md") || lowerName.endsWith(".pdf") ||
                lowerName.endsWith(".png") || lowerName.endsWith(".jpg") || lowerName.endsWith(".jpeg") || lowerName.endsWith(".webp")
        if (!isSupported) {
            releaseLock()
            viewModelScope.launch {
                _effect.send(ProfileEffect.ShowSnackbar("Định dạng tệp không được hỗ trợ. Vui lòng tải tài liệu (.pdf, .txt, .md) hoặc hình ảnh (.jpg, .png)."))
            }
            return
        }
        val maxAllowedBytes = if (lowerName.endsWith(".png") || lowerName.endsWith(".jpg") || lowerName.endsWith(".jpeg") || lowerName.endsWith(".webp")) {
            10 * 1024 * 1024
        } else {
            2 * 1024 * 1024
        }
        if (fileBytes.size > maxAllowedBytes) {
            releaseLock()
            val limitMb = if (maxAllowedBytes > 2 * 1024 * 1024) "10MB" else "2MB"
            viewModelScope.launch {
                _effect.send(ProfileEffect.ShowSnackbar("Dung lượng tệp vượt quá giới hạn $limitMb."))
            }
            return
        }
        if (fileBytes.isEmpty()) {
            releaseLock()
            viewModelScope.launch {
                _effect.send(ProfileEffect.ShowSnackbar("Tệp không có nội dung."))
            }
            return
        }

        val nlp = nlpRepo
        if (nlp == null) {
            releaseLock()
            viewModelScope.launch {
                _effect.send(ProfileEffect.ShowSnackbar("Dịch vụ gợi ý kỹ năng chưa sẵn sàng"))
            }
            return
        }

        _state.update { it.copy(isExtractingDocument = true, activeExtractionSource = source) }
        viewModelScope.launch {
            nlp.extractSkillsFromDocumentWithWarning(fileBytes, fileName)
                .onSuccess { docResult ->
                    val extracted = docResult.skills
                    _state.update { it.copy(isExtractingDocument = false, activeExtractionSource = null) }
                    if (extracted.isEmpty()) {
                        val message = docResult.warning ?: "Không phát hiện kỹ năng nào trong tệp."
                        _effect.send(ProfileEffect.ShowSnackbar(message))
                    } else {
                        val currentHaveSkillIds = _state.value.mySkills
                            .filter { it.type.name == "HAVE" }
                            .map { it.skillId }
                            .toSet()

                        val items = extracted.map { dto ->
                            val alreadyHas = currentHaveSkillIds.contains(dto.skillId)
                            ExtractedSkillItem(
                                skill = dto,
                                isSelected = !alreadyHas,
                                level = dto.suggestedLevel.coerceIn(1, 5),
                                isAlreadyAdded = alreadyHas
                            )
                        }

                        val newBio = if (_state.value.bio.isBlank() && !docResult.profileSummary.isNullOrBlank()) {
                            docResult.profileSummary
                        } else {
                            _state.value.bio
                        }

                        _state.update {
                            it.copy(
                                bio = newBio,
                                extractedSkills = items,
                                extractionWarning = docResult.warning,
                                showSkillExtractionSheet = true
                            )
                        }
                    }
                }
                .onFailure { e ->
                    _state.update { it.copy(isExtractingDocument = false, activeExtractionSource = null) }
                    _effect.send(ProfileEffect.ShowSnackbar(e.message ?: "Lỗi xử lý tệp"))
                }
        }
    }
}


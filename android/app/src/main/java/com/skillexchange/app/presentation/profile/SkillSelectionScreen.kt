package com.skillexchange.app.presentation.profile

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.skillexchange.app.core.ui.theme.*
import com.skillexchange.app.core.ui.util.CategoryIconHelper
import com.skillexchange.app.domain.model.SkillType
import kotlinx.coroutines.flow.collectLatest
import org.koin.androidx.compose.koinViewModel

private val SKILL_SELECTION_SLUG_REGEX = Regex("^[a-zA-Z0-9_-]+$")

@Composable
fun SkillSelectionScreen(
    onNavigateToHome: () -> Unit,
    onNavigateToProfileSetup: () -> Unit = {},
    viewModel: ProfileViewModel = koinViewModel()
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalContext.current

    val documentPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        if (uri != null) {
            viewModel.onIntent(
                ProfileIntent.UploadDocumentUri(
                    contentResolver = context.applicationContext.contentResolver,
                    uri = uri
                )
            )
        }
    }

    val ocrImagePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri: Uri? ->
        if (uri != null) {
            viewModel.onIntent(
                ProfileIntent.UploadDocumentUri(
                    contentResolver = context.applicationContext.contentResolver,
                    uri = uri,
                    isImageSource = true
                )
            )
        }
    }

    LaunchedEffect(viewModel.effect) {
        viewModel.effect.collectLatest { effect ->
            when (effect) {
                is ProfileEffect.ShowSnackbar       -> snackbarHostState.showSnackbar(effect.message)
                is ProfileEffect.NavigateToHome     -> onNavigateToHome()
                is ProfileEffect.OpenDocumentPicker -> documentPickerLauncher.launch("*/*")
                is ProfileEffect.OpenImagePicker    -> {
                    ocrImagePickerLauncher.launch(
                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                    )
                }
                else -> {}
            }
        }
    }

    val selectedCat = remember(state.categories, state.selectedCategoryId) {
        state.categories.find { it.id == state.selectedCategoryId }
            ?: state.categories.firstOrNull()
    }
    val tabType = if (state.selectedTab == 0) SkillType.HAVE else SkillType.WANT
    val myTabSkills = remember(state.mySkills, tabType) {
        state.mySkills.filter { it.type == tabType }
    }
    val editingSkill = remember(state.mySkills, state.selectedSkillIdForEdit) {
        state.mySkills.find { it.id == state.selectedSkillIdForEdit }
    }
    val chunkedCategorySkills = remember(selectedCat?.skills) {
        selectedCat?.skills?.chunked(2).orEmpty()
    }
    val myTabSkillsBySkillId = remember(myTabSkills) {
        myTabSkills.associateBy { it.skillId }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        containerColor = Color(0xFFF8FAFF),
        bottomBar = {
            Surface(
                color = Color(0xFFF8FAFF),
                shadowElevation = 8.dp
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp, vertical = 10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(52.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(Brush.horizontalGradient(listOf(GradientStart, Brand500, GradientMid))),
                        contentAlignment = Alignment.Center
                    ) {
                        Button(
                            onClick = onNavigateToProfileSetup,
                            modifier = Modifier.fillMaxSize(),
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Color.Transparent,
                                disabledContainerColor = Color.Transparent
                            ),
                            elevation = ButtonDefaults.buttonElevation(0.dp)
                        ) {
                            Text(
                                "Quản lý hồ sơ",
                                fontWeight = FontWeight.Bold,
                                fontSize = 16.sp,
                                color = Color.White
                            )
                        }
                    }

                    TextButton(
                        onClick = onNavigateToHome,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            "Trở về trang chủ",
                            color = TextSecondaryLight,
                            fontSize = 14.sp
                        )
                    }
                }
            }
        }
    ) { paddingValues ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            item {
                Spacer(modifier = Modifier.height(16.dp))
                Text("Kỹ năng của tôi",
                    fontSize = 22.sp, fontWeight = FontWeight.Bold, color = TextPrimaryLight)
                Text("Chọn kỹ năng bạn có hoặc muốn học",
                    fontSize = 14.sp, color = TextSecondaryLight)
                Spacer(modifier = Modifier.height(8.dp))
            }

            // HAVE / WANT tab
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0xFFE0F2FE))
                        .padding(4.dp)
                ) {
                    listOf("Kỹ năng có", "Kỹ năng muốn học").forEachIndexed { index, label ->
                        val selected = state.selectedTab == index
                        Box(
                            modifier = Modifier
                                .weight(1f).height(40.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (selected) Brand500 else Color.Transparent)
                                .clickable { viewModel.onIntent(ProfileIntent.SelectTab(index)) },
                            contentAlignment = Alignment.Center
                        ) {
                            Text(label, color = if (selected) Color.White else TextSecondaryLight,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                                fontSize = 13.sp)
                        }
                    }
                }
            }

            // My skills (current tab)
            if (myTabSkills.isNotEmpty()) {
                item(key = "selected_skills", contentType = "selected_skills") {
                    Text("Đã chọn (${myTabSkills.size})",
                        fontSize = 13.sp, color = TextSecondaryLight, fontWeight = FontWeight.SemiBold)
                    Spacer(modifier = Modifier.height(8.dp))
                    myTabSkills.forEach { skill ->
                        val isSelectedForEdit = state.selectedSkillIdForEdit == skill.id
                        UserSkillChip(
                            name = skill.skillName,
                            level = skill.proficiencyLevel,
                            type = skill.type,
                            isSelected = isSelectedForEdit,
                            onClick = { viewModel.onIntent(ProfileIntent.SelectSkillForEdit(skill.id)) },
                            onRemove = { viewModel.onIntent(ProfileIntent.RemoveSkill(skill.id)) }
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                    }
                }
            }

            // Proficiency slider (only for HAVE)
            if (state.selectedTab == 0) {
                item(key = "proficiency_slider", contentType = "proficiency_slider") {
                    ProficiencySlider(
                        level = state.proficiencyLevel,
                        editingSkillName = editingSkill?.skillName,
                        onLevelPreview = { viewModel.onIntent(ProfileIntent.PreviewProficiency(it)) },
                        onLevelCommit = { viewModel.onIntent(ProfileIntent.SetProficiency(it)) }
                    )
                }
            }

            // Smart AI / OCR / Document extraction row
            item(key = "smart_extraction_row", contentType = "smart_extraction_row") {
                val isAnyExtracting = state.isExtractingSkills || state.isExtractingDocument
                val isImageScanning = state.isExtractingDocument && state.activeExtractionSource == ExtractionSource.IMAGE_OCR
                val isDocumentUploading = state.isExtractingDocument && state.activeExtractionSource != ExtractionSource.IMAGE_OCR
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = { viewModel.onIntent(ProfileIntent.RequestSkillExtraction) },
                        enabled = !isAnyExtracting,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
                    ) {
                        if (state.isExtractingSkills) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(14.dp),
                                strokeWidth = 2.dp,
                                color = Brand500
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Đang xử lý...", fontSize = 11.sp, color = Brand500, fontWeight = FontWeight.SemiBold)
                        } else {
                            Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = Brand500, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Gợi ý AI", fontSize = 12.sp, color = Brand500, fontWeight = FontWeight.SemiBold)
                        }
                    }

                    OutlinedButton(
                        onClick = { viewModel.onIntent(ProfileIntent.RequestOcrScan) },
                        enabled = !isAnyExtracting,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
                    ) {
                        if (isImageScanning) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(14.dp),
                                strokeWidth = 2.dp,
                                color = Brand500
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Đang quét...", fontSize = 11.sp, color = Brand500, fontWeight = FontWeight.SemiBold)
                        } else {
                            Icon(Icons.Default.PhotoCamera, contentDescription = null, tint = Brand500, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Quét ảnh", fontSize = 12.sp, color = Brand500, fontWeight = FontWeight.SemiBold)
                        }
                    }

                    OutlinedButton(
                        onClick = { viewModel.onIntent(ProfileIntent.RequestDocumentUpload) },
                        enabled = !isAnyExtracting,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
                    ) {
                        if (isDocumentUploading) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(14.dp),
                                strokeWidth = 2.dp,
                                color = Brand500
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Đang tải...", fontSize = 11.sp, color = Brand500, fontWeight = FontWeight.SemiBold)
                        } else {
                            Icon(Icons.Default.UploadFile, contentDescription = null, tint = Brand500, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Tài liệu", fontSize = 12.sp, color = Brand500, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }

            // Category picker
            item(key = "category_picker", contentType = "category_picker") {
                Text("Danh mục", fontSize = 14.sp, color = TextSecondaryLight, fontWeight = FontWeight.SemiBold)
                Spacer(modifier = Modifier.height(8.dp))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(
                        items = state.categories,
                        key = { it.id },
                        contentType = { "category" }
                    ) { cat ->
                        val isSelected = (state.selectedCategoryId ?: state.categories.firstOrNull()?.id) == cat.id
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center,
                            modifier = Modifier
                                .clip(RoundedCornerShape(20.dp))
                                .background(if (isSelected) Brand500 else Color.White)
                                .border(1.dp, if (isSelected) Brand500 else Color(0xFFCBD5E1), RoundedCornerShape(20.dp))
                                .clickable { viewModel.onIntent(ProfileIntent.SelectCategory(cat.id)) }
                                .padding(horizontal = 14.dp, vertical = 8.dp)
                        ) {
                            Text(
                                text = cat.name,
                                color = if (isSelected) Color.White else TextPrimaryLight,
                                fontSize = 13.sp,
                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal
                            )
                        }
                    }
                }
            }

            // Skills in selected category
            if (selectedCat != null) {
                item(key = "category_header_${selectedCat.id}", contentType = "category_header") {
                    Text(selectedCat.name, fontSize = 15.sp,
                        fontWeight = FontWeight.Bold, color = TextPrimaryLight)
                    Spacer(modifier = Modifier.height(8.dp))
                }
                items(
                    items = chunkedCategorySkills,
                    key = { row -> row.first().id },
                    contentType = { "skill_row" }
                ) { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        row.forEach { skill ->
                            val existingUserSkill = myTabSkillsBySkillId[skill.id]
                            val alreadyAdded = existingUserSkill != null
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(if (alreadyAdded) Color(0xFFEFF6FF) else Color.White)
                                    .border(
                                        1.dp,
                                        if (alreadyAdded) Brand500 else Color(0xFFCBD5E1),
                                        RoundedCornerShape(12.dp)
                                    )
                                    .clickable {
                                        if (!alreadyAdded) {
                                            viewModel.onIntent(ProfileIntent.AddSkill(skill.id))
                                        } else {
                                            viewModel.onIntent(ProfileIntent.SelectSkillForEdit(existingUserSkill?.id))
                                        }
                                    }
                                    .padding(12.dp)
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(skill.name, color = TextPrimaryLight, fontSize = 13.sp,
                                        modifier = Modifier.weight(1f))
                                    if (alreadyAdded) {
                                        Icon(Icons.Default.Check, null,
                                            tint = Brand500, modifier = Modifier.size(16.dp))
                                    }
                                }
                            }
                        }
                        if (row.size == 1) Spacer(modifier = Modifier.weight(1f))
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                }
            }

            item(key = "bottom_spacer", contentType = "spacer") { Spacer(modifier = Modifier.height(80.dp)) }
        }
    }

    ProfileExtractionDialogsAndSheet(
        state = state,
        onIntent = viewModel::onIntent
    )
}

private fun formatCategoryLabel(icon: String, name: String): String {
    return if (icon.isBlank() || icon.matches(SKILL_SELECTION_SLUG_REGEX)) {
        name
    } else {
        "$icon $name"
    }
}

@Composable
private fun UserSkillChip(
    name: String,
    level: Int,
    type: SkillType,
    isSelected: Boolean,
    onClick: () -> Unit,
    onRemove: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(if (type == SkillType.HAVE) Color(0xFFEFF6FF) else Color(0xFFF0FDF4))
            .border(
                width = if (isSelected) 1.5.dp else 0.dp,
                color = if (isSelected) Brand500 else Color.Transparent,
                shape = RoundedCornerShape(10.dp)
            )
            .clickable { onClick() }
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(name, color = TextPrimaryLight, fontSize = 13.sp, modifier = Modifier.weight(1f))
        if (type == SkillType.HAVE) {
            repeat(5) { i ->
                Box(modifier = Modifier.size(8.dp).clip(CircleShape)
                    .background(if (i < level) Brand500 else Color(0xFFCBD5E1)))
                Spacer(modifier = Modifier.width(2.dp))
            }
        }
        IconButton(
            onClick = onRemove,
            modifier = Modifier.size(36.dp)
        ) {
            Icon(
                Icons.Default.Close,
                contentDescription = "Xóa kỹ năng",
                tint = TextSecondaryLight,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

@Composable
private fun ProficiencySlider(
    level: Int,
    editingSkillName: String?,
    onLevelPreview: (Int) -> Unit,
    onLevelCommit: (Int) -> Unit
) {
    val labels = listOf("Mới học", "Cơ bản", "Trung bình", "Thành thạo", "Chuyên gia")
    var latestLevel by remember { mutableIntStateOf(level) }
    LaunchedEffect(level) { latestLevel = level }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(Color.White)
            .padding(16.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text("Mức độ thành thạo", fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold, color = TextPrimaryLight)
                if (editingSkillName != null) {
                    Text("Đang chỉnh: $editingSkillName", fontSize = 12.sp, color = Brand500, fontWeight = FontWeight.Medium)
                }
            }
            Text(labels.getOrNull(level - 1) ?: "",
                fontSize = 13.sp, color = Brand500, fontWeight = FontWeight.Bold)
        }
        Spacer(modifier = Modifier.height(8.dp))
        Slider(
            value = level.toFloat(),
            onValueChange = {
                val next = it.toInt()
                latestLevel = next
                onLevelPreview(next)
            },
            onValueChangeFinished = { onLevelCommit(latestLevel) },
            valueRange = 1f..5f,
            steps = 3,
            colors = SliderDefaults.colors(
                thumbColor = Brand500,
                activeTrackColor = Brand500,
                inactiveTrackColor = Color(0xFFCBD5E1)
            )
        )
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("1", fontSize = 11.sp, color = TextSecondaryLight)
            Text("5", fontSize = 11.sp, color = TextSecondaryLight)
        }
    }
}

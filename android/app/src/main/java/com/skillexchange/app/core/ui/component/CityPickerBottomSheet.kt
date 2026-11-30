package com.skillexchange.app.core.ui.component

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.skillexchange.app.core.ui.theme.Brand500
import com.skillexchange.app.core.ui.theme.TextPrimaryLight
import com.skillexchange.app.core.ui.theme.TextSecondaryLight
import com.skillexchange.app.domain.model.VietnamCities

/**
 * Ô chọn tỉnh/thành chỉ đọc (read-only), tránh nhập tay sai chính tả.
 * Khi chạm vào sẽ mở [CityPickerBottomSheet].
 */
@Composable
fun CitySelectorField(
    selectedCity: String,
    onClick: () -> Unit,
    onClear: (() -> Unit)? = null,
    label: String = "Tỉnh / Thành phố sinh sống",
    placeholder: String = "Chọn tỉnh / thành phố (VD: Hà Nội, TP. Hồ Chí Minh)",
    modifier: Modifier = Modifier
) {
    val displayValue = remember(selectedCity) {
        if (selectedCity.isBlank()) ""
        else VietnamCities.resolveCanonicalName(selectedCity) ?: selectedCity
    }

    Column(modifier = modifier.fillMaxWidth()) {
        Text(
            text = label,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            color = TextSecondaryLight,
            modifier = Modifier.padding(start = 4.dp, bottom = 6.dp)
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(if (displayValue.isNotBlank()) Color.White else Color(0xFFF8FAFF))
                .border(
                    width = 1.dp,
                    color = if (displayValue.isNotBlank()) Brand500 else Color(0xFFCBD5E1),
                    shape = RoundedCornerShape(12.dp)
                )
                .clickable(onClick = onClick)
                .padding(start = 14.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Default.LocationOn,
                contentDescription = "Vị trí",
                tint = if (displayValue.isNotBlank()) Brand500 else TextSecondaryLight,
                modifier = Modifier.size(20.dp)
            )
            Spacer(modifier = Modifier.width(10.dp))
            Text(
                text = displayValue.ifBlank { placeholder },
                color = if (displayValue.isNotBlank()) TextPrimaryLight else Color(0xFF94A3B8),
                fontSize = 15.sp,
                fontWeight = if (displayValue.isNotBlank()) FontWeight.Medium else FontWeight.Normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if (displayValue.isNotBlank() && onClear != null) {
                IconButton(
                    onClick = onClear,
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Xóa tỉnh/thành phố",
                        tint = TextSecondaryLight,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
            Icon(
                imageVector = Icons.Default.KeyboardArrowDown,
                contentDescription = "Mở danh sách tỉnh/thành phố",
                tint = TextSecondaryLight,
                modifier = Modifier
                    .padding(end = 8.dp)
                    .size(22.dp)
            )
        }
    }
}

/**
 * Bottom sheet chọn tỉnh/thành phố từ danh sách 34 tỉnh/thành chuẩn:
 * - Hỗ trợ tìm kiếm có dấu, không dấu và viết tắt.
 * - Chip chọn nhanh thành phố phổ biến.
 * - Danh sách cuộn phân nhóm theo 3 vùng miền.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun CityPickerBottomSheet(
    selectedCity: String?,
    onCitySelected: (String?) -> Unit,
    onDismiss: () -> Unit,
    allowClearAll: Boolean = false,
    title: String = "Chọn tỉnh / thành phố"
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var searchQuery by remember { mutableStateOf("") }

    val canonicalSelected = remember(selectedCity) {
        VietnamCities.resolveCanonicalName(selectedCity) ?: selectedCity?.takeIf { it.isNotBlank() }
    }
    val filteredCities = remember(searchQuery) {
        VietnamCities.search(searchQuery)
    }
    val groupedRegions = remember(filteredCities) {
        VietnamCities.groupByRegion(filteredCities)
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = Color.White,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.85f)
                .imePadding()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        color = TextPrimaryLight
                    )
                    Text(
                        text = "34 tỉnh / thành phố Việt Nam",
                        fontSize = 12.sp,
                        color = TextSecondaryLight
                    )
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Đóng",
                        tint = TextSecondaryLight
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Search bar
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = {
                    Text(
                        text = "Tìm kiếm (VD: Hà Nội, HCM, Đà Nẵng...)",
                        fontSize = 14.sp,
                        color = Color(0xFF94A3B8)
                    )
                },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Default.Search,
                        contentDescription = "Tìm kiếm tỉnh/thành phố",
                        tint = Brand500
                    )
                },
                trailingIcon = {
                    if (searchQuery.isNotEmpty()) {
                        IconButton(onClick = { searchQuery = "" }) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Xóa từ khóa tìm kiếm",
                                tint = TextSecondaryLight
                            )
                        }
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = Brand500,
                    unfocusedBorderColor = Color(0xFFCBD5E1),
                    focusedContainerColor = Color.White,
                    unfocusedContainerColor = Color(0xFFF8FAFF)
                ),
                modifier = Modifier.fillMaxWidth()
            )

            Spacer(modifier = Modifier.height(12.dp))

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentPadding = PaddingValues(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                // Tùy chọn "Tất cả" khi dùng trong bộ lọc
                if (allowClearAll && searchQuery.isBlank()) {
                    item(key = "all_cities_option", contentType = "option") {
                        val isAllSelected = canonicalSelected == null
                        CityListRow(
                            label = "Tất cả tỉnh / thành phố",
                            isSelected = isAllSelected,
                            onClick = {
                                onCitySelected(null)
                                onDismiss()
                            }
                        )
                        HorizontalDivider(color = Color(0xFFF1F5F9))
                    }
                }

                // Thành phố phổ biến khi chưa gõ tìm kiếm
                if (searchQuery.isBlank()) {
                    item(key = "popular_section", contentType = "popular") {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = "Thành phố phổ biến",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = TextSecondaryLight
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                VietnamCities.POPULAR.forEach { city ->
                                    val isSelected = canonicalSelected == city.name
                                    FilterChip(
                                        selected = isSelected,
                                        onClick = {
                                            onCitySelected(city.name)
                                            onDismiss()
                                        },
                                        label = {
                                            Text(
                                                text = city.name,
                                                fontSize = 13.sp,
                                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal
                                            )
                                        },
                                        colors = FilterChipDefaults.filterChipColors(
                                            selectedContainerColor = Brand500,
                                            selectedLabelColor = Color.White
                                        )
                                    )
                                }
                            }
                        }
                        HorizontalDivider(color = Color(0xFFF1F5F9))
                    }
                }

                // Trạng thái không tìm thấy kết quả
                if (groupedRegions.isEmpty()) {
                    item(key = "empty_search", contentType = "empty") {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 32.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = "Không tìm thấy tỉnh / thành phố phù hợp với \"$searchQuery\"",
                                fontSize = 14.sp,
                                color = TextSecondaryLight
                            )
                            TextButton(onClick = { searchQuery = "" }) {
                                Text("Xóa tìm kiếm", color = Brand500, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                } else {
                    // Danh sách phân nhóm theo 3 vùng miền
                    groupedRegions.forEach { (region, cities) ->
                        item(key = "header_${region.name}", contentType = "region_header") {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 12.dp, bottom = 4.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(Color(0xFFF1F5F9))
                                    .padding(horizontal = 12.dp, vertical = 6.dp)
                            ) {
                                Text(
                                    text = "${region.label} (${cities.size})",
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Brand500
                                )
                            }
                        }

                        items(
                            items = cities,
                            key = { it.name },
                            contentType = { "city_item" }
                        ) { city ->
                            CityListRow(
                                label = city.name,
                                isSelected = canonicalSelected == city.name,
                                onClick = {
                                    onCitySelected(city.name)
                                    onDismiss()
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CityListRow(
    label: String,
    isSelected: Boolean,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (isSelected) Color(0xFFEFF6FF) else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = label,
            fontSize = 15.sp,
            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (isSelected) Brand500 else TextPrimaryLight,
            modifier = Modifier.weight(1f)
        )
        if (isSelected) {
            Icon(
                imageVector = Icons.Default.Check,
                contentDescription = "Đang chọn",
                tint = Brand500,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

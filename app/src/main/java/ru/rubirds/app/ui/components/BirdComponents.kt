@file:OptIn(ExperimentalMaterial3Api::class)

package ru.rubirds.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBackIosNew
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import ru.rubirds.app.data.local.RegionEntity
import ru.rubirds.app.ui.theme.BirdBrand
import ru.rubirds.app.util.TextNormalize

@Composable
fun BirdHeaderBar(
    title: String,
    subtitle: String? = null,
    backLabel: String? = null,
    onBack: (() -> Unit)? = null,
    onTitleClick: (() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
) {
    Surface(
        color = BirdBrand.HeaderYellow,
        contentColor = BirdBrand.OnHeaderYellow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .heightIn(min = 54.dp)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (onBack != null) {
                Row(
                    modifier = Modifier
                        .clickable(onClick = onBack)
                        .padding(end = 8.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        Icons.Default.ArrowBackIosNew,
                        contentDescription = backLabel ?: "Назад",
                        modifier = Modifier.size(18.dp),
                    )
                    if (!backLabel.isNullOrBlank()) {
                        Spacer(Modifier.width(2.dp))
                        Text(backLabel, style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }

            Column(
                modifier = Modifier
                    .weight(1f)
                    .then(if (onTitleClick != null) Modifier.clickable(onClick = onTitleClick) else Modifier),
                horizontalAlignment = if (onBack != null) Alignment.CenterHorizontally else Alignment.Start,
            ) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        subtitle,
                        style = MaterialTheme.typography.labelSmall,
                        color = BirdBrand.OnHeaderYellow.copy(alpha = 0.72f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                content = actions,
            )
        }
    }
}

@Composable
fun GroupedCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 1.dp,
    ) {
        Column(content = content)
    }
}

@Composable
fun HairlineDivider() {
    Divider(
        color = MaterialTheme.colorScheme.outline.copy(alpha = 0.45f),
        thickness = 0.75.dp,
        modifier = Modifier.padding(horizontal = 16.dp),
    )
}

@Composable
fun RegionPickerDialog(
    regions: List<RegionEntity>,
    selectedCode: String,
    allowAllOption: Boolean = true,
    recentCode: String = "",
    countryCode: String = "",
    defaultRegionCode: String = "",
    detectedRegionCode: String = "",
    frequentCodes: List<String> = emptyList(),
    onDismiss: () -> Unit,
    onSelect: (RegionEntity?) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    val byCode = remember(regions) { regions.associateBy { it.code } }
    val country = remember(regions, countryCode) {
        regions.firstOrNull { it.code == countryCode && countryCode.isNotBlank() }
    }
    var worldwide by remember { mutableStateOf(false) }

    val quickItems = remember(regions, byCode, detectedRegionCode, defaultRegionCode, frequentCodes, recentCode) {
        val seen = linkedSetOf<String>()
        val result = mutableListOf<Pair<RegionEntity, String>>()
        fun addElevated(code: String, label: String) {
            if (code.isBlank()) return
            val raw = byCode[code] ?: return
            val elevated = elevateToRegionLevel(raw, byCode)
            if (seen.add(elevated.code)) {
                result += elevated to label
            }
        }
        addElevated(detectedRegionCode, "По GPS (рядом)")
        addElevated(defaultRegionCode, "По умолчанию (из настроек)")
        for (fc in frequentCodes) {
            addElevated(fc, "Часто используется")
        }
        if (frequentCodes.isEmpty() && detectedRegionCode.isBlank() && defaultRegionCode.isBlank()) {
            addElevated(recentCode, "Последний использованный")
        }
        result
    }

    val filtered = remember(regions, country, worldwide, query) {
        filterRegionsForPicker(regions, country, worldwide, query)
    }

    FullscreenOverlay(
        onDismissRequest = onDismiss,
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background,
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                BirdHeaderBar(
                    title = "Регион",
                    backLabel = "Назад",
                    onBack = onDismiss,
                )

                Surface(
                    color = MaterialTheme.colorScheme.surface,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        placeholder = { Text("Поиск региона или района") },
                        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            unfocusedContainerColor = MaterialTheme.colorScheme.background,
                            focusedContainerColor = MaterialTheme.colorScheme.background,
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                    )
                }

                LazyColumn(
                    modifier = Modifier.weight(1f).navigationBarsPadding(),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (query.isBlank() && (allowAllOption || quickItems.isNotEmpty())) {
                        item {
                            Text(
                                "Быстрый выбор",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(start = 4.dp, bottom = 6.dp),
                            )
                            GroupedCard {
                                var needDivider = false
                                if (allowAllOption) {
                                    RegionRow(
                                        name = "Все регионы",
                                        selected = selectedCode.isBlank(),
                                        onClick = { onSelect(null) },
                                    )
                                    needDivider = true
                                }
                                for ((reg, subtitle) in quickItems) {
                                    if (needDivider) HairlineDivider()
                                    RegionRow(
                                        name = reg.name,
                                        subtitle = subtitle,
                                        selected = selectedCode == reg.code,
                                        onClick = { onSelect(reg) },
                                    )
                                    needDivider = true
                                }
                            }
                        }
                    }

                    item {
                        Text(
                            if (query.isBlank()) "Страны и регионы" else "Найдено (${filtered.size})",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(start = 4.dp, bottom = 6.dp),
                        )
                    }

                    if (filtered.isEmpty()) item {
                        Text(if (regions.isEmpty()) "Справочник регионов ещё не загружен" else "Ничего не найдено",
                            modifier = Modifier.padding(16.dp))
                    }
                    items(filtered.size, key = { filtered[it].code }) { idx ->
                        val reg = filtered[idx]
                        val parentHint = regionHierarchySubtitle(reg, byCode)
                        RegionRow(
                            name = reg.name,
                            subtitle = parentHint,
                            selected = selectedCode == reg.code,
                            onClick = { onSelect(reg) },
                        )
                        HairlineDivider()
                    }
                }
            }
        }
    }
}

@Composable
private fun RegionRow(
    name: String,
    subtitle: String? = null,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.bodyLarge)
            if (!subtitle.isNullOrBlank()) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (selected) {
            Icon(
                Icons.Default.Check,
                contentDescription = "Выбрано",
                tint = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

internal fun countryRegions(list: List<RegionEntity>, country: RegionEntity): List<RegionEntity> {
    val index = list.associateBy { it.code }
    return list.filter { region ->
        var node: RegionEntity? = region
        val visited = mutableSetOf<String>()
        while (node != null && visited.add(node.code)) {
            if (node.code == country.code) return@filter true
            node = index[node.parentCode]
        }
        false
    }
}

internal fun matchRegion(list: List<RegionEntity>, country: RegionEntity, area: String?): RegionEntity =
    matchRegionByAddress(list, country, area, null)

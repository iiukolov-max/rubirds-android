@file:OptIn(ExperimentalMaterial3Api::class)

package ru.rubirds.app.ui.screens

import ru.rubirds.app.ui.viewmodel.LocalHybridKeys
import ru.rubirds.app.ui.viewmodel.excludingTaxonKeys
import ru.rubirds.app.ui.viewmodel.isExcludedTaxonCode
import ru.rubirds.app.ui.viewmodel.speciesKey

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import coil.compose.AsyncImage
import ru.rubirds.app.BuildConfig
import ru.rubirds.app.data.local.*
import ru.rubirds.app.data.remote.dto.SpeciesInfoDataDto
import ru.rubirds.app.data.remote.dto.StatsDataDto
import ru.rubirds.app.security.*
import ru.rubirds.app.ui.components.BirdHeaderBar
import ru.rubirds.app.ui.components.GroupedCard
import ru.rubirds.app.ui.components.HairlineDivider
import ru.rubirds.app.ui.components.RegionPickerDialog
import ru.rubirds.app.ui.theme.BirdBrand
import ru.rubirds.app.util.TextNormalize
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private enum class MyListMode { MY_LIST, ALL_SPECIES }
private enum class MyListSort(val label: String) { NEWEST("Новые сверху"), ALPHA("По алфавиту") }

@Composable
fun MyListAndCatalogScreen(
    stats: StatsDataDto?,
    species: List<TaxonEntity>,
    regions: List<RegionEntity>,
    personalSpecies: List<PersonalSpeciesEntity>,
    loadStats: suspend (Int?, List<String>) -> StatsDataDto,
    selectedDetail: Pair<TaxonEntity, SpeciesInfoDataDto?>?,
    isSyncing: Boolean,
    onBackHome: () -> Unit,
    onOpenSpecies: (TaxonEntity) -> Unit,
    onCloseDetail: () -> Unit,
    onRefresh: () -> Unit,
    defaultRegionCode: String = "",
    detectedRegionCode: String = "",
    frequentRegionCodes: List<String> = emptyList(),
) {
    var mode by remember { mutableStateOf(MyListMode.MY_LIST) }
    var selectedYear by remember { mutableStateOf<Int?>(null) }
    var selectedRegion by remember { mutableStateOf<RegionEntity?>(null) }
    var sortMode by remember { mutableStateOf(MyListSort.NEWEST) }
    var catalogSearch by remember { mutableStateOf("") }
    var chart by remember { mutableStateOf(0) }

    var showYearMenu by remember { mutableStateOf(false) }
    var showSortMenu by remember { mutableStateOf(false) }
    var showRegionPicker by remember { mutableStateOf(false) }

    val regMap = remember(regions) { regions.associateBy { it.code } }
    val speciesMap = remember(species) { species.associateBy { it.code } }

    val excluded = LocalHybridKeys.current
    val personalMap = remember(personalSpecies, excluded) { personalSpecies.filterNot { isExcludedTaxonCode(it.taxonCode, excluded) }.associateBy { speciesKey(it.taxonCode) } }
    val availableYears = stats?.byYear.orEmpty().map { it.year }.distinct().sortedDescending()
    val filtered = selectedYear != null || selectedRegion != null
    var retry by remember { mutableStateOf(0) }
    val response = key(selectedYear, selectedRegion, stats?.snapshotAt, excluded, retry, regMap) {
        produceState<Result<StatsDataDto>?>(null) {
            if (filtered) {
                try {
                    val path = mutableListOf<String>()
                    val seen = mutableSetOf<String>()
                    var node = selectedRegion
                    while (node != null) {
                        check(seen.add(node.code))
                        path.add(node.name)
                        node = regMap[node.parentCode]
                    }
                    value = Result.success(loadStats(selectedYear, path.reversed()))
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    value = Result.failure(e)
                }
            }
        }
    }.value
    val current = if (filtered) response?.getOrNull() else stats
    if (chart != 0) HistoryChart(current, chart, { chart = it }, { chart = 0 })
    val timeline = current?.speciesTimeline.orEmpty()
    val (myRows, unresolved) = remember(excluded, timeline, speciesMap, sortMode) {
        data class AggRow(
            val code: String,
            val ru: String,
            val firstDate: String,
            val lastDate: String,
            val regionName: String,
            val encounters: Int,
        )
        val missing = mutableSetOf<String>()
        val numeric = speciesMap.values.groupBy { speciesKey(it.code) }
        fun resolve(code: String) = speciesMap[code] ?: numeric[speciesKey(code)]?.singleOrNull()
        val byCode = HashMap<String, AggRow>()
        for (entry in timeline) {
            if (speciesKey(entry.taxonCode).isEmpty() || isExcludedTaxonCode(entry.taxonCode, excluded)) continue
            val sp = resolve(entry.taxonCode)
            if (sp == null) { missing.add(entry.taxonCode); continue }
            byCode[sp.code] = AggRow(sp.code, sp.ru.ifBlank { sp.lat }, entry.firstDate,
                entry.lastDate, "", entry.encounters)
        }
        val list = byCode.values.toList()
        when (sortMode) {
            MyListSort.NEWEST -> list.sortedWith(compareByDescending<AggRow> { it.firstDate }.thenBy { it.ru })
            MyListSort.ALPHA -> list.sortedBy { it.ru }
        } to missing.size
    }

    val nonHybridSpecies = remember(species, excluded) {
        species.excludingTaxonKeys(excluded)
    }
    val allSpeciesFiltered = remember(nonHybridSpecies, catalogSearch) {
        if (catalogSearch.isBlank()) nonHybridSpecies.take(200)
        else nonHybridSpecies.filter { TextNormalize.matchScore(it.ru, it.lat, catalogSearch) > 0 }.take(200)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        BirdHeaderBar(
            title = "Мой список",
            backLabel = "Главная",
            onBack = onBackHome,
        )

        // Hero Summary + Filters matching 01:15
        Surface(
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        val headlineCount = if (mode == MyListMode.MY_LIST) {
                            myRows.size
                        } else nonHybridSpecies.size
                        Text(
                            if (mode == MyListMode.MY_LIST && current == null) "—" else "$headlineCount",
                            style = MaterialTheme.typography.headlineLarge,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            ru.rubirds.app.util.speciesLabel(headlineCount),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(bottom = 4.dp),
                        )
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(
                            selected = mode == MyListMode.MY_LIST,
                            onClick = { mode = MyListMode.MY_LIST },
                            label = { Text("Мои") },
                        )
                        FilterChip(
                            selected = mode == MyListMode.ALL_SPECIES,
                            onClick = { mode = MyListMode.ALL_SPECIES },
                            label = { Text("Все виды") },
                        )
                    }
                }

                if (mode == MyListMode.MY_LIST) {
                    if (unresolved > 0) Text("Нет в справочнике: $unresolved. В итог не включены.", style = MaterialTheme.typography.bodySmall)
                    if (current != null) {
                        Text(
                            "Встреч: ${current.totalEncounters} · Карточек: ${current.totalCards}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        item {
                            Box {
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = MaterialTheme.colorScheme.background,
                                    modifier = Modifier.clickable { showYearMenu = true },
                                ) {
                                    Row(modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Text(selectedYear?.toString() ?: "Все годы", style = MaterialTheme.typography.labelLarge)
                                        Icon(Icons.Default.ArrowDropDown, contentDescription = null, modifier = Modifier.size(18.dp))
                                    }
                                }
                                DropdownMenu(expanded = showYearMenu, onDismissRequest = { showYearMenu = false }) {
                                    DropdownMenuItem(text = { Text("Все годы") }, onClick = { selectedYear = null; showYearMenu = false })
                                    availableYears.forEach { y ->
                                        DropdownMenuItem(text = { Text("$y") }, onClick = { selectedYear = y; showYearMenu = false })
                                    }
                                }
                            }
                        }
                        item {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.background,
                                modifier = Modifier.clickable { showRegionPicker = true },
                            ) {
                                Row(modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Text(selectedRegion?.name ?: "Все регионы", style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Icon(Icons.Default.ArrowDropDown, contentDescription = null, modifier = Modifier.size(18.dp))
                                }
                            }
                        }
                        item {
                            Box {
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = MaterialTheme.colorScheme.background,
                                    modifier = Modifier.clickable { showSortMenu = true },
                                ) {
                                    Row(modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Text(sortMode.label, style = MaterialTheme.typography.labelLarge)
                                        Icon(Icons.Default.ArrowDropDown, contentDescription = null, modifier = Modifier.size(18.dp))
                                    }
                                }
                                DropdownMenu(expanded = showSortMenu, onDismissRequest = { showSortMenu = false }) {
                                    MyListSort.values().forEach { sm ->
                                        DropdownMenuItem(text = { Text(sm.label) }, onClick = { sortMode = sm; showSortMenu = false })
                                    }
                                }
                            }
                        }
                    }
                } else {
                    OutlinedTextField(
                        value = catalogSearch,
                        onValueChange = { catalogSearch = it },
                        placeholder = { Text("Поиск по русскому или латинскому названию") },
                        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            unfocusedContainerColor = MaterialTheme.colorScheme.background,
                            focusedContainerColor = MaterialTheme.colorScheme.background,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
        Divider(color = BirdBrand.DividerGray, thickness = 0.75.dp)

        LazyColumn(
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (mode == MyListMode.MY_LIST) {
                item {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { chart = 1 }, modifier = Modifier.weight(1f)) {
                            Text("По годам")
                        }
                        OutlinedButton(onClick = { chart = 2 }, modifier = Modifier.weight(1f)) {
                            Text("По странам")
                        }
                    }
                }
                if (filtered && response == null) {
                    item {
                        GroupedCard {
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(24.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                CircularProgressIndicator(modifier = Modifier.size(28.dp), strokeWidth = 2.5.dp)
                                Text("Загружаем статистику по выбранному фильтру…", style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                } else if (filtered && response?.isFailure == true) {
                    item {
                        val errMsg = ru.rubirds.app.data.remote.NetworkErrorMapper.toUserMessage(
                            response.exceptionOrNull(),
                            fallback = "Не удалось обновить данные",
                        )
                        GroupedCard {
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(24.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text("Ошибка загрузки выборки", fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.error)
                                Text(errMsg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                OutlinedButton(onClick = { retry++ }) {
                                    Text("Повторить")
                                }
                            }
                        }
                    }
                } else if (myRows.isEmpty()) {
                    item {
                        GroupedCard {
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(24.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text("Нет видов за выбранный период и регион", fontWeight = FontWeight.Medium)
                                Text("Нажмите «Обновить» ниже для синхронизации с RU-BIRDS", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                } else {
                    item {
                        GroupedCard {
                            myRows.forEachIndexed { idx, row ->
                                if (idx > 0) HairlineDivider()
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { speciesMap[row.code]?.let(onOpenSpecies) }
                                        .padding(horizontal = 16.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                                        Text(row.ru, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        val sub = listOfNotNull(
                                            if (row.firstDate.isNotBlank()) "впервые ${row.firstDate}" else null,
                                            row.regionName.ifBlank { null },
                                        ).joinToString(" · ")
                                        if (sub.isNotBlank()) {
                                            Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        }
                                    }
                                    Column(horizontalAlignment = Alignment.End) {
                                        Text("${row.encounters}", fontWeight = FontWeight.Bold)
                                        Text("Встреч", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                            }
                        }
                    }
                }
            } else {
                item {
                    GroupedCard {
                        allSpeciesFiltered.forEachIndexed { idx, sp ->
                            if (idx > 0) HairlineDivider()
                            val ps = personalMap[speciesKey(sp.code)]
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onOpenSpecies(sp) }
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                if (!sp.thumb.isNullOrBlank()) {
                                    AsyncImage(
                                        model = BuildConfig.SITE_BASE_URL + sp.thumb,
                                        contentDescription = sp.ru,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.size(44.dp).clip(RoundedCornerShape(10.dp)),
                                    )
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(sp.ru, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(sp.lat, style = MaterialTheme.typography.bodySmall, fontStyle = FontStyle.Italic, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                if (ps != null) {
                                    Icon(Icons.Default.CheckCircle, contentDescription = "Отмечен", tint = BirdBrand.ActionGreen, modifier = Modifier.size(20.dp))
                                }
                            }
                        }
                    }
                }
            }
        }

        // Bottom refresh bar matching 01:15
        Surface(color = MaterialTheme.colorScheme.surface, modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    when {
                        filtered && response == null -> "Загружаем статистику…"
                        filtered && response?.isFailure == true -> "Не удалось загрузить выборку"
                        current == null -> "Нет серверной статистики"
                        else -> "Серверная статистика"
                    }, modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedButton(
                    onClick = { if (filtered) retry++ else onRefresh() },
                    enabled = !isSyncing,
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                ) {
                    if (filtered && response == null || !filtered && current == null && isSyncing) CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                    else Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Обновить")
                }
            }
        }
    }

    if (showRegionPicker) {
        RegionPickerDialog(
            regions = regions,
            selectedCode = selectedRegion?.code.orEmpty(),
            allowAllOption = true,
            recentCode = selectedRegion?.code.orEmpty(),
            defaultRegionCode = defaultRegionCode,
            detectedRegionCode = detectedRegionCode,
            frequentCodes = frequentRegionCodes,
            onDismiss = { showRegionPicker = false },
            onSelect = { reg ->
                selectedRegion = reg
                showRegionPicker = false
            },
        )
    }

    if (selectedDetail != null) {
        val (taxon, info) = selectedDetail
        val row = myRows.firstOrNull { it.code == taxon.code }
        val ps = personalMap[speciesKey(taxon.code)]
        AlertDialog(
            onDismissRequest = onCloseDetail,
            title = { Text(taxon.ru) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(taxon.lat, style = MaterialTheme.typography.bodyMedium, fontStyle = FontStyle.Italic, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (!taxon.thumb.isNullOrBlank()) {
                        AsyncImage(
                            model = BuildConfig.SITE_BASE_URL + taxon.thumb,
                            contentDescription = taxon.ru,
                            modifier = Modifier.fillMaxWidth().height(160.dp).clip(RoundedCornerShape(12.dp)),
                            contentScale = ContentScale.Fit,
                        )
                    }
                    if (mode == MyListMode.MY_LIST) {
                        if (row != null) Text("Встречи в списке: ${row.encounters} · ${row.firstDate} — ${row.lastDate}")

                    } else if (ps != null) {
                        Text("Ваши встречи: ${ps.encounters} · ${ps.firstDate} — ${ps.lastDate}")
                    } else {
                        Text("Ещё не отмечен в вашем лайфлисте", color = BirdBrand.AmberTarget)
                    }
                    if (info != null && info.byMonth.size == 12) {
                        Text("Встреч в RU-BIRDS: ${info.totalEncounters}", fontWeight = FontWeight.SemiBold)
                        val maxM = (info.byMonth.maxOrNull() ?: 1).coerceAtLeast(1)
                        val monthsRu = listOf("Я", "Ф", "М", "А", "М", "И", "И", "А", "С", "О", "Н", "Д")
                        Row(
                            modifier = Modifier.fillMaxWidth().height(64.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.Bottom,
                        ) {
                            info.byMonth.forEachIndexed { idx, v ->
                                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.weight(1f)) {
                                    val h = ((v.toFloat() / maxM) * 38f).coerceAtLeast(2f)
                                    Surface(modifier = Modifier.width(10.dp).height(h.dp), color = BirdBrand.ActionGreen, shape = RoundedCornerShape(3.dp)) {}
                                    Text(monthsRu[idx], style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = { Button(onClick = onCloseDetail) { Text("Закрыть") } },
        )
    }
}

@Composable
fun SettingsScreen(
    prefs: AppPreferences,
    session: UserSession?,
    regions: List<RegionEntity>,
    offlineMaps: List<OfflineMapRegionEntity>,
    catalogError: String?,
    voiceDiagnostics: List<ru.rubirds.app.voice.VoiceDiagnosticEntry> = emptyList(),
    speciesCount: Int,
    cacheSizeBytes: () -> Long,
    onBackHome: () -> Unit,
    onSelectDefaultRegion: (String, String) -> Unit,
    onSetTheme: (AppThemeMode) -> Unit,
    onUpdateTargets: (Boolean, Boolean, Boolean, TargetPriority, Boolean, Boolean) -> Unit,
    onDownloadRegion: (String) -> Unit,
    onCancelDownload: (String) -> Unit,
    onRemoveOfflineRegion: (String) -> Unit,
    onRefreshCatalogs: () -> Unit,
    onSignOut: () -> Unit,
    detectedRegionCode: String = "",
    frequentRegionCodes: List<String> = emptyList(),
) {
    var showRegionPicker by remember { mutableStateOf(false) }
    var showOfflineDialog by remember { mutableStateOf(false) }

    val syncTimeLabel = remember(prefs.lastCatalogsSyncAt, speciesCount, catalogError) {
        when {
            prefs.lastCatalogsSyncAt > 0L -> DateTimeFormatter.ofPattern("dd.MM.yyyy, HH:mm")
                .withZone(ZoneId.systemDefault())
                .format(Instant.ofEpochMilli(prefs.lastCatalogsSyncAt)) + " · $speciesCount вид."
            catalogError != null -> "ошибка загрузки"
            else -> "не загружены"
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        BirdHeaderBar(
            title = "Настройки",
            backLabel = "Назад",
            onBack = onBackHome,
        )

        LazyColumn(
            modifier = Modifier.weight(1f).navigationBarsPadding(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item {
                SectionLabel("УЧЁТНАЯ ЗАПИСЬ")
                GroupedCard {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("Логин", style = MaterialTheme.typography.bodyLarge)
                        Text(
                            session?.observerName?.ifBlank { session.login } ?: session?.login.orEmpty(),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    HairlineDivider()
                    Box(
                        modifier = Modifier.fillMaxWidth().clickable(onClick = onSignOut).padding(14.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("Выйти", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                    }
                }
            }

            item {
                SectionLabel("НАБЛЮДЕНИЯ")
                GroupedCard {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { showRegionPicker = true }
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Основной регион", style = MaterialTheme.typography.bodyLarge)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(prefs.defaultRegionName.ifBlank { "не выбран" }, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Icon(Icons.Default.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    HairlineDivider()
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Скрывать координаты по умолчанию", modifier = Modifier.weight(1f))
                        Switch(
                            checked = prefs.hideGpsByDefault,
                            onCheckedChange = {
                                onUpdateTargets(prefs.showLifers, prefs.showYearTargets, prefs.showRegionTargets, prefs.targetPriority, it, prefs.voiceBeepFeedback)
                            },
                        )
                    }
                    HairlineDivider()
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Звук/вибрация при голосовом вводе", modifier = Modifier.weight(1f))
                        Switch(
                            checked = prefs.voiceBeepFeedback,
                            onCheckedChange = {
                                onUpdateTargets(prefs.showLifers, prefs.showYearTargets, prefs.showRegionTargets, prefs.targetPriority, prefs.hideGpsByDefault, it)
                            },
                        )
                    }
                }
            }

            item {
                SectionLabel("ЦЕЛИ И ОФОРМЛЕНИЕ")
                GroupedCard {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Порядок в «Что рядом»", style = MaterialTheme.typography.labelLarge)
                        Text("Сначала лайферы, затем новые виды для региона и для года.", style = MaterialTheme.typography.bodyMedium)
                        Text("Тема", style = MaterialTheme.typography.labelLarge)
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(
                                listOf(
                                    AppThemeMode.LIGHT to "Светлая",
                                    AppThemeMode.DARK to "Тёмная",
                                    AppThemeMode.NIGHT to "Ночь/Рассвет",
                                )
                            ) { (m, lbl) ->
                                FilterChip(selected = prefs.themeMode == m, onClick = { onSetTheme(m) }, label = { Text(lbl) })
                            }
                        }
                    }
                }
            }

            item {
                SectionLabel("СПРАВОЧНИКИ И ОФЛАЙН-КАРТЫ")
                GroupedCard {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("Справочники")
                        Text(syncTimeLabel, color = if (catalogError != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (catalogError != null) {
                        Text(
                            catalogError,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                        )
                    }
                    HairlineDivider()
                    Box(
                        modifier = Modifier.fillMaxWidth().clickable(onClick = onRefreshCatalogs).padding(14.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("Обновить справочники", color = BirdBrand.ActionGreen, fontWeight = FontWeight.SemiBold)
                    }
                    HairlineDivider()
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { showOfflineDialog = true }
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Офлайн-карты областей")
                        Icon(Icons.Default.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Divider(color = BirdBrand.DividerGray, thickness = 0.75.dp)
                    val ctx = androidx.compose.ui.platform.LocalContext.current
                    val scope = rememberCoroutineScope()
                    val modelState by ru.rubirds.app.voice.VoiceModelManager.state.collectAsState()
                    val voicePrefs = remember(ctx) {
                        ctx.getSharedPreferences("rubirds_voice_prefs", android.content.Context.MODE_PRIVATE)
                    }
                    LaunchedEffect(Unit) {
                        ru.rubirds.app.voice.VoiceModelManager.refreshState(ctx)
                    }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Офлайн-модель голосового ввода")
                                Text(
                                    when (val ms = modelState) {
                                        is ru.rubirds.app.voice.VoiceModelDownloadState.Installed ->
                                            "Установлена (${ms.sizeBytes / (1024 * 1024)} МБ)"
                                        is ru.rubirds.app.voice.VoiceModelDownloadState.Downloading ->
                                            "Загрузка: ${ms.percent}%"
                                        ru.rubirds.app.voice.VoiceModelDownloadState.Verifying ->
                                            "Проверка SHA-256…"
                                        ru.rubirds.app.voice.VoiceModelDownloadState.Unpacking ->
                                            "Распаковка…"
                                        is ru.rubirds.app.voice.VoiceModelDownloadState.Error ->
                                            ms.message
                                        ru.rubirds.app.voice.VoiceModelDownloadState.NotInstalled ->
                                            "Не загружена (~44 МБ)"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (modelState is ru.rubirds.app.voice.VoiceModelDownloadState.Error)
                                        MaterialTheme.colorScheme.error
                                    else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            when (modelState) {
                                is ru.rubirds.app.voice.VoiceModelDownloadState.Installed -> {
                                    TextButton(onClick = {
                                        scope.launch { ru.rubirds.app.voice.VoiceModelManager.deleteModel(ctx) }
                                    }) { Text("Удалить") }
                                }
                                is ru.rubirds.app.voice.VoiceModelDownloadState.Downloading,
                                ru.rubirds.app.voice.VoiceModelDownloadState.Verifying,
                                ru.rubirds.app.voice.VoiceModelDownloadState.Unpacking -> {
                                    CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
                                }
                                else -> {
                                    TextButton(onClick = {
                                        scope.launch { ru.rubirds.app.voice.VoiceModelManager.downloadAndInstall(ctx) }
                                    }) { Text("Скачать") }
                                }
                            }
                        }
                        if (ru.rubirds.app.BuildConfig.DEBUG && ru.rubirds.app.voice.TinyAsrSpeechRecognitionEngine(ctx).isAvailable()) {
                            var engine by remember { mutableStateOf(voicePrefs.getString("asr_engine", "vosk")) }
                            Text("Движок голосового ввода")
                            Row {
                                listOf("vosk" to "Vosk", "tinyasr" to "TinyASR").forEach { (key, label) ->
                                    TextButton(onClick = {
                                        engine = key
                                        voicePrefs.edit().putString("asr_engine", key).apply()
                                    }) { Text(if (engine == key) "✓ " + label else label) }
                                }
                            }
                        }
                        if (modelState is ru.rubirds.app.voice.VoiceModelDownloadState.Downloading) {
                            LinearProgressIndicator(
                                progress = (modelState as ru.rubirds.app.voice.VoiceModelDownloadState.Downloading).percent / 100f,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                    Divider(color = BirdBrand.DividerGray, thickness = 0.75.dp)
                    if (ru.rubirds.app.BuildConfig.DEBUG) {
                        val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
                        TextButton(enabled = voiceDiagnostics.isNotEmpty(), onClick = {
                            val report = voiceDiagnostics.asReversed().joinToString("\n\n") { entry ->
                                listOf(
                                    entry.timestampMs.toString() + " · сессия " + entry.sessionId + " · " + entry.engine,
                                    "Финал: " + entry.rawTranscript,
                                    "Гипотезы: " + entry.hypotheses.joinToString { it.text + " [" + it.confidence + "]" },
                                    "Выбрано: " + entry.chosenHypothesis,
                                    "Нормализация: " + ru.rubirds.app.voice.VoiceTextNormalizer.normalize(entry.chosenHypothesis),
                                    entry.itemsSummary.joinToString("\n"),
                                    "Пропущено: " + entry.unrecognized.joinToString(),
                                    "Разбор: " + entry.elapsedMs + " мс",
                                ).joinToString("\n")
                            }
                            clipboard.setText(androidx.compose.ui.text.AnnotatedString(report))
                        }) { Text("Копировать журнал голосового ввода (" + voiceDiagnostics.size + ")") }
                    }
                }
            }

            item {
                SectionLabel("О ПРИЛОЖЕНИИ")
                GroupedCard {
                    Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Версия")
                        Text(BuildConfig.VERSION_NAME, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }

    if (showRegionPicker) {
        RegionPickerDialog(
            regions = regions,
            selectedCode = prefs.defaultRegionCode,
            allowAllOption = false,
            recentCode = prefs.defaultRegionCode,
            defaultRegionCode = prefs.defaultRegionCode,
            detectedRegionCode = detectedRegionCode,
            frequentCodes = frequentRegionCodes,
            onDismiss = { showRegionPicker = false },
            onSelect = { reg ->
                if (reg != null) onSelectDefaultRegion(reg.code, reg.name)
                showRegionPicker = false
            },
        )
    }

    if (showOfflineDialog) {
        OfflineMapsManagerDialog(
            regions = offlineMaps,
            cacheSizeBytes = cacheSizeBytes(),
            onDismiss = { showOfflineDialog = false },
            onDownload = onDownloadRegion,
            onCancel = onCancelDownload,
            onRemove = onRemoveOfflineRegion,
        )
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 4.dp, bottom = 6.dp),
    )
}

internal data class ChartBar(val label: String, val species: Int, val lifers: Int? = null)

internal fun chartBars(stats: StatsDataDto?, yearly: Boolean): List<ChartBar> =
    if (yearly) stats?.byYear.orEmpty().sortedByDescending { it.year }.map {
        ChartBar(it.year.toString(), it.speciesCount, it.newLifersCount)
    } else stats?.byCountry.orEmpty().sortedByDescending { it.speciesCount }.map {
        ChartBar(it.name.ifBlank { "Страна не указана" }, it.speciesCount)
    }

@Composable
private fun HistoryChart(stats: StatsDataDto?, mode: Int, select: (Int) -> Unit, close: () -> Unit) {
    val yearly = mode == 1
    val bars = remember(stats, yearly) { chartBars(stats, yearly) }
    val max = (bars.maxOfOrNull { it.species } ?: 0).coerceAtLeast(1).toFloat()
    ru.rubirds.app.ui.components.FullscreenOverlay(onDismissRequest = close) {
        Surface(modifier = Modifier.fillMaxSize()) {
            Column(modifier = Modifier.fillMaxSize()) {
                BirdHeaderBar(title = "Виды за всё время", backLabel = "Мой список", onBack = close)
                Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = yearly, onClick = { select(1) }, label = { Text("По годам") })
                    FilterChip(selected = !yearly, onClick = { select(2) }, label = { Text("По странам") })
                }
                Text(if (yearly) "Оранжевым выделены лайферы — виды, встреченные впервые в жизни."
                    else "Каждый вид учитывается один раз в каждой стране.",
                    modifier = Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodyMedium)
                Text("По данным сервера, без локальных черновиков и фильтров списка",
                    modifier = Modifier.padding(16.dp), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                LazyColumn(
                    modifier = Modifier.weight(1f).navigationBarsPadding(),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(20.dp),
                ) {
                    if (bars.isEmpty()) item { Text("Нет данных. Обновите статистику в «Моём списке».") }
                    items(bars) { bar ->
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(bar.label, Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
                                Text(bar.species.toString() + (bar.lifers?.let { "  ·  лайферов $it" } ?: ""))
                            }
                            Box(Modifier.fillMaxWidth().height(14.dp).clip(RoundedCornerShape(5.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant)) {
                                Box(Modifier.fillMaxWidth(bar.species / max).fillMaxHeight().background(BirdBrand.ActionGreen))
                                bar.lifers?.let { n ->
                                    Box(Modifier.fillMaxWidth(n / max).fillMaxHeight().background(Color(0xFFF19B36)))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

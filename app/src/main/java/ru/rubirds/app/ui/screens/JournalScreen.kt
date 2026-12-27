@file:OptIn(ExperimentalMaterial3Api::class)

package ru.rubirds.app.ui.screens

import ru.rubirds.app.ui.viewmodel.LocalHybridKeys
import ru.rubirds.app.ui.viewmodel.recordedSpeciesCount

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
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Polyline
import ru.rubirds.app.data.local.*
import ru.rubirds.app.ui.components.BirdHeaderBar
import ru.rubirds.app.ui.components.GroupedCard
import ru.rubirds.app.ui.theme.BirdBrand
import java.util.Locale

private enum class JournalFilter(val label: String) {
    ALL("Все"),
    PENDING("Не отправлены"),
    SYNCED("На сервере"),
    DELETED("Удалённые"),
}

@Composable
fun JournalScreen(
    cards: List<CardWithObservations>,
    regions: List<RegionEntity>,
    activeEditSessionCardIds: Set<String> = emptySet(),
    onBackHome: () -> Unit,
    onEditCard: (String) -> Unit,
    onUploadCard: (String) -> Unit,
    onResolve: (CardEntity, Boolean) -> Unit,
    onMarkDelete: (String) -> Unit,
    onReconcileCard: (String) -> Unit = {},
    progress: String,
    onSyncAll: () -> Unit,
) {
    var filter by remember { mutableStateOf(JournalFilter.ALL) }
    var search by remember { mutableStateOf("") }
    var deleteConfirmCard by remember { mutableStateOf<CardWithObservations?>(null) }
    var previewTrackCard by remember { mutableStateOf<CardWithObservations?>(null) }

    val regMap = remember(regions) { regions.associateBy { it.code } }
    // Task 03 + Stage 4: only cards explicitly ready for batch upload (exclude active edit sessions, NEEDS_RECONCILIATION, PENDING_UPLOAD, ERROR, conflicts)
    val unsentCards = remember(cards, activeEditSessionCardIds) {
        cards.filter {
            !it.card.deletionMark &&
                it.card.localId !in activeEditSessionCardIds &&
                it.card.syncState == CardSyncState.FINISHED.name &&
                it.card.conflictJson.isBlank() &&
                it.observations.isNotEmpty()
        }
    }
    val pendingDeleteCards = remember(cards) {
        cards.filter {
            it.card.syncState == CardSyncState.PENDING_DELETE.name && it.card.conflictJson.isBlank()
        }
    }

    val filtered = remember(cards, filter, search) {
        cards.filter { bundle ->
            val c = bundle.card
            val matchesTab = when (filter) {
                JournalFilter.ALL -> !c.deletionMark
                JournalFilter.PENDING -> c.syncState in listOf(
                    CardSyncState.DRAFT.name, CardSyncState.FINISHED.name,
                    CardSyncState.PENDING_UPLOAD.name,
                    CardSyncState.NEEDS_RECONCILIATION.name,
                    CardSyncState.PENDING_DELETE.name,
                    CardSyncState.ERROR.name,
                ) || c.conflictJson.isNotBlank()
                JournalFilter.SYNCED -> c.syncState == CardSyncState.SYNCED.name && !c.deletionMark
                JournalFilter.DELETED -> c.deletionMark || c.syncState == CardSyncState.PENDING_DELETE.name
            }
            val q = search.trim()
            val matchesSearch = q.isEmpty() ||
                c.route.contains(q, ignoreCase = true) ||
                c.number.contains(q, ignoreCase = true) ||
                c.dateIso.contains(q, ignoreCase = true) ||
                bundle.observations.any { ru.rubirds.app.util.TextNormalize.matchScore(it.ruName, it.latName, q) > 0 }
            matchesTab && matchesSearch
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        BirdHeaderBar(
            title = "Журнал",
            backLabel = "Главная",
            onBack = onBackHome,
            actions = {
                IconButton(onClick = onSyncAll, enabled = progress.isBlank()) {
                    Icon(Icons.Default.Sync, contentDescription = "Обновить", tint = BirdBrand.OnHeaderYellow)
                }
            },
        )

        if (progress.isNotBlank()) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            Text(progress, Modifier.padding(horizontal = 16.dp, vertical = 4.dp), style = MaterialTheme.typography.labelMedium)
        }
        Surface(color = MaterialTheme.colorScheme.surface, modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = search,
                    onValueChange = { search = it },
                    placeholder = { Text("Поиск по виду, маршруту, дате") },
                    singleLine = true,
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    shape = RoundedCornerShape(12.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        unfocusedContainerColor = MaterialTheme.colorScheme.background,
                        focusedContainerColor = MaterialTheme.colorScheme.background,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(JournalFilter.values()) { jf ->
                        FilterChip(
                            selected = filter == jf,
                            onClick = { filter = jf },
                            label = { Text(jf.label) },
                        )
                    }
                }
            }
        }
        Divider(color = BirdBrand.DividerGray, thickness = 0.75.dp)

        LazyColumn(
            modifier = Modifier.weight(1f).navigationBarsPadding(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // V03 + V08 + 3.1: Show batch action only on ALL/PENDING tabs when search is empty
            val showBatchBanner = search.isBlank() &&
                (filter == JournalFilter.ALL || filter == JournalFilter.PENDING) &&
                (unsentCards.isNotEmpty() || pendingDeleteCards.isNotEmpty())
            if (showBatchBanner) {
                val totalPending = unsentCards.size + pendingDeleteCards.size
                item {
                    GroupedCard {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    if (pendingDeleteCards.isEmpty()) "Готовы к отправке: ${unsentCards.size}"
                                    else "Ожидают синхронизации: $totalPending",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                )
                                Text(
                                    if (pendingDeleteCards.isEmpty()) "Каждая карточка отправляется отдельно"
                                    else "К отправке: ${unsentCards.size}, на удаление: ${pendingDeleteCards.size}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Button(
                                onClick = {
                                    unsentCards.forEach { onUploadCard(it.card.localId) }
                                    if (pendingDeleteCards.isNotEmpty()) onSyncAll()
                                },
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(12.dp),
                            ) {
                                Text(
                                    if (unsentCards.isEmpty()) "Синхронизировать (${pendingDeleteCards.size})"
                                    else "Отправить готовые (${unsentCards.size})"
                                )
                            }
                        }
                    }
                }
            }

            if (filtered.isEmpty() && progress.isBlank()) {
                item {
                    val emptyMsg = when {
                        search.isNotBlank() -> "По вашему запросу ничего не найдено"
                        filter == JournalFilter.ALL -> "Здесь появятся ваши наблюдения"
                        filter == JournalFilter.PENDING -> "Все готовые карточки отправлены"
                        filter == JournalFilter.SYNCED -> "Нет загруженных карточек"
                        else -> "Нет удалённых карточек"
                    }
                    GroupedCard {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp, vertical = 28.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                emptyMsg,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                            )
                        }
                    }
                }
            }

            items(filtered, key = { it.card.localId }) { bundle ->
                val hybridKeys = LocalHybridKeys.current
                val c = bundle.card
                val resolvedRegion = regMap[c.regionCode]?.name.orEmpty()
                val rName = resolvedRegion.ifBlank { "Регион не выбран" }
                val distinctSp = bundle.observations.recordedSpeciesCount(hybridKeys)
                val timeStr = c.dateIso.drop(11).take(5)
                val cardTitle = when {
                    c.route.isNotBlank() -> c.route
                    resolvedRegion.isNotBlank() -> resolvedRegion
                    timeStr.isNotBlank() -> "Наблюдения в $timeStr"
                    else -> "Наблюдения"
                }
                val (dayStr, monthStr) = formatDayMonth(c.dateIso.take(10))
                val hasUnsavedEdit = c.localId in activeEditSessionCardIds
                val (statusTxt, statusBg, statusFg) = when {
                    hasUnsavedEdit -> Triple("Есть несохранённые правки", BirdBrand.AmberTarget.copy(alpha = 0.20f), BirdBrand.AmberTarget)
                    c.conflictJson.isNotBlank() -> Triple("Конфликт версий", MaterialTheme.colorScheme.errorContainer, MaterialTheme.colorScheme.error)
                    c.deletionMark && c.syncState == CardSyncState.ERROR.name -> Triple("Не удалена", MaterialTheme.colorScheme.errorContainer, MaterialTheme.colorScheme.error)
                    c.syncState == CardSyncState.PENDING_DELETE.name -> Triple("Ожидает удаления", MaterialTheme.colorScheme.secondaryContainer, MaterialTheme.colorScheme.onSecondaryContainer)
                    c.syncState == CardSyncState.NEEDS_RECONCILIATION.name -> Triple("Требуется сверка", MaterialTheme.colorScheme.tertiaryContainer, MaterialTheme.colorScheme.onTertiaryContainer)
                    c.deletionMark -> Triple("Удалена", MaterialTheme.colorScheme.errorContainer, MaterialTheme.colorScheme.error)
                    c.syncState == CardSyncState.PENDING_UPLOAD.name -> Triple("Ожидает отправки", BirdBrand.AmberTarget.copy(alpha = 0.16f), BirdBrand.AmberTarget)
                    c.syncState == CardSyncState.FINISHED.name -> Triple(
                        if (c.serverId.isNotBlank()) "Изменена на устройстве" else "Завершена • на устройстве",
                        MaterialTheme.colorScheme.secondaryContainer,
                        MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                    c.syncState == CardSyncState.SYNCED.name -> Triple("На сервере", BirdBrand.ActionGreen.copy(alpha = 0.14f), BirdBrand.ActionGreen)
                    c.syncState == CardSyncState.ERROR.name -> Triple("Ошибка данных", MaterialTheme.colorScheme.errorContainer, MaterialTheme.colorScheme.error)
                    else -> Triple("Черновик", BirdBrand.AmberTarget.copy(alpha = 0.16f), BirdBrand.AmberTarget)
                }

                GroupedCard(modifier = Modifier.clickable { onEditCard(c.localId) }) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        // V08 / BUG-004: full width for title & stats; status badge placed on its own row below
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.Top,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.width(42.dp)) {
                                Text(dayStr, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                                Text(monthStr, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(
                                    cardTitle,
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (c.route.isNotBlank() && resolvedRegion.isNotBlank()) {
                                    Text(
                                        resolvedRegion,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                // Keep time, species count, and km as non-breaking tokens
                                val statLine = listOf(
                                    timeStr.ifBlank { null },
                                    "$distinctSp\u00A0вид.",
                                    String.format(Locale.US, "%.2f\u00A0км", c.routeLengthKm),
                                ).filterNotNull().joinToString(" · ")
                                Text(
                                    statLine,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Surface(color = statusBg, shape = RoundedCornerShape(8.dp)) {
                                    Text(
                                        statusTxt,
                                        color = statusFg,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                    )
                                }
                            }
                        }

                        if (c.conflictJson.isBlank() && c.deletionMark && c.syncState == CardSyncState.ERROR.name) {
                            TextButton(onClick = { deleteConfirmCard = bundle }) { Text("Повторить удаление") }
                        } else if (c.conflictJson.isBlank() && c.syncState == CardSyncState.NEEDS_RECONCILIATION.name) {
                            TextButton(onClick = { onReconcileCard(c.localId) }, enabled = progress.isBlank()) { Text("Проверить отправку") }
                        } else if (c.conflictJson.isBlank() && c.syncState == CardSyncState.PENDING_DELETE.name && c.lastError.isNotBlank()) {
                            TextButton(onClick = onSyncAll, enabled = progress.isBlank()) { Text("Повторить удаление") }
                        }
                        if (c.conflictJson.isNotBlank()) {
                            var compare by remember(c) { mutableStateOf(false) }
                            Button(onClick = { compare = true }) { Text("Сравнить версии") }
                            if (compare) {
                                val remote = remember(c) { ru.rubirds.app.data.repository.parseConflict(c, c.conflictJson) }
                                if (remote != null) AlertDialog(
                                    onDismissRequest = { compare = false },
                                    title = { Text("Какую версию сохранить?") },
                                    text = {
                                        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                            Text("Выбранная версия заменит другую целиком.")
                                            Text("Телефон", fontWeight = FontWeight.Bold)
                                            if (c.deletionMark) Text("Запрошено удаление")
                                            Text(listOf(c.dateIso, c.route, c.comment, c.observersCsv, "Точек GPS — " + bundle.trackPoints.size).filter { it.isNotBlank() }.joinToString("\n"))
                                            bundle.observations.forEach { Text(it.ruName + " × " + it.count + " " + it.timeStr + " " + it.note) }
                                            Text("Сайт", fontWeight = FontWeight.Bold)
                                            if (remote.deletionMark) Text("Помечена на удаление")
                                            Text(listOf(remote.date, remote.route, remote.comment, remote.observers.joinToString(), "Точек GPS — " + remote.track.orEmpty().size).filter { it.isNotBlank() }.joinToString("\n"))
                                            remote.observations.orEmpty().forEach { Text(it.ru + " × " + it.count + " " + it.time + " " + it.note) }
                                        }
                                    },
                                    confirmButton = { TextButton(onClick = { compare = false; onResolve(c, false) }) {
                                        Text(if (c.deletionMark) "Удалить на сайте" else "Отправить с телефона")
                                    } },
                                    dismissButton = { TextButton(onClick = { compare = false; onResolve(c, true) }) { Text("Принять с сайта") } }
                                )
                            }
                        }
                        if (c.lastError.isNotBlank()) {
                            Text(c.lastError, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            TextButton(onClick = { onEditCard(c.localId) }) { Text("Открыть") }
                            // V03: Show "Отправить" only for cards ready to upload (FINISHED/ERROR with observations, never for SYNCED/DRAFT/PENDING/RECONCILE)
                            val showUploadAction = !c.deletionMark &&
                                c.conflictJson.isBlank() &&
                                bundle.observations.isNotEmpty() &&
                                (c.syncState == CardSyncState.FINISHED.name || c.syncState == CardSyncState.ERROR.name)
                            if (showUploadAction) {
                                TextButton(onClick = { onUploadCard(c.localId) }) { Text("Отправить") }
                            }
                            if (bundle.trackPoints.size >= 2) {
                                IconButton(onClick = { previewTrackCard = bundle }, modifier = Modifier.size(48.dp)) {
                                    Icon(Icons.Default.Route, contentDescription = "Трек", tint = BirdBrand.ActionGreen, modifier = Modifier.size(18.dp))
                                }
                            }
                            Spacer(Modifier.weight(1f))
                            if (!c.deletionMark) {
                                val hasConflict = c.conflictJson.isNotBlank()
                                IconButton(
                                    onClick = {
                                        if (hasConflict) {
                                            onMarkDelete(c.localId)
                                        } else {
                                            deleteConfirmCard = bundle
                                        }
                                    },
                                    modifier = Modifier.size(48.dp),
                                ) {
                                    Icon(
                                        Icons.Default.DeleteOutline,
                                        contentDescription = if (hasConflict) "Сначала разрешите конфликт версий" else "Удалить",
                                        tint = if (hasConflict) MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
                                        else MaterialTheme.colorScheme.error,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    val delBundle = deleteConfirmCard
    if (delBundle != null) {
        AlertDialog(
            onDismissRequest = { deleteConfirmCard = null },
            title = { Text("Пометить карточку на удаление?") },
            text = { Text("Карточка от ${delBundle.card.dateIso.take(10)} будет снята с проведения и помечена на удаление в базе 1С RU-BIRDS.") },
            confirmButton = {
                Button(
                    onClick = { onMarkDelete(delBundle.card.localId); deleteConfirmCard = null },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                ) { Text("Пометить") }
            },
            dismissButton = { TextButton(onClick = { deleteConfirmCard = null }) { Text("Отмена") } },
        )
    }

    val trkBundle = previewTrackCard
    if (trkBundle != null) {
        ru.rubirds.app.ui.components.FullscreenOverlay(onDismissRequest = { previewTrackCard = null }) {
            Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                Column(modifier = Modifier.fillMaxSize()) {
                    BirdHeaderBar(
                        title = String.format(Locale.US, "Трек %.2f км", trkBundle.card.routeLengthKm),
                        subtitle = "${trkBundle.trackPoints.size} точек",
                        backLabel = "Журнал",
                        onBack = { previewTrackCard = null },
                    )
                    Box(modifier = Modifier.fillMaxWidth().weight(1f, fill = true).navigationBarsPadding().clipToBounds()) {
                        AndroidView(
                            modifier = Modifier.fillMaxSize(),
                            factory = { context ->
                                MapView(context).apply {
                                    setTileSource(TileSourceFactory.MAPNIK)
                                    setMultiTouchControls(true)
                                    val pts = trkBundle.trackPoints.map { GeoPoint(it.latitude, it.longitude) }
                                    val poly = Polyline(this).apply {
                                        setPoints(pts)
                                        outlinePaint.color = android.graphics.Color.rgb(20, 108, 67)
                                        outlinePaint.strokeWidth = 7f
                                    }
                                    overlays.add(poly)
                                    pts.firstOrNull()?.let {
                                        controller.setZoom(13.5)
                                        controller.setCenter(it)
                                    }
                                }
                            },
                        )
                    }
                }
            }
        }
    }
}

private fun formatDayMonth(isoDate: String): Pair<String, String> {
    val parts = isoDate.split('-')
    if (parts.size < 3) return isoDate to ""
    val day = parts[2].trimStart('0').ifBlank { "1" }
    val monthName = when (parts[1]) {
        "01" -> "янв"
        "02" -> "фев"
        "03" -> "мар"
        "04" -> "апр"
        "05" -> "май"
        "06" -> "июн"
        "07" -> "июл"
        "08" -> "авг"
        "09" -> "сен"
        "10" -> "окт"
        "11" -> "ноя"
        "12" -> "дек"
        else -> parts[1]
    }
    return day to monthName
}

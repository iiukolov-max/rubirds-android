package ru.rubirds.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ru.rubirds.app.data.local.TaxonEntity
import ru.rubirds.app.ui.theme.BirdBrand
import ru.rubirds.app.util.TextNormalize
import ru.rubirds.app.voice.*

/**
 * Compact active listening strip shown directly below the species search bar.
 * Never takes over the whole screen or hides the observation list.
 */
@Composable
fun CompactVoiceListeningStrip(
    state: SpeechEngineState,
    onFinish: () -> Unit,
    onCancel: () -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val isListening = state is SpeechEngineState.Listening
    val showProgress = state is SpeechEngineState.Preparing || state is SpeechEngineState.Processing || state is SpeechEngineState.Speaking
    val isError = state is SpeechEngineState.Error

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp),
        shape = RoundedCornerShape(12.dp),
        color = if (isError) MaterialTheme.colorScheme.errorContainer else Color(0xFFEFF8F1),
        tonalElevation = 1.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(CircleShape)
                    .background(
                        when {
                            isError -> MaterialTheme.colorScheme.error
                            isListening -> Color(0xFFC62828)
                            else -> BirdBrand.ActionGreen
                        }
                    ),
                contentAlignment = Alignment.Center,
            ) {
                if (showProgress) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        color = Color.White,
                        strokeWidth = 2.dp,
                    )
                } else {
                    Icon(
                        if (isError) Icons.Default.Warning else Icons.Default.Mic,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }

            Text(
                text = when (state) {
                    is SpeechEngineState.Listening -> state.partialText.ifBlank { "Слушаю… Назовите вид и количество" }
                    SpeechEngineState.Preparing -> "Подготовка микрофона…"
                    SpeechEngineState.Processing -> "Разбираю фразу…"
                    SpeechEngineState.Speaking -> "Озвучиваю результат…"
                    is SpeechEngineState.Error -> state.message
                    SpeechEngineState.Idle -> ""
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (isError) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )

            if (isListening) {
                IconButton(onClick = onFinish, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Default.Stop, contentDescription = "Готово", tint = BirdBrand.ActionGreen)
                }
            } else if (state is SpeechEngineState.Error && state.isRecoverable) {
                TextButton(onClick = onRetry, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)) {
                    Text("Повтор", style = MaterialTheme.typography.labelMedium)
                }
            }
            IconButton(onClick = onCancel, modifier = Modifier.size(32.dp)) {
                Icon(Icons.Default.Close, contentDescription = "Отмена", tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/**
 * Compact preview/confirmation panel for parsed voice observations:
 *   Большая синица          [-] 3 [+] [×]
 *   Обыкновенный поползень  [-] 1 [+] [×]
 *   [Добавить наблюдения]
 */
@Composable
fun CompactVoiceDraftCard(
    items: List<VoiceParsedItem>,
    unrecognized: List<String>,
    catalog: List<TaxonEntity>,
    onUpdateCount: (String, Int) -> Unit,
    onSetCount: (String, Int) -> Unit,
    onReplaceTaxon: (String, TaxonEntity) -> Unit,
    onRemoveItem: (String) -> Unit,
    onSetDuplicateResolution: (String, DuplicateResolution) -> Unit,
    onConfirmAll: () -> Unit,
    onMicAgain: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (items.isEmpty() && unrecognized.isEmpty()) return

    var pickingForItemId by remember { mutableStateOf<String?>(null) }
    var editingCountItem by remember { mutableStateOf<VoiceParsedItem?>(null) }

    val readyCount = items.count { it.isReadyToSave() }
    val pendingCount = items.size - readyCount

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 2.dp,
        shadowElevation = 2.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "Распознанные наблюдения",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    IconButton(onClick = onMicAgain, modifier = Modifier.size(30.dp)) {
                        Icon(Icons.Default.Mic, contentDescription = "Добавить голосом", tint = BirdBrand.ActionGreen, modifier = Modifier.size(18.dp))
                    }
                    IconButton(onClick = onDismiss, modifier = Modifier.size(30.dp)) {
                        Icon(Icons.Default.Close, contentDescription = "Закрыть", tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
                    }
                }
            }

            items.forEach { item ->
                VoiceDraftItemRow(
                    item = item,
                    onPickTaxon = { pickingForItemId = item.id },
                    onQuickSelectCandidate = { taxon -> onReplaceTaxon(item.id, taxon) },
                    onDecrement = { onUpdateCount(item.id, -1) },
                    onIncrement = { onUpdateCount(item.id, 1) },
                    onTapCount = { editingCountItem = item },
                    onRemove = { onRemoveItem(item.id) },
                    onDuplicateChoice = { res -> onSetDuplicateResolution(item.id, res) },
                )
            }

            if (unrecognized.isNotEmpty()) {
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.55f),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        "Не распознано: ${unrecognized.joinToString(", ")}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Button(
                    onClick = onConfirmAll,
                    enabled = readyCount > 0,
                    colors = ButtonDefaults.buttonColors(containerColor = BirdBrand.ActionGreen),
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(vertical = 8.dp, horizontal = 12.dp),
                ) {
                    Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        when {
                            readyCount > 0 && pendingCount > 0 -> "Добавить $readyCount (ещё $pendingCount уточнить)"
                            readyCount > 0 -> "Добавить наблюдения ($readyCount)"
                            else -> "Требуется уточнение ($pendingCount)"
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }

    // Species replacement / disambiguation dialog
    pickingForItemId?.let { itemId ->
        val item = items.firstOrNull { it.id == itemId }
        if (item == null) {
            pickingForItemId = null
        } else {
            var query by remember(itemId) { mutableStateOf(item.speciesFragment) }
            val filtered = remember(query, catalog) {
                if (query.isBlank()) item.candidates.map { it.taxon }.ifEmpty { catalog.take(30) }
                else catalog.mapNotNull { sp ->
                    val sc = TextNormalize.matchScore(sp.ru, sp.lat, query)
                    if (sc > 0) sp to sc else null
                }.sortedByDescending { it.second }.take(30).map { it.first }
            }
            AlertDialog(
                onDismissRequest = { pickingForItemId = null },
                title = { Text("Выберите вид") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = query,
                            onValueChange = { query = it },
                            singleLine = true,
                            label = { Text("Поиск вида") },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        LazyColumn(modifier = Modifier.heightIn(max = 260.dp)) {
                            items(filtered, key = { it.code }) { sp ->
                                TextButton(
                                    onClick = {
                                        onReplaceTaxon(itemId, sp)
                                        pickingForItemId = null
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text(sp.ru, modifier = Modifier.fillMaxWidth())
                                }
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { pickingForItemId = null }) { Text("Закрыть") }
                },
            )
        }
    }

    // Manual numeric count editor dialog
    editingCountItem?.let { item ->
        var text by remember(item.id) { mutableStateOf((item.count.value ?: 1).toString()) }
        AlertDialog(
            onDismissRequest = { editingCountItem = null },
            title = { Text("Количество особей") },
            text = {
                OutlinedTextField(
                    value = text,
                    onValueChange = { v -> text = v.filter { it.isDigit() }.take(6) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    label = { Text(item.matchedTaxon?.ru ?: item.speciesFragment) },
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val parsed = text.toIntOrNull()?.coerceIn(1, 100000) ?: 1
                    onSetCount(item.id, parsed)
                    editingCountItem = null
                }) { Text("Сохранить") }
            },
            dismissButton = {
                TextButton(onClick = { editingCountItem = null }) { Text("Отмена") }
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun VoiceDraftItemRow(
    item: VoiceParsedItem,
    onPickTaxon: () -> Unit,
    onQuickSelectCandidate: (TaxonEntity) -> Unit,
    onDecrement: () -> Unit,
    onIncrement: () -> Unit,
    onTapCount: () -> Unit,
    onRemove: () -> Unit,
    onDuplicateChoice: (DuplicateResolution) -> Unit,
) {
    val bgColor = when {
        item.matchedTaxon == null || item.isAmbiguous -> Color(0xFFFFF8E1)
        item.tier == VoiceConfidenceTier.MEDIUM -> Color(0xFFF3F8FF)
        else -> MaterialTheme.colorScheme.background
    }
    Surface(
        color = bgColor,
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 7.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clickable(onClick = onPickTaxon),
                ) {
                    Text(
                        text = item.matchedTaxon?.ru ?: "Уточнить: «${item.speciesFragment}»",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = if (item.matchedTaxon != null) FontWeight.Medium else FontWeight.SemiBold,
                        color = if (item.matchedTaxon != null) MaterialTheme.colorScheme.onSurface else Color(0xFF8A5A00),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (item.notReadyReason.isNotBlank() && !item.isReadyToSave()) {
                        Text(
                            text = item.notReadyReason,
                            style = MaterialTheme.typography.labelSmall,
                            color = Color(0xFF8A5A00),
                        )
                    } else if (item.count.needsConfirmation) {
                        Text(
                            text = when (item.count.kind) {
                                VoiceCountKind.RANGE -> "Диапазон: ${item.count.raw} (уточните)"
                                VoiceCountKind.APPROXIMATE -> "Примерно: ${item.count.raw} (уточните)"
                                VoiceCountKind.LOWER_BOUND -> "Не меньше: ${item.count.raw} (уточните)"
                                VoiceCountKind.UPPER_BOUND -> "Не больше: ${item.count.raw} (уточните)"
                                VoiceCountKind.UNKNOWN -> "Количество неизвестно (${item.count.raw})"
                                VoiceCountKind.INVALID -> item.count.reason.ifBlank { "Некорректное количество" }
                                else -> "Уточните количество"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = Color(0xFF8A5A00),
                        )
                    }
                }

                // [-] count [+] [×]
                IconButton(onClick = onDecrement, modifier = Modifier.size(28.dp)) {
                    Icon(Icons.Default.Remove, contentDescription = "Уменьшить", modifier = Modifier.size(16.dp))
                }
                Text(
                    text = item.count.displayLabel(),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clickable(onClick = onTapCount)
                        .padding(horizontal = 4.dp),
                )
                IconButton(onClick = onIncrement, modifier = Modifier.size(28.dp)) {
                    Icon(Icons.Default.Add, contentDescription = "Увеличить", modifier = Modifier.size(16.dp))
                }
                IconButton(onClick = onRemove, modifier = Modifier.size(28.dp)) {
                    Icon(Icons.Default.Close, contentDescription = "Удалить", tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(16.dp))
                }
            }

            // Quick candidate chips for ambiguous or low-confidence items
            if ((item.matchedTaxon == null || item.isAmbiguous) && item.candidates.isNotEmpty()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    item.candidates.take(2).forEach { cand ->
                        AssistChip(
                            onClick = { onQuickSelectCandidate(cand.taxon) },
                            label = {
                                Text(
                                    cand.taxon.ru,
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                            modifier = Modifier.weight(1f, fill = false),
                        )
                    }
                }
            }

            // Duplicate species resolution when taxon is already in the current card
            if (item.matchedTaxon != null && (item.existingCount ?: 0) > 0) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "В карточке: ${item.existingCount}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FilterChip(
                        selected = item.duplicateResolution != DuplicateResolution.REPLACE,
                        onClick = { onDuplicateChoice(DuplicateResolution.ADD) },
                        label = { Text("Добавить", style = MaterialTheme.typography.labelSmall) },
                    )
                    FilterChip(
                        selected = item.duplicateResolution == DuplicateResolution.REPLACE,
                        onClick = { onDuplicateChoice(DuplicateResolution.REPLACE) },
                        label = { Text("Заменить", style = MaterialTheme.typography.labelSmall) },
                    )
                }
            }
        }
    }
}

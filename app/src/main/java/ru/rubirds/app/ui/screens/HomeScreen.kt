package ru.rubirds.app.ui.screens

import ru.rubirds.app.ui.viewmodel.LocalHybridKeys
import ru.rubirds.app.ui.viewmodel.recordedSpeciesCount

import androidx.compose.foundation.background
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MenuBook
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material.icons.outlined.FormatListBulleted
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ru.rubirds.app.data.local.CardSyncState
import ru.rubirds.app.data.local.CardWithObservations
import ru.rubirds.app.location.LiveTrackState
import ru.rubirds.app.security.UserSession
import ru.rubirds.app.ui.components.BirdHeaderBar
import ru.rubirds.app.ui.theme.BirdBrand
import java.util.Locale

@Composable
fun HomeScreen(
    session: UserSession?,
    activeDraft: CardWithObservations?,
    liveTrack: LiveTrackState,
    pendingCount: Int,
    currentDay: java.time.LocalDate = java.time.LocalDate.now(),
    catalogError: String?,
    speciesCount: Int,
    isSyncing: Boolean,
    syncStage: String,
    onStartNewObservation: () -> Unit,
    onContinueObservation: () -> Unit,
    onRetryCatalogs: () -> Unit,
) {
    val obsLabel = session?.observerName?.ifBlank { session.login } ?: session?.login.orEmpty()
    val hasDraftContent = activeDraft != null &&
        activeDraft.card.syncState == CardSyncState.DRAFT.name &&
        (activeDraft.observations.isNotEmpty() || activeDraft.trackPoints.isNotEmpty() ||
              activeDraft.card.route.isNotBlank() || activeDraft.card.comment.isNotBlank() || liveTrack.isRecording)
    val isTodayDraft = activeDraft != null && ru.rubirds.app.data.repository.isCardForToday(activeDraft.card.dateIso, currentDay)
    val hasActiveDraftContent = hasDraftContent && isTodayDraft
    val hasStaleDraft = hasDraftContent && !isTodayDraft

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        BirdHeaderBar(
            title = "RU-BIRDS",
            subtitle = if (isSyncing) syncStage.ifBlank { "Обновление…" } else "RU-BIRDS · $obsLabel",
            actions = {
                if (isSyncing) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = BirdBrand.OnHeaderYellow,
                    )
                }
            },
        )

        BoxWithConstraints(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
        ) {
            val minContentHeight = maxHeight
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .defaultMinSize(minHeight = minContentHeight)
                    .padding(horizontal = 24.dp, vertical = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterVertically),
            ) {
                if (catalogError != null && speciesCount == 0) {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.errorContainer,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                "Справочники видов и регионов не загружены",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                            )
                            Text(
                                catalogError,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                            )
                            TextButton(
                                onClick = onRetryCatalogs,
                                contentPadding = PaddingValues(0.dp),
                            ) {
                                Text("Повторить загрузку", fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }

                val actionLabel = if (hasActiveDraftContent) "Продолжить наблюдение" else "Начать наблюдение"
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.clickable(
                        role = androidx.compose.ui.semantics.Role.Button,
                        onClickLabel = actionLabel,
                        onClick = if (hasActiveDraftContent) onContinueObservation else onStartNewObservation,
                    ),
                ) {
                    // Giant yellow Start button matching reference design
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(184.dp)
                            .shadow(elevation = 10.dp, shape = CircleShape, spotColor = BirdBrand.HeaderYellow)
                            .clip(CircleShape)
                            .background(BirdBrand.HeaderYellow),
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = Color.White.copy(alpha = 0.25f),
                            modifier = Modifier.size(164.dp),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    Icons.Outlined.Explore,
                                    contentDescription = null,
                                    tint = BirdBrand.OnHeaderYellow,
                                    modifier = Modifier.size(74.dp),
                                )
                            }
                        }
                    }

                    Text(
                        actionLabel,
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onBackground,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                val hybridKeys = LocalHybridKeys.current
                if (hasStaleDraft && activeDraft != null) {
                    val spCnt = activeDraft.observations.recordedSpeciesCount(hybridKeys)
                    val dayStr = activeDraft.card.dateIso.take(10).split("-").reversed().joinToString(".")
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surface,
                        tonalElevation = 2.dp,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                "Незавершённый черновик от $dayStr · $spCnt вид.",
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                "Новая карточка создаётся отдельно на каждый день.",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                TextButton(onClick = onContinueObservation, contentPadding = PaddingValues(0.dp)) {
                                    Text("Завершить карточку", fontWeight = FontWeight.SemiBold)
                                }
                                TextButton(onClick = onStartNewObservation, contentPadding = PaddingValues(0.dp)) {
                                    Text("Начать сегодняшнюю")
                                }
                            }
                        }
                    }
                }
                if (hasActiveDraftContent && activeDraft != null) {
                    val spCnt = activeDraft.observations.recordedSpeciesCount(hybridKeys)
                    val dist = if (liveTrack.isRecording) liveTrack.distanceKm else activeDraft.card.routeLengthKm
                    Surface(
                        shape = RoundedCornerShape(20.dp),
                        color = MaterialTheme.colorScheme.surface,
                        tonalElevation = 2.dp,
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                String.format(Locale.US, "Черновик: %d вид. · %.2f км", spCnt, dist),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.Medium,
                            )
                            TextButton(
                                onClick = onStartNewObservation,
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 2.dp),
                            ) {
                                Text("Начать новое", style = MaterialTheme.typography.labelLarge)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun HomeBottomDock(
    pendingCount: Int,
    onOpenJournal: () -> Unit,
    onOpenNearby: () -> Unit,
    onOpenMyList: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    // Bottom floating pill dock placed inside Scaffold.bottomBar so Snackbar always sits strictly above it
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.background)
            .navigationBarsPadding()
            .padding(horizontal = 18.dp, vertical = 12.dp),
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(26.dp),
            color = MaterialTheme.colorScheme.surface,
            shadowElevation = 6.dp,
            tonalElevation = 2.dp,
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                DockItem(
                    icon = Icons.Default.MenuBook,
                    label = "Журнал",
                    a11yLabel = "Журнал",
                    badgeCount = pendingCount,
                    onClick = onOpenJournal,
                    modifier = Modifier.weight(0.95f),
                )
                DockItem(
                    icon = Icons.Default.MyLocation,
                    label = "Рядом",
                    a11yLabel = "Что рядом",
                    onClick = onOpenNearby,
                    modifier = Modifier.weight(0.9f),
                )
                DockItem(
                    icon = Icons.Outlined.FormatListBulleted,
                    label = "Список",
                    a11yLabel = "Мой список",
                    onClick = onOpenMyList,
                    modifier = Modifier.weight(0.9f),
                )
                DockItem(
                    icon = Icons.Default.Settings,
                    label = "Настройки",
                    a11yLabel = "Настройки",
                    onClick = onOpenSettings,
                    modifier = Modifier.weight(1.25f),
                )
            }
        }
    }
}

@Composable
private fun DockItem(
    icon: ImageVector,
    label: String,
    a11yLabel: String = label,
    badgeCount: Int = 0,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 6.dp, horizontal = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box {
            Icon(
                icon,
                contentDescription = a11yLabel,
                tint = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.size(23.dp),
            )
            if (badgeCount > 0) {
                Surface(
                    shape = CircleShape,
                    color = BirdBrand.ActionGreen,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .offset(x = 8.dp, y = (-5).dp)
                        .defaultMinSize(minWidth = 17.dp, minHeight = 17.dp),
                ) {
                    Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 4.dp)) {
                        Text(
                            "$badgeCount",
                            color = Color.White,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
            }
        }
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            softWrap = false,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

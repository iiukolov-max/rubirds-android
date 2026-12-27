@file:OptIn(ExperimentalMaterial3Api::class)

package ru.rubirds.app.ui.screens

import ru.rubirds.app.ui.viewmodel.LocalHybridKeys
import ru.rubirds.app.ui.viewmodel.recordedSpeciesCount
import ru.rubirds.app.ui.viewmodel.recordedIndividualCount

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import kotlinx.coroutines.launch
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import ru.rubirds.app.data.local.*
import ru.rubirds.app.location.LiveTrackState
import ru.rubirds.app.ui.components.*
import ru.rubirds.app.ui.theme.BirdBrand
import ru.rubirds.app.util.ClipboardUtils
import ru.rubirds.app.util.GeoUtils
import ru.rubirds.app.util.LatLon
import ru.rubirds.app.util.TextNormalize
import ru.rubirds.app.voice.VoiceEngineState
import ru.rubirds.app.voice.VoiceMatchResult
import java.util.Locale

private enum class ChecklistSubPage { LIST, FINISH }

@Composable
fun ChecklistScreen(
    activeCardBundle: CardWithObservations?,
    species: List<TaxonEntity>,
    regions: List<RegionEntity>,
    biotopes: List<BiotopeEntity>,
    weatherList: List<WeatherEntity>,
    criteria: List<BreedingCriterionEntity>,
    seasonalScores: Map<String, Double>,
    regionChecklist: List<RegionalChecklistEntryEntity>,
    regionChecklistName: String = "",
    countryChecklist: List<RegionalChecklistEntryEntity> = emptyList(),
    countryChecklistName: String = "",
    catalogError: String?,
    liveTrack: LiveTrackState,
    voiceState: VoiceEngineState,
    voiceSuggestions: List<VoiceMatchResult>,
    currentGps: LatLon?,
    currentDay: java.time.LocalDate = java.time.LocalDate.now(),
    liferBanner: String?,
    onBackHome: () -> Unit,
    onDismissLifer: () -> Unit,
    onRetryCatalogs: () -> Unit,
    onUpdateCard: ((CardEntity) -> CardEntity) -> Unit,
    onAddSpecies: (TaxonEntity, Int, Double?, Double?, Boolean, Boolean, ru.rubirds.app.data.repository.CoordinateSource, String?) -> Unit,
    onIncrement: (ObservationEntity, Boolean) -> Unit,
    onUpdateObservation: (ObservationEntity, Boolean, (Boolean) -> Unit) -> Unit,
    onUpdateCommonCardCoordinates: (Double, Double, (Boolean) -> Unit) -> Unit = { _, _, cb -> cb(false) },
    onRemoveObservation: (ObservationEntity) -> Unit,
    onUploadCard: () -> Unit,
    onSaveWithoutUpload: () -> Unit,
    onToggleTrack: () -> Unit,
    onStartVoice: (Boolean) -> Unit,
    voiceNotice: String,
    voicePending: Boolean,
    onVoiceChoice: (TaxonEntity) -> Unit,
    onResetVoice: () -> Unit,
    onDismissChoice: () -> Unit,
    onStartSmartVoice: (Boolean) -> Unit = {},
    smartVoiceActive: Boolean = false,
    canCorrectVoice: Boolean = false,
    onCorrectLastVoiceSpecies: (TaxonEntity) -> Unit = {},
    onFinishSmartVoice: () -> Unit = {},
    onCancelSmartVoice: () -> Unit = {},
    onDismissVoiceDraft: () -> Unit = {},
    onUpdateVoiceDraftCount: (String, Int) -> Unit = { _, _ -> },
    onSetVoiceDraftCount: (String, Int) -> Unit = { _, _ -> },
    onReplaceVoiceDraftTaxon: (String, TaxonEntity) -> Unit = { _, _ -> },
    onRemoveVoiceDraftItem: (String) -> Unit = {},
    onSetVoiceDraftDuplicateResolution: (String, ru.rubirds.app.voice.DuplicateResolution) -> Unit = { _, _ -> },
    onCommitVoiceDraft: () -> Unit = {},
    speechState: ru.rubirds.app.voice.SpeechEngineState = ru.rubirds.app.voice.SpeechEngineState.Idle,
    voiceDraftItems: List<ru.rubirds.app.voice.VoiceParsedItem> = emptyList(),
    voiceUnrecognized: List<String> = emptyList(),
    onStopVoice: () -> Unit,
    seen: ru.rubirds.app.ui.viewmodel.SeenHistory,
    countryCode: String,
    defaultRegionCode: String = "",
    detectedRegionCode: String = "",
    frequentRegionCodes: List<String> = emptyList(),
    regionCrossing: ru.rubirds.app.ui.components.RegionCrossingPrompt? = null,
    onCrossingCreateNewCard: () -> Unit = {},
    onCrossingSetCountry: () -> Unit = {},
    onDismissCrossing: () -> Unit = {},
    onRegionSelected: (String) -> Unit,
    onRequestLocation: () -> Unit,
    hasActiveEditSession: Boolean = false,
    activeEditHasChanges: Boolean = false,
    draftObservationJson: String = "",
    onBeginEditSession: ((Boolean) -> Unit) -> Unit = { it(true) },
    onDequeueAndBeginEdit: ((Boolean) -> Unit) -> Unit = { it(true) },
    onSaveDraftObservation: (String) -> Unit = {},
    draftOwner: String = "",
    readFieldDraft: (String, String, String) -> String = { _, _, _ -> "" },
    writeFieldDraft: (String, String, String, String) -> Unit = { _, _, _, _ -> },
    onCommitEditSession: ((ru.rubirds.app.data.repository.CommitEditOutcome) -> Unit) -> Unit = {},
    onDiscardEditSession: (() -> Unit) -> Unit = {},
    onRestoreFromServer: (String, (Boolean) -> Unit) -> Unit = { _, _ -> },
) {
    val ctx = LocalContext.current
    val card = activeCardBundle?.card
    val observations = activeCardBundle?.observations.orEmpty()
    // B8 + V02: derive completion reactively from current lifecycle/date/deletion state and observable currentDay
    val isCompletedCard = card != null && ru.rubirds.app.data.repository.CardPolicy.isCompletedCard(card, currentDay)
    val isEditingCompleted = isCompletedCard && hasActiveEditSession
    val isReadOnly = isCompletedCard && !isEditingCompleted
    val allowAutoGps = !isCompletedCard
    val allowExplicitGps = card != null && ru.rubirds.app.data.repository.CardPolicy.canUseExplicitCurrentGps(card, currentDay)

    var showDiscardSessionConfirm by remember(card?.localId) { mutableStateOf(false) }
    var showExitUnsavedDialog by remember(card?.localId) { mutableStateOf(false) }
    var showRestoreConfirm by remember(card?.localId) { mutableStateOf(false) }
    var showDequeueConfirm by remember(card?.localId) { mutableStateOf(false) }
    var showCardMenu by remember(card?.localId) { mutableStateOf(false) }
    var resumedSessionPromptDismissed by remember(card?.localId) { mutableStateOf(false) }
    var startedSessionInThisVisit by remember(card?.localId) { mutableStateOf(false) }
    var restoredDraftObsState by remember(card?.localId) { mutableStateOf<ru.rubirds.app.data.repository.DraftObservationEditorState?>(null) }
    val showResumeSessionDialog = isCompletedCard && hasActiveEditSession && !startedSessionInThisVisit && !resumedSessionPromptDismissed

    val pointPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { onRequestLocation() }
    LaunchedEffect(activeCardBundle?.card?.localId, regions.isEmpty(), allowAutoGps) {
        if (activeCardBundle == null || regions.isEmpty() || !allowAutoGps) return@LaunchedEffect
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED)
            pointPermission.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
        else onRequestLocation()
    }
    var subPage by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(ChecklistSubPage.LIST) }
    var searching by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var searchAllSpecies by remember { mutableStateOf(false) }
    var constrained by remember { mutableStateOf(true) }
    var voiceMode by remember { mutableStateOf(false) }
    var showRegionPicker by remember { mutableStateOf(false) }
    var editingObservation by remember { mutableStateOf<ObservationEntity?>(null) }
    var checklistWarning by remember { mutableStateOf<ru.rubirds.app.data.repository.OutOfChecklistWarning?>(null) }
    // B4: historical point selection state for retrospective additions (reset per card)
    var lastRetrospectivePoint by remember(card?.localId) { mutableStateOf<LatLon?>(null) }
    var pendingRetrospectiveTaxon by remember(card?.localId) { mutableStateOf<TaxonEntity?>(null) }
    var showRetrospectiveMapPicker by remember(card?.localId) { mutableStateOf(false) }

    val cardTrackLatLons = remember(activeCardBundle?.trackPoints) {
        activeCardBundle?.trackPoints.orEmpty()
            .filter { ru.rubirds.app.data.repository.isValidCoordinatePair(it.latitude, it.longitude) }
            .map { LatLon(it.latitude, it.longitude) }
    }
    val cardReferencePoints = remember(observations) {
        observations.mapNotNull { o ->
            val la = o.latitude
            val lo = o.longitude
            if (la != null && lo != null && ru.rubirds.app.data.repository.isValidCoordinatePair(la, lo)) {
                LatLon(la, lo) to o.ruName
            } else null
        }
    }
    val historicalFallbackPoint = remember(lastRetrospectivePoint, cardReferencePoints, cardTrackLatLons) {
        lastRetrospectivePoint
            ?: cardReferencePoints.firstOrNull()?.first
            ?: cardTrackLatLons.firstOrNull()
            ?: LatLon(55.7558, 37.6173)
    }

    LaunchedEffect(isCompletedCard) {
        if (isCompletedCard) {
            voiceMode = false
            onStopVoice()
            if (!isEditingCompleted) {
                searching = false
                searchQuery = ""
                showRegionPicker = false
                pendingRetrospectiveTaxon = null
                showRetrospectiveMapPicker = false
            }
        }
    }

    val locPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        if (grants.values.any { it }) onToggleTrack()
    }
    val micPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) onStartVoice(constrained)
    }

    val smartMicPrefs = remember { ctx.getSharedPreferences("rubirds_voice_prefs", android.content.Context.MODE_PRIVATE) }
    var showFirstVoiceChoice by remember { mutableStateOf(false) }
    var pendingOffline by remember { mutableStateOf(false) }
    var voiceSetupError by remember { mutableStateOf("") }
    val smartMicPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) onStartSmartVoice(pendingOffline)
        else voiceSetupError = "Разрешите доступ к микрофону для голосового ввода."
    }
    val startSmartVoice: (Boolean) -> Unit = { offline ->
        voiceSetupError = ""
        val micGranted = ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (micGranted) onStartSmartVoice(offline)
        else {
            pendingOffline = offline
            smartMicPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }
    val voiceModelScope = rememberCoroutineScope()
    val voiceModelState by ru.rubirds.app.voice.VoiceModelManager.state.collectAsState()
    val modelBusy = voiceModelState is ru.rubirds.app.voice.VoiceModelDownloadState.Downloading ||
        voiceModelState is ru.rubirds.app.voice.VoiceModelDownloadState.Verifying ||
        voiceModelState is ru.rubirds.app.voice.VoiceModelDownloadState.Unpacking
    val triggerSmartVoice: () -> Unit = {
        val installed = ru.rubirds.app.voice.VoiceModelManager.isInstalled(ctx)
        when {
            modelBusy -> Unit
            smartMicPrefs.getString("asr_engine", "vosk") == "tinyasr" -> startSmartVoice(true)
            installed -> startSmartVoice(true)
            else -> showFirstVoiceChoice = true
        }
    }
    if (showFirstVoiceChoice) {
        AlertDialog(
            onDismissRequest = { showFirstVoiceChoice = false },
            title = { Text("Скачать модель Vosk") },
            text = { Text("Модель нужна один раз. После установки голосовой ввод работает без интернета.") },
            confirmButton = {
                TextButton(onClick = {
                    showFirstVoiceChoice = false
                    voiceSetupError = ""
                    voiceModelScope.launch {
                        if (ru.rubirds.app.voice.VoiceModelManager.downloadAndInstall(ctx)) startSmartVoice(true)
                        else voiceSetupError = "Не удалось скачать модель Vosk."
                    }
                }) { Text("Скачать") }
            },
            dismissButton = { TextButton(onClick = { showFirstVoiceChoice = false }) { Text("Отмена") } },
        )
    }

    val checklistSet = remember(regionChecklist) { regionChecklist.map { it.taxonCode }.toSet() }
    val resolvedRegionName = remember(card?.regionCode, regions) {
        regions.firstOrNull { it.code == card?.regionCode }?.name.orEmpty()
    }
    val regionName = resolvedRegionName.ifBlank { "Регион не выбран" }
    val cardHeaderTitle = remember(card?.route, resolvedRegionName, card?.dateIso) {
        val routeTitle = card?.route?.trim().orEmpty()
        when {
            routeTitle.isNotBlank() -> routeTitle
            resolvedRegionName.isNotBlank() -> resolvedRegionName
            else -> formatCardFallbackTitle(card?.dateIso.orEmpty())
        }
    }
    val isTrackingThisCard = liveTrack.isRecording && card != null && liveTrack.activeCardId == card.localId

    val groupedObserved = remember(observations) {
        observations.sortedByDescending { it.sortOrder }
    }

    val searchCandidates = remember(species, searchQuery, searchAllSpecies, checklistSet, seasonalScores) {
        val useRegionOnly = !searchAllSpecies && checklistSet.isNotEmpty()
        val base = species.asSequence().filter { sp ->
            if (useRegionOnly) sp.code in checklistSet else true
        }
        if (searchQuery.isBlank()) {
            base.sortedWith(
                compareByDescending<TaxonEntity> { seasonalScores[it.code] ?: 0.0 }
                    .thenBy { it.ru }
            ).take(120).toList()
        } else {
            base.mapNotNull { sp ->
                val sc = TextNormalize.matchScore(sp.ru, sp.lat, searchQuery)
                if (sc > 0) sp to (sc * 10.0 + (seasonalScores[sp.code] ?: 0.0)) else null
            }.sortedByDescending { it.second }.map { it.first }.take(120).toList()
        }
    }

    if (showResumeSessionDialog) {
        AlertDialog(
            onDismissRequest = { resumedSessionPromptDismissed = true },
            title = { Text("Есть несохранённые правки") },
            text = { Text("Для этой карточки сохранена незавершённая рабочая копия. Продолжить редактирование или отменить изменения?") },
            confirmButton = {
                Button(onClick = {
                    resumedSessionPromptDismissed = true
                    // BUG-07: restore unfinished observation editor fields if process died mid-edit
                    if (draftObservationJson.isNotBlank()) {
                        val draft = runCatching {
                            ru.rubirds.app.data.remote.NetworkModule.json.decodeFromString<ru.rubirds.app.data.repository.DraftObservationEditorState>(
                                draftObservationJson
                            )
                        }.getOrNull()
                        val targetObs = draft?.let { d -> observations.firstOrNull { it.localObsId == d.localObsId } }
                        if (draft != null && targetObs != null) {
                            restoredDraftObsState = draft
                            editingObservation = targetObs
                        }
                    }
                }) {
                    Text("Продолжить редактирование")
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    resumedSessionPromptDismissed = true
                    onDiscardEditSession { }
                }) {
                    Text("Отменить изменения")
                }
            },
        )
    }

    if (showDequeueConfirm) {
        AlertDialog(
            onDismissRequest = { showDequeueConfirm = false },
            title = { Text("Карточка ожидает отправки") },
            text = { Text("Чтобы изменить карточку, необходимо снять её с очереди отправки.") },
            confirmButton = {
                Button(onClick = {
                    showDequeueConfirm = false
                    startedSessionInThisVisit = true
                    onDequeueAndBeginEdit { }
                }) {
                    Text("Снять с очереди и редактировать")
                }
            },
            dismissButton = {
                TextButton(onClick = { showDequeueConfirm = false }) {
                    Text("Отмена")
                }
            },
        )
    }

    if (showDiscardSessionConfirm) {
        AlertDialog(
            onDismissRequest = { showDiscardSessionConfirm = false },
            title = { Text("Отменить изменения?") },
            text = { Text("Будут отменены только правки текущего сеанса. Прежняя сохранённая версия карточки на устройстве останется без изменений.") },
            confirmButton = {
                Button(onClick = {
                    showDiscardSessionConfirm = false
                    onDiscardEditSession { }
                }) {
                    Text("Отменить изменения")
                }
            },
            dismissButton = {
                TextButton(onClick = { showDiscardSessionConfirm = false }) {
                    Text("Продолжить")
                }
            },
        )
    }

    if (showExitUnsavedDialog) {
        AlertDialog(
            onDismissRequest = { showExitUnsavedDialog = false },
            title = { Text("Несохранённые изменения") },
            text = { Text("Сохранить изменения карточки на устройстве перед выходом?") },
            confirmButton = {
                Button(onClick = {
                    showExitUnsavedDialog = false
                    onCommitEditSession { outcome ->
                        if (outcome == ru.rubirds.app.data.repository.CommitEditOutcome.COMMITTED_WITH_CHANGES ||
                            outcome == ru.rubirds.app.data.repository.CommitEditOutcome.NO_CHANGES_DISCARDED
                        ) {
                            onBackHome()
                        }
                    }
                }) {
                    Text("Сохранить")
                }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { showExitUnsavedDialog = false }) {
                        Text("Продолжить")
                    }
                    TextButton(onClick = {
                        showExitUnsavedDialog = false
                        onDiscardEditSession { onBackHome() }
                    }) {
                        Text("Отменить изменения")
                    }
                }
            },
        )
    }

    if (showRestoreConfirm && card != null) {
        AlertDialog(
            onDismissRequest = { showRestoreConfirm = false },
            title = { Text("Восстановить с сервера?") },
            text = { Text("Заменить карточку версией с сервера? Все сохранённые на этом устройстве изменения этой карточки, которые ещё не отправлены, будут потеряны.") },
            confirmButton = {
                Button(onClick = {
                    showRestoreConfirm = false
                    onRestoreFromServer(card.localId) { }
                }) {
                    Text("Восстановить")
                }
            },
            dismissButton = {
                TextButton(onClick = { showRestoreConfirm = false }) {
                    Text("Отмена")
                }
            },
        )
    }

    androidx.activity.compose.BackHandler(enabled = isCompletedCard && hasActiveEditSession && editingObservation == null && subPage == ChecklistSubPage.LIST) {
        if (activeEditHasChanges) {
            showExitUnsavedDialog = true
        } else {
            onDiscardEditSession { onBackHome() }
        }
    }

    val obsDetail = editingObservation
    if (obsDetail != null) {
        val fieldCard = card?.localId?.takeUnless { isCompletedCard }
        val fieldDraft = remember(draftOwner, fieldCard, obsDetail.localObsId) {
            fieldCard?.let { id ->
                val json = readFieldDraft(draftOwner, id, obsDetail.localObsId)
                if (json.isBlank()) null else runCatching {
                    ru.rubirds.app.data.remote.NetworkModule.json.decodeFromString<ru.rubirds.app.data.repository.DraftObservationEditorState>(json)
                }.getOrNull()?.takeIf { it.localObsId == obsDetail.localObsId }
            }
        }
        fun saveEditor(json: String) {
            if (fieldCard != null) writeFieldDraft(draftOwner, fieldCard, obsDetail.localObsId, json)
            else if (isEditingCompleted) onSaveDraftObservation(json)
        }
        var isSavingObservation by remember(obsDetail.localObsId) { mutableStateOf(false) }
        val detailFallback = if (isCompletedCard) historicalFallbackPoint else (currentGps ?: historicalFallbackPoint)
        ObservationDetailPage(
            observation = obsDetail,
            species = species,
            criteria = criteria,
            regionName = regionName,
            checklistSet = checklistSet,
            seasonalScores = seasonalScores,
            seen = seen,
            introducedKeys = ru.rubirds.app.ui.viewmodel.introducedKeysForRegionChain(
                card?.regionCode,
                regions,
                ru.rubirds.app.ui.viewmodel.LocalIntroduced.current,
            ),
            fallbackLat = detailFallback.lat,
            fallbackLon = detailFallback.lon,
            referencePoints = cardReferencePoints,
            trackPoints = cardTrackLatLons,
            readOnly = isReadOnly,
            allowGps = allowExplicitGps,
            isCompletedCard = isCompletedCard,
            cardGpsInHeader = card?.gpsInHeader,
            isLastObservation = observations.size <= 1,
            isSaving = isSavingObservation,
            initialDraftState = fieldDraft ?: restoredDraftObsState?.takeIf { it.localObsId == obsDetail.localObsId },
            onPersistDraftState = if (fieldCard != null || isEditingCompleted) { st ->
                val json = if (st == null) "" else runCatching {
                    ru.rubirds.app.data.remote.NetworkModule.json.encodeToString(
                        ru.rubirds.app.data.repository.DraftObservationEditorState.serializer(),
                        st,
                    )
                }.getOrDefault("")
                saveEditor(json)
            } else null,
            onSave = { updated, explicitCoordChange ->
                if (isSavingObservation) return@ObservationDetailPage
                if (!isReadOnly && (explicitCoordChange || ru.rubirds.app.data.repository.hasObservationContentChanges(obsDetail, updated))) {
                    // BUG-16 + BUG-23 + RC8: block duplicate taps, pass explicitCoordChange flag
                    val targetObsId = obsDetail.localObsId
                    isSavingObservation = true
                    onUpdateObservation(updated, explicitCoordChange) { ok ->
                        isSavingObservation = false
                        if (ok && !isCompletedCard) saveEditor("")
                        if (ok && editingObservation?.localObsId == targetObsId) {
                            restoredDraftObsState = null
                            editingObservation = null
                        }
                    }
                } else {
                    saveEditor("")
                    restoredDraftObsState = null
                    editingObservation = null
                }
            },
            onDiscard = {
                saveEditor("")
                restoredDraftObsState = null
                editingObservation = null
            },
            onDelete = {
                if (!isReadOnly) {
                    if (!isCompletedCard) saveEditor("")
                    onRemoveObservation(obsDetail)
                }
                restoredDraftObsState = null
                editingObservation = null
            },
        )
        return
    }

    if (subPage == ChecklistSubPage.FINISH && card != null) {
        FinishCardPage(
            card = card,
            observations = observations,
            regionName = regionName,
            trackDistanceKm = if (isTrackingThisCard) liveTrack.distanceKm else card.routeLengthKm,
            isEditingCompletedSession = isCompletedCard && hasActiveEditSession,
            fallbackLat = historicalFallbackPoint.lat,
            fallbackLon = historicalFallbackPoint.lon,
            referencePoints = cardReferencePoints,
            trackPoints = cardTrackLatLons,
            onBack = { subPage = ChecklistSubPage.LIST },
            onUpdateCard = onUpdateCard,
            onUpdateCommonCardCoordinates = onUpdateCommonCardCoordinates,
            onUpload = {
                onStopVoice()
                onUploadCard()
                onBackHome()
            },
            onSaveOnly = {
                onStopVoice()
                onSaveWithoutUpload()
                onBackHome()
            },
            onCloseWithoutFinish = {
                onStopVoice()
                onBackHome()
            },
        )
        return
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        BirdHeaderBar(
            title = cardHeaderTitle,
            subtitle = when {
                isReadOnly && resolvedRegionName.isBlank() -> "Регион не выбран · просмотр"
                isReadOnly -> "просмотр"
                isCompletedCard && resolvedRegionName.isBlank() -> "Регион не выбран · редактирование"
                isCompletedCard -> "редактирование"
                resolvedRegionName.isBlank() -> "Выбрать регион"
                else -> "изменить регион"
            },
            backLabel = "",
            onBack = {
                onStopVoice()
                if (isCompletedCard && hasActiveEditSession) {
                    if (activeEditHasChanges) {
                        showExitUnsavedDialog = true
                    } else {
                        onDiscardEditSession { onBackHome() }
                    }
                } else {
                    onBackHome()
                }
            },
            onTitleClick = if (isCompletedCard) null else ({ showRegionPicker = true }),
            actions = {
                if (isCompletedCard && hasActiveEditSession) {
                    TextButton(onClick = { subPage = ChecklistSubPage.FINISH }) {
                        Text(
                            "Сведения",
                            color = BirdBrand.OnHeaderYellow,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                } else if (isReadOnly && card != null && card.serverId.isNotBlank()) {
                    Box {
                        IconButton(onClick = { showCardMenu = true }) {
                            Icon(
                                Icons.Default.MoreVert,
                                contentDescription = "Меню карточки",
                                tint = BirdBrand.OnHeaderYellow,
                            )
                        }
                        DropdownMenu(
                            expanded = showCardMenu,
                            onDismissRequest = { showCardMenu = false },
                        ) {
                            DropdownMenuItem(
                                text = { Text("Восстановить с сервера") },
                                onClick = {
                                    showCardMenu = false
                                    showRestoreConfirm = true
                                },
                            )
                        }
                    }
                }
                if (allowAutoGps) {
                    IconButton(onClick = {
                        val fine = ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                        if (fine) onToggleTrack()
                        else locPermissionLauncher.launch(
                            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
                        )
                    }) {
                        Icon(
                            if (isTrackingThisCard) Icons.Default.StopCircle else Icons.Default.Route,
                            contentDescription = "Трек GPS",
                            tint = if (isTrackingThisCard) Color(0xFFB71C1C) else BirdBrand.OnHeaderYellow,
                        )
                    }
                }
            },
        )

        // Sub-header info strip matching 00:12
        Surface(
            color = BirdBrand.HeaderYellow.copy(alpha = 0.25f),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 7.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val startTime = card?.dateIso?.drop(11)?.take(5).orEmpty().ifBlank { "—" }
                val dist = if (isTrackingThisCard) liveTrack.distanceKm else (card?.routeLengthKm ?: 0.0)
                Text(
                    String.format(Locale.US, "с %s · %.2f км", startTime, dist),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                val hybridKeys = LocalHybridKeys.current
                Text(
                    "Видов: ${observations.recordedSpeciesCount(hybridKeys)}",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        if (liferBanner != null) {
            Surface(
                color = MaterialTheme.colorScheme.tertiaryContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("★ $liferBanner", fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onTertiaryContainer)
                    TextButton(onClick = onDismissLifer, contentPadding = PaddingValues(0.dp)) { Text("ОК") }
                }
            }
        }

        if (voiceMode) {
            DisposableEffect(Unit) { onDispose { onStopVoice() } }
            VoiceModeBody(
                voiceState = voiceState,
                suggestions = voiceSuggestions,
                observed = groupedObserved,
                onToggleVoice = {
                    if (voiceState is VoiceEngineState.Listening) {
                        onStopVoice()
                    } else {
                        val micGranted = ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                        if (micGranted) onStartVoice(constrained)
                        else micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    }
                },
                notice = voiceNotice,
                pending = voicePending,
                catalog = species,
                constrained = constrained,
                onDictionary = {
                    constrained = it
                    if (voiceState is VoiceEngineState.Listening) onStartVoice(it)
                },
                onReset = onResetVoice,
                dismiss = onDismissChoice,
                onPickSuggestion = onVoiceChoice,
                onTapObs = { editingObservation = it },
                modifier = Modifier.weight(1f),
            )
        } else {
            // "+ Добавить вид" or live Search field (hidden in read-only view mode)
            if (!isReadOnly) {
            Surface(
                color = MaterialTheme.colorScheme.surface,
                modifier = Modifier.fillMaxWidth(),
            ) {
                if (!searching) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .clickable {
                                    searching = true
                                    searchAllSpecies = false
                                }
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(Icons.Default.Add, contentDescription = null, tint = BirdBrand.ActionGreen)
                            Text(
                                "Добавить вид",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Medium,
                            )
                        }
                        if (allowAutoGps) {
                            IconButton(
                                onClick = {
                                    if (smartVoiceActive) {
                                        onFinishSmartVoice()
                                    } else {
                                        triggerSmartVoice()
                                    }
                                },
                            ) {
                                Icon(
                                    if (smartVoiceActive) Icons.Default.Stop else Icons.Default.Mic,
                                    contentDescription = "Голосовой ввод видов",
                                    tint = if (smartVoiceActive) Color(0xFFC62828) else BirdBrand.ActionGreen,
                                )
                            }
                        }
                    }
                } else {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        OutlinedTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            placeholder = { Text("Название вида") },
                            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                            trailingIcon = if (allowAutoGps) {
                                {
                                    IconButton(
                                        onClick = {
                                            if (smartVoiceActive) {
                                                onFinishSmartVoice()
                                            } else {
                                                triggerSmartVoice()
                                            }
                                        },
                                    ) {
                                        Icon(
                                            if (smartVoiceActive) Icons.Default.Stop else Icons.Default.Mic,
                                            contentDescription = "Голосовой ввод видов",
                                            tint = if (smartVoiceActive) Color(0xFFC62828) else BirdBrand.ActionGreen,
                                        )
                                    }
                                }
                            } else null,
                            singleLine = true,
                            shape = RoundedCornerShape(12.dp),
                            colors = OutlinedTextFieldDefaults.colors(
                                unfocusedContainerColor = MaterialTheme.colorScheme.background,
                                focusedContainerColor = MaterialTheme.colorScheme.background,
                            ),
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = {
                            searching = false
                            searchQuery = ""
                        }) {
                            Text("Отмена")
                        }
                    }
                }
            }
            if (voiceModelState is ru.rubirds.app.voice.VoiceModelDownloadState.Downloading ||
                voiceModelState is ru.rubirds.app.voice.VoiceModelDownloadState.Verifying ||
                voiceModelState is ru.rubirds.app.voice.VoiceModelDownloadState.Unpacking
            ) {
                Surface(
                    color = Color(0xFFEFF8F1),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                ) {
                    Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            when (val ms = voiceModelState) {
                                is ru.rubirds.app.voice.VoiceModelDownloadState.Downloading -> "Загрузка офлайн-модели: ${ms.percent}%"
                                ru.rubirds.app.voice.VoiceModelDownloadState.Verifying -> "Проверка целостности модели…"
                                ru.rubirds.app.voice.VoiceModelDownloadState.Unpacking -> "Распаковка модели…"
                                else -> ""
                            },
                            style = MaterialTheme.typography.labelSmall,
                        )
                        if (voiceModelState is ru.rubirds.app.voice.VoiceModelDownloadState.Downloading) {
                            LinearProgressIndicator(
                                progress = (voiceModelState as ru.rubirds.app.voice.VoiceModelDownloadState.Downloading).percent / 100f,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
            }
            if (speechState !is ru.rubirds.app.voice.SpeechEngineState.Idle) {
                ru.rubirds.app.ui.components.CompactVoiceListeningStrip(
                    state = speechState,
                    onFinish = onFinishSmartVoice,
                    onCancel = onCancelSmartVoice,
                    onRetry = triggerSmartVoice,
                )
            }
            if (voiceSetupError.isNotBlank() || voiceNotice.isNotBlank() || canCorrectVoice) {
                var correct by remember { mutableStateOf(false) }
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(voiceSetupError.ifBlank { voiceNotice }, Modifier.weight(1f),
                        style = MaterialTheme.typography.labelSmall, maxLines = 2)
                    if (canCorrectVoice) TextButton(onClick = {
                        onCancelSmartVoice()
                        correct = true
                    }) { Text("Исправить вид") }
                }
                if (correct) {
                    var query by remember { mutableStateOf("") }
                    val matches = remember(query, species) {
                        val label = query.trim()
                        if (label.isBlank()) emptyList() else species.asSequence()
                            .filter { it.isSpecies && !it.isFolder &&
                                TextNormalize.matchScore(it.ru, it.lat, label) > 0 }
                            .take(20).toList()
                    }
                    AlertDialog(
                        onDismissRequest = { correct = false },
                        title = { Text("Исправить последнюю голосовую встречу") },
                        text = {
                            Column {
                                OutlinedTextField(query, { query = it }, label = { Text("Название вида") }, singleLine = true)
                                LazyColumn(Modifier.heightIn(max = 230.dp)) {
                                    items(matches) { taxon ->
                                        TextButton(onClick = { correct = false; onCorrectLastVoiceSpecies(taxon) }) {
                                            Text(taxon.ru)
                                        }
                                    }
                                }
                            }
                        },
                        confirmButton = { TextButton(onClick = { correct = false }) { Text("Закрыть") } },
                    )
                }
            }
            Divider(color = BirdBrand.DividerGray, thickness = 0.75.dp)
            }

            LazyColumn(
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (searching && !isReadOnly) {
                    if (species.isEmpty()) {
                        item {
                            GroupedCard {
                                Column(
                                    modifier = Modifier.padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text("Справочник видов пуст", fontWeight = FontWeight.SemiBold)
                                    Text(
                                        catalogError ?: "Нажмите для загрузки справочника с сервера.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Button(onClick = onRetryCatalogs) { Text("Загрузить справочники") }
                                }
                            }
                        }
                    } else {
                        item {
                            Text(
                                if (!searchAllSpecies && checklistSet.isNotEmpty())
                                    "Виды региона · $regionName"
                                else
                                    "Все виды базы (${species.size})",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(start = 4.dp),
                            )
                        }
                        item {
                            val introducedMapForSearch = ru.rubirds.app.ui.viewmodel.LocalIntroduced.current
                            val introducedForSearch = remember(card?.regionCode, regions, introducedMapForSearch) {
                                ru.rubirds.app.ui.viewmodel.introducedKeysForRegionChain(card?.regionCode, regions, introducedMapForSearch)
                            }
                            GroupedCard {
                                searchCandidates.forEachIndexed { idx, sp ->
                                    if (idx > 0) HairlineDivider()
                                    val isLifer = seen.isLifer(sp.code) && ru.rubirds.app.ui.viewmodel.speciesKey(sp.code) !in introducedForSearch
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable {
                                                if (isCompletedCard) {
                                                    val commonState = ru.rubirds.app.data.repository.analyzeCommonGps(card?.gpsInHeader, observations)
                                                    if (commonState is ru.rubirds.app.data.repository.CommonGpsState.Individual) {
                                                        pendingRetrospectiveTaxon = sp
                                                    } else {
                                                        onAddSpecies(
                                                            sp, 1, null, null, true, false,
                                                            ru.rubirds.app.data.repository.CoordinateSource.REUSED_CARD_POINT, null,
                                                        )
                                                    }
                                                } else {
                                                    onAddSpecies(
                                                        sp, 1, null, null, false, allowAutoGps,
                                                        ru.rubirds.app.data.repository.CoordinateSource.LIVE_GPS, null,
                                                    )
                                                }
                                                searching = false
                                                searchQuery = ""
                                            }
                                            .padding(horizontal = 16.dp, vertical = 12.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                ru.rubirds.app.util.russianSpeciesTitle(sp.ru, sp.lat),
                                                style = MaterialTheme.typography.bodyLarge,
                                                fontWeight = FontWeight.Medium,
                                            )
                                            Text(
                                                sp.lat,
                                                style = MaterialTheme.typography.bodySmall,
                                                fontStyle = FontStyle.Italic,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                        if (isLifer) {
                                            Surface(
                                                color = BirdBrand.AmberTarget.copy(alpha = 0.14f),
                                                shape = RoundedCornerShape(8.dp),
                                            ) {
                                                Text(
                                                    "Лайфер",
                                                    color = BirdBrand.AmberTarget,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        if (!searchAllSpecies && checklistSet.isNotEmpty()) {
                            item {
                                OutlinedButton(
                                    onClick = { searchAllSpecies = true },
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(14.dp),
                                ) {
                                    Text("Искать во всех видах (${species.size})")
                                }
                            }
                        }
                    }
                } else {
                    if (groupedObserved.isEmpty()) {
                        item {
                            GroupedCard {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(24.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text(
                                        "В этой карточке пока нет видов",
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    Text(
                                        "Нажмите «+ Добавить вид» сверху или включите голосовой ввод микрофоном.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    } else {
                        item {
                            GroupedCard {
                                groupedObserved.forEachIndexed { idx, obs ->
                                    if (idx > 0) HairlineDivider()
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable { editingObservation = obs }
                                            .padding(horizontal = 14.dp, vertical = 12.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    ) {
                                        Surface(
                                            shape = RoundedCornerShape(10.dp),
                                            color = MaterialTheme.colorScheme.surfaceVariant,
                                            modifier = Modifier
                                                .defaultMinSize(minWidth = 38.dp, minHeight = 36.dp)
                                                .then(
                                                    if (!isReadOnly) {
                                                        Modifier.clickable { onIncrement(obs, isCompletedCard) }
                                                    } else Modifier
                                                ),
                                        ) {
                                            Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 8.dp)) {
                                                Text(
                                                    if (isReadOnly) "${obs.count}" else "${obs.count}  +1",
                                                    style = MaterialTheme.typography.titleSmall,
                                                    fontWeight = FontWeight.Bold,
                                                )
                                            }
                                        }
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                obs.ruName,
                                                style = MaterialTheme.typography.bodyLarge,
                                                fontWeight = FontWeight.Medium,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            val metaSub = listOf(
                                                obs.timeStr.trim(),
                                                obs.gps.ifBlank { "Без координат" },
                                            ).filter { it.isNotBlank() }.joinToString(" · ")
                                            Text(
                                                metaSub,
                                                style = MaterialTheme.typography.bodySmall,
                                                fontStyle = FontStyle.Italic,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                        if (!isReadOnly) {
                                            species.firstOrNull { it.code == obs.taxonCode }?.let { taxon ->
                                                TextButton(onClick = {
                                                    if (isCompletedCard) {
                                                        pendingRetrospectiveTaxon = taxon
                                                    } else {
                                                        onAddSpecies(
                                                            taxon, 1, null, null, false, allowAutoGps,
                                                            ru.rubirds.app.data.repository.CoordinateSource.LIVE_GPS, null,
                                                        )
                                                    }
                                                }) {
                                                    Text("+ Точка")
                                                }
                                            }
                                        }
                                        Icon(
                                            Icons.Default.ChevronRight,
                                            contentDescription = "Детали",
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // V09: Hide bottom action bar while searching so "Завершить" cannot be tapped accidentally above the keyboard
        if (!searching && (!isReadOnly || (card != null && !card.deletionMark))) {
            Surface(
                color = MaterialTheme.colorScheme.background,
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (!isReadOnly && observations.isEmpty()) {
                        Text(
                            "Добавьте хотя бы один вид",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else if (isReadOnly) {
                        Text(
                            "Режим просмотра",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        Spacer(Modifier.width(1.dp))
                    }
                    if (isReadOnly) {
                        val canSendNow = card != null &&
                            card.syncState == CardSyncState.FINISHED.name &&
                            observations.isNotEmpty() &&
                            !card.deletionMark &&
                            card.conflictJson.isBlank()
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (canSendNow) {
                                OutlinedButton(
                                    onClick = onUploadCard,
                                    shape = RoundedCornerShape(14.dp),
                                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                                ) {
                                    Text("Отправить", fontWeight = FontWeight.SemiBold)
                                }
                            }
                            Button(
                                onClick = {
                                    if (card != null && ru.rubirds.app.data.repository.requiresDequeueBeforeEdit(card)) {
                                        showDequeueConfirm = true
                                    } else {
                                        startedSessionInThisVisit = true
                                        onBeginEditSession { }
                                    }
                                },
                                shape = RoundedCornerShape(14.dp),
                                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
                            ) {
                                Text(
                                    "Редактировать",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        }
                    } else if (isCompletedCard && hasActiveEditSession) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            OutlinedButton(
                                onClick = {
                                    if (activeEditHasChanges) {
                                        showDiscardSessionConfirm = true
                                    } else {
                                        onDiscardEditSession { }
                                    }
                                },
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(14.dp),
                            ) {
                                Text("Отменить")
                            }
                            Button(
                                enabled = activeEditHasChanges && observations.isNotEmpty(),
                                onClick = {
                                    onCommitEditSession { }
                                },
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(14.dp),
                            ) {
                                Text("Сохранить", fontWeight = FontWeight.SemiBold)
                            }
                        }
                    } else {
                        val canFinishDraft = card != null &&
                            ru.rubirds.app.data.repository.CardPolicy.check(
                                card,
                                ru.rubirds.app.data.repository.CardOperation.FINISH_CARD,
                                today = currentDay,
                                observationsCount = observations.size,
                            ).isAllowed
                        val introducedMap = ru.rubirds.app.ui.viewmodel.LocalIntroduced.current
                        val introducedForCard = remember(card?.regionCode, regions, introducedMap) {
                            val out = linkedSetOf<String>()
                            val byCode = regions.associateBy { it.code }
                            var curCode = card?.regionCode.orEmpty()
                            val visited = mutableSetOf<String>()
                            while (curCode.isNotBlank() && visited.add(curCode)) {
                                out += introducedMap[ru.rubirds.app.ui.viewmodel.speciesKey(curCode)].orEmpty()
                                curCode = byCode[curCode]?.parentCode.orEmpty()
                            }
                            out
                        }
                        Button(
                            onClick = {
                                val warn = ru.rubirds.app.data.repository.findOutOfChecklistSpecies(
                                    observations = observations,
                                    regionChecklistCodes = regionChecklist.map { it.taxonCode },
                                    countryChecklistCodes = countryChecklist.map { it.taxonCode },
                                    regionName = regionChecklistName.ifBlank { regionName },
                                    countryName = countryChecklistName,
                                    introducedInRegionCodes = introducedForCard,
                                )
                                if (!warn.isEmpty) {
                                    checklistWarning = warn
                                } else {
                                    subPage = ChecklistSubPage.FINISH
                                }
                            },
                            enabled = observations.isNotEmpty(),
                            shape = RoundedCornerShape(14.dp),
                            contentPadding = PaddingValues(horizontal = 24.dp, vertical = 12.dp),
                        ) {
                            Text(
                                if (canFinishDraft) "Завершить" else "Сохранить",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
            }
        }
    }

    val warn = checklistWarning
    if (warn != null) {
        AlertDialog(
            onDismissRequest = { checklistWarning = null },
            title = { Text("Вы уверены, что не ошиблись?") },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (warn.missingInCountry.isNotEmpty()) {
                        val cTitle = if (warn.countryName.isNotBlank()) {
                            "Отсутствуют в списке страны (${warn.countryName}):"
                        } else {
                            "Отсутствуют в списке страны:"
                        }
                        Text(cTitle, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.error)
                        warn.missingInCountry.forEach { spName ->
                            Text("• $spName", style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                    if (warn.missingInRegionOnly.isNotEmpty()) {
                        val rTitle = if (warn.regionName.isNotBlank()) {
                            "Отсутствуют в списке области (${warn.regionName}):"
                        } else {
                            "Отсутствуют в списке области:"
                        }
                        Text(rTitle, fontWeight = FontWeight.SemiBold)
                        warn.missingInRegionOnly.forEach { spName ->
                            Text("• $spName", style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                    Text(
                        "Проверьте, пожалуйста, правильность определения видов перед завершением карточки.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        checklistWarning = null
                        subPage = ChecklistSubPage.FINISH
                    },
                ) {
                    Text("Да, продолжить")
                }
            },
            dismissButton = {
                TextButton(onClick = { checklistWarning = null }) {
                    Text("Проверить список")
                }
            },
        )
    }

    if (showRegionPicker && card != null) {
        RegionPickerDialog(
            regions = regions,
            selectedCode = card.regionCode,
            allowAllOption = false,
            recentCode = card.regionCode,
            countryCode = countryCode,
            defaultRegionCode = defaultRegionCode,
            detectedRegionCode = detectedRegionCode,
            frequentCodes = frequentRegionCodes,
            onDismiss = { showRegionPicker = false },
            onSelect = { reg ->
                if (reg != null) {
                    onRegionSelected(reg.code)
                }
                showRegionPicker = false
            },
        )
    }

    val retroTaxon = pendingRetrospectiveTaxon
    if (retroTaxon != null && !showRetrospectiveMapPicker) {
        val uniqueObsPoints = remember(observations) {
            observations.mapNotNull { o ->
                val la = o.latitude
                val lo = o.longitude
                if (la != null && lo != null && ru.rubirds.app.data.repository.isValidCoordinatePair(la, lo)) {
                    listOf(o.localObsId, LatLon(la, lo), o.ruName, GeoUtils.formatGps(la, lo), o.timeStr.trim())
                } else null
            }.distinctBy { it[3] as String }.take(4)
        }
        var retroGpsLoading by remember(retroTaxon.code) { mutableStateOf(false) }
        var retroGpsToken by remember(retroTaxon.code) { mutableStateOf(0) }
        var retroGpsPoint by remember(retroTaxon.code) { mutableStateOf<LatLon?>(null) }
        var retroGpsStatus by remember(retroTaxon.code) { mutableStateOf("") }
        var retroGpsError by remember(retroTaxon.code) { mutableStateOf("") }

        val retroGpsPermLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.RequestPermission()
        ) { granted ->
            if (granted) {
                retroGpsError = ""
                retroGpsStatus = ""
                retroGpsLoading = true
                retroGpsToken++
            } else {
                retroGpsLoading = false
                retroGpsError = "Нет разрешения на точный GPS. Выберите точку на карте."
            }
        }

        val startExplicitTodayGps: () -> Unit = {
            if (allowExplicitGps) {
                val hasFine = ContextCompat.checkSelfPermission(
                    ctx,
                    Manifest.permission.ACCESS_FINE_LOCATION,
                ) == PackageManager.PERMISSION_GRANTED
                if (!hasFine) {
                    retroGpsPermLauncher.launch(Manifest.permission.ACCESS_FINE_LOCATION)
                } else {
                    retroGpsError = ""
                    retroGpsStatus = ""
                    retroGpsLoading = true
                    retroGpsToken++
                }
            }
        }

        DisposableEffect(retroGpsToken, retroTaxon.code, allowExplicitGps) {
            if (!allowExplicitGps || !retroGpsLoading || retroGpsToken == 0) {
                onDispose { }
            } else {
                val lm = ctx.getSystemService(android.content.Context.LOCATION_SERVICE) as? android.location.LocationManager
                val providers = if (lm != null) ru.rubirds.app.location.LocationFixSelector.activeProviders(lm) else emptyList()
                if (lm == null || providers.isEmpty()) {
                    retroGpsLoading = false
                    retroGpsError = "Геолокация выключена. Включите местоположение или выберите точку на карте."
                    onDispose { }
                } else {
                    val startedAtNs = android.os.SystemClock.elapsedRealtimeNanos()
                    val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
                    var finished = false
                    var bestFix: ru.rubirds.app.location.LocationCandidate? = null
                    val listener = object : android.location.LocationListener {
                        override fun onLocationChanged(location: android.location.Location) {
                            if (finished) return
                            if (location.elapsedRealtimeNanos < startedAtNs - 10_000_000_000L) return
                            val cand = ru.rubirds.app.location.LocationFixSelector.toCandidate(location)
                            if (!ru.rubirds.app.location.LocationFixSelector.shouldReplace(bestFix, cand)) return
                            bestFix = cand
                            retroGpsPoint = LatLon(cand.lat, cand.lon)
                            val accStr = "±${cand.accuracyM.toInt()} м"
                            val pLabel = ru.rubirds.app.location.LocationFixSelector.providerLabel(cand.provider)
                            val hhmmss = java.time.LocalTime.now().format(java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss"))
                            val isGpsPrecise = cand.provider == android.location.LocationManager.GPS_PROVIDER && cand.accuracyM <= 30f
                            val isFusedVeryPrecise = cand.provider != android.location.LocationManager.NETWORK_PROVIDER && cand.accuracyM <= 20f
                            if (isGpsPrecise || isFusedVeryPrecise) {
                                finished = true
                                mainHandler.removeCallbacksAndMessages(null)
                                runCatching { lm.removeUpdates(this) }
                                retroGpsLoading = false
                                retroGpsError = ""
                                retroGpsStatus = "$pLabel · $accStr · $hhmmss"
                            } else {
                                retroGpsError = ""
                                retroGpsStatus = "$pLabel · $accStr · уточняем по GPS…"
                            }
                        }
                        @Deprecated("Deprecated in Java")
                        override fun onStatusChanged(provider: String?, status: Int, extras: android.os.Bundle?) {}
                        override fun onProviderEnabled(provider: String) {}
                        override fun onProviderDisabled(provider: String) {}
                    }
                    val timeoutRunnable = Runnable {
                        if (!finished) {
                            finished = true
                            runCatching { lm.removeUpdates(listener) }
                            retroGpsLoading = false
                            val bf = bestFix
                            if (bf != null) {
                                val pLabel = ru.rubirds.app.location.LocationFixSelector.providerLabel(bf.provider)
                                val hhmmss = java.time.LocalTime.now().format(java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss"))
                                retroGpsError = ""
                                retroGpsStatus = "$pLabel · ±${bf.accuracyM.toInt()} м · $hhmmss"
                            } else {
                                retroGpsError = "Не удалось получить координаты за 20 с. Повторите или выберите на карте."
                            }
                        }
                    }
                    var subscribed = 0
                    for (provider in providers) {
                        val ok = runCatching {
                            @Suppress("MissingPermission")
                            lm.requestLocationUpdates(provider, 500L, 0f, listener, android.os.Looper.getMainLooper())
                            true
                        }.getOrDefault(false)
                        if (ok) subscribed++
                    }
                    if (subscribed > 0) {
                        mainHandler.postDelayed(timeoutRunnable, 20_000L)
                    } else {
                        finished = true
                        retroGpsLoading = false
                        retroGpsError = "Не удалось запустить геолокацию. Выберите точку на карте."
                    }
                    onDispose {
                        finished = true
                        mainHandler.removeCallbacks(timeoutRunnable)
                        runCatching { lm.removeUpdates(listener) }
                    }
                }
            }
        }

        AlertDialog(
            onDismissRequest = {
                retroGpsLoading = false
                pendingRetrospectiveTaxon = null
            },
            title = { Text("Место наблюдения: ${retroTaxon.ru}") },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        if (allowExplicitGps) {
                            "Выберите место, где вы наблюдали птицу — на карте, из другой встречи или по кнопке «Моё местоположение»:"
                        } else {
                            "Укажите место наблюдения:"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (allowExplicitGps) {
                        OutlinedButton(
                            onClick = startExplicitTodayGps,
                            enabled = !retroGpsLoading,
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(10.dp),
                        ) {
                            Text(if (retroGpsPoint == null) "Моё местоположение" else "Обновить моё местоположение")
                        }
                        if (retroGpsLoading) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                Text("Поиск спутников GPS…", style = MaterialTheme.typography.bodySmall)
                                TextButton(onClick = { retroGpsLoading = false }) { Text("Отменить") }
                            }
                        }
                        if (retroGpsStatus.isNotBlank()) {
                            Text(retroGpsStatus, style = MaterialTheme.typography.bodySmall, color = BirdBrand.ActionGreen)
                        }
                        if (retroGpsError.isNotBlank()) {
                            Text(retroGpsError, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                        }
                        retroGpsPoint?.let { gpt ->
                            Button(
                                onClick = {
                                    retroGpsLoading = false
                                    lastRetrospectivePoint = gpt
                                    onAddSpecies(
                                        retroTaxon, 1, gpt.lat, gpt.lon, true, false,
                                        ru.rubirds.app.data.repository.CoordinateSource.EXPLICIT_TODAY_GPS, null,
                                    )
                                    pendingRetrospectiveTaxon = null
                                },
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(10.dp),
                            ) {
                                Text(
                                    "Добавить с GPS (${GeoUtils.formatGps(gpt.lat, gpt.lon)})",
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                    lastRetrospectivePoint?.let { lp ->
                        Button(
                            onClick = {
                                retroGpsLoading = false
                                onAddSpecies(
                                    retroTaxon, 1, lp.lat, lp.lon, true, false,
                                    ru.rubirds.app.data.repository.CoordinateSource.REUSED_CARD_POINT, null,
                                )
                                pendingRetrospectiveTaxon = null
                            },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(10.dp),
                        ) {
                            Text("Повторить выбранную (${GeoUtils.formatGps(lp.lat, lp.lon)})", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    OutlinedButton(
                        onClick = {
                            retroGpsLoading = false
                            showRetrospectiveMapPicker = true
                        },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(10.dp),
                    ) {
                        Text("Выбрать точку на карте")
                    }
                    if (uniqueObsPoints.isNotEmpty()) {
                        Text(
                            "Или скопировать из строки этой карточки:",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        uniqueObsPoints.forEach { item ->
                            val obsId = item[0] as String
                            val pt = item[1] as LatLon
                            val name = item[2] as String
                            val gpsStr = item[3] as String
                            val tStr = item[4] as String
                            val srcHeader = if (tStr.isNotBlank()) "$name · $tStr" else name
                            OutlinedButton(
                                onClick = {
                                    retroGpsLoading = false
                                    lastRetrospectivePoint = pt
                                    onAddSpecies(
                                        retroTaxon, 1, pt.lat, pt.lon, true, false,
                                        ru.rubirds.app.data.repository.CoordinateSource.COPIED_OBSERVATION, obsId,
                                    )
                                    pendingRetrospectiveTaxon = null
                                },
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(10.dp),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                            ) {
                                Column(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Text(srcHeader, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                                    Text(gpsStr, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = {
                    retroGpsLoading = false
                    pendingRetrospectiveTaxon = null
                }) {
                    Text("Отмена")
                }
            },
        )
    }

    if (retroTaxon != null && showRetrospectiveMapPicker) {
        // R01: initialLat/initialLon = null so user MUST explicitly tap the map before "Выбрать" is enabled
        CoordinatePickerDialog(
            initialLat = null,
            initialLon = null,
            fallbackLat = historicalFallbackPoint.lat,
            fallbackLon = historicalFallbackPoint.lon,
            title = retroTaxon.ru,
            referencePoints = cardReferencePoints,
            trackPoints = cardTrackLatLons,
            onDismiss = {
                showRetrospectiveMapPicker = false
                pendingRetrospectiveTaxon = null
            },
            onPicked = { pLat, pLon ->
                val pt = LatLon(pLat, pLon)
                lastRetrospectivePoint = pt
                onAddSpecies(
                    retroTaxon, 1, pLat, pLon, true, false,
                    ru.rubirds.app.data.repository.CoordinateSource.MANUAL_MAP, null,
                )
                showRetrospectiveMapPicker = false
                pendingRetrospectiveTaxon = null
            },
        )
    }

    if (regionCrossing != null && card != null && regionCrossing.cardLocalId == card.localId) {
        AlertDialog(
            onDismissRequest = onDismissCrossing,
            title = { Text("Сменилась область") },
            text = {
                Text(
                    "Карточка открыта для «${regionCrossing.currentRegionName}», а текущие координаты — «${regionCrossing.detectedRegionName}».\n\nСоздать новую карточку для новой области или расширить регион текущей до «${regionCrossing.countryName}»?"
                )
            },
            confirmButton = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    Button(
                        onClick = onCrossingCreateNewCard,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Text("Создать новую карточку")
                    }
                    OutlinedButton(
                        onClick = onCrossingSetCountry,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Text("Выбрать регион: ${regionCrossing.countryName}")
                    }
                    TextButton(
                        onClick = onDismissCrossing,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Оставить «${regionCrossing.currentRegionName}»")
                    }
                }
            },
        )
    }
}

@Composable
private fun VoiceModeBody(
    voiceState: VoiceEngineState,
    suggestions: List<VoiceMatchResult>,
    observed: List<ObservationEntity>,
    onToggleVoice: () -> Unit,
    notice: String,
    pending: Boolean,
    catalog: List<TaxonEntity>,
    constrained: Boolean,
    onDictionary: (Boolean) -> Unit,
    onReset: () -> Unit,
    dismiss: () -> Unit,
    onPickSuggestion: (TaxonEntity) -> Unit,
    onTapObs: (ObservationEntity) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        GroupedCard {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(18.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(84.dp)
                        .clip(CircleShape)
                        .background(
                            if (voiceState is VoiceEngineState.Listening) MaterialTheme.colorScheme.error
                            else BirdBrand.ActionGreen
                        )
                        .clickable(onClick = onToggleVoice),
                ) {
                    if (voiceState is VoiceEngineState.LoadingModel) {
                        CircularProgressIndicator(color = Color.White, modifier = Modifier.size(28.dp), strokeWidth = 2.5.dp)
                    } else {
                        Icon(
                            if (voiceState is VoiceEngineState.Listening) Icons.Default.Stop else Icons.Default.Mic,
                            contentDescription = "Микрофон",
                            tint = Color.White,
                            modifier = Modifier.size(36.dp),
                        )
                    }
                }
                Text(
                    when (voiceState) {
                        is VoiceEngineState.Listening -> voiceState.partialText.ifBlank { "Слушаю... Назовите вид и число" }
                        is VoiceEngineState.LoadingModel -> "Подготовка модели Vosk RU..."
                        is VoiceEngineState.Error -> voiceState.message
                        else -> "Офлайн-диктовка без интернета: «зяблик три»"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (voiceState is VoiceEngineState.Error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                )
            }
        }

        var search by remember(pending) { mutableStateOf(false) }
        var reset by remember { mutableStateOf(false) }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Словарь птиц")
            Switch(checked = constrained, onCheckedChange = onDictionary)
            TextButton(onClick = { reset = true }) { Text("Сброс") }
        }
        if (reset) AlertDialog(onDismissRequest = { reset = false },
            title = { Text("Удалить личные подсказки?") },
            confirmButton = { TextButton(onClick = { reset = false; onReset() }) { Text("Удалить") } },
            dismissButton = { TextButton(onClick = { reset = false }) { Text("Отмена") } })
        if (pending && search) {
            var query by remember { mutableStateOf("") }
            AlertDialog(onDismissRequest = { search = false },
                title = { Text("Выбрать и запомнить") },
                text = {
                    Column {
                        Text(notice)
                        OutlinedTextField(value = query, onValueChange = { query = it }, singleLine = true,
                            label = { Text("Поиск по названию") })
                        LazyColumn(Modifier.heightIn(max = 300.dp)) {
                            items(catalog.filter { TextNormalize.matchScore(it.ru, it.lat, query) > 0 }) { bird ->
                                TextButton(onClick = { search = false; onPickSuggestion(bird) }) { Text(bird.ru) }
                            }
                        }
                    }
                }, confirmButton = { TextButton(onClick = { search = false }) { Text("Закрыть") } })
        }
        Text(notice.ifBlank { "«Три зяблика» · «Ещё два» · «Новая точка» · «Отменить» · «Повтори»" },
            style = MaterialTheme.typography.bodySmall)
        if (pending) {
            androidx.compose.foundation.lazy.LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                item { AssistChip(onClick = dismiss, label = { Text("Пропустить") }) }
                item { AssistChip(onClick = { search = true }, label = { Text("Найти вид") }) }
                items(suggestions) { m ->
                    AssistChip(onClick = { onPickSuggestion(m.taxon) }, label = { Text(m.taxon.ru) })
                }
            }
        }

        LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(observed, key = { it.localObsId }) { o ->
                GroupedCard(modifier = Modifier.clickable { onTapObs(o) }) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(o.ruName, fontWeight = FontWeight.Medium)
                            Text(o.timeStr, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Text("${o.count}", fontWeight = FontWeight.Bold, color = BirdBrand.ActionGreen)
                    }
                }
            }
        }
    }
}

@Composable
private fun ObservationDetailPage(
    observation: ObservationEntity,
    species: List<TaxonEntity>,
    criteria: List<BreedingCriterionEntity>,
    regionName: String,
    checklistSet: Set<String> = emptySet(),
    seasonalScores: Map<String, Double> = emptyMap(),
    seen: ru.rubirds.app.ui.viewmodel.SeenHistory = ru.rubirds.app.ui.viewmodel.SeenHistory(),
    introducedKeys: Set<String> = emptySet(),
    fallbackLat: Double,
    fallbackLon: Double,
    referencePoints: List<Pair<LatLon, String>> = emptyList(),
    trackPoints: List<LatLon> = emptyList(),
    readOnly: Boolean = false,
    allowGps: Boolean = true,
    isCompletedCard: Boolean = false,
    cardGpsInHeader: Boolean? = null,
    isLastObservation: Boolean = false,
    isSaving: Boolean = false,
    initialDraftState: ru.rubirds.app.data.repository.DraftObservationEditorState? = null,
    onPersistDraftState: ((ru.rubirds.app.data.repository.DraftObservationEditorState?) -> Unit)? = null,
    onSave: (ObservationEntity, Boolean) -> Unit,
    onDiscard: () -> Unit = {},
    onDelete: () -> Unit,
) {
    var taxonCode by remember(observation.localObsId) { mutableStateOf(initialDraftState?.taxonCode ?: observation.taxonCode) }
    var ruName by remember(observation.localObsId) { mutableStateOf(initialDraftState?.ruName ?: observation.ruName) }
    var latName by remember(observation.localObsId) { mutableStateOf(initialDraftState?.latName ?: observation.latName) }
    var showSpeciesPicker by remember(observation.localObsId) { mutableStateOf(false) }
    var count by remember(observation.localObsId) { mutableStateOf(initialDraftState?.countText?.toIntOrNull() ?: observation.count) }
    var countText by remember(observation.localObsId) { mutableStateOf(initialDraftState?.countText ?: observation.count.toString()) }
    var notWild by remember(observation.localObsId) { mutableStateOf(initialDraftState?.notWild ?: observation.notWild) }
    var criterionCode by remember(observation.localObsId) { mutableStateOf(initialDraftState?.criterionCode ?: observation.criterionCode) }
    var biotopeCode by remember(observation.localObsId) { mutableStateOf(initialDraftState?.biotopeCode ?: observation.biotopeCode) }
    var timeStr by remember(observation.localObsId) { mutableStateOf(initialDraftState?.timeStr ?: observation.timeStr) }
    var note by remember(observation.localObsId) { mutableStateOf(initialDraftState?.note ?: observation.note) }
    var lat by remember(observation.localObsId) { mutableStateOf(initialDraftState?.lat ?: observation.latitude) }
    var lon by remember(observation.localObsId) { mutableStateOf(initialDraftState?.lon ?: observation.longitude) }
    var coordsExplicitlyChanged by remember(observation.localObsId) {
        mutableStateOf(
            initialDraftState != null &&
                (initialDraftState.lat != observation.latitude || initialDraftState.lon != observation.longitude)
        )
    }
    var showMapPicker by remember(observation.localObsId) { mutableStateOf(false) }
    var showCriteriaPicker by remember(observation.localObsId) { mutableStateOf(false) }
    var showDeleteConfirm by remember(observation.localObsId) { mutableStateOf(false) }
    var showBackUnsavedConfirm by remember(observation.localObsId) { mutableStateOf(false) }
    val resolvedInitialGps = remember(observation.localObsId, observation.gps, observation.latitude, observation.longitude) {
        ru.rubirds.app.data.repository.resolveObservationGps(observation)
    }
    var gpsLoading by remember(observation.localObsId) { mutableStateOf(false) }
    var gpsStatusText by remember(observation.localObsId) { mutableStateOf("") }
    var gpsErrorText by remember(observation.localObsId) { mutableStateOf("") }
    var gpsRequestToken by remember(observation.localObsId) { mutableStateOf(0) }
    val detailCtx = LocalContext.current

    val gpsPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            gpsErrorText = ""
            gpsStatusText = ""
            gpsLoading = true
            gpsRequestToken++
        } else {
            gpsLoading = false
            gpsErrorText = "Нет разрешения на точный GPS. Выберите точку на карте."
        }
    }

    val startFreshGpsFix: () -> Unit = {
        val hasFine = ContextCompat.checkSelfPermission(
            detailCtx,
            Manifest.permission.ACCESS_FINE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasFine) {
            gpsPermissionLauncher.launch(Manifest.permission.ACCESS_FINE_LOCATION)
        } else {
            gpsErrorText = ""
            gpsStatusText = ""
            gpsLoading = true
            gpsRequestToken++
        }
    }

    // Progressive location fix: fast provider (Fused/Network) first, then refine with GPS_PROVIDER
    DisposableEffect(gpsRequestToken, observation.localObsId) {
        if (!gpsLoading || gpsRequestToken == 0) {
            onDispose { }
        } else {
            val lm = detailCtx.getSystemService(android.content.Context.LOCATION_SERVICE) as? android.location.LocationManager
            val providers = if (lm != null) ru.rubirds.app.location.LocationFixSelector.activeProviders(lm) else emptyList()
            if (lm == null || providers.isEmpty()) {
                gpsLoading = false
                gpsErrorText = "Геолокация выключена. Включите местоположение или выберите точку на карте."
                onDispose { }
            } else {
                val startedAtNs = android.os.SystemClock.elapsedRealtimeNanos()
                val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
                var finished = false
                var bestFix: ru.rubirds.app.location.LocationCandidate? = null
                val listener = object : android.location.LocationListener {
                    override fun onLocationChanged(location: android.location.Location) {
                        if (finished) return
                        if (location.elapsedRealtimeNanos < startedAtNs - 10_000_000_000L) return
                        val cand = ru.rubirds.app.location.LocationFixSelector.toCandidate(location)
                        if (!ru.rubirds.app.location.LocationFixSelector.shouldReplace(bestFix, cand)) return
                        bestFix = cand
                        lat = cand.lat
                        lon = cand.lon
                        coordsExplicitlyChanged = true
                        val accStr = "±${cand.accuracyM.toInt()} м"
                        val pLabel = ru.rubirds.app.location.LocationFixSelector.providerLabel(cand.provider)
                        val hhmmss = java.time.LocalTime.now().format(java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss"))
                        val isGpsPrecise = cand.provider == android.location.LocationManager.GPS_PROVIDER && cand.accuracyM <= 30f
                        val isFusedVeryPrecise = cand.provider != android.location.LocationManager.NETWORK_PROVIDER && cand.accuracyM <= 20f
                        if (isGpsPrecise || isFusedVeryPrecise) {
                            finished = true
                            mainHandler.removeCallbacksAndMessages(null)
                            runCatching { lm.removeUpdates(this) }
                            gpsLoading = false
                            gpsErrorText = ""
                            gpsStatusText = "$pLabel · $accStr · $hhmmss"
                        } else {
                            gpsErrorText = ""
                            gpsStatusText = "$pLabel · $accStr · уточняем по GPS…"
                        }
                    }
                    @Deprecated("Deprecated in Java")
                    override fun onStatusChanged(provider: String?, status: Int, extras: android.os.Bundle?) {}
                    override fun onProviderEnabled(provider: String) {}
                    override fun onProviderDisabled(provider: String) {}
                }
                val timeoutRunnable = Runnable {
                    if (!finished) {
                        finished = true
                        runCatching { lm.removeUpdates(listener) }
                        gpsLoading = false
                        val bf = bestFix
                        if (bf != null) {
                            val pLabel = ru.rubirds.app.location.LocationFixSelector.providerLabel(bf.provider)
                            val hhmmss = java.time.LocalTime.now().format(java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss"))
                            gpsErrorText = ""
                            gpsStatusText = "$pLabel · ±${bf.accuracyM.toInt()} м · $hhmmss"
                        } else {
                            gpsErrorText = "Не удалось получить координаты за 20 с. Повторите или выберите на карте."
                        }
                    }
                }
                var subscribed = 0
                for (provider in providers) {
                    val ok = runCatching {
                        @Suppress("MissingPermission")
                        lm.requestLocationUpdates(provider, 500L, 0f, listener, android.os.Looper.getMainLooper())
                        true
                    }.getOrDefault(false)
                    if (ok) subscribed++
                }
                if (subscribed > 0) {
                    mainHandler.postDelayed(timeoutRunnable, 20_000L)
                } else {
                    finished = true
                    gpsLoading = false
                    gpsErrorText = "Не удалось запустить геолокацию. Выберите точку на карте."
                }
                onDispose {
                    finished = true
                    mainHandler.removeCallbacks(timeoutRunnable)
                    runCatching { lm.removeUpdates(listener) }
                }
            }
        }
    }

    val saveCurrent: () -> Unit = {
        val resolvedCount = parseBirdCountInput(countText, fallback = count)
        val candidate = observation.copy(
            taxonCode = taxonCode,
            ruName = ruName,
            latName = latName,
            count = resolvedCount,
            notWild = notWild,
            criterionCode = criterionCode,
            biotopeCode = biotopeCode,
            timeStr = observation.timeStr,
            note = note,
            latitude = lat,
            longitude = lon,
        )
        onSave(candidate, coordsExplicitlyChanged)
    }

    if (showSpeciesPicker && !readOnly) {
        var spQuery by remember(observation.localObsId) { mutableStateOf("") }
        var spSearchAll by remember(observation.localObsId) { mutableStateOf(false) }
        val spCandidates = remember(species, spQuery, spSearchAll, checklistSet, seasonalScores) {
            val useRegionOnly = !spSearchAll && checklistSet.isNotEmpty()
            val base = species.asSequence().filter { sp ->
                if (useRegionOnly) sp.code in checklistSet else true
            }
            if (spQuery.isBlank()) {
                base.sortedWith(
                    compareByDescending<TaxonEntity> { seasonalScores[it.code] ?: 0.0 }
                        .thenBy { it.ru }
                ).take(120).toList()
            } else {
                base.mapNotNull { sp ->
                    val sc = TextNormalize.matchScore(sp.ru, sp.lat, spQuery)
                    if (sc > 0) sp to (sc * 10.0 + (seasonalScores[sp.code] ?: 0.0)) else null
                }.sortedByDescending { it.second }.map { it.first }.take(120).toList()
            }
        }
        androidx.activity.compose.BackHandler { showSpeciesPicker = false }
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background),
        ) {
            BirdHeaderBar(
                title = "Выбрать вид",
                backLabel = "Встреча",
                onBack = { showSpeciesPicker = false },
            )
            Surface(
                color = MaterialTheme.colorScheme.surface,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = spQuery,
                        onValueChange = { spQuery = it },
                        placeholder = { Text("Название вида") },
                        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            unfocusedContainerColor = MaterialTheme.colorScheme.background,
                            focusedContainerColor = MaterialTheme.colorScheme.background,
                        ),
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = { showSpeciesPicker = false }) {
                        Text("Отмена")
                    }
                }
            }
            Divider(color = BirdBrand.DividerGray, thickness = 0.75.dp)
            LazyColumn(
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                item {
                    Text(
                        if (!spSearchAll && checklistSet.isNotEmpty())
                            "Виды региона · $regionName"
                        else
                            "Все виды базы (${species.size})",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 4.dp),
                    )
                }
                item {
                    GroupedCard {
                        spCandidates.forEachIndexed { idx, sp ->
                            if (idx > 0) HairlineDivider()
                            val isLifer = seen.isLifer(sp.code) && ru.rubirds.app.ui.viewmodel.speciesKey(sp.code) !in introducedKeys
                            val isCurrent = sp.code == taxonCode
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        taxonCode = sp.code
                                        ruName = sp.ru
                                        latName = sp.lat
                                        showSpeciesPicker = false
                                    }
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        ru.rubirds.app.util.russianSpeciesTitle(sp.ru, sp.lat),
                                        style = MaterialTheme.typography.bodyLarge,
                                        fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Medium,
                                        color = if (isCurrent) BirdBrand.ActionGreen else MaterialTheme.colorScheme.onSurface,
                                    )
                                    Text(
                                        sp.lat,
                                        style = MaterialTheme.typography.bodySmall,
                                        fontStyle = FontStyle.Italic,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                if (isLifer) {
                                    Surface(
                                        color = BirdBrand.AmberTarget.copy(alpha = 0.14f),
                                        shape = RoundedCornerShape(8.dp),
                                    ) {
                                        Text(
                                            "Лайфер",
                                            color = BirdBrand.AmberTarget,
                                            style = MaterialTheme.typography.labelSmall,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                if (!spSearchAll && checklistSet.isNotEmpty()) {
                    item {
                        OutlinedButton(
                            onClick = { spSearchAll = true },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(14.dp),
                        ) {
                            Text("Искать во всех видах (${species.size})")
                        }
                    }
                }
            }
        }
        return
    }

    val hasLocalObsEdits: Boolean = !readOnly && (
        taxonCode != observation.taxonCode ||
            (countText.trim().toIntOrNull() ?: count) != observation.count ||
            notWild != observation.notWild ||
            criterionCode != observation.criterionCode ||
            biotopeCode != observation.biotopeCode ||
            timeStr != observation.timeStr ||
            note != observation.note ||
            lat != observation.latitude ||
            lon != observation.longitude
        )

    // BUG-07: persist unfinished observation editor fields into Room edit session so they survive process death
    LaunchedEffect(
        hasLocalObsEdits, taxonCode, ruName, latName, countText, notWild,
        criterionCode, biotopeCode, timeStr, note, lat, lon,
    ) {
        val cb = onPersistDraftState ?: return@LaunchedEffect
        kotlinx.coroutines.delay(250L)
        if (hasLocalObsEdits) {
            cb(
                ru.rubirds.app.data.repository.DraftObservationEditorState(
                    localObsId = observation.localObsId,
                    taxonCode = taxonCode,
                    ruName = ruName,
                    latName = latName,
                    countText = countText,
                    notWild = notWild,
                    criterionCode = criterionCode,
                    biotopeCode = biotopeCode,
                    timeStr = timeStr,
                    note = note,
                    lat = lat,
                    lon = lon,
                )
            )
        } else {
            cb(null)
        }
    }

    val handleBack: () -> Unit = {
        if (!readOnly && hasLocalObsEdits) {
            showBackUnsavedConfirm = true
        } else {
            onDiscard()
        }
    }

    if (showBackUnsavedConfirm) {
        AlertDialog(
            onDismissRequest = { showBackUnsavedConfirm = false },
            title = { Text("Изменения встречи") },
            text = { Text("Применить внесённые изменения к рабочей копии карточки?") },
            confirmButton = {
                Button(onClick = {
                    showBackUnsavedConfirm = false
                    saveCurrent()
                }) {
                    Text("Применить к карточке")
                }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { showBackUnsavedConfirm = false }) {
                        Text("Продолжить")
                    }
                    TextButton(onClick = {
                        showBackUnsavedConfirm = false
                        onDiscard()
                    }) {
                        Text("Отменить правки")
                    }
                }
            },
        )
    }

    androidx.activity.compose.BackHandler(onBack = handleBack)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        BirdHeaderBar(
            title = "Встреча",
            backLabel = "Список",
            onBack = handleBack,
            actions = {
                if (!readOnly) {
                    TextButton(
                        onClick = saveCurrent,
                        enabled = !isSaving,
                    ) {
                        Text(
                            if (isSaving) "Сохранение…" else "Готово",
                            color = BirdBrand.OnHeaderYellow,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            },
        )

        LazyColumn(
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item {
                val canChangeSpecies = !readOnly && species.isNotEmpty()
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .then(if (canChangeSpecies) Modifier.clickable { showSpeciesPicker = true } else Modifier)
                        .padding(vertical = 2.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        ru.rubirds.app.util.russianSpeciesTitle(ruName, latName),
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        latName,
                        style = MaterialTheme.typography.bodyMedium,
                        fontStyle = FontStyle.Italic,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            item {
                GroupedCard {
                    // Quantity stepper row matching 00:31
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("Количество", style = MaterialTheme.typography.bodyLarge)
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            if (!readOnly) {
                                Surface(
                                    shape = CircleShape,
                                    color = MaterialTheme.colorScheme.background,
                                    modifier = Modifier
                                        .size(36.dp)
                                        .clickable {
                                            val cur = parseBirdCountInput(countText, fallback = count)
                                            val next = (cur - 1).coerceAtLeast(1)
                                            count = next
                                            countText = next.toString()
                                        },
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(Icons.Default.Remove, contentDescription = "Меньше", modifier = Modifier.size(18.dp))
                                    }
                                }
                            }
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                modifier = Modifier.defaultMinSize(minWidth = 64.dp, minHeight = 36.dp),
                            ) {
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                ) {
                                    if (readOnly) {
                                        Text("$count", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                                    } else {
                                        BasicTextField(
                                            value = countText,
                                            onValueChange = { raw ->
                                                val digits = sanitizeBirdCountDigits(raw)
                                                countText = digits
                                                digits.toIntOrNull()?.takeIf { it >= 1 }?.let { count = it }
                                            },
                                            singleLine = true,
                                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                            textStyle = MaterialTheme.typography.titleMedium.copy(
                                                fontWeight = FontWeight.Bold,
                                                textAlign = TextAlign.Center,
                                                color = MaterialTheme.colorScheme.onSurface,
                                            ),
                                            modifier = Modifier.widthIn(min = 48.dp, max = 96.dp),
                                        )
                                    }
                                }
                            }
                            if (!readOnly) {
                                Surface(
                                    shape = CircleShape,
                                    color = BirdBrand.ActionGreen,
                                    modifier = Modifier
                                        .size(36.dp)
                                        .clickable {
                                            val cur = parseBirdCountInput(countText, fallback = count)
                                            val next = (cur + 1).coerceAtMost(999_999)
                                            count = next
                                            countText = next.toString()
                                        },
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(Icons.Default.Add, contentDescription = "Больше", tint = Color.White, modifier = Modifier.size(18.dp))
                                    }
                                }
                            }
                        }
                    }
                    HairlineDivider()

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("Не дикая птица", style = MaterialTheme.typography.bodyLarge)
                        Switch(checked = notWild, onCheckedChange = { if (!readOnly) notWild = it }, enabled = !readOnly)
                    }
                    HairlineDivider()

                    val selectedCrit = remember(criteria, criterionCode) {
                        criteria.firstOrNull { it.code == criterionCode }
                    }
                    val selectedCat = selectedCrit?.let { ru.rubirds.app.ui.components.breedingCategoryOf(it) }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .then(if (!readOnly) Modifier.clickable { showCriteriaPicker = true } else Modifier)
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    "Гнездовой статус",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                if (selectedCrit != null && selectedCat != null) {
                                    Surface(
                                        color = selectedCat.accentColor.copy(alpha = 0.14f),
                                        shape = RoundedCornerShape(6.dp),
                                    ) {
                                        Text(
                                            ru.rubirds.app.ui.components.breedingBadgeText(selectedCrit),
                                            color = selectedCat.accentColor,
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.Bold,
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                        )
                                    }
                                }
                            }
                            if (!readOnly) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    if (selectedCrit != null) {
                                        IconButton(
                                            onClick = { criterionCode = "" },
                                            modifier = Modifier.size(28.dp),
                                        ) {
                                            Icon(
                                                Icons.Default.Close,
                                                contentDescription = "Сбросить статус",
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.size(16.dp),
                                            )
                                        }
                                    }
                                    Icon(
                                        Icons.Default.ChevronRight,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                        Text(
                            selectedCrit?.name ?: if (readOnly) "Не выбран" else "Не выбран — нажмите для выбора",
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (selectedCrit != null) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    HairlineDivider()

                    // C1: Coordinates row with two explicit actions: map picker + fresh GPS fix
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text("Координаты", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        val currentGpsRes = if (lat != null && lon != null) ru.rubirds.app.util.GpsParseResult.Valid(lat!!, lon!!) else resolvedInitialGps
                        val gpsDisplayText = when (currentGpsRes) {
                            is ru.rubirds.app.util.GpsParseResult.Valid -> GeoUtils.formatGps(currentGpsRes.lat, currentGpsRes.lon)
                            is ru.rubirds.app.util.GpsParseResult.Unrecognized -> "Координаты записаны, формат не распознан: ${currentGpsRes.raw}"
                            ru.rubirds.app.util.GpsParseResult.AccessRestricted -> "Координаты скрыты"
                            ru.rubirds.app.util.GpsParseResult.Empty -> "Координаты не заданы"
                        }
                        val copyableCoordsText = when (currentGpsRes) {
                            is ru.rubirds.app.util.GpsParseResult.Valid -> GeoUtils.formatGps(currentGpsRes.lat, currentGpsRes.lon)
                            is ru.rubirds.app.util.GpsParseResult.Unrecognized -> currentGpsRes.raw.trim().takeIf { it.isNotBlank() }
                            else -> null
                        }
                        val obsCtx = LocalContext.current
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                gpsDisplayText,
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.weight(1f),
                            )
                            if (copyableCoordsText != null) {
                                IconButton(
                                    onClick = {
                                        if (ClipboardUtils.copyCoordinates(obsCtx, copyableCoordsText)) {
                                            gpsErrorText = ""
                                            gpsStatusText = "Координаты скопированы"
                                        }
                                    },
                                    modifier = Modifier.size(36.dp),
                                ) {
                                    Icon(
                                        Icons.Default.ContentCopy,
                                        contentDescription = "Скопировать координаты",
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                        }
                        if (cardGpsInHeader == true) {
                            Text(
                                "Общие для всех встреч в карточке",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (gpsStatusText.isNotBlank()) {
                            Text(gpsStatusText, style = MaterialTheme.typography.bodySmall, color = BirdBrand.ActionGreen)
                        }
                        if (gpsErrorText.isNotBlank()) {
                            Text(gpsErrorText, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                        }
                        if (gpsLoading) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                                Text("Поиск спутников GPS…", style = MaterialTheme.typography.bodySmall)
                                TextButton(onClick = { gpsLoading = false }) { Text("Отменить") }
                            }
                        }
                        val canEditRowCoords = !readOnly && ru.rubirds.app.data.repository.canManuallyEditObservationCoordinates(cardGpsInHeader)
                        if (canEditRowCoords) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                OutlinedButton(
                                    onClick = {
                                        gpsLoading = false
                                        showMapPicker = true
                                    },
                                    modifier = Modifier.weight(1f),
                                    shape = RoundedCornerShape(10.dp),
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                                ) {
                                    Text("На карте", maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                if (allowGps) {
                                    FilledTonalIconButton(
                                        onClick = startFreshGpsFix,
                                        enabled = !gpsLoading,
                                        modifier = Modifier.size(48.dp),
                                    ) {
                                        Icon(
                                            Icons.Default.MyLocation,
                                            contentDescription = "Получить текущие координаты",
                                            tint = BirdBrand.ActionGreen,
                                        )
                                    }
                                }
                            }
                        } else if (!readOnly) {
                            Text(
                                when (cardGpsInHeader) {
                                    true -> "Общие координаты карточки. Изменить общую точку можно в свойствах карточки."
                                    else -> "Режим координат не подтверждён сервером. Изменение координат временно недоступно."
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    HairlineDivider()

                    // RC8: Время наблюдения отображается только для чтения (редактирование времени отключено)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Время", style = MaterialTheme.typography.bodyLarge)
                        Text(
                            observation.timeStr.ifBlank { "—" },
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            item {
                Text(
                    "Комментарий",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 4.dp),
                )
                Spacer(Modifier.height(6.dp))
                GroupedCard {
                    OutlinedTextField(
                        value = note,
                        onValueChange = { if (!readOnly) note = it },
                        readOnly = readOnly,
                        placeholder = { Text(if (readOnly) "Нет комментария" else "Обстоятельства встречи, определительн...") },
                        colors = OutlinedTextFieldDefaults.colors(
                            unfocusedBorderColor = Color.Transparent,
                            focusedBorderColor = Color.Transparent,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            if (!readOnly) {
                item {
                    Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        TextButton(onClick = {
                            if (isCompletedCard) showDeleteConfirm = true else onDelete()
                        }) {
                            Text("Удалить встречу", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
            }
        }
    }

    if (showDeleteConfirm) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            title = { Text(if (isLastObservation) "Нельзя удалить последнюю строку" else "Удалить встречу?") },
            text = {
                Text(
                    if (isLastObservation)
                        "В завершённой карточке должна оставаться хотя бы одна встреча. Если нужно убрать всю карточку, пометьте её на удаление в журнале."
                    else
                        "Встреча «${observation.ruName}» будет удалена из карточки."
                )
            },
            confirmButton = {
                if (isLastObservation) {
                    Button(onClick = { showDeleteConfirm = false }) { Text("Понятно") }
                } else {
                    Button(
                        onClick = {
                            showDeleteConfirm = false
                            onDelete()
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    ) { Text("Удалить") }
                }
            },
            dismissButton = if (isLastObservation) null else ({
                TextButton(onClick = { showDeleteConfirm = false }) { Text("Отмена") }
            }),
        )
    }

    if (showMapPicker) {
        CoordinatePickerDialog(
            initialLat = lat,
            initialLon = lon,
            fallbackLat = fallbackLat,
            fallbackLon = fallbackLon,
            title = ruName,
            referencePoints = referencePoints,
            trackPoints = trackPoints,
            onDismiss = { showMapPicker = false },
            onPicked = { pLat, pLon ->
                lat = pLat
                lon = pLon
                coordsExplicitlyChanged = true
                showMapPicker = false
            },
        )
    }

    if (showCriteriaPicker) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        val grouped = remember(criteria) { ru.rubirds.app.ui.components.groupBreedingCriteria(criteria) }
        var selectedCategory by remember { mutableStateOf<ru.rubirds.app.ui.components.BreedingCategory?>(null) }
        val visibleGroups = remember(grouped, selectedCategory) {
            if (selectedCategory == null) grouped else grouped.filter { it.category == selectedCategory }
        }
        ModalBottomSheet(
            onDismissRequest = { showCriteriaPicker = false },
            sheetState = sheetState,
            containerColor = MaterialTheme.colorScheme.surface,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .fillMaxHeight(0.85f)
                    .navigationBarsPadding(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        "Гнездовой статус",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (criterionCode.isNotBlank()) {
                            TextButton(onClick = { criterionCode = ""; showCriteriaPicker = false }) {
                                Text("Сбросить")
                            }
                        }
                        TextButton(onClick = { showCriteriaPicker = false }) {
                            Text("Закрыть")
                        }
                    }
                }
                LazyRow(
                    modifier = Modifier.fillMaxWidth(),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    item {
                        FilterChip(
                            selected = selectedCategory == null,
                            onClick = { selectedCategory = null },
                            label = { Text("Все") },
                        )
                    }
                    items(grouped, key = { it.category.name }) { grp ->
                        FilterChip(
                            selected = selectedCategory == grp.category,
                            onClick = {
                                selectedCategory = if (selectedCategory == grp.category) null else grp.category
                            },
                            label = { Text(grp.category.shortTitle) },
                        )
                    }
                }
                HairlineDivider()
                LazyColumn(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    item(key = "__none__") {
                        val isNone = criterionCode.isBlank()
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = if (isNone) BirdBrand.ActionGreen.copy(alpha = 0.10f) else Color.Transparent,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { criterionCode = ""; showCriteriaPicker = false },
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    "Не выбран (без статуса)",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    fontWeight = if (isNone) FontWeight.SemiBold else FontWeight.Normal,
                                )
                                if (isNone) {
                                    Icon(
                                        Icons.Default.Check,
                                        contentDescription = null,
                                        tint = BirdBrand.ActionGreen,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                        }
                    }
                    visibleGroups.forEach { grp ->
                        item(key = "hdr_${grp.category.name}") {
                            Text(
                                grp.category.fullTitle,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = grp.category.accentColor,
                                modifier = Modifier.padding(start = 12.dp, top = 12.dp, bottom = 4.dp),
                            )
                        }
                        items(grp.items, key = { it.code }) { cr ->
                            val isSelected = cr.code == criterionCode
                            val badge = ru.rubirds.app.ui.components.breedingBadgeText(cr)
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = if (isSelected) grp.category.accentColor.copy(alpha = 0.12f) else Color.Transparent,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { criterionCode = cr.code; showCriteriaPicker = false },
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.Top,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Surface(
                                        color = grp.category.accentColor.copy(alpha = 0.14f),
                                        shape = RoundedCornerShape(8.dp),
                                        modifier = Modifier.padding(top = 1.dp),
                                    ) {
                                        Text(
                                            badge,
                                            color = grp.category.accentColor,
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.Bold,
                                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                                        )
                                    }
                                    Text(
                                        cr.name,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                        modifier = Modifier.weight(1f),
                                    )
                                    if (isSelected) {
                                        Icon(
                                            Icons.Default.Check,
                                            contentDescription = null,
                                            tint = grp.category.accentColor,
                                            modifier = Modifier
                                                .padding(top = 2.dp)
                                                .size(18.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FinishCardPage(
    card: CardEntity,
    observations: List<ObservationEntity>,
    regionName: String,
    trackDistanceKm: Double,
    isEditingCompletedSession: Boolean = false,
    fallbackLat: Double = 55.7558,
    fallbackLon: Double = 37.6173,
    referencePoints: List<Pair<LatLon, String>> = emptyList(),
    trackPoints: List<LatLon> = emptyList(),
    onBack: () -> Unit,
    onUpdateCard: ((CardEntity) -> CardEntity) -> Unit,
    onUpdateCommonCardCoordinates: (Double, Double, (Boolean) -> Unit) -> Unit = { _, _, cb -> cb(false) },
    onUpload: () -> Unit,
    onSaveOnly: () -> Unit,
    onCloseWithoutFinish: () -> Unit = onBack,
) {
    val isCompleted = ru.rubirds.app.data.repository.CardPolicy.isCompletedCard(card)
    val canFinishDraft = ru.rubirds.app.data.repository.CardPolicy.check(
        card,
        ru.rubirds.app.data.repository.CardOperation.FINISH_CARD,
        observationsCount = observations.size,
    ).isAllowed
    val canUploadNow = ru.rubirds.app.data.repository.CardPolicy.check(
        card,
        ru.rubirds.app.data.repository.CardOperation.UPLOAD_CARD,
        observationsCount = observations.size,
    ).isAllowed
    var route by androidx.compose.runtime.saveable.rememberSaveable(card.localId) { mutableStateOf(card.route) }
    var comment by androidx.compose.runtime.saveable.rememberSaveable(card.localId) { mutableStateOf(card.comment) }
    var observers by androidx.compose.runtime.saveable.rememberSaveable(card.localId) { mutableStateOf(card.observersCsv) }
    var fullList by androidx.compose.runtime.saveable.rememberSaveable(card.localId) { mutableStateOf(card.fullList) }
    var pendingFullListValue by remember { mutableStateOf<Boolean?>(null) }
    var hideGps by androidx.compose.runtime.saveable.rememberSaveable(card.localId) { mutableStateOf(card.hideGps) }
    var noGbif by androidx.compose.runtime.saveable.rememberSaveable(card.localId) { mutableStateOf(card.noGbif) }
    var showCommonMapPicker by remember(card.localId) { mutableStateOf(false) }
    var pendingCommonCoords by remember(card.localId) { mutableStateOf<LatLon?>(null) }

    val isExistingServerCard = card.serverId.isNotBlank() || card.number.isNotBlank()
    val observersReadOnly = isCompleted || isExistingServerCard
    val applyCardFields: () -> Unit = {
        val changed = (!isCompleted && route != card.route) ||
            comment != card.comment ||
            (!observersReadOnly && observers != card.observersCsv) ||
            fullList != card.fullList ||
            hideGps != card.hideGps ||
            noGbif != card.noGbif
        if (changed) {
            onUpdateCard {
                it.copy(
                    route = if (isCompleted) it.route else route,
                    comment = comment,
                    observersCsv = if (observersReadOnly) it.observersCsv else observers,
                    fullList = fullList,
                    hideGps = hideGps,
                    noGbif = noGbif,
                    routeLengthKm = if (isCompleted) it.routeLengthKm else trackDistanceKm,
                )
            }
        }
    }

    androidx.activity.compose.BackHandler {
        if (!isEditingCompletedSession) {
            applyCardFields()
        }
        onBack()
    }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        BirdHeaderBar(
            title = when {
                isEditingCompletedSession -> "Сведения о карточке"
                canFinishDraft -> "Завершение"
                else -> "Сохранение изменений"
            },
            backLabel = if (isEditingCompletedSession) "Отмена" else "К списку",
            onBack = {
                if (!isEditingCompletedSession) {
                    applyCardFields()
                }
                onBack()
            },
            actions = {
                if (isEditingCompletedSession) {
                    TextButton(onClick = {
                        applyCardFields()
                        onBack()
                    }) {
                        Text("Готово", color = BirdBrand.OnHeaderYellow, fontWeight = FontWeight.SemiBold)
                    }
                }
            },
        )

        LazyColumn(
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item {
                val hybridKeys = LocalHybridKeys.current
                val spCnt = observations.recordedSpeciesCount(hybridKeys)
                val indCnt = observations.recordedIndividualCount()
                GroupedCard {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(regionName, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Text(
                            "Дата: ${card.dateIso.take(10)} ${card.dateIso.drop(11).take(5)}".trim(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            String.format(Locale.US, "Видов: %d · Особей: %d · %.2f км", spCnt, indCnt, trackDistanceKm),
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = BirdBrand.ActionGreen,
                        )
                    }
                }
            }

            if (ru.rubirds.app.data.repository.canEditCommonCardCoordinates(card.gpsInHeader)) {
                item {
                    val commonState = remember(card.gpsInHeader, observations) {
                        ru.rubirds.app.data.repository.analyzeCommonGps(card.gpsInHeader, observations)
                    }
                    val currentCommonText = when (commonState) {
                        is ru.rubirds.app.data.repository.CommonGpsState.CommonConsistent ->
                            GeoUtils.formatGps(commonState.latLon.lat, commonState.latLon.lon)
                        is ru.rubirds.app.data.repository.CommonGpsState.CommonUnrecognized ->
                            "Нераспознанный формат: ${commonState.sharedRawGps}"
                        else -> "Координаты не заданы или противоречивы"
                    }
                    val copyableCommonText = when (commonState) {
                        is ru.rubirds.app.data.repository.CommonGpsState.CommonConsistent ->
                            GeoUtils.formatGps(commonState.latLon.lat, commonState.latLon.lon)
                        is ru.rubirds.app.data.repository.CommonGpsState.CommonUnrecognized ->
                            commonState.sharedRawGps.trim().takeIf { it.isNotBlank() }
                        else -> null
                    }
                    val finishCtx = LocalContext.current
                    GroupedCard {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text("Общая точка карточки", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    currentCommonText,
                                    style = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier.weight(1f),
                                )
                                if (copyableCommonText != null) {
                                    IconButton(
                                        onClick = { ClipboardUtils.copyCoordinates(finishCtx, copyableCommonText) },
                                        modifier = Modifier.size(36.dp),
                                    ) {
                                        Icon(
                                            Icons.Default.ContentCopy,
                                            contentDescription = "Скопировать координаты",
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                }
                            }
                            Text(
                                "Общие координаты применяются ко всем встречам карточки (${observations.size}).",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            val canChangeCommonNow = commonState is ru.rubirds.app.data.repository.CommonGpsState.CommonConsistent ||
                                commonState is ru.rubirds.app.data.repository.CommonGpsState.CommonUnrecognized
                            if (!isCompleted || isEditingCompletedSession) {
                                if (canChangeCommonNow) {
                                    OutlinedButton(
                                        onClick = { showCommonMapPicker = true },
                                        modifier = Modifier.fillMaxWidth(),
                                        shape = RoundedCornerShape(10.dp),
                                    ) {
                                        Text("Изменить общую точку")
                                    }
                                } else {
                                    Text(
                                        "Значения GPS отсутствуют или противоречат друг другу. Исправьте карточку в 1С.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.error,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            item {
                GroupedCard {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                            Text("Это полный список встреченных видов", fontWeight = FontWeight.Medium)
                            Text(
                                "Записаны все виды, которые удалось определить",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = fullList,
                            onCheckedChange = { next ->
                                if (isCompleted) pendingFullListValue = next else fullList = next
                            },
                        )
                    }
                }
            }

            item {
                Text(
                    "ДОПОЛНИТЕЛЬНО",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 4.dp),
                )
                Spacer(Modifier.height(6.dp))
                GroupedCard {
                    OutlinedTextField(
                        value = route,
                        onValueChange = { if (!isCompleted) route = it },
                        readOnly = isCompleted,
                        label = { Text(if (isCompleted) "Место / маршрут (не изменяется)" else "Место / маршрут или урочище") },
                        singleLine = true,
                        colors = OutlinedTextFieldDefaults.colors(unfocusedBorderColor = Color.Transparent, focusedBorderColor = Color.Transparent),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    HairlineDivider()
                    OutlinedTextField(
                        value = comment,
                        onValueChange = { comment = it },
                        label = { Text("Комментарий к карточке") },
                        colors = OutlinedTextFieldDefaults.colors(unfocusedBorderColor = Color.Transparent, focusedBorderColor = Color.Transparent),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    HairlineDivider()
                    OutlinedTextField(
                        value = observers,
                        onValueChange = { if (!observersReadOnly) observers = it },
                        readOnly = observersReadOnly,
                        label = { Text(if (observersReadOnly) "Участники (только просмотр)" else "Наблюдатели (через запятую)") },
                        singleLine = true,
                        colors = OutlinedTextFieldDefaults.colors(unfocusedBorderColor = Color.Transparent, focusedBorderColor = Color.Transparent),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    HairlineDivider()
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Скрывать координаты", style = MaterialTheme.typography.bodyLarge)
                        Switch(checked = hideGps, onCheckedChange = { hideGps = it })
                    }
                    HairlineDivider()
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Не выгружать в GBIF", style = MaterialTheme.typography.bodyLarge)
                        Switch(checked = noGbif, onCheckedChange = { noGbif = it })
                    }
                }
            }

            item {
                if (isEditingCompletedSession) {
                    // BUG-05: In completed-card edit session, "Сведения" only applies metadata to the working copy (no POST, no second save path)
                    Row(
                        modifier = Modifier.fillMaxWidth().navigationBarsPadding(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        OutlinedButton(
                            onClick = onBack,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.weight(1f).height(48.dp),
                        ) {
                            Text("Отмена")
                        }
                        Button(
                            onClick = {
                                applyCardFields()
                                onBack()
                            },
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.weight(1f).height(48.dp),
                        ) {
                            Text("Готово", fontWeight = FontWeight.SemiBold)
                        }
                    }
                } else {
                    Button(
                        onClick = {
                            applyCardFields()
                            onUpload()
                        },
                        enabled = canUploadNow,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth().height(50.dp),
                    ) {
                        Text("Отправить на сервер", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    }
                    Spacer(Modifier.height(6.dp))
                    if (canFinishDraft) {
                        TextButton(
                            onClick = {
                                applyCardFields()
                                onSaveOnly()
                            },
                            enabled = observations.isNotEmpty(),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                "Завершить без отправки",
                                color = if (observations.isNotEmpty()) BirdBrand.ActionGreen else MaterialTheme.colorScheme.onSurfaceVariant,
                                fontWeight = FontWeight.Medium,
                            )
                        }
                    } else {
                        TextButton(
                            onClick = {
                                applyCardFields()
                                onCloseWithoutFinish()
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                "Сохранить локально",
                                color = BirdBrand.ActionGreen,
                                fontWeight = FontWeight.Medium,
                            )
                        }
                    }
                }
            }
        }
    }

    if (showCommonMapPicker) {
        val commonInit = remember(observations) {
            observations.firstNotNullOfOrNull { row ->
                val r = ru.rubirds.app.data.repository.resolveObservationGps(row)
                if (r is ru.rubirds.app.util.GpsParseResult.Valid) LatLon(r.lat, r.lon) else null
            }
        }
        CoordinatePickerDialog(
            initialLat = commonInit?.lat,
            initialLon = commonInit?.lon,
            fallbackLat = fallbackLat,
            fallbackLon = fallbackLon,
            title = "Общая точка карточки",
            referencePoints = referencePoints,
            trackPoints = trackPoints,
            onDismiss = { showCommonMapPicker = false },
            onPicked = { pLat, pLon ->
                showCommonMapPicker = false
                pendingCommonCoords = LatLon(pLat, pLon)
            },
        )
    }
    val confirmCommon = pendingCommonCoords
    if (confirmCommon != null) {
        AlertDialog(
            onDismissRequest = { pendingCommonCoords = null },
            title = { Text("Изменить общую точку?") },
            text = {
                Text(
                    "Новые координаты (${GeoUtils.formatGps(confirmCommon.lat, confirmCommon.lon)}) будут применены ко всем ${observations.size} встречам этой карточки. Режим общих координат сохранится."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val target = confirmCommon
                    pendingCommonCoords = null
                    onUpdateCommonCardCoordinates(target.lat, target.lon) { _ -> }
                }) { Text("Применить ко всем") }
            },
            dismissButton = {
                TextButton(onClick = { pendingCommonCoords = null }) { Text("Отмена") }
            },
        )
    }
    val nextFullList = pendingFullListValue
    if (nextFullList != null) {
        AlertDialog(
            onDismissRequest = { pendingFullListValue = null },
            title = { Text("Изменить полноту списка?") },
            text = {
                Text(
                    if (nextFullList)
                        "Отметить эту завершённую карточку как «Полный список встреченных видов»?"
                    else
                        "Снять признак «Полный список встреченных видов» у завершённой карточки?"
                )
            },
            confirmButton = {
                Button(onClick = {
                    fullList = nextFullList
                    pendingFullListValue = null
                }) { Text("Подтвердить") }
            },
            dismissButton = {
                TextButton(onClick = { pendingFullListValue = null }) { Text("Отмена") }
            },
        )
    }
}

internal fun changeDay(iso: String, day: java.time.LocalDate) = day.toString() + iso.drop(10)

internal fun sanitizeBirdCountDigits(raw: String): String =
    raw.filter { it.isDigit() }.take(6)

internal fun parseBirdCountInput(raw: String, fallback: Int): Int {
    val parsed = sanitizeBirdCountDigits(raw).toIntOrNull()
    return (parsed ?: fallback).coerceIn(1, 999_999)
}

internal fun sanitizeManualTimeInput(raw: String): String {
    val clean = raw.filter { it.isDigit() || it == ':' }
    return if (clean.contains(':')) {
        val parts = clean.split(':')
        val h = parts.getOrNull(0).orEmpty().filter { it.isDigit() }.take(2)
        val m = parts.getOrNull(1).orEmpty().filter { it.isDigit() }.take(2)
        "$h:$m"
    } else {
        val digits = clean.take(4)
        if (digits.length > 2) "${digits.substring(0, 2)}:${digits.substring(2)}" else digits
    }
}

/**
 * Validates and normalizes manual HH:mm input.
 * Blank string -> "" (valid empty time for retrospective observations).
 * Valid HH:mm (00:00..23:59) -> zero-padded "HH:mm".
 * Invalid string -> null.
 */
internal fun normalizeManualTimeInput(raw: String): String? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return ""
    val m = Regex("^(\\d{1,2}):(\\d{2})$").matchEntire(trimmed) ?: return null
    val h = m.groupValues[1].toIntOrNull() ?: return null
    val min = m.groupValues[2].toIntOrNull() ?: return null
    if (h !in 0..23 || min !in 0..59) return null
    return String.format(Locale.US, "%02d:%02d", h, min)
}

internal fun formatCardFallbackTitle(dateIso: String): String {
    val day = ru.rubirds.app.data.repository.parseCardCalendarDay(dateIso) ?: return "Наблюдения"
    val months = arrayOf(
        "января", "февраля", "марта", "апреля", "мая", "июня",
        "июля", "августа", "сентября", "октября", "ноября", "декабря",
    )
    return "Наблюдения ${day.dayOfMonth} ${months[day.monthValue - 1]}"
}

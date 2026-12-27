package ru.rubirds.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ru.rubirds.app.ui.screens.*
import ru.rubirds.app.ui.theme.RuBirdsTheme
import ru.rubirds.app.ui.viewmodel.MainViewModel

private enum class AppPage {
    HOME,
    CHECKLIST,
    JOURNAL,
    NEARBY,
    MY_LIST,
    SETTINGS,
}

class MainActivity : ComponentActivity() {
    private val vm: MainViewModel by viewModels()

    override fun onStop() {
        vm.stopVoiceFlow()
        super.onStop()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = android.graphics.Color.TRANSPARENT
        window.navigationBarColor = android.graphics.Color.TRANSPARENT
        val insetsCtrl = androidx.core.view.WindowCompat.getInsetsController(window, window.decorView)
        insetsCtrl.isAppearanceLightStatusBars = true
        insetsCtrl.isAppearanceLightNavigationBars = true
        setContent {
            val prefs by vm.prefs.collectAsStateWithLifecycle()
            val session by vm.session.collectAsStateWithLifecycle()
            val authUi by vm.authUi.collectAsStateWithLifecycle()
            val overlayState = remember { ru.rubirds.app.ui.components.FullscreenOverlayState() }

            androidx.compose.runtime.CompositionLocalProvider(
                ru.rubirds.app.ui.viewmodel.LocalIntroduced provides prefs.introduced,
                ru.rubirds.app.ui.viewmodel.LocalHybridKeys provides prefs.hybridKeys,
                ru.rubirds.app.ui.components.LocalFullscreenOverlayState provides overlayState,
            ) {
            RuBirdsTheme(mode = prefs.themeMode) {
            Box(modifier = Modifier.fillMaxSize()) {
                if (session == null) {
                    LoginScreen(
                        authState = authUi,
                        onSignIn = vm::signIn,
                    )
                } else {
                    var currentPage by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(AppPage.HOME) }
                    var checklistReturnPage by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(AppPage.HOME) }
                    val snackbarHost = remember { SnackbarHostState() }

                    val activeCard by vm.activeCard.collectAsStateWithLifecycle()
                    val species by vm.species.collectAsStateWithLifecycle()
                    val regions by vm.regions.collectAsStateWithLifecycle()
                    val biotopes by vm.biotopes.collectAsStateWithLifecycle()
                    val weatherList by vm.weatherList.collectAsStateWithLifecycle()
                    val criteria by vm.criteria.collectAsStateWithLifecycle()
                    val personalSpecies by vm.personalSpecies.collectAsStateWithLifecycle()
                    val seasonalScores by vm.seasonalScores.collectAsStateWithLifecycle()
                    val regionChecklist by vm.regionChecklistCodes.collectAsStateWithLifecycle()
                    val regionChecklistName by vm.regionChecklistName.collectAsStateWithLifecycle()
                    val countryChecklistPair by vm.countryChecklistCodes.collectAsStateWithLifecycle()
                    val allCards by vm.allCards.collectAsStateWithLifecycle()
                    val pendingCount by vm.pendingSyncCount.collectAsStateWithLifecycle()
                    val offlineMaps by vm.offlineMaps.collectAsStateWithLifecycle()
                    val liveTrack by vm.liveTrack.collectAsStateWithLifecycle()
                    val voiceState by vm.voiceState.collectAsStateWithLifecycle()
                    val voiceSuggestions by vm.voiceSuggestions.collectAsStateWithLifecycle()
                    val nearbyState by vm.nearbyUi.collectAsStateWithLifecycle()
                    val mapState by vm.mapUi.collectAsStateWithLifecycle()
                    val statsState by vm.statsUi.collectAsStateWithLifecycle()
                    val selectedDetail by vm.selectedSpeciesDetail.collectAsStateWithLifecycle()
                    val currentGps by vm.currentGps.collectAsStateWithLifecycle()
                    val currentDay by vm.currentDay.collectAsStateWithLifecycle()
                    val syncMsg by vm.syncMessage.collectAsStateWithLifecycle()
                    val activeEditSession by vm.activeEditSession.collectAsStateWithLifecycle()
                    val activeEditHasChanges by vm.activeEditHasChanges.collectAsStateWithLifecycle()
                    val activeEditDraftObsJson by vm.activeEditDraftObservationJson.collectAsStateWithLifecycle()
                    val activeEditSessionCardIds by vm.activeEditSessionCardIds.collectAsStateWithLifecycle()

                    val lifecycleOwner = androidx.compose.ui.platform.LocalLifecycleOwner.current
                    DisposableEffect(lifecycleOwner) {
                        val obs = androidx.lifecycle.LifecycleEventObserver { _, event ->
                            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                                vm.refreshCurrentDay()
                            } else if (event == androidx.lifecycle.Lifecycle.Event.ON_STOP) {
                                vm.stopVoiceFlow()
                            }
                        }
                        lifecycleOwner.lifecycle.addObserver(obs)
                        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
                    }
                    val catalogError by vm.catalogError.collectAsStateWithLifecycle()
                    val isSyncing by vm.isSyncing.collectAsStateWithLifecycle()
                    val liferBanner by vm.liferBanner.collectAsStateWithLifecycle()

                    LaunchedEffect(syncMsg) {
                        val msg = syncMsg
                        if (!msg.isNullOrBlank()) {
                            snackbarHost.showSnackbar(msg)
                            vm.clearSyncMessage()
                        }
                    }

                    BackHandler(enabled = currentPage != AppPage.HOME) {
                        if (currentPage == AppPage.CHECKLIST) {
                            vm.stopVoiceFlow()
                            vm.leaveChecklist()
                            currentPage = checklistReturnPage
                            checklistReturnPage = AppPage.HOME
                        } else {
                            currentPage = AppPage.HOME
                        }
                    }

                    Scaffold(
                        contentWindowInsets = WindowInsets(0, 0, 0, 0),
                        bottomBar = {
                            if (currentPage == AppPage.HOME) {
                                HomeBottomDock(
                                    pendingCount = pendingCount,
                                    onOpenJournal = { currentPage = AppPage.JOURNAL },
                                    onOpenNearby = { currentPage = AppPage.NEARBY },
                                    onOpenMyList = { currentPage = AppPage.MY_LIST },
                                    onOpenSettings = { currentPage = AppPage.SETTINGS },
                                )
                            }
                        },
                        snackbarHost = {
                            SnackbarHost(
                                hostState = snackbarHost,
                                modifier = if (currentPage == AppPage.HOME) Modifier else Modifier.navigationBarsPadding(),
                            )
                        },
                    ) { innerPadding ->
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(innerPadding),
                        ) {
                            when (currentPage) {
                                AppPage.HOME -> HomeScreen(
                                    session = session,
                                    activeDraft = activeCard,
                                    liveTrack = liveTrack,
                                    pendingCount = pendingCount,
                                    currentDay = currentDay,
                                    catalogError = catalogError,
                                    speciesCount = species.size,
                                    isSyncing = isSyncing,
                                    syncStage = vm.journalProgress.collectAsStateWithLifecycle().value,
                                    onStartNewObservation = {
                                        vm.startNewDraftCard()
                                        checklistReturnPage = AppPage.HOME
                                        currentPage = AppPage.CHECKLIST
                                    },
                                    onContinueObservation = {
                                        checklistReturnPage = AppPage.HOME
                                        currentPage = AppPage.CHECKLIST
                                    },
                                    onRetryCatalogs = vm::refreshCatalogsOnly,
                                )

                                AppPage.CHECKLIST -> ChecklistScreen(
                                    activeCardBundle = activeCard,
                                    species = species,
                                    regions = regions,
                                    biotopes = biotopes,
                                    weatherList = weatherList,
                                    criteria = criteria,
                                    seasonalScores = seasonalScores,
                                    seen = vm.seen.collectAsStateWithLifecycle().value,
                                    regionChecklist = regionChecklist,
                                    regionChecklistName = regionChecklistName,
                                    countryChecklist = countryChecklistPair.second,
                                    countryChecklistName = countryChecklistPair.first,
                                    catalogError = catalogError,
                                    liveTrack = liveTrack,
                                    voiceState = voiceState,
                                    voiceSuggestions = voiceSuggestions,
                                    currentGps = currentGps,
                                    currentDay = currentDay,
                                    liferBanner = liferBanner,
                                    onBackHome = {
                                        vm.leaveChecklist()
                                        currentPage = checklistReturnPage
                                        checklistReturnPage = AppPage.HOME
                                    },
                                    onDismissLifer = vm::clearLiferBanner,
                                    onRetryCatalogs = vm::refreshCatalogsOnly,
                                    onUpdateCard = vm::updateActiveCard,
                                    onAddSpecies = { tx, cnt, lat, lon, retrospective, allowGps, source, copiedObsId ->
                                        vm.addOrIncrementSpecies(
                                            taxon = tx,
                                            delta = cnt,
                                            explicitLat = lat,
                                            explicitLon = lon,
                                            fromVoice = false,
                                            allowRetrospectiveEdit = retrospective,
                                            allowGps = allowGps,
                                            coordinateSource = source,
                                            copiedFromObsId = copiedObsId,
                                        )
                                    },
                                    onUpdateObservation = { obs, explicitCoordChange, onSaved ->
                                        vm.updateObservation(obs, explicitCoordinateChange = explicitCoordChange, onSaved = onSaved)
                                    },
                                    onUpdateCommonCardCoordinates = { lat, lon, onDone ->
                                        vm.updateCommonCardCoordinates(lat, lon, onDone)
                                    },
                                    onIncrement = { obs, retrospective ->
                                        vm.incrementPoint(obs, allowRetrospectiveEdit = retrospective)
                                    },
                                    onRemoveObservation = vm::removeObservation,
                                    onUploadCard = vm::uploadActiveCard,
                                    onSaveWithoutUpload = vm::finishLocal,
                                    onToggleTrack = vm::toggleTrackRecording,
                                    onStartVoice = vm::startVoiceFlow,
                                    voiceNotice = vm.voiceNotice.collectAsStateWithLifecycle().value,
                                    voicePending = vm.voicePending.collectAsStateWithLifecycle().value,
                                    onVoiceChoice = vm::chooseVoiceTaxon,
                                    onResetVoice = vm::resetVoiceDictionary,
                                    onDismissChoice = vm::dismissVoiceChoice,
                                    onStopVoice = vm::stopVoiceFlow,
                                    onStartSmartVoice = vm::startSmartVoice,
                                    smartVoiceActive = vm.smartVoiceActive.collectAsStateWithLifecycle().value,
                                    canCorrectVoice = vm.canCorrectVoice.collectAsStateWithLifecycle().value,
                                    onCorrectLastVoiceSpecies = vm::correctLastVoiceSpecies,
                                    onFinishSmartVoice = vm::finishSmartVoice,
                                    onCancelSmartVoice = vm::cancelSmartVoice,
                                    onDismissVoiceDraft = vm::dismissVoiceDraft,
                                    onUpdateVoiceDraftCount = vm::updateVoiceDraftCount,
                                    onSetVoiceDraftCount = vm::setVoiceDraftCount,
                                    onReplaceVoiceDraftTaxon = vm::replaceVoiceDraftTaxon,
                                    onRemoveVoiceDraftItem = vm::removeVoiceDraftItem,
                                    onSetVoiceDraftDuplicateResolution = vm::setVoiceDraftDuplicateResolution,
                                    onCommitVoiceDraft = vm::commitVoiceDraft,
                                    speechState = vm.speechState.collectAsStateWithLifecycle().value,
                                    voiceDraftItems = vm.voiceDraftItems.collectAsStateWithLifecycle().value,
                                    voiceUnrecognized = vm.voiceUnrecognized.collectAsStateWithLifecycle().value,
                                    onRequestLocation = vm::detectRegion,
                                    countryCode = vm.currentCountry.collectAsStateWithLifecycle().value,
                                    defaultRegionCode = prefs.defaultRegionCode,
                                    detectedRegionCode = vm.detectedRegionCode.collectAsStateWithLifecycle().value,
                                    frequentRegionCodes = vm.frequentRegionCodes.collectAsStateWithLifecycle().value,
                                    regionCrossing = vm.regionCrossing.collectAsStateWithLifecycle().value,
                                    onCrossingCreateNewCard = vm::createNewCardForCrossing,
                                    onCrossingSetCountry = vm::switchCardRegionToCountry,
                                    onDismissCrossing = vm::dismissRegionCrossing,
                                    onRegionSelected = vm::selectRegion,
                                    hasActiveEditSession = activeEditSession != null,
                                    activeEditHasChanges = activeEditHasChanges,
                                    draftObservationJson = activeEditDraftObsJson,
                                    onBeginEditSession = vm::beginEditActiveCard,
                                    onDequeueAndBeginEdit = vm::dequeueAndBeginEditActiveCard,
                                    onSaveDraftObservation = vm::saveDraftObservation,
                                    draftOwner = session?.login.orEmpty(),
                                    readFieldDraft = vm::readFieldDraft,
                                    writeFieldDraft = vm::writeFieldDraft,
                                    onCommitEditSession = vm::commitEditActiveCard,
                                    onDiscardEditSession = vm::discardEditActiveCard,
                                    onRestoreFromServer = vm::restoreCardFromServer,
                                )

                                AppPage.JOURNAL -> JournalScreen(
                                    cards = allCards,
                                    regions = regions,
                                    activeEditSessionCardIds = activeEditSessionCardIds,
                                    onBackHome = { currentPage = AppPage.HOME },
                                    onEditCard = { localId ->
                                        vm.openCardForEditing(localId)
                                        checklistReturnPage = AppPage.JOURNAL
                                        currentPage = AppPage.CHECKLIST
                                    },
                                    onUploadCard = vm::uploadSpecificCard,
                                    onResolve = vm::resolveConflict,
                                    onMarkDelete = vm::markCardDelete,
                                    onReconcileCard = vm::reconcileCard,
                                    progress = vm.journalProgress.collectAsStateWithLifecycle().value,
                                    onSyncAll = { vm.refreshAll(full = false) },
                                )

                                AppPage.NEARBY -> MapAndNearbyScreen(
                                    mapState = mapState,
                                    nearbyState = nearbyState,
                                    nearbyObsState = vm.nearbyObsUi.collectAsStateWithLifecycle().value,
                                    species = species,
                                    regions = regions,
                                    defaultRegionCode = prefs.defaultRegionCode,
                                    detectedRegionCode = vm.detectedRegionCode.collectAsStateWithLifecycle().value,
                                    frequentRegionCodes = vm.frequentRegionCodes.collectAsStateWithLifecycle().value,
                                    offlineMaps = offlineMaps,
                                    activeCard = activeCard,
                                    currentGps = currentGps,
                                    onBackHome = {
                                        vm.clearNearbyObservations()
                                        currentPage = AppPage.HOME
                                    },
                                    regionName = prefs.defaultRegionName,
                                    onLoadMapBbox = { s, n, w, e, tax, from, goal, season, reg ->
                                        vm.loadMapViewport(from, s, n, w, e, taxonCode = tax, goal = goal, season = season, regionOverride = reg)
                                    },
                                    onToggleOnlyMine = vm::toggleMapOnlyMine,
                                    onRefreshNearby = { lat, lon, r, d, season, reg, mine, fixed ->
                                        vm.refreshNearby(lat, lon, r, d, season, regionOverride = reg, onlyMine = mine, setFixedCenter = fixed)
                                    },
                                    onLoadNearbyObs = { title, sub, chips, lat, lon, r, d, season, mine, tax, goal, reg, s, n, w, e ->
                                        vm.loadNearbyObservations(
                                            title = title, subtitle = sub, speciesChips = chips,
                                            lat = lat, lon = lon, radiusKm = r, days = d, seasonMode = season,
                                            onlyMine = mine, taxonCode = tax, goal = goal, regionName = reg,
                                            south = s, north = n, west = w, east = e,
                                        )
                                    },
                                    onLoadMoreNearbyObs = vm::loadMoreNearbyObservations,
                                    onSetNearbyObsSort = vm::setNearbyObservationsSort,
                                    onClearNearbyObs = vm::clearNearbyObservations,
                                    locate = vm::readLastKnownLocation,
                                    onRequestFreshLocation = vm::requestFreshLocation,
                                    onDownloadRegion = vm::startOfflineRegionDownload,
                                    onCancelDownload = vm::cancelOfflineRegionDownload,
                                    onRemoveOfflineRegion = vm::removeOfflineRegion,
                                    cacheSizeBytes = vm.mapDownloader::cacheSizeBytes,
                                )

                                AppPage.MY_LIST -> MyListAndCatalogScreen(
                                    loadStats = vm::filteredStats,
                                    stats = statsState,
                                    species = vm.listCatalog.collectAsStateWithLifecycle().value,
                                    regions = regions,
                                    personalSpecies = personalSpecies,
                                    selectedDetail = selectedDetail,
                                    isSyncing = isSyncing,
                                    onBackHome = { currentPage = AppPage.HOME },
                                    onOpenSpecies = vm::openSpeciesDetail,
                                    onCloseDetail = vm::closeSpeciesDetail,
                                    onRefresh = { vm.refreshAll(full = false) },
                                    defaultRegionCode = prefs.defaultRegionCode,
                                    detectedRegionCode = vm.detectedRegionCode.collectAsStateWithLifecycle().value,
                                    frequentRegionCodes = vm.frequentRegionCodes.collectAsStateWithLifecycle().value,
                                )

                                AppPage.SETTINGS -> SettingsScreen(
                                    voiceDiagnostics = vm.voiceDiagnostics.collectAsStateWithLifecycle().value,
                                    prefs = prefs,
                                    session = session,
                                    regions = regions,
                                    offlineMaps = offlineMaps,
                                    catalogError = catalogError,
                                    speciesCount = species.count { it.isSpecies && !ru.rubirds.app.ui.viewmodel.isExcludedTaxonCode(it.code, prefs.hybridKeys) },
                                    cacheSizeBytes = vm.mapDownloader::cacheSizeBytes,
                                    onBackHome = { currentPage = AppPage.HOME },
                                    onSelectDefaultRegion = vm::updateDefaultRegion,
                                    onSetTheme = vm::setThemeMode,
                                    onUpdateTargets = vm::updateTargetPreferences,
                                    onDownloadRegion = vm::startOfflineRegionDownload,
                                    onCancelDownload = vm::cancelOfflineRegionDownload,
                                    onRemoveOfflineRegion = vm::removeOfflineRegion,
                                    onRefreshCatalogs = vm::refreshCatalogsOnly,
                                    onSignOut = vm::signOut,
                                    detectedRegionCode = vm.detectedRegionCode.collectAsStateWithLifecycle().value,
                                    frequentRegionCodes = vm.frequentRegionCodes.collectAsStateWithLifecycle().value,
                                )
                            }
                        }
                    }
                }
                ru.rubirds.app.ui.components.FullscreenOverlayHost(state = overlayState)
            }
            }
            }
        }
    }
}
